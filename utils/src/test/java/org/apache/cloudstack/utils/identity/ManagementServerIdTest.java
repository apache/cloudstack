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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.MacAddress;

public class ManagementServerIdTest {

    // Give each test its own temporary folder
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    // Choose where this test will save its ID
    private Path idFile() {
        return folder.getRoot().toPath().resolve("identity/management-server.id");
    }

    // Fail the test if the code asks for a new ID when it should not
    private LongSupplier unexpectedLookup() {
        return () -> {
            throw new AssertionError("Network interfaces must not be consulted");
        };
    }

    // Keep the saved ID even when the network card would give a different ID
    @Test
    public void preservesInitialIdWhenNetworkInterfacesChange() throws IOException {
        Path path = idFile();
        assertEquals(130014950130305L, ManagementServerId.load(path, null, () -> 130014950130305L));
        assertEquals(130014950130305L, ManagementServerId.load(path, null, () -> 42L));
        assertEquals(130014950130305L, ManagementServerId.load(path, null, unexpectedLookup()));
    }

    // Use the chosen ID first and keep the saved ID for later
    @Test
    public void configuredIdTakesPrecedenceOverSavedId() throws IOException {
        Path path = idFile();
        ManagementServerId.load(path, null, () -> 42L);
        assertEquals(123L, ManagementServerId.load(path, "123", unexpectedLookup()));
        assertEquals(42L, ManagementServerId.load(path, null, unexpectedLookup()));
    }

    // A chosen ID still works when we cannot save a file
    @Test
    public void configuredIdDoesNotRequireWritableStorage() throws IOException {
        Path path = folder.newFile("not-a-directory").toPath().resolve("id");
        assertEquals(123L, ManagementServerId.load(path, "123", unexpectedLookup()));
    }

    // Reject bad IDs from the settings and do not save them
    @Test
    public void rejectsInvalidConfiguredIds() {
        for (String value : new String[] {"", "0", "-1", "invalid", "9223372036854775808"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ManagementServerId.load(idFile(), value, unexpectedLookup()));
        }
        assertFalse(Files.exists(idFile()));
    }

    // Reject a bad saved ID without changing its file
    @Test
    public void rejectsInvalidSavedIdsWithoutReplacingThem() throws IOException {
        Path path = folder.newFile("id").toPath();
        for (String value : new String[] {"", "0", "-1", "invalid", "9223372036854775808", "1".repeat(65)}) {
            Files.write(path, value.getBytes(StandardCharsets.UTF_8));
            assertThrows(IllegalArgumentException.class,
                    () -> ManagementServerId.load(path, null, unexpectedLookup()));
            assertEquals(value, Files.readString(path));
        }
    }

    // Do not save a new ID if it is zero or negative
    @Test
    public void rejectsInvalidInitialIdsWithoutSavingThem() {
        for (long value : new long[] {0L, -1L}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ManagementServerId.load(idFile(), null, () -> value));
        }
        assertFalse(Files.exists(idFile()));
    }

    // Report an error when the ID file cannot be saved
    @Test
    public void failsWhenIdentityCannotBeSaved() throws IOException {
        Path path = folder.newFile("not-a-directory").toPath().resolve("id");
        assertThrows(IOException.class, () -> ManagementServerId.load(path, null, unexpectedLookup()));
    }

    // A failed write leaves no broken ID file and a later try can succeed
    @Test
    public void failedInitialWriteDoesNotPublishAnInvalidIdentity() throws IOException {
        Path path = idFile();
        AtomicReference<FileChannel> underlyingWriter = new AtomicReference<>();
        // Make the file writer fail on purpose
        FileChannel failedWriter = Mockito.mock(FileChannel.class);
        Mockito.when(failedWriter.write(Mockito.any(ByteBuffer.class))).thenThrow(new IOException("Interrupted write"));
        Mockito.doAnswer(invocation -> {
            underlyingWriter.get().close();
            return null;
        }).when(failedWriter).close();

        try (MockedStatic<FileChannel> channels = Mockito.mockStatic(FileChannel.class, invocation -> {
            FileChannel channel = (FileChannel) invocation.callRealMethod();
            Path openedPath = invocation.getArgument(0);
            if (openedPath.getFileName().toString().endsWith(".lock")) {
                return channel;
            }
            underlyingWriter.compareAndSet(null, channel);
            return failedWriter;
        })) {
            assertThrows(IOException.class, () -> ManagementServerId.load(path, null, () -> 42L));
        }

        assertFalse(Files.exists(path));
        try (Stream<Path> files = Files.list(path.getParent())) {
            assertEquals(1L, files.count()); // Only the interprocess lock remains
        }
        assertEquals(43L, ManagementServerId.load(path, null, () -> 43L));
    }

    // Allow spaces around a valid ID and accept the biggest allowed number
    @Test
    public void readsWhitespaceAndFullLongIds() throws IOException {
        Path path = folder.newFile("id").toPath();
        Files.writeString(path, "  " + Long.MAX_VALUE + "\n", StandardCharsets.UTF_8);
        assertEquals(Long.MAX_VALUE, ManagementServerId.load(path, null, unexpectedLookup()));
    }

    // Use the chosen file and ID settings and report a bad saved file
    @Test
    public void usesJvmSettingsAndReportsInvalidStorage() throws IOException {
        String previousFile = System.getProperty("management.server.id.file");
        String previousId = System.getProperty("management.server.id");
        Path path = folder.newFile("id").toPath();
        try (ProviderMock lookup = new ProviderMock()) {
            System.setProperty("management.server.id.file", path.toString());
            System.clearProperty("management.server.id");
            Files.writeString(path, "42\n", StandardCharsets.UTF_8);
            assertEquals(42L, ManagementServerId.get());

            System.setProperty("management.server.id", "123");
            assertEquals(123L, ManagementServerId.get());

            System.clearProperty("management.server.id");
            Files.writeString(path, "invalid", StandardCharsets.UTF_8);
            assertThrows(CloudRuntimeException.class, ManagementServerId::get);
        } finally {
            restoreProperty("management.server.id.file", previousFile);
            restoreProperty("management.server.id", previousId);
        }
    }

    // Save the database ID on upgrade even when the network card gives another ID
    @Test
    public void recoversDatabaseIdBeforeMacAndKeepsItOnRestart() throws IOException {
        checkDatabaseRecovery(OptionalLong.of(111L), false);
    }

    // Only a server with no matching database record gets a MAC based ID
    @Test
    public void newServerUsesMacWhenDatabaseHasNoRecord() throws IOException {
        checkDatabaseRecovery(OptionalLong.empty(), false);
    }

    // Failed database lookups must not leave a new permanent ID file
    @Test
    public void databaseFailureDoesNotCreateIdFile() throws IOException {
        checkDatabaseRecovery(OptionalLong.empty(), true);
    }

    @SuppressWarnings("unchecked")
    private void checkDatabaseRecovery(OptionalLong recovered, boolean fail) throws IOException {
        String previousFile = System.getProperty("management.server.id.file");
        String previousId = System.getProperty("management.server.id");
        Path path = idFile();
        ServiceLoader<ManagementServerIdProvider> loader = Mockito.mock(ServiceLoader.class);
        ManagementServerIdProvider provider = Mockito.mock(ManagementServerIdProvider.class);
        try (MockedStatic<ServiceLoader> services = Mockito.mockStatic(ServiceLoader.class);
                MockedStatic<MacAddress> mac = Mockito.mockStatic(MacAddress.class)) {
            System.setProperty("management.server.id.file", path.toString());
            System.clearProperty("management.server.id");
            services.when(() -> ServiceLoader.load(ManagementServerIdProvider.class)).thenReturn(loader);
            Mockito.when(loader.findFirst()).thenReturn(Optional.of(provider));
            if (fail) {
                Mockito.when(provider.findExistingId()).thenThrow(new CloudRuntimeException("Database unavailable"));
                assertThrows(CloudRuntimeException.class, ManagementServerId::get);
                assertFalse(Files.exists(path));
                mac.verifyNoInteractions();
            } else {
                Mockito.when(provider.findExistingId()).thenReturn(recovered);
                MacAddress address = Mockito.mock(MacAddress.class);
                mac.when(MacAddress::getMacAddress).thenReturn(address);
                Mockito.when(address.toLong()).thenReturn(222L);
                long expected = recovered.orElse(222L);
                assertEquals(expected, ManagementServerId.get());
                assertEquals(Long.toString(expected), Files.readString(path).trim());
                Mockito.when(provider.findExistingId()).thenThrow(new AssertionError("Saved IDs must skip the database"));
                assertEquals(expected, ManagementServerId.get());
                Mockito.verify(provider).findExistingId();
                if (recovered.isPresent()) {
                    mac.verifyNoInteractions();
                }
            }
        } finally {
            restoreProperty("management.server.id.file", previousFile);
            restoreProperty("management.server.id", previousId);
        }
    }

    // Keep the ID when the database already records this server IP
    @Test
    public void matchingIpIsAllowed() {
        ManagementServerId.validate(111L, provider("192.0.2.1", "192.0.2.1"), null);
    }

    // Stop a possible clone and tell the admin the two choices
    @Test
    public void differentIpRequiresExplicitChoice() {
        CloudRuntimeException error = assertThrows(CloudRuntimeException.class,
                () -> ManagementServerId.validate(111L, provider("192.0.2.1", "192.0.2.2"), null));
        assertTrue(error.getMessage().contains("192.0.2.1"));
        assertTrue(error.getMessage().contains("192.0.2.2"));
        assertTrue(error.getMessage().contains("reset.from=111"));
        assertTrue(error.getMessage().contains("previous.ip=192.0.2.1"));
    }

    // The original server may keep its ID after confirming its recorded old IP
    @Test
    public void confirmedIpMoveKeepsIdentity() {
        ManagementServerId.validate(111L, provider("192.0.2.1", "192.0.2.2"), "192.0.2.1");
        assertThrows(CloudRuntimeException.class,
                () -> ManagementServerId.validate(111L, provider("192.0.2.1", "192.0.2.2"), "192.0.2.3"));
    }

    // An ID that has not been registered yet is allowed
    @Test
    public void unregisteredIdIsAllowed() {
        ManagementServerId.validate(222L, provider("192.0.2.1", "192.0.2.2"), null);
    }

    // A rejected clone must keep the copied file untouched
    @Test
    public void rejectedCloneDoesNotChangeSavedId() throws IOException {
        Path path = folder.newFile("copied-id").toPath();
        Files.writeString(path, "111\n");
        assertThrows(CloudRuntimeException.class, () -> ManagementServerId.load(path, null, unexpectedLookup(),
                id -> ManagementServerId.validate(id, provider("192.0.2.1", "192.0.2.2"), null), null, unexpectedLookup()));
        assertEquals("111\n", Files.readString(path));
    }

    // A conflicting first ID must not create a permanent file
    @Test
    public void rejectedInitialIdDoesNotCreateFile() {
        assertThrows(CloudRuntimeException.class, () -> ManagementServerId.load(idFile(), null, () -> 111L,
                id -> ManagementServerId.validate(id, provider("192.0.2.1", "192.0.2.2"), null), null, unexpectedLookup()));
        assertFalse(Files.exists(idFile()));
    }

    // Replace the copied ID once and keep the replacement on later starts
    @Test
    public void cloneResetIsPersistentAndRepeatSafe() throws IOException {
        Path path = folder.newFile("copied-id").toPath();
        Files.writeString(path, "111\n");
        ManagementServerIdProvider lookup = provider("192.0.2.1", "192.0.2.2");
        assertEquals(222L, ManagementServerId.load(path, null, unexpectedLookup(),
                id -> ManagementServerId.validate(id, lookup, null), "111", () -> 222L));
        assertEquals("222\n", Files.readString(path));
        assertEquals(222L, ManagementServerId.load(path, null, unexpectedLookup(),
                id -> ManagementServerId.validate(id, lookup, null), "111", unexpectedLookup()));
    }

    // A reset needs a copied file and must not compete with an explicit ID
    @Test
    public void rejectsInvalidResetRequests() {
        assertThrows(IllegalArgumentException.class, () -> ManagementServerId.load(idFile(), null,
                unexpectedLookup(), id -> { }, "111", unexpectedLookup()));
        assertThrows(IllegalArgumentException.class, () -> ManagementServerId.load(idFile(), "123",
                unexpectedLookup(), id -> { }, "111", unexpectedLookup()));
        assertThrows(IllegalArgumentException.class, () -> ManagementServerId.load(idFile(), null,
                unexpectedLookup(), id -> { }, "bad", unexpectedLookup()));
        assertFalse(Files.exists(idFile()));
    }

    // A bad replacement must leave the old file unchanged
    @Test
    public void rejectedReplacementKeepsOldFile() throws IOException {
        Path path = folder.newFile("copied-id").toPath();
        Files.writeString(path, "111\n");
        assertThrows(IllegalArgumentException.class, () -> ManagementServerId.load(path, null,
                unexpectedLookup(), id -> { }, "111", () -> 111L));
        assertThrows(CloudRuntimeException.class, () -> ManagementServerId.load(path, null,
                unexpectedLookup(), id -> { throw new CloudRuntimeException("Lookup failed"); }, "111", () -> 222L));
        assertEquals("111\n", Files.readString(path));
    }

    // A failed replacement write must preserve the original ID file
    @Test
    public void failedResetWriteKeepsOldFile() throws IOException {
        Path path = folder.newFile("copied-id").toPath();
        Files.writeString(path, "111\n");
        try (MockedStatic<FileChannel> channels = Mockito.mockStatic(FileChannel.class, Mockito.CALLS_REAL_METHODS)) {
            channels.when(() -> FileChannel.open(Mockito.any(Path.class), Mockito.eq(java.nio.file.StandardOpenOption.WRITE)))
                    .thenThrow(new IOException("Write failed"));
            assertThrows(IOException.class, () -> ManagementServerId.load(path, null,
                    unexpectedLookup(), id -> { }, "111", () -> 222L));
        }
        assertEquals("111\n", Files.readString(path));
        assertEquals(222L, ManagementServerId.load(path, null, unexpectedLookup(), id -> { }, "111", () -> 222L));
    }

    // Skip zero and IDs that are already recorded in the database
    @Test
    public void choosesUnusedPositiveCloneId() {
        ManagementServerIdProvider lookup = provider("192.0.2.1", "192.0.2.2");
        java.util.Iterator<Long> values = List.of(0L, 111L, 222L).iterator();
        assertEquals(222L, ManagementServerId.freshId(lookup, () -> values.next()));
        assertThrows(CloudRuntimeException.class, () -> ManagementServerId.freshId(lookup, () -> 111L));
    }

    // The real settings must keep a moved server ID or reset a copied ID only once
    @Test
    public void startupSettingsHandleIpMoveAndCloneReset() throws IOException {
        String oldFile = System.getProperty("management.server.id.file");
        String oldId = System.getProperty("management.server.id");
        String oldIp = System.getProperty("management.server.id.previous.ip");
        String oldReset = System.getProperty("management.server.id.reset.from");
        Path path = folder.newFile("copied-id").toPath();
        Files.writeString(path, "111\n");
        try (ProviderMock lookup = new ProviderMock()) {
            Mockito.when(lookup.provider.findServiceIp(111L)).thenReturn(Optional.of("192.0.2.1"));
            Mockito.when(lookup.provider.getServiceIp()).thenReturn("192.0.2.2");
            System.setProperty("management.server.id.file", path.toString());
            System.clearProperty("management.server.id");
            System.clearProperty("management.server.id.previous.ip");
            System.clearProperty("management.server.id.reset.from");
            assertThrows(CloudRuntimeException.class, ManagementServerId::get);
            assertEquals("111\n", Files.readString(path));
            System.setProperty("management.server.id.previous.ip", "192.0.2.1");
            assertEquals(111L, ManagementServerId.get());
            System.clearProperty("management.server.id.previous.ip");
            System.setProperty("management.server.id.reset.from", "111");
            long replacement = ManagementServerId.get();
            assertTrue(replacement > 0 && replacement != 111L);
            assertEquals(Long.toString(replacement), Files.readString(path).trim());
            assertEquals(replacement, ManagementServerId.get());
        } finally {
            restoreProperty("management.server.id.file", oldFile);
            restoreProperty("management.server.id", oldId);
            restoreProperty("management.server.id.previous.ip", oldIp);
            restoreProperty("management.server.id.reset.from", oldReset);
        }
    }

    private ManagementServerIdProvider provider(String recordedIp, String currentIp) {
        ManagementServerIdProvider lookup = Mockito.mock(ManagementServerIdProvider.class);
        Mockito.when(lookup.findServiceIp(111L)).thenReturn(Optional.of(recordedIp));
        Mockito.when(lookup.getServiceIp()).thenReturn(currentIp);
        return lookup;
    }

    // Supply a fake database lookup without opening a real database connection
    private static class ProviderMock implements AutoCloseable {
        final ManagementServerIdProvider provider = Mockito.mock(ManagementServerIdProvider.class);
        final MockedStatic<ServiceLoader> services;

        @SuppressWarnings("unchecked")
        ProviderMock() {
            ServiceLoader<ManagementServerIdProvider> loader = Mockito.mock(ServiceLoader.class);
            Mockito.when(loader.findFirst()).thenReturn(Optional.of(provider));
            services = Mockito.mockStatic(ServiceLoader.class);
            services.when(() -> ServiceLoader.load(ManagementServerIdProvider.class)).thenReturn(loader);
        }

        @Override
        public void close() {
            services.close();
        }
    }

    // Three programs using the same file must all get the same ID
    @Test
    public void concurrentProcessesUseTheSameId() throws Exception {
        Path path = idFile();
        List<Process> processes = new ArrayList<>();
        try {
            for (int i = 1; i <= 3; i++) {
                processes.add(new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", System.getProperty("java.class.path"), IdWriter.class.getName(), path.toString(), Integer.toString(i))
                        .redirectErrorStream(true).start());
            }
            for (Process process : processes) {
                assertTrue("ID writer timed out", process.waitFor(30, TimeUnit.SECONDS));
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                assertEquals(output, 0, process.exitValue());
                assertEquals(Files.readString(path).trim(), output);
            }
        } finally {
            for (Process process : processes) {
                process.destroyForcibly();
            }
        }
    }

    // A small helper program that loads an ID and prints it
    public static class IdWriter {
        public static void main(String[] args) throws IOException {
            System.out.println(ManagementServerId.load(Paths.get(args[0]), null, () -> Long.parseLong(args[1])));
        }
    }

    // Put the settings back so one test does not affect another
    private void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
