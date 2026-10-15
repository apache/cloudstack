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
package com.cloud.hypervisor.kvm.resource.wrapper;

import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.backup.BackupAnswer;
import org.apache.cloudstack.backup.RestoreBackupCommand;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.logging.log4j.Logger;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.storage.KVMPhysicalDisk;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.resource.CommandWrapper;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import com.cloud.vm.VirtualMachine;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtRestoreBackupCommandWrapperTest {

    private LibvirtRestoreBackupCommandWrapper wrapper;
    private LibvirtComputingResource libvirtComputingResource;
    private RestoreBackupCommand command;

    @Before
    public void setUp() {
        wrapper = new LibvirtRestoreBackupCommandWrapper();
        libvirtComputingResource = Mockito.mock(LibvirtComputingResource.class);
        command = Mockito.mock(RestoreBackupCommand.class);
    }

    @Test
    public void testExecuteWithVmExistsNull() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenReturn(0); // Other commands success
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenReturn(new Pair<>(0, "vda"));

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertTrue(backupAnswer.getResult());
                Assert.assertEquals("volume-123", backupAnswer.getDetails());
            }
        }
    }

    /**
     * An RBD backup is a chain of `rbd export-diff` streams with no link between them, so the
     * agent has to recreate the image and replay every diff from the chain's full anchor up to the
     * backup being restored, in that order.
     */
    @Test
    public void testExecuteRestoresRbdVolumeByReplayingTheWholeDiffChain() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        // The provider sets both; the chain paths are what an rbddiff restore actually reads.
        lenient().when(command.getBackupPath()).thenReturn("test-vm/inc1");
        when(command.getBackupFormat()).thenReturn("rbddiff");
        when(command.getBackupChainPaths()).thenReturn(Arrays.asList("test-vm/full", "test-vm/inc1"));
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getWait()).thenReturn(60);
        when(command.getMountTimeout()).thenReturn(30);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.RBD);
        when(primaryDataStore.getUuid()).thenReturn("ceph-pool-uuid");
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("cephpool/vol-uuid"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("vol-uuid"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("vol-uuid"));

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        when(storagePoolMgr.getStoragePool(any(), anyString())).thenReturn(pool);
        lenient().when(pool.getSourceHost()).thenReturn("10.0.1.2");
        lenient().when(pool.getSourcePort()).thenReturn(6789);

        List<String[]> executed = new ArrayList<>();
        List<Long> importTimeouts = new ArrayList<>();

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(invocation -> {
                            // executeCommandForExitValue is varargs, so Mockito hands the
                            // arguments over either already expanded or still packed.
                            Object[] raw = invocation.getArguments();
                            if (raw.length == 1 && raw[0] instanceof String[]) {
                                executed.add((String[]) raw[0]);
                            } else {
                                String[] parts = new String[raw.length];
                                for (int i = 0; i < raw.length; i++) {
                                    parts[i] = String.valueOf(raw[i]);
                                }
                                executed.add(parts);
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            Object[] raw = invocation.getArguments();
                            String[] parts;
                            if (raw.length == 2 && raw[1] instanceof String[]) {
                                parts = (String[]) raw[1];
                            } else {
                                parts = new String[raw.length - 1];
                                for (int i = 1; i < raw.length; i++) {
                                    parts[i - 1] = String.valueOf(raw[i]);
                                }
                            }
                            executed.add(parts);
                            if (Arrays.asList(parts).contains("import-diff")) {
                                importTimeouts.add((Long) raw[0]);
                            }
                            return 0;
                        });
                // Two piped commands run on this path: `rbd info` for the size and `rbd snap ls`
                // for what the image carries. They are told apart by the subcommand, since the
                // info output has a "name" of its own which would otherwise read as a snapshot.
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenAnswer(invocation -> {
                            List<String[]> commands = invocation.getArgument(0);
                            List<String> args = Arrays.asList(commands.get(0));
                            if (args.contains("snap") && args.contains("ls")) {
                                return new Pair<>(0, "[]");
                            }
                            return new Pair<>(0, "{\"name\":\"vol-uuid\",\"size\":1073741824}");
                        });

                Answer result = wrapper.execute(command, libvirtComputingResource);
                Assert.assertTrue(((BackupAnswer) result).getResult());
            }
        }

        List<String> importedDiffs = new ArrayList<>();
        boolean created = false;
        for (String[] cmd : executed) {
            List<String> args = Arrays.asList(cmd);
            if (args.contains("import-diff")) {
                importedDiffs.add(args.get(args.indexOf("import-diff") + 1));
            } else if (args.contains("create")) {
                created = true;
                Assert.assertTrue("the image must be recreated at its own size, in bytes",
                        args.contains("1073741824B"));
                Assert.assertTrue("no diff may be replayed before the image is recreated",
                        importedDiffs.isEmpty());
            }
        }
        Assert.assertTrue("the target image must be recreated before the chain is replayed", created);
        Assert.assertEquals("the chain must be replayed full-anchor first",
                Arrays.asList("/tmp/csbackup.abc123/test-vm/full/root.vol-uuid.rbddiff",
                              "/tmp/csbackup.abc123/test-vm/inc1/root.vol-uuid.rbddiff"),
                importedDiffs);
        Assert.assertEquals("every diff must be replayed with the restore timeout, not the one hour default",
                Arrays.asList(60000L, 60000L), importTimeouts);
    }

    /**
     * {@code rbd import-diff} resizes the image to the size recorded in the diff, the size the volume
     * had when it was backed up. A volume grown since then keeps its new size in the database, so the
     * image has to be brought back to the size it was recreated with.
     */
    @Test
    public void testExecuteResizesRbdImageBackToItsSizeAfterReplayingTheDiffChain() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        lenient().when(command.getBackupPath()).thenReturn("test-vm/inc1");
        when(command.getBackupFormat()).thenReturn("rbddiff");
        when(command.getBackupChainPaths()).thenReturn(Arrays.asList("test-vm/full", "test-vm/inc1"));
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getWait()).thenReturn(60);
        when(command.getMountTimeout()).thenReturn(30);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.RBD);
        when(primaryDataStore.getUuid()).thenReturn("ceph-pool-uuid");
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("cephpool/vol-uuid"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("vol-uuid"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("vol-uuid"));

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        when(storagePoolMgr.getStoragePool(any(), anyString())).thenReturn(pool);
        lenient().when(pool.getSourceHost()).thenReturn("10.0.1.2");
        lenient().when(pool.getSourcePort()).thenReturn(6789);

        List<String[]> executed = new ArrayList<>();
        boolean[] imported = {false};

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(invocation -> {
                            Object[] raw = invocation.getArguments();
                            if (raw.length == 1 && raw[0] instanceof String[]) {
                                executed.add((String[]) raw[0]);
                            } else {
                                String[] parts = new String[raw.length];
                                for (int i = 0; i < raw.length; i++) {
                                    parts[i] = String.valueOf(raw[i]);
                                }
                                executed.add(parts);
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            Object[] raw = invocation.getArguments();
                            String[] parts = new String[raw.length - 1];
                            if (raw.length == 2 && raw[1] instanceof String[]) {
                                parts = (String[]) raw[1];
                            } else {
                                for (int i = 1; i < raw.length; i++) {
                                    parts[i - 1] = String.valueOf(raw[i]);
                                }
                            }
                            executed.add(parts);
                            if (Arrays.asList(parts).contains("import-diff")) {
                                imported[0] = true;
                            }
                            return 0;
                        });
                // The image is 2 GiB when the restore starts (it was grown after the backup was
                // taken); once a diff has been replayed it has the 1 GiB the diff recorded.
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenAnswer(invocation -> {
                            List<String[]> commands = invocation.getArgument(0);
                            List<String> args = Arrays.asList(commands.get(0));
                            if (args.contains("snap") && args.contains("ls")) {
                                return new Pair<>(0, "[]");
                            }
                            return new Pair<>(0, imported[0] ? "{\"name\":\"vol-uuid\",\"size\":1073741824}"
                                    : "{\"name\":\"vol-uuid\",\"size\":2147483648}");
                        });

                Answer result = wrapper.execute(command, libvirtComputingResource);
                Assert.assertTrue(((BackupAnswer) result).getResult());
            }
        }

        boolean replayed = false;
        boolean resized = false;
        for (String[] cmd : executed) {
            List<String> args = Arrays.asList(cmd);
            if (args.contains("import-diff")) {
                replayed = true;
            } else if (args.contains("resize")) {
                Assert.assertTrue("the image must be resized only once the chain has been replayed", replayed);
                Assert.assertTrue("the image must go back to the size it was recreated with, in bytes",
                        args.contains("2147483648B"));
                Assert.assertTrue("the image may have to shrink back if the diff recorded a larger size",
                        args.contains("--allow-shrink"));
                resized = true;
            }
        }
        Assert.assertTrue("the image must be resized back after the chain is replayed", resized);
    }

    private static final String SNAPSHOT_LISTING_FAILS = "rbd snap ls fails";
    private static final String IMAGE_DOES_NOT_EXIST = "rbd snap ls finds no image";

    private Object[] restoreTwoRbdVolumes(Storage.StoragePoolType secondPoolType, String snapshotsOfSecondImage) throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        lenient().when(command.getBackupPath()).thenReturn("test-vm/inc1");
        when(command.getBackupFormat()).thenReturn("rbddiff");
        when(command.getBackupChainPaths()).thenReturn(Arrays.asList("test-vm/full", "test-vm/inc1"));
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getWait()).thenReturn(60);
        when(command.getMountTimeout()).thenReturn(30);
        PrimaryDataStoreTO firstStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(firstStore.getPoolType()).thenReturn(Storage.StoragePoolType.RBD);
        lenient().when(firstStore.getUuid()).thenReturn("ceph-pool-uuid");
        PrimaryDataStoreTO secondStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(secondStore.getPoolType()).thenReturn(secondPoolType);
        lenient().when(secondStore.getUuid()).thenReturn("second-pool-uuid");
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(firstStore, secondStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("cephpool/vol1", "cephpool/vol2"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("vol1", "vol2"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("vol1", "vol2"));

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        lenient().when(storagePoolMgr.getStoragePool(any(), anyString())).thenReturn(pool);
        lenient().when(pool.getSourceHost()).thenReturn("10.0.1.2");
        lenient().when(pool.getSourcePort()).thenReturn(6789);

        List<String[]> executed = new ArrayList<>();
        Answer result;
        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);
            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(invocation -> {
                            Object[] raw = invocation.getArguments();
                            if (raw.length == 1 && raw[0] instanceof String[]) {
                                executed.add((String[]) raw[0]);
                            } else {
                                String[] parts = new String[raw.length];
                                for (int i = 0; i < raw.length; i++) {
                                    parts[i] = String.valueOf(raw[i]);
                                }
                                executed.add(parts);
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            Object[] raw = invocation.getArguments();
                            String[] parts = new String[raw.length - 1];
                            for (int i = 1; i < raw.length; i++) {
                                parts[i - 1] = String.valueOf(raw[i]);
                            }
                            executed.add(parts);
                            return 0;
                        });
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenAnswer(invocation -> {
                            List<String[]> commands = invocation.getArgument(0);
                            List<String> args = Arrays.asList(commands.get(0));
                            if (args.contains("snap") && args.contains("ls")) {
                                if (args.contains("cephpool/vol2") && SNAPSHOT_LISTING_FAILS.equals(snapshotsOfSecondImage)) {
                                    return new Pair<>(1, "");
                                }
                                if (args.contains("cephpool/vol2") && IMAGE_DOES_NOT_EXIST.equals(snapshotsOfSecondImage)) {
                                    return new Pair<>(2, "");
                                }
                                return new Pair<>(0, args.contains("cephpool/vol2") ? snapshotsOfSecondImage : "[]");
                            }
                            return new Pair<>(0, "{\"name\":\"vol\",\"size\":1073741824}");
                        });
                result = wrapper.execute(command, libvirtComputingResource);
            }
        }
        return new Object[] {result, executed};
    }

    private void assertNoImageWasTouched(Object[] outcome) {
        @SuppressWarnings("unchecked")
        List<String[]> executed = (List<String[]>) outcome[1];
        for (String[] cmd : executed) {
            List<String> args = Arrays.asList(cmd);
            Assert.assertFalse("no image may be removed or rewritten when a later volume cannot be restored",
                    args.contains("rm") || args.contains("purge") || args.contains("import-diff") || args.contains("create"));
        }
    }

    @Test
    public void testExecuteChecksEveryRbdVolumeForForeignSnapshotsBeforeRemovingAny() throws Exception {
        Object[] outcome = restoreTwoRbdVolumes(Storage.StoragePoolType.RBD, "[{\"name\":\"user-snap\"}]");
        BackupAnswer answer = (BackupAnswer) outcome[0];
        Assert.assertFalse(answer.getResult());
        Assert.assertTrue(answer.getDetails().contains("user-snap"));
        assertNoImageWasTouched(outcome);
    }

    @Test
    public void testExecuteRefusesToRestoreWhenTheSnapshotsOfAnRbdVolumeCannotBeListed() throws Exception {
        Object[] outcome = restoreTwoRbdVolumes(Storage.StoragePoolType.RBD, SNAPSHOT_LISTING_FAILS);
        BackupAnswer answer = (BackupAnswer) outcome[0];
        Assert.assertFalse(answer.getResult());
        Assert.assertTrue(answer.getDetails().contains("Unable to list the snapshots of RBD image cephpool/vol2"));
        assertNoImageWasTouched(outcome);
    }

    @Test
    public void testExecuteRestoresIntoAnImageThatDoesNotExistYet() throws Exception {
        // `rbd snap ls` exits with ENOENT for an image which is not there, as when a restore creates a new volume.
        Object[] outcome = restoreTwoRbdVolumes(Storage.StoragePoolType.RBD, IMAGE_DOES_NOT_EXIST);
        Assert.assertTrue(((BackupAnswer) outcome[0]).getResult());
    }

    @Test
    public void testExecuteRefusesAnRbdBackupForNonRbdTargetBeforeRemovingAnyImage() throws Exception {
        Object[] outcome = restoreTwoRbdVolumes(Storage.StoragePoolType.NetworkFilesystem, "[]");
        BackupAnswer answer = (BackupAnswer) outcome[0];
        Assert.assertFalse(answer.getResult());
        Assert.assertTrue(answer.getDetails().contains("can only be restored to RBD storage"));
        assertNoImageWasTouched(outcome);
    }

    @Test
    public void testExecuteRefusesToRestoreAnRbdVolumeCarryingAForeignSnapshot() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        // The provider sets both; the chain paths are what an rbddiff restore actually reads.
        lenient().when(command.getBackupPath()).thenReturn("test-vm/inc1");
        when(command.getBackupFormat()).thenReturn("rbddiff");
        when(command.getBackupChainPaths()).thenReturn(Arrays.asList("test-vm/full", "test-vm/inc1"));
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getWait()).thenReturn(60);
        when(command.getMountTimeout()).thenReturn(30);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.RBD);
        when(primaryDataStore.getUuid()).thenReturn("ceph-pool-uuid");
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("cephpool/vol-uuid"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("vol-uuid"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("vol-uuid"));

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        when(storagePoolMgr.getStoragePool(any(), anyString())).thenReturn(pool);
        lenient().when(pool.getSourceHost()).thenReturn("10.0.1.2");
        lenient().when(pool.getSourcePort()).thenReturn(6789);

        List<String[]> executed = new ArrayList<>();

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(invocation -> {
                            // executeCommandForExitValue is varargs, so Mockito hands the
                            // arguments over either already expanded or still packed.
                            Object[] raw = invocation.getArguments();
                            if (raw.length == 1 && raw[0] instanceof String[]) {
                                executed.add((String[]) raw[0]);
                            } else {
                                String[] parts = new String[raw.length];
                                for (int i = 0; i < raw.length; i++) {
                                    parts[i] = String.valueOf(raw[i]);
                                }
                                executed.add(parts);
                            }
                            return 0;
                        });
                // Two piped commands run on this path: `rbd info` for the size and `rbd snap ls`
                // for what the image carries. They are told apart by the subcommand, since the
                // info output has a "name" of its own which would otherwise read as a snapshot.
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenAnswer(invocation -> {
                            List<String[]> commands = invocation.getArgument(0);
                            List<String> args = Arrays.asList(commands.get(0));
                            if (args.contains("snap") && args.contains("ls")) {
                                return new Pair<>(0, "[{\"name\":\"csbackup-1791\"},{\"name\":\"user-snap\"}]");
                            }
                            return new Pair<>(0, "{\"name\":\"vol-uuid\",\"size\":1073741824}");
                        });

                Answer result = wrapper.execute(command, libvirtComputingResource);
                // The chain anchor is ours to drop; user-snap is not, so the restore is refused
                // before the image is touched.
                Assert.assertFalse(((BackupAnswer) result).getResult());
                Assert.assertTrue(((BackupAnswer) result).getDetails().contains("user-snap"));
                Assert.assertFalse(((BackupAnswer) result).getDetails().contains("csbackup-1791"));
            }
        }

        for (String[] cmd : executed) {
            List<String> args = Arrays.asList(cmd);
            Assert.assertFalse("the image must not be touched when a foreign snapshot is present",
                    args.contains("rm") || args.contains("purge") || args.contains("import-diff"));
        }
    }

    @Test
    public void testExecuteWithVmExistsTrue() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getDiskType()).thenReturn("root");
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenReturn(0); // Other commands success

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertTrue(backupAnswer.getResult());
            }
        }
    }

    @Test
    public void testExecuteWithVmExistsFalse() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(false);
        when(command.getDiskType()).thenReturn("root");
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenReturn(0); // Other commands success

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertTrue(backupAnswer.getResult());
            }
        }
    }

    @Test
    public void testExecuteWithCifsMountType() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("//192.168.1.100/backup");
        when(command.getBackupRepoType()).thenReturn("cifs");
        when(command.getMountOptions()).thenReturn("username=user,password=pass");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(Mockito.anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() ->
                                Script.executePipedCommands(anyList(), anyLong()))
                        .thenReturn(new Pair<>(0, "vda")); // Current device

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertTrue(backupAnswer.getResult());
            }
        }
    }

    @Test
    public void testExecuteWithMountFailure() throws Exception {
        lenient().when(command.getVmName()).thenReturn("test-vm");
        lenient().when(command.getBackupPath()).thenReturn("backup/path");
        lenient().when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        lenient().when(command.getBackupRepoType()).thenReturn("nfs");
        lenient().when(command.getMountOptions()).thenReturn("rw");
        lenient().when(command.isVmExists()).thenReturn(null);
        lenient().when(command.getDiskType()).thenReturn("root");
        lenient().when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        lenient().when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        lenient().when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        lenient().when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        lenient().when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        lenient().when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenReturn(1); // Mount failure

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertFalse(backupAnswer.getResult());
                Assert.assertTrue(backupAnswer.getDetails().contains("Failed to mount the backup repository"));
            }
        }
    }

    @Test
    public void testExecuteWithBackupFileNotFound() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenAnswer(invocation -> {
                            String command = invocation.getArgument(0);
                            if (command.contains("ls ")) {
                                return 1; // File not found
                            }
                            return 0; // Other commands success
                        });

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertFalse(backupAnswer.getResult());
                Assert.assertTrue(backupAnswer.getDetails().contains("Backup file for the volume [volume-123] does not exist"));
            }
        }
    }

    @Test
    public void testExecuteWithCorruptBackupFile() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenAnswer(invocation -> {
                            String command = invocation.getArgument(0);
                            if (command.contains("ls ")) {
                                return 0; // File exists
                            } else if (command.contains("qemu-img check")) {
                                return 1; // Corrupt file
                            }
                            return 0; // Other commands success
                        });

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertFalse(backupAnswer.getResult());
                Assert.assertTrue(backupAnswer.getDetails().contains("Backup qcow2 file for the volume [volume-123] is corrupt"));
            }
        }
    }

    @Test
    public void testExecuteWithRsyncFailure() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            if (Arrays.stream(invocation.getArguments()).map(String::valueOf).anyMatch("rsync"::equals)) {
                                return 1; // Rsync failure
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenAnswer(invocation -> {
                            String command = invocation.getArgument(0);
                            if (command.contains("ls ")) {
                                return 0; // File exists
                            } else if (command.contains("qemu-img check")) {
                                return 0; // File is valid
                            } else if (command.contains("qemu-img info") && command.contains("backing-filename")) {
                                return 1; // No backing chain — exercise the rsync path (full backups)
                            }
                            return 0; // Other commands success
                        });

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertFalse(backupAnswer.getResult());
                Assert.assertTrue(backupAnswer.getDetails().contains("Unable to restore contents from the backup volume [volume-123]"));
            }
        }
    }

    @Test
    public void testExecuteWithAttachVolumeFailure() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(null);
        when(command.getDiskType()).thenReturn("root");
        when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(invocation -> {
                            if (Arrays.stream(invocation.getArguments()).map(String::valueOf).anyMatch("attach-disk"::equals)) {
                                return 1; // Attach failure
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenAnswer(invocation -> {
                            String command = invocation.getArgument(0);
                            if (command.contains("ls ")) {
                                return 0; // File exists
                            } else if (command.contains("qemu-img check")) {
                                return 0; // File is valid
                            }
                            return 0; // Other commands success
                        });
                scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                        .thenReturn(new Pair<>(0, "vda"));

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertFalse(backupAnswer.getResult());
                Assert.assertTrue(backupAnswer.getDetails().contains("Failed to attach volume to VM: test-vm"));
            }
        }
    }

    @Test
    public void testExecuteWithTempDirectoryCreationFailure() throws Exception {
        lenient().when(command.getVmName()).thenReturn("test-vm");
        lenient().when(command.getBackupPath()).thenReturn("backup/path");
        lenient().when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        lenient().when(command.getBackupRepoType()).thenReturn("nfs");
        lenient().when(command.getMountOptions()).thenReturn("rw");
        lenient().when(command.isVmExists()).thenReturn(null);
        lenient().when(command.getDiskType()).thenReturn("root");
        lenient().when(command.getRestoreVolumeSizes()).thenReturn(Arrays.asList(1024L));
        lenient().when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        lenient().when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        lenient().when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        lenient().when(command.getVmState()).thenReturn(VirtualMachine.State.Running);
        lenient().when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            filesMock.when(() -> Files.createTempDirectory(anyString()))
                    .thenThrow(new IOException("Failed to create temp directory"));

            Answer result = wrapper.execute(command, libvirtComputingResource);

            Assert.assertNotNull(result);
            Assert.assertTrue(result instanceof BackupAnswer);
            BackupAnswer backupAnswer = (BackupAnswer) result;
            Assert.assertFalse(backupAnswer.getResult());
            Assert.assertTrue(backupAnswer.getDetails().contains("Failed to create the tmp mount directory for restore"));
        }
    }

    @Test
    public void testExecuteWithMultipleVolumes() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getDiskType()).thenReturn("root");
        PrimaryDataStoreTO primaryDataStore1 = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO primaryDataStore2 = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore1.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(primaryDataStore2.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(
                primaryDataStore1,
                primaryDataStore2
        ));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList(
                "/var/lib/libvirt/images/volume-123",
                "/var/lib/libvirt/images/volume-456"
        ));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("volume-123", "volume-456"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123", "volume-456"));
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenReturn(0); // All commands success
                scriptMock.when(() -> Script.executeCommand(any(String[].class)))
                        .thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenReturn(0); // All commands success

                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertNotNull(result);
                Assert.assertTrue(result instanceof BackupAnswer);
                BackupAnswer backupAnswer = (BackupAnswer) result;
                Assert.assertTrue(backupAnswer.getResult());
            }
        }
    }

    /**
     * The management server sends the volumes to restore into in the order of the backed up volumes (it
     * matches them by uuid). Their paths do not have to contain the backed up uuid: a volume migrated to
     * another pool, or created from a snapshot, has a path that differs from its uuid. Each backup file
     * has to be written into the volume at the same position.
     */
    @Test
    public void testRestoreOfExistingVmWritesEachBackupIntoTheVolumeAtTheSamePosition() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getDiskType()).thenReturn("root");
        PrimaryDataStoreTO pool = Mockito.mock(PrimaryDataStoreTO.class);
        lenient().when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(pool, pool, pool));
        // data-vol-a was migrated, so its path is a different name than its uuid
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList(
                "/var/lib/libvirt/images/root-vol",
                "/var/lib/libvirt/images/migrated-path-of-a",
                "/var/lib/libvirt/images/data-vol-b"
        ));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("root-vol", "data-vol-a", "data-vol-b"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("root-vol", "data-vol-a", "data-vol-b"));
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class))).thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString()))
                        .thenAnswer(invocation -> {
                            String command = invocation.getArgument(0);
                            // No backing chain, so the restore takes the rsync path this test asserts on.
                            return command.contains("backing-filename") ? 1 : 0;
                        });
                filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

                Answer result = wrapper.execute(command, libvirtComputingResource);

                Assert.assertTrue(((BackupAnswer) result).getResult());
                scriptMock.verify(() -> Script.executeCommandForExitValue(anyLong(), aryEq(new String[] {"rsync", "-az",
                        "/tmp/csbackup.abc123/backup/path/root.root-vol.qcow2", "/var/lib/libvirt/images/root-vol"})));
                scriptMock.verify(() -> Script.executeCommandForExitValue(anyLong(), aryEq(new String[] {"rsync", "-az",
                        "/tmp/csbackup.abc123/backup/path/datadisk.data-vol-a.qcow2", "/var/lib/libvirt/images/migrated-path-of-a"})));
                scriptMock.verify(() -> Script.executeCommandForExitValue(anyLong(), aryEq(new String[] {"rsync", "-az",
                        "/tmp/csbackup.abc123/backup/path/datadisk.data-vol-b.qcow2", "/var/lib/libvirt/images/data-vol-b"})));
            }
        }
    }

    private String invokeGetDeviceToAttachDisk(String vmName) throws Exception {
        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("getDeviceToAttachDisk", String.class);
        method.setAccessible(true);
        try {
            return (String) method.invoke(wrapper, vmName);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    private String[] captureAttachCommand(Storage.StoragePoolType poolType) throws Exception {
        PrimaryDataStoreTO volumePool = Mockito.mock(PrimaryDataStoreTO.class);
        lenient().when(volumePool.getPoolType()).thenReturn(poolType);
        lenient().when(volumePool.getHost()).thenReturn("10.0.0.1");
        lenient().when(volumePool.getUuid()).thenReturn("pool-uuid");
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool primaryPool = Mockito.mock(KVMStoragePool.class);
        lenient().when(storagePoolMgr.getStoragePool(any(), anyString())).thenReturn(primaryPool);
        lenient().when(primaryPool.getAuthUserName()).thenReturn("cloudstack");

        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("attachVolumeToVm",
                KVMStoragePoolManager.class, String.class, PrimaryDataStoreTO.class, String.class);
        method.setAccessible(true);

        final String[][] captured = new String[1][];
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenReturn(new Pair<>(0, "vda" + System.lineSeparator()));
            scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                    .thenAnswer(invocation -> {
                        // Mockito expands varargs, so the command comes back as individual arguments.
                        captured[0] = Arrays.stream(invocation.getArguments()).map(String::valueOf).toArray(String[]::new);
                        return 0;
                    });
            method.invoke(wrapper, storagePoolMgr, "test-vm", volumePool, "/path/to/volume");
        }
        return captured[0];
    }

    @Test
    public void testGetDeviceToAttachDiskTrimsOutputBeforeIncrementing() throws Exception {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            // executePipedCommands appends a line separator to each line it reads.
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenReturn(new Pair<>(0, "vda" + System.lineSeparator()));

            Assert.assertEquals("vdb", invokeGetDeviceToAttachDisk("test-vm"));
        }
    }

    @Test
    public void testGetDeviceToAttachDiskPassesUnquotedAwkProgram() throws Exception {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            final List<String[]>[] captured = new List[1];
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenAnswer(invocation -> {
                        captured[0] = invocation.getArgument(0);
                        return new Pair<>(0, "vda" + System.lineSeparator());
                    });

            invokeGetDeviceToAttachDisk("test-vm");

            String[] awkCmd = captured[0].get(1);
            // The commands are executed without a shell, so the program must carry no shell quotes.
            Assert.assertEquals("awk", awkCmd[0]);
            Assert.assertEquals("$2==\"disk\" && $3 ~ /^vd/ {print $3}", awkCmd[1]);
        }
    }

    @Test
    public void testGetDeviceToAttachDiskRequestsDomblklistDetails() throws Exception {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            final AtomicReference<List<String[]>> captured = new AtomicReference<>();
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenAnswer(invocation -> {
                        captured.set(invocation.getArgument(0));
                        return new Pair<>(0, "vdb" + System.lineSeparator());
                    });

            Assert.assertEquals("vdc", invokeGetDeviceToAttachDisk("test-vm"));

            // --details adds the Type column the awk program filters on (verified separately in
            // testGetDeviceToAttachDiskPassesUnquotedAwkProgram); without it cdrom rows can't be
            // told apart from real disks at all.
            String[] domblkCmd = captured.get().get(0);
            Assert.assertTrue("domblklist must request --details so the Type column is available to filter on",
                    Arrays.asList(domblkCmd).contains("--details"));
        }
    }

    @Test
    public void testGetDeviceToAttachDiskUsesVdaWhenVmHasNoVirtioDisk() throws Exception {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            // A VM with only an IDE root disk (hda) and cdroms (hdc, hdd): the awk filter keeps no rows.
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenReturn(new Pair<>(0, ""));

            // hdb would be picked otherwise, and IDE disks cannot be hot-plugged.
            Assert.assertEquals("vda", invokeGetDeviceToAttachDisk("test-vm"));
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testGetDeviceToAttachDiskFailsWhenDomblklistFails() throws Exception {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong()))
                    .thenReturn(new Pair<>(1, ""));

            invokeGetDeviceToAttachDisk("test-vm");
        }
    }

    @Test
    public void testAttachVolumeUsesQcow2SubdriverForFileBackedPool() throws Exception {
        String[] cmd = captureAttachCommand(Storage.StoragePoolType.NetworkFilesystem);
        List<String> args = Arrays.asList(cmd);

        Assert.assertTrue(args.contains("attach-disk"));
        Assert.assertTrue(args.contains("--driver"));
        Assert.assertTrue(args.contains("qemu"));
        Assert.assertEquals("qcow2", args.get(args.indexOf("--subdriver") + 1));
    }

    @Test
    public void testAttachVolumeOmitsQcow2SubdriverForLinstor() throws Exception {
        String[] cmd = captureAttachCommand(Storage.StoragePoolType.Linstor);
        List<String> args = Arrays.asList(cmd);

        // Linstor volumes are raw DRBD block devices, declaring qcow2 makes libvirt reject them.
        Assert.assertTrue(args.contains("attach-disk"));
        Assert.assertFalse(args.contains("--subdriver"));
    }

    @Test
    public void testAttachVolumePassesRbdXmlThroughAFile() throws Exception {
        String[] cmd = captureAttachCommand(Storage.StoragePoolType.RBD);
        List<String> args = Arrays.asList(cmd);

        Assert.assertTrue(args.contains("attach-device"));
        // The XML has to reach virsh as a file, a here-document cannot work without a shell.
        Assert.assertFalse(args.stream().anyMatch(arg -> arg.contains("EOF")));
        Assert.assertTrue(args.get(args.size() - 1).endsWith(".xml"));
    }

    @Test
    public void testMountUsesTheConfiguredTimeout() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                final long[] mountTimeout = new long[1];
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            if (Arrays.stream(invocation.getArguments()).map(String::valueOf).anyMatch("mount"::equals)) {
                                mountTimeout[0] = invocation.getArgument(0);
                                return 1; // stop the restore right after the mount
                            }
                            return 0;
                        });

                wrapper.execute(command, libvirtComputingResource);

                Assert.assertEquals(30 * 1000L, mountTimeout[0]);
            }
        }
    }

    @Test
    public void testMountFailureRemovesTheTemporaryDirectory() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenReturn(1); // the mount fails

                wrapper.execute(command, libvirtComputingResource);

                // the directory created for the mount must not be left behind
                filesMock.verify(() -> Files.deleteIfExists(any(Path.class)));
            }
        }
    }

    @Test
    public void testUnmountIsBoundedByTheConfiguredTimeout() throws Exception {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getDiskType()).thenReturn("root");
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getMountTimeout()).thenReturn(30);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                        .thenAnswer(invocation -> invocation.getArgument(0));
                final long[] umountTimeout = new long[] { -1 };
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(invocation -> {
                            if (Arrays.stream(invocation.getArguments()).map(String::valueOf).anyMatch("umount"::equals)) {
                                umountTimeout[0] = invocation.getArgument(0);
                            }
                            return 0;
                        });
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);

                wrapper.execute(command, libvirtComputingResource);

                // an unreachable repository blocks umount just as it blocks mount
                Assert.assertEquals(30 * 1000L, umountTimeout[0]);
            }
        }
    }

    /**
     * Restores a backup onto a LINSTOR volume through replaceBlockDeviceWithBackup and returns
     * the QemuImg instance used for the copy together with its constructor arguments.
     */
    private Pair<QemuImg, List<?>> restoreOntoLinstorVolume(boolean createTargetVolume, boolean newVolumeReadsAsZero)
            throws Exception {
        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("replaceBlockDeviceWithBackup",
                KVMStoragePoolManager.class, PrimaryDataStoreTO.class, String.class, String.class, int.class,
                boolean.class, Long.class);
        method.setAccessible(true);

        PrimaryDataStoreTO volumePool = Mockito.mock(PrimaryDataStoreTO.class);
        when(volumePool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
        when(volumePool.getUuid()).thenReturn("pool-uuid");
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool linstorPool = Mockito.mock(KVMStoragePool.class);
        lenient().when(linstorPool.newVolumeReadsAsZero("volume-123")).thenReturn(newVolumeReadsAsZero);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.Linstor, "pool-uuid")).thenReturn(linstorPool);

        final List<?>[] ctorArgs = new List<?>[1];
        try (MockedConstruction<QemuImg> qemuMock = mockConstruction(QemuImg.class,
                (mock, context) -> ctorArgs[0] = context.arguments())) {
            boolean result = (boolean) method.invoke(wrapper, storagePoolMgr, volumePool,
                    "/dev/drbd/by-res/cs-volume-123/0", "/mnt/backup/root.volume-123.qcow2", 60,
                    createTargetVolume, 1024L);

            Assert.assertTrue(result);
            Assert.assertEquals(1, qemuMock.constructed().size());
            QemuImg qemu = qemuMock.constructed().get(0);
            Mockito.verify(qemu).convert(any(QemuImgFile.class), any(QemuImgFile.class));
            if (!createTargetVolume) {
                Mockito.verify(linstorPool, Mockito.never()).newVolumeReadsAsZero(anyString());
            }
            return new Pair<>(qemu, ctorArgs[0]);
        }
    }

    @Test
    public void testInPlaceLinstorRestoreDoesNotSkipZeroes() throws Exception {
        // Even on a thin pool: the volume still holds its old data, so the backup's zero regions
        // must be written.
        Pair<QemuImg, List<?>> restore = restoreOntoLinstorVolume(false, true);

        Assert.assertEquals(Boolean.FALSE, restore.second().get(1));
        Mockito.verify(restore.first()).setSkipTargetVolumeCreation(true);
    }

    @Test
    public void testLinstorRestoreToNewThickVolumeDoesNotSkipZeroes() throws Exception {
        Pair<QemuImg, List<?>> restore = restoreOntoLinstorVolume(true, false);

        Assert.assertEquals(Boolean.FALSE, restore.second().get(1));
        Mockito.verify(restore.first()).setSkipTargetVolumeCreation(true);
    }

    @Test
    public void testLinstorRestoreToNewThinVolumeSkipsZeroes() throws Exception {
        Pair<QemuImg, List<?>> restore = restoreOntoLinstorVolume(true, true);

        Assert.assertEquals(Boolean.TRUE, restore.second().get(1));
        Mockito.verify(restore.first()).setSkipTargetVolumeCreation(true);
    }

    @Test
    public void testRestoreOntoRbdVolumeMasksCephKeyWhenConvertFails() throws Exception {
        String cephKey = "AQBfake+key/ForUnitTests0000000000000000==";
        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("replaceBlockDeviceWithBackup",
                KVMStoragePoolManager.class, PrimaryDataStoreTO.class, String.class, String.class, int.class,
                boolean.class, Long.class);
        method.setAccessible(true);
        Logger loggerMock = Mockito.mock(Logger.class);
        Field loggerField = CommandWrapper.class.getDeclaredField("logger");
        loggerField.setAccessible(true);
        loggerField.set(wrapper, loggerMock);

        PrimaryDataStoreTO volumePool = Mockito.mock(PrimaryDataStoreTO.class);
        when(volumePool.getPoolType()).thenReturn(Storage.StoragePoolType.RBD);
        when(volumePool.getUuid()).thenReturn("pool-uuid");
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool rbdPool = Mockito.mock(KVMStoragePool.class);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.RBD, "pool-uuid")).thenReturn(rbdPool);
        when(rbdPool.getPhysicalDisk("cloudstack/volume-123")).thenReturn(Mockito.mock(KVMPhysicalDisk.class));
        when(rbdPool.getSourceHost()).thenReturn("10.0.0.1");
        when(rbdPool.getAuthUserName()).thenReturn("cloudstack");
        when(rbdPool.getAuthSecret()).thenReturn(cephKey);

        try (MockedConstruction<QemuImg> ignored = mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(any(QemuImgFile.class), any(QemuImgFile.class)))) {
            boolean result = (boolean) method.invoke(wrapper, storagePoolMgr, volumePool, "cloudstack/volume-123",
                    "/mnt/backup/root.volume-123.qcow2", 60, false, null);

            Assert.assertFalse(result);
            ArgumentCaptor<Object> destFilename = ArgumentCaptor.forClass(Object.class);
            Mockito.verify(loggerMock).error(anyString(), any(Object.class), destFilename.capture(), any(Object.class));
            Assert.assertTrue(destFilename.getValue().toString().startsWith("rbd:cloudstack/volume-123:"));
            Assert.assertTrue(destFilename.getValue().toString().contains(":key=******:"));
            Assert.assertFalse(destFilename.getValue().toString().contains(cephKey));
        }
    }
}
