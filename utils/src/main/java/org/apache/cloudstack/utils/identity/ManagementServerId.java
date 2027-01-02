// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

package org.apache.cloudstack.utils.identity;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.ServiceLoader;
import java.util.function.LongSupplier;
import java.util.function.LongConsumer;

import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.MacAddress;

/**
 * Keeps the management server ID the same across restarts
 */
final class ManagementServerId {

    private ManagementServerId() {
    }

    /**
     * Loads the configured or saved ID, or recovers the previous ID on first startup after an upgrade
     */
    static long get() {
        Path path = Paths.get(System.getProperty("management.server.id.file",
                Paths.get(System.getProperty("user.home"), ".cloudstack", "management-server.id").toString()));
        try {
            return load(path, System.getProperty("management.server.id"), ManagementServerId::initialId,
                    id -> validate(id, database(), System.getProperty("management.server.id.previous.ip")),
                    System.getProperty("management.server.id.reset.from"),
                    () -> freshId(database(), new SecureRandom()::nextLong));
        } catch (IOException | IllegalArgumentException e) {
            throw new CloudRuntimeException("Unable to load the management server ID from " + path, e);
        }
    }

    private static long initialId() {
        ManagementServerIdProvider provider = database();
        OptionalLong existingId = provider.findExistingId();
        return existingId.isPresent() ? existingId.getAsLong() : MacAddress.getMacAddress().toLong();
    }

    private static ManagementServerIdProvider database() {
        return ServiceLoader.load(ManagementServerIdProvider.class).findFirst()
                .orElseThrow(() -> new CloudRuntimeException("Management server ID database lookup is unavailable"));
    }

    /**
     * Requires explicit confirmation before reusing an ID recorded at a different IP
     */
    static void validate(long id, ManagementServerIdProvider provider, String previousIp) {
        Optional<String> recordedIp = provider.findServiceIp(id);
        if (recordedIp.isPresent() && !recordedIp.get().equals(provider.getServiceIp())
                && !recordedIp.get().equals(previousIp)) {
            throw new CloudRuntimeException("Management server ID " + id + " is recorded at " + recordedIp.get()
                    + ", but this server is configured for " + provider.getServiceIp() + ". "
                    + "CloudStack stopped to avoid using the same ID on two servers if this VM is a clone.\n\n"
                    + "For a new cloned server with a copied ID file, set\n"
                    + "-Dmanagement.server.id.reset.from=" + id + "\n\n"
                    + "For the same server moved to a new IP, stop the old instance and set\n"
                    + "-Dmanagement.server.id.previous.ip=" + recordedIp.get() + "\n"
                    + "See INSTALL.md.");
        }
    }

    static long freshId(ManagementServerIdProvider provider, LongSupplier random) {
        for (int attempt = 0; attempt < 16; attempt++) {
            long id = random.getAsLong() & Long.MAX_VALUE;
            if (id > 0 && !provider.findServiceIp(id).isPresent()) {
                return id;
            }
        }
        throw new CloudRuntimeException("Unable to choose an unused management server ID");
    }

    static long load(Path path, String configuredId, LongSupplier initialId) throws IOException {
        return load(path, configuredId, initialId, id -> { }, null, initialId);
    }

    /**
     * Loads or initializes the ID under a shared file lock
     * A reset applies once because it identifies the copied ID to replace
     */
    static long load(Path path, String configuredId, LongSupplier initialId, LongConsumer validate,
            String resetFrom, LongSupplier newId) throws IOException {
        Long copiedId = resetFrom == null ? null : parse(resetFrom);
        if (configuredId != null) {
            if (copiedId != null) {
                throw new IllegalArgumentException("Remove management.server.id before using management.server.id.reset.from");
            }
            long id = parse(configuredId);
            validate.accept(id);
            return id;
        }

        Files.createDirectories(path.toAbsolutePath().getParent());
        try (FileChannel lockChannel = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = lockChannel.lock()) {
            if (Files.exists(path)) {
                return loadOrReplaceSavedId(path, validate, copiedId, newId);
            }
            if (copiedId != null) {
                throw new IllegalArgumentException("management.server.id.reset.from requires an existing copied ID file");
            }

            long id = parse(Long.toString(initialId.getAsLong()));
            validate.accept(id);
            save(path, id);
            return id;
        }
    }

    /**
     * Reuses the saved ID unless an explicit reset names that ID
     * The caller holds the file lock through validation and replacement
     */
    private static long loadOrReplaceSavedId(Path path, LongConsumer validate, Long copiedId, LongSupplier newId) throws IOException {
        if (Files.size(path) > 64) {
            throw new IllegalArgumentException("Invalid management server ID file");
        }
        long savedId = parse(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
        if (copiedId == null || copiedId.longValue() != savedId) {
            validate.accept(savedId);
            return savedId;
        }
        long replacement = parse(Long.toString(newId.getAsLong()));
        if (replacement == savedId) {
            throw new IllegalArgumentException("A cloned server must receive a different ID");
        }
        validate.accept(replacement);
        save(path, replacement);
        return replacement;
    }

    /**
     * Writes the complete ID to a temporary file in the same directory for an atomic rename
     */
    private static void save(Path path, long id) throws IOException {
        Path temporary = Files.createTempFile(path.toAbsolutePath().getParent(), "management-server-id-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(id + "\n");
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static long parse(String value) {
        long id = Long.parseLong(value.trim());
        if (id <= 0) {
            throw new IllegalArgumentException("Management server ID must be a positive integer");
        }
        return id;
    }
}
