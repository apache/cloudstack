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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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

    /** Trimmed {@code qemu-img info --output=json} of a plain qcow2: no top-level "encrypted" key. */
    private static final String PLAIN_QCOW2_INFO = "{\"virtual-size\": 1048576, \"filename\": \"volume-123\", \"format\": \"qcow2\"}";
    /** Same for a LUKS-encrypted qcow2 written by nasbackup.sh -e. */
    private static final String ENCRYPTED_QCOW2_INFO = "{\"virtual-size\": 1048576, \"filename\": \"volume-123\", \"format\": \"qcow2\", \"encrypted\": true}";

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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                // qemu-img info reads the header; a plain qcow2 has no "encrypted" key
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);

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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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
                        .thenReturn(PLAIN_QCOW2_INFO);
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

    /** Mockito hands varargs to the answer as individual arguments; rebuild the command line from {@code from}. */
    private static String joinArgs(Object[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (args[i] instanceof String[]) {
                sb.append(String.join(" ", (String[]) args[i]));
            } else {
                sb.append(args[i]);
            }
            if (i < args.length - 1) {
                sb.append(' ');
            }
        }
        return sb.toString();
    }

    private static void recordQemuImg(List<String> calls, String cmdline) {
        if (cmdline.startsWith("qemu-img")) {
            calls.add(cmdline);
        }
    }

    private void stubEncryptedNfsRestore(String passphrase) {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(false);
        when(command.getWait()).thenReturn(60);
        when(command.getEncryptionPassphrase()).thenReturn(passphrase);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getMountTimeout()).thenReturn(30);
    }

    @Test
    public void testEncryptedBackupIsCheckedAndDecryptedWithTheSecret() throws Exception {
        stubEncryptedNfsRestore("s3cret");
        List<String> qemuImgCalls = new ArrayList<>();

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString(), anyInt(), any(Boolean.class))).thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(ENCRYPTED_QCOW2_INFO);
                // mount/umount also run through executeCommandForExitValue (#14006); only qemu-img matters here
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(inv -> { recordQemuImg(qemuImgCalls, joinArgs(inv.getArguments(), 0)); return 0; });
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(inv -> { recordQemuImg(qemuImgCalls, joinArgs(inv.getArguments(), 1)); return 0; });

                BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

                Assert.assertTrue(answer.getDetails(), answer.getResult());
                Assert.assertEquals(2, qemuImgCalls.size());
                Assert.assertTrue(qemuImgCalls.get(0), qemuImgCalls.get(0).startsWith("qemu-img check --object secret,id=sec0,file="));
                Assert.assertTrue(qemuImgCalls.get(0), qemuImgCalls.get(0).contains("encrypt.key-secret=sec0"));
                Assert.assertTrue(qemuImgCalls.get(1), qemuImgCalls.get(1).startsWith("qemu-img convert -O qcow2 --object secret,id=sec0,file="));
                Assert.assertTrue(qemuImgCalls.get(1), qemuImgCalls.get(1).endsWith(" /var/lib/libvirt/images/volume-123"));
                // the rsync used for plain backups must not run for an encrypted one
                scriptMock.verify(() -> Script.runSimpleBashScriptForExitValue(Mockito.startsWith("rsync"), anyInt(), any(Boolean.class)), Mockito.never());
            }
        }
    }

    private void stubPlainNfsRestoreOfExistingVm() {
        when(command.getVmName()).thenReturn("test-vm");
        when(command.getBackupPath()).thenReturn("backup/path");
        when(command.getBackupRepoAddress()).thenReturn("192.168.1.100:/backup");
        when(command.getBackupRepoType()).thenReturn("nfs");
        when(command.getMountOptions()).thenReturn("rw");
        when(command.isVmExists()).thenReturn(true);
        when(command.getWait()).thenReturn(60);
        PrimaryDataStoreTO primaryDataStore = Mockito.mock(PrimaryDataStoreTO.class);
        when(primaryDataStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        when(command.getRestoreVolumePools()).thenReturn(Arrays.asList(primaryDataStore));
        when(command.getRestoreVolumePaths()).thenReturn(Arrays.asList("/var/lib/libvirt/images/volume-123"));
        when(command.getBackupVolumesUUIDs()).thenReturn(Arrays.asList("volume-123"));
        when(command.getBackupFiles()).thenReturn(Arrays.asList("volume-123"));
        when(command.getMountTimeout()).thenReturn(30);
    }

    @Test
    public void testRestoreFailsClosedWhenEncryptionStateCannotBeDetermined() throws Exception {
        stubPlainNfsRestoreOfExistingVm();
        List<String> copyCalls = new ArrayList<>();

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString())).thenAnswer(inv -> inv.getArgument(0));
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                // qemu-img info failed (missing binary, unreadable file, timeout): Script returns null
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(null);
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(inv -> { copyCalls.add(joinArgs(inv.getArguments(), 1)); return 0; });
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class)))
                        .thenAnswer(inv -> { copyCalls.add(joinArgs(inv.getArguments(), 0)); return 0; });

                BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

                Assert.assertFalse("restore must fail when the encryption state is unknown", answer.getResult());
                Assert.assertTrue(answer.getDetails(), answer.getDetails().contains("refusing to restore"));
                Assert.assertTrue("nothing may be copied onto the volume: " + copyCalls,
                        copyCalls.stream().noneMatch(c -> c.startsWith("rsync") || c.startsWith("qemu-img convert")));
            }
        }
    }

    @Test
    public void testRestoreAcceptsLeakedClustersAsAPass() throws Exception {
        stubPlainNfsRestoreOfExistingVm();

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString())).thenAnswer(inv -> inv.getArgument(0));
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class))).thenReturn(0);
                scriptMock.when(() -> Script.executeCommandForExitValue(any(String[].class))).thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenAnswer(inv -> {
                    String cmd = inv.getArgument(0);
                    if (cmd.startsWith("qemu-img check")) {
                        return 3; // leaked clusters only
                    }
                    if (cmd.contains("qemu-img info") && cmd.contains("backing-filename")) {
                        return 1; // no backing chain: plain full backup
                    }
                    return 0;
                });

                BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);
                Assert.assertTrue(answer.getDetails(), answer.getResult());

                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(Mockito.startsWith("qemu-img check"))).thenReturn(2);
                BackupAnswer corrupt = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);
                Assert.assertFalse("a corrupt backup (exit 2) must still be rejected", corrupt.getResult());
                Assert.assertTrue(corrupt.getDetails(), corrupt.getDetails().contains("is corrupt"));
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
                // qemu-img info reads the header; a plain qcow2 has no "encrypted" key
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);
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
    public void testEncryptedBackupWithoutPassphraseFailsClearly() throws Exception {
        stubEncryptedNfsRestore(null);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            Path tempPath = Mockito.mock(Path.class);
            when(tempPath.toString()).thenReturn("/tmp/csbackup.abc123");
            filesMock.when(() -> Files.createTempDirectory(anyString())).thenReturn(tempPath);
            filesMock.when(() -> Files.deleteIfExists(any(Path.class))).thenReturn(true);

            try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString(), anyInt(), any(Boolean.class))).thenReturn(0);
                scriptMock.when(() -> Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(0);
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(ENCRYPTED_QCOW2_INFO);
                List<String> qemuImgCalls = new ArrayList<>();
                scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class)))
                        .thenAnswer(inv -> { recordQemuImg(qemuImgCalls, joinArgs(inv.getArguments(), 1)); return 0; });

                BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

                Assert.assertFalse(answer.getResult());
                Assert.assertTrue(answer.getDetails(), answer.getDetails().contains("LUKS-encrypted but no passphrase is configured"));
                Assert.assertTrue("no qemu-img command may run without a passphrase: " + qemuImgCalls, qemuImgCalls.isEmpty());
            }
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

            String[] awkCmd = captured[0].get(captured[0].size() - 1);
            // The commands are executed without a shell, so the program must carry no shell quotes.
            Assert.assertEquals("awk", awkCmd[0]);
            Assert.assertEquals("{print $1}", awkCmd[1]);
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testGetDeviceToAttachDiskFailsWhenNoDeviceIsReturned() throws Exception {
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
                scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);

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
                boolean.class, Long.class, File.class);
        method.setAccessible(true);

        PrimaryDataStoreTO volumePool = Mockito.mock(PrimaryDataStoreTO.class);
        when(volumePool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
        when(volumePool.getUuid()).thenReturn("pool-uuid");
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool linstorPool = Mockito.mock(KVMStoragePool.class);
        lenient().when(linstorPool.newVolumeReadsAsZero("volume-123")).thenReturn(newVolumeReadsAsZero);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.Linstor, "pool-uuid")).thenReturn(linstorPool);

        final List<?>[] ctorArgs = new List<?>[1];
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class);
             MockedConstruction<QemuImg> qemuMock = mockConstruction(QemuImg.class,
                (mock, context) -> ctorArgs[0] = context.arguments())) {
            // The encryption probe reads the backup header with qemu-img info; show it a plain qcow2.
            scriptMock.when(() -> Script.getExecutableAbsolutePath(anyString()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);
            boolean result = (boolean) method.invoke(wrapper, storagePoolMgr, volumePool,
                    "/dev/drbd/by-res/cs-volume-123/0", "/mnt/backup/root.volume-123.qcow2", 60,
                    createTargetVolume, 1024L, (File) null);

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
    public void testEncryptedRestoreToNewLinstorVolumeSkipsTargetCreation() throws Exception {
        // createPhysicalDisk already made the volume, so qemu-img must not try to create it again.
        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("replaceBlockDeviceWithBackup",
                KVMStoragePoolManager.class, PrimaryDataStoreTO.class, String.class, String.class, int.class,
                boolean.class, Long.class, File.class);
        method.setAccessible(true);
        PrimaryDataStoreTO volumePool = Mockito.mock(PrimaryDataStoreTO.class);
        when(volumePool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
        when(volumePool.getUuid()).thenReturn("pool-uuid");
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.Linstor, "pool-uuid")).thenReturn(Mockito.mock(KVMStoragePool.class));

        List<String> convert = new ArrayList<>();
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class);
             MockedConstruction<QemuImg> ignored = mockConstruction(QemuImg.class)) {
            scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(ENCRYPTED_QCOW2_INFO);
            scriptMock.when(() -> Script.executeCommandForExitValue(anyLong(), any(String[].class))).thenAnswer(invocation -> {
                for (int i = 1; i < invocation.getArguments().length; i++) {
                    convert.add(invocation.getArgument(i));
                }
                return 0;
            });
            boolean result = (boolean) method.invoke(wrapper, storagePoolMgr, volumePool,
                    "/dev/drbd/by-res/cs-volume-123/0", "/mnt/backup/root.volume-123.qcow2", 60, true, 1048576L, new File("/tmp/key"));

            Assert.assertTrue(result);
        }
        Assert.assertTrue(convert.contains("convert"));
        Assert.assertTrue(convert.contains("-n"));
    }

    @Test
    public void testRestoreOntoRbdVolumeMasksCephKeyWhenConvertFails() throws Exception {
        String cephKey = "AQBfake+key/ForUnitTests0000000000000000==";
        Method method = LibvirtRestoreBackupCommandWrapper.class.getDeclaredMethod("replaceBlockDeviceWithBackup",
                KVMStoragePoolManager.class, PrimaryDataStoreTO.class, String.class, String.class, int.class,
                boolean.class, Long.class, File.class);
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

        try (MockedStatic<Script> scriptMock = mockStatic(Script.class);
             MockedConstruction<QemuImg> ignored = mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(any(QemuImgFile.class), any(QemuImgFile.class)))) {
            scriptMock.when(() -> Script.executeCommand(any(String[].class))).thenReturn(PLAIN_QCOW2_INFO);
            boolean result = (boolean) method.invoke(wrapper, storagePoolMgr, volumePool, "cloudstack/volume-123",
                    "/mnt/backup/root.volume-123.qcow2", 60, false, null, null);

            Assert.assertFalse(result);
            ArgumentCaptor<Object> destFilename = ArgumentCaptor.forClass(Object.class);
            Mockito.verify(loggerMock).error(anyString(), any(Object.class), destFilename.capture(), any(Object.class));
            Assert.assertTrue(destFilename.getValue().toString().startsWith("rbd:cloudstack/volume-123:"));
            Assert.assertTrue(destFilename.getValue().toString().contains(":key=******:"));
            Assert.assertFalse(destFilename.getValue().toString().contains(cephKey));
        }
    }
}
