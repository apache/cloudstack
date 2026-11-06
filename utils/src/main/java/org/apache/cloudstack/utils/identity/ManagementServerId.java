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

// Keeps the management server ID the same across restarts
final class ManagementServerId {

    private ManagementServerId() {
    }

    // Find the ID file and load the ID
    static long get() {
        Path path = Paths.get(System.getProperty("management.server.id.file",
                Paths.get(System.getProperty("user.home"), ".cloudstack", "management-server.id").toString()));
        try {
            // Use the ID from management.server.id if it is set
            // Otherwise, read the saved ID from the file at path
            // If the file does not exist, look for the old ID in the database first
            return load(path, System.getProperty("management.server.id"), ManagementServerId::initialId,
                    id -> validate(id, database(), System.getProperty("management.server.id.previous.ip")),
                    System.getProperty("management.server.id.reset.from"),
                    () -> freshId(database(), new SecureRandom()::nextLong));
        } catch (IOException | IllegalArgumentException e) {
            // Stop with a clear error instead of silently choosing a different identity
            throw new CloudRuntimeException("Unable to load the management server ID from " + path, e);
        }
    }

    // Recover the old server ID before asking a network card for a new one
    private static long initialId() {
        ManagementServerIdProvider provider = database();
        OptionalLong existingId = provider.findExistingId();
        return existingId.isPresent() ? existingId.getAsLong() : MacAddress.getMacAddress().toLong();
    }

    private static ManagementServerIdProvider database() {
        return ServiceLoader.load(ManagementServerIdProvider.class).findFirst()
                .orElseThrow(() -> new CloudRuntimeException("Management server ID database lookup is unavailable"));
    }

    // A different recorded IP needs an explicit choice before startup can continue
    static void validate(long id, ManagementServerIdProvider provider, String previousIp) {
        Optional<String> recordedIp = provider.findServiceIp(id);
        if (recordedIp.isPresent() && !recordedIp.get().equals(provider.getServiceIp())
                && !recordedIp.get().equals(previousIp)) {
            throw new CloudRuntimeException("Management server ID " + id + " is recorded at " + recordedIp.get()
                    + " but this server uses " + provider.getServiceIp() + ". Startup stopped before registration. "
                    + "For a new cloned server with a copied ID file, set -Dmanagement.server.id.reset.from=" + id
                    + ". For the same server moved to a new IP, stop the old instance and set "
                    + "-Dmanagement.server.id.previous.ip=" + recordedIp.get() + ". See INSTALL.md");
        }
    }

    // Give a confirmed clone a fresh ID that is not already in the database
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

    static long load(Path path, String configuredId, LongSupplier initialId, LongConsumer validate,
            String resetFrom, LongSupplier newId) throws IOException {
        // A reset names the copied ID so leaving the setting in place cannot reset it again
        Long copiedId = resetFrom == null ? null : parse(resetFrom);
        if (configuredId != null) {
            if (copiedId != null) {
                throw new IllegalArgumentException("Remove management.server.id before using management.server.id.reset.from");
            }
            long id = parse(configuredId);
            validate.accept(id);
            return id;
        }

        // Ensure the directory exists, then lock the neighboring .lock file so
        // two processes cannot initialize the same identity file at the same time
        Files.createDirectories(path.toAbsolutePath().getParent());
        try (FileChannel lockChannel = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = lockChannel.lock()) {
            // Reuse the saved ID without checking network interfaces again
            if (Files.exists(path)) {
                // An ID is a short number; reject an unexpectedly large file
                if (Files.size(path) > 64) {
                    throw new IllegalArgumentException("Invalid management server ID file");
                }
                long savedId = parse(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
                if (copiedId == null || copiedId.longValue() != savedId) {
                    validate.accept(savedId);
                    return savedId;
                }
                // Only an explicit reset may replace the copied ID
                long replacement = parse(Long.toString(newId.getAsLong()));
                if (replacement == savedId) {
                    throw new IllegalArgumentException("A cloned server must receive a different ID");
                }
                validate.accept(replacement);
                save(path, replacement);
                return replacement;
            }
            if (copiedId != null) {
                throw new IllegalArgumentException("management.server.id.reset.from requires an existing copied ID file");
            }

            // With no saved file, recover the old ID or create one for a new server
            long id = parse(Long.toString(initialId.getAsLong()));
            validate.accept(id);
            save(path, id);
            return id;
        }
    }

    private static void save(Path path, long id) throws IOException {
        // Write in the same directory so the completed file can be renamed atomically
        Path temporary = Files.createTempFile(path.toAbsolutePath().getParent(), "management-server-id-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(id + "\n");
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                // Flush the complete ID to storage before publishing it
                channel.force(true);
            }
            // Make the completed file appear under its final name in one operation
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // Clean up after a failed save; a successful move already removed this name
            Files.deleteIfExists(temporary);
        }
    }

    // Ignore surrounding whitespace and require a positive whole number that fits in a Java long
    private static long parse(String value) {
        long id = Long.parseLong(value.trim());
        if (id <= 0) {
            throw new IllegalArgumentException("Management server ID must be a positive integer");
        }
        return id;
    }
}
