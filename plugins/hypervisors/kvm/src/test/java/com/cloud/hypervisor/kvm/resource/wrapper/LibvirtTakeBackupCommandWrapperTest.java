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

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.cloudstack.backup.BackupAnswer;
import org.apache.cloudstack.backup.TakeBackupCommand;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.DomainBlockInfo;
import org.libvirt.DomainInfo;
import org.libvirt.LibvirtException;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.DiskDef;
import com.cloud.hypervisor.kvm.storage.KVMBackupSnapshot;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtTakeBackupCommandWrapperTest {

    private LibvirtTakeBackupCommandWrapper wrapper;
    private LibvirtComputingResource libvirtComputingResource;
    private TakeBackupCommand command;

    @Before
    public void setUp() {
        wrapper = new LibvirtTakeBackupCommandWrapper();
        libvirtComputingResource = Mockito.mock(LibvirtComputingResource.class);
        when(libvirtComputingResource.getNasBackupPath()).thenReturn("nasbackup.sh");
        command = new TakeBackupCommand("i-2-3-VM", "i-2-3-VM/2026.10.04.00.00.00");
        command.setBackupRepoType("nfs");
        command.setBackupRepoAddress("10.0.0.1:/backup");
        command.setWait(60);
    }

    @SuppressWarnings("unchecked")
    private List<String> runAndCaptureArgv() {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong())).thenReturn(new Pair<>(0, "1024"));

            BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);
            Assert.assertTrue(answer.getResult());

            ArgumentCaptor<List<String[]>> captor = ArgumentCaptor.forClass(List.class);
            scriptMock.verify(() -> Script.executePipedCommands(captor.capture(), anyLong()));
            return Arrays.asList(captor.getValue().get(0));
        }
    }

    @Test
    public void executePassesQuiesceTimeoutWhenQuiescing() {
        command.setQuiesce(true);
        command.setQuiesceTimeout(30);

        List<String> argv = runAndCaptureArgv();

        int idx = argv.indexOf("--quiesce-timeout");
        Assert.assertTrue(idx > 0);
        Assert.assertEquals("30", argv.get(idx + 1));
        Assert.assertEquals("true", argv.get(argv.indexOf("-q") + 1));
    }

    @Test
    public void executeOmitsQuiesceTimeoutWithoutQuiesce() {
        command.setQuiesce(false);
        command.setQuiesceTimeout(30);

        Assert.assertFalse(runAndCaptureArgv().contains("--quiesce-timeout"));
    }

    @Test
    public void executeOmitsQuiesceTimeoutWhenNotPositive() {
        command.setQuiesce(true);
        command.setQuiesceTimeout(0);

        Assert.assertFalse(runAndCaptureArgv().contains("--quiesce-timeout"));
    }

    private void runFailing(Pair<Integer, String> result, boolean expectJobAbort) {
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong())).thenReturn(result);
            scriptMock.when(() -> Script.getExecutableAbsolutePath("virsh")).thenReturn("/usr/bin/virsh");

            BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);
            Assert.assertFalse(answer.getResult());

            if (expectJobAbort) {
                scriptMock.verify(() -> Script.executeCommandForExitValue("/usr/bin/virsh", "-c", "qemu:///system",
                        "domjobabort", "i-2-3-VM"));
            } else {
                scriptMock.verify(() -> Script.executeCommandForExitValue(anyString(), anyString(), anyString(),
                        anyString(), anyString()), never());
            }
        }
    }

    private static final String LINSTOR_DEVICE = "/dev/drbd/by-res/cs-vol-1/0";

    /** A stopped VM with one volume on a LINSTOR pool; its device exists here as given. */
    private KVMStoragePoolManager mockStoppedVmOnLinstor(boolean deviceExists) {
        PrimaryDataStoreTO pool = Mockito.mock(PrimaryDataStoreTO.class);
        when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
        Mockito.lenient().when(pool.getUuid()).thenReturn("pool-uuid");
        command.setVolumePools(Collections.singletonList(pool));
        command.setVolumePaths(Collections.singletonList(LINSTOR_DEVICE));
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        wrapper = Mockito.spy(wrapper);
        Mockito.doReturn(deviceExists).when(wrapper).deviceExists(LINSTOR_DEVICE);
        return storagePoolMgr;
    }

    @Test
    public void executeConnectsLinstorVolumeMissingOnThisHost() {
        KVMStoragePoolManager storagePoolMgr = mockStoppedVmOnLinstor(false);

        List<String> argv = runAndCaptureArgv();

        Assert.assertEquals(LINSTOR_DEVICE, argv.get(argv.indexOf("-d") + 1));
        InOrder inOrder = Mockito.inOrder(storagePoolMgr);
        inOrder.verify(storagePoolMgr).connectPhysicalDisk(Storage.StoragePoolType.Linstor, "pool-uuid", "vol-1", null);
        inOrder.verify(storagePoolMgr).disconnectPhysicalDisk(Storage.StoragePoolType.Linstor, "pool-uuid", "vol-1");
    }

    @Test
    public void executeLeavesLinstorVolumeWithDeviceOnThisHostAlone() {
        KVMStoragePoolManager storagePoolMgr = mockStoppedVmOnLinstor(true);

        runAndCaptureArgv();

        Mockito.verify(storagePoolMgr, never()).connectPhysicalDisk(Mockito.any(Storage.StoragePoolType.class),
                anyString(), anyString(), Mockito.any());
        Mockito.verify(storagePoolMgr, never()).disconnectPhysicalDisk(Mockito.any(Storage.StoragePoolType.class),
                anyString(), anyString());
    }

    @Test
    public void executeDisconnectsConnectedVolumeWhenBackupFails() {
        KVMStoragePoolManager storagePoolMgr = mockStoppedVmOnLinstor(false);

        runFailing(new Pair<>(1, "qemu-img convert failed"), false);

        Mockito.verify(storagePoolMgr).disconnectPhysicalDisk(Storage.StoragePoolType.Linstor, "pool-uuid", "vol-1");
    }

    @Test
    public void executeFailsWhenLinstorVolumeCannotBeConnected() {
        KVMStoragePoolManager storagePoolMgr = mockStoppedVmOnLinstor(false);
        when(storagePoolMgr.connectPhysicalDisk(Storage.StoragePoolType.Linstor, "pool-uuid", "vol-1", null))
                .thenThrow(new CloudRuntimeException("resource not found"));

        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

            Assert.assertFalse(answer.getResult());
            Assert.assertTrue(answer.getDetails().contains("resource not found"));
            scriptMock.verify(() -> Script.executePipedCommands(anyList(), anyLong()), never());
        }
        Mockito.verify(storagePoolMgr, never()).disconnectPhysicalDisk(Mockito.any(Storage.StoragePoolType.class),
                anyString(), anyString());
    }

    /** The VM runs here with disks of the given sizes on a pool that hands out scratch devices. */
    private KVMStoragePool mockRunningVmOnScratchPool(long... diskSizes) throws LibvirtException {
        LibvirtUtilitiesHelper libvirtUtilitiesHelper = Mockito.mock(LibvirtUtilitiesHelper.class);
        Connect conn = Mockito.mock(Connect.class);
        Domain dm = Mockito.mock(Domain.class);
        DomainInfo info = new DomainInfo();
        info.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
        when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        when(libvirtUtilitiesHelper.getConnectionByVmName("i-2-3-VM")).thenReturn(conn);
        when(libvirtComputingResource.getDomain(conn, "i-2-3-VM")).thenReturn(dm);
        when(dm.getInfo()).thenReturn(info);

        List<DiskDef> disks = new ArrayList<>();
        List<PrimaryDataStoreTO> pools = new ArrayList<>();
        List<String> volumePaths = new ArrayList<>();
        List<String> scratchDevices = new ArrayList<>();
        for (int i = 0; i < diskSizes.length; i++) {
            String label = "vd" + (char) ('a' + i);
            DiskDef disk = Mockito.mock(DiskDef.class);
            when(disk.getDeviceType()).thenReturn(DiskDef.DeviceType.DISK);
            when(disk.getDiskLabel()).thenReturn(label);
            DomainBlockInfo blockInfo = Mockito.mock(DomainBlockInfo.class);
            when(blockInfo.getCapacity()).thenReturn(diskSizes[i]);
            when(dm.blockInfo(label)).thenReturn(blockInfo);
            disks.add(disk);

            PrimaryDataStoreTO pool = Mockito.mock(PrimaryDataStoreTO.class);
            when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
            pools.add(pool);
            volumePaths.add("/dev/drbd/by-res/cs-vol-" + i + "/0");
            scratchDevices.add("/dev/scratch/" + label);
        }
        DiskDef cdrom = Mockito.mock(DiskDef.class);
        when(cdrom.getDeviceType()).thenReturn(DiskDef.DeviceType.CDROM);
        disks.add(cdrom);
        when(libvirtComputingResource.getDisks(conn, "i-2-3-VM")).thenReturn(disks);
        when(pools.get(0).getUuid()).thenReturn("pool-uuid");
        command.setVolumePools(pools);
        command.setVolumePaths(volumePaths);
        wrapper = Mockito.spy(wrapper);
        Mockito.doReturn(true).when(wrapper).deviceExists(anyString());

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool scratchPool = Mockito.mock(KVMStoragePool.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.Linstor, "pool-uuid")).thenReturn(scratchPool);
        when(scratchPool.createBackupScratch(Mockito.eq("i-2-3-VM"), anyList()))
                .thenReturn(new Pair<>("cs-bkscratch-1", scratchDevices));
        return scratchPool;
    }

    @Test
    public void executeAbortsPullBackupJobOnTimeout() throws LibvirtException {
        command.setMode("full");
        command.setMethod("content");
        KVMStoragePool scratchPool = mockRunningVmOnScratchPool(1L << 30);

        runFailing(new Pair<>(-1, Script.ERR_TIMEOUT), true);

        Mockito.verify(scratchPool).deleteBackupScratch("cs-bkscratch-1");
    }

    @Test
    public void executeLeavesPullBackupJobToScriptOnFailure() throws LibvirtException {
        command.setMode("full");
        command.setMethod("content");
        KVMStoragePool scratchPool = mockRunningVmOnScratchPool(1L << 30);

        runFailing(new Pair<>(1, "qemu-img convert failed"), false);

        Mockito.verify(scratchPool).deleteBackupScratch("cs-bkscratch-1");
    }

    @Test
    public void executeFailsWhenScratchCannotBeCreated() throws LibvirtException {
        command.setMode("full");
        command.setMethod("content");
        KVMStoragePool scratchPool = mockRunningVmOnScratchPool(1L << 30);
        when(scratchPool.createBackupScratch(Mockito.eq("i-2-3-VM"), anyList()))
                .thenThrow(new CloudRuntimeException("no storage pool"));

        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

            Assert.assertFalse(answer.getResult());
            Assert.assertTrue(answer.getDetails().contains("no storage pool"));
            scriptMock.verify(() -> Script.executePipedCommands(anyList(), anyLong()), never());
        }
        Mockito.verify(scratchPool, never()).deleteBackupScratch(anyString());
    }

    @Test
    public void executeKeepsBackupWhenScratchCannotBeDeleted() throws LibvirtException {
        command.setMode("full");
        command.setMethod("content");
        KVMStoragePool scratchPool = mockRunningVmOnScratchPool(1L << 30);
        Mockito.doThrow(new CloudRuntimeException("in use")).when(scratchPool).deleteBackupScratch("cs-bkscratch-1");

        Assert.assertTrue(runAndCaptureArgv().contains("--scratch-devs"));
    }

    @Test
    public void executeTakesStoppedVmBackupWithoutScratch() throws LibvirtException {
        command.setMode("full");
        command.setMethod("content");
        LibvirtUtilitiesHelper libvirtUtilitiesHelper = Mockito.mock(LibvirtUtilitiesHelper.class);
        Connect conn = Mockito.mock(Connect.class);
        when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        when(libvirtUtilitiesHelper.getConnectionByVmName("i-2-3-VM")).thenReturn(conn);
        when(libvirtComputingResource.getDomain(conn, "i-2-3-VM")).thenThrow(Mockito.mock(LibvirtException.class));

        Assert.assertFalse(runAndCaptureArgv().contains("--scratch-devs"));
    }

    @Test
    public void scratchSizeHoldsAFullyAllocatedQcow2() {
        // qemu-img measure -O qcow2 --size <n>, "fully allocated size"
        Assert.assertTrue(LibvirtTakeBackupCommandWrapper.scratchSize(540909568L) >= 541327360L);
        Assert.assertTrue(LibvirtTakeBackupCommandWrapper.scratchSize(5371715584L) >= 5372837888L);
        Assert.assertTrue(LibvirtTakeBackupCommandWrapper.scratchSize(1099511627776L) >= 1099679662080L);
    }

    @Test
    public void executeDoesNotAbortPushBackupJobOnTimeout() {
        command.setMode("legacy-full");

        runFailing(new Pair<>(-1, Script.ERR_TIMEOUT), false);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void executePassesContentMethodToScript() throws LibvirtException {
        command.setMode("incremental");
        command.setMethod("content");
        command.setParentPaths(Arrays.asList("i-2-3-VM/2026.10.03.00.00.00/root.vol-0.qcow2",
                "i-2-3-VM/2026.10.03.00.00.00/datadisk.vol-1.qcow2"));
        KVMStoragePool scratchPool = mockRunningVmOnScratchPool(1L << 30, 5L << 30);

        List<String> argv = runAndCaptureArgv();

        Assert.assertEquals("incremental", argv.get(argv.indexOf("-M") + 1));
        Assert.assertEquals("content", argv.get(argv.indexOf("--method") + 1));
        Assert.assertFalse(argv.contains("--bitmap-new"));
        // One scratch device per disk, in disk order, each large enough for the whole disk.
        Assert.assertEquals("/dev/scratch/vda,/dev/scratch/vdb", argv.get(argv.indexOf("--scratch-devs") + 1));
        ArgumentCaptor<List<Long>> sizes = ArgumentCaptor.forClass(List.class);
        Mockito.verify(scratchPool).createBackupScratch(Mockito.eq("i-2-3-VM"), sizes.capture());
        Assert.assertEquals(Arrays.asList(LibvirtTakeBackupCommandWrapper.scratchSize(1L << 30),
                LibvirtTakeBackupCommandWrapper.scratchSize(5L << 30)), sizes.getValue());
        Mockito.verify(scratchPool).deleteBackupScratch("cs-bkscratch-1");
    }

    @Test
    public void executeOmitsScratchDevicesForPushMode() {
        command.setMode("legacy-full");

        Assert.assertFalse(runAndCaptureArgv().contains("--scratch-devs"));
    }

    @Test
    public void executeRejectsContentIncrementalWithoutParentPaths() {
        command.setMode("incremental");
        command.setMethod("content");

        BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

        Assert.assertFalse(answer.getResult());
        Assert.assertEquals("content incremental mode requires parentPaths", answer.getDetails());
    }

    @Test
    public void executeRejectsLegacyFullWithContentMethod() {
        command.setMode("legacy-full");
        command.setMethod("content");

        BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

        Assert.assertFalse(answer.getResult());
    }

    @Test
    public void executeMasksCephKeyInFailureOutput() {
        String cephKey = "AQBfake+key/ForUnitTests0000000000000000==";
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong())).thenReturn(new Pair<>(1,
                    "qemu-img convert failed for rbd:cloudstack/vol-1:id=cloudstack:key=" + cephKey + ":rbd_default_format=2 error"));

            BackupAnswer answer = (BackupAnswer) wrapper.execute(command, libvirtComputingResource);

            Assert.assertFalse(answer.getResult());
            Assert.assertEquals("qemu-img convert failed for rbd:cloudstack/vol-1:id=cloudstack:key=******:rbd_default_format=2 error",
                    answer.getDetails());
        }
    }

    private static final String SNAPSHOT_POOL_UUID = "snapshot-pool-uuid";

    /**
     * A VM with the given number of volumes on a LINSTOR pool that takes a storage snapshot of them for the backup,
     * as requested by the command.
     */
    private KVMBackupSnapshot mockVmOnSnapshotPool(boolean running, String... changeIds) throws LibvirtException {
        LibvirtUtilitiesHelper libvirtUtilitiesHelper = Mockito.mock(LibvirtUtilitiesHelper.class);
        Connect conn = Mockito.mock(Connect.class);
        Mockito.lenient().when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        Mockito.lenient().when(libvirtUtilitiesHelper.getConnectionByVmName("i-2-3-VM")).thenReturn(conn);
        if (running) {
            Domain dm = Mockito.mock(Domain.class);
            DomainInfo info = new DomainInfo();
            info.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
            Mockito.lenient().when(libvirtComputingResource.getDomain(conn, "i-2-3-VM")).thenReturn(dm);
            Mockito.lenient().when(dm.getInfo()).thenReturn(info);
            Mockito.lenient().when(libvirtComputingResource.getDisks(conn, "i-2-3-VM")).thenReturn(new ArrayList<>());
        } else {
            Mockito.lenient().when(libvirtComputingResource.getDomain(conn, "i-2-3-VM"))
                    .thenThrow(Mockito.mock(LibvirtException.class));
        }

        List<PrimaryDataStoreTO> pools = new ArrayList<>();
        List<String> volumePaths = new ArrayList<>();
        List<KVMBackupSnapshot.Volume> snapshotVolumes = new ArrayList<>();
        for (int i = 0; i < changeIds.length; i++) {
            PrimaryDataStoreTO pool = Mockito.mock(PrimaryDataStoreTO.class);
            when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.Linstor);
            when(pool.getUuid()).thenReturn(SNAPSHOT_POOL_UUID);
            pools.add(pool);
            volumePaths.add("/dev/drbd/by-res/cs-vol-" + i + "/0");
            snapshotVolumes.add(new KVMBackupSnapshot.Volume("/dev/drbd/snapshot-" + i, changeIds[i]));
        }
        command.setVolumePools(pools);
        command.setVolumePaths(volumePaths);
        command.setMethod("content");
        command.setStorageSnapshot(true);
        wrapper = Mockito.spy(wrapper);
        Mockito.lenient().doReturn(true).when(wrapper).deviceExists(anyString());

        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        KVMBackupSnapshot snapshot = Mockito.mock(KVMBackupSnapshot.class);
        when(libvirtComputingResource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        when(storagePoolMgr.getStoragePool(Storage.StoragePoolType.Linstor, SNAPSHOT_POOL_UUID)).thenReturn(pool);
        when(pool.prepareBackupSnapshot(anyList())).thenReturn(snapshot);
        Mockito.lenient().when(snapshot.open()).thenReturn(snapshotVolumes);
        Mockito.lenient().when(pool.createBackupScratch(Mockito.eq("i-2-3-VM"), anyList()))
                .thenReturn(new Pair<>("cs-bkscratch-1", new ArrayList<>()));
        return snapshot;
    }

    /**
     * Runs the command with every nasbackup.sh call succeeding, except the operations (-o) given as failing.
     *
     * @return the arguments of each nasbackup.sh call, in order
     */
    @SuppressWarnings("unchecked")
    private List<List<String>> runAndCaptureCalls(List<BackupAnswer> answer, String... failingOperations) {
        List<List<String>> calls = new ArrayList<>();
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong())).thenAnswer(invocation -> {
                List<String> argv = Arrays.asList(((List<String[]>) invocation.getArgument(0)).get(0));
                calls.add(argv);
                String operation = argv.get(argv.indexOf("-o") + 1);
                return Arrays.asList(failingOperations).contains(operation)
                        ? new Pair<>(1, operation + " failed") : new Pair<>(0, "1024");
            });
            answer.add((BackupAnswer) wrapper.execute(command, libvirtComputingResource));
        }
        return calls;
    }

    private static String operationOf(List<String> argv) {
        return argv.get(argv.indexOf("-o") + 1);
    }

    @Test
    public void executeTakesBackupFromStorageSnapshot() throws LibvirtException {
        command.setMode("full");
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a", null);
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        // Not quiescing: the backup is the only call, there is no freeze and no thaw.
        Assert.assertEquals(1, calls.size());
        List<String> argv = calls.get(0);
        Assert.assertEquals("/dev/drbd/snapshot-0,/dev/drbd/snapshot-1", argv.get(argv.indexOf("--snapshot-devs") + 1));
        Assert.assertEquals("/dev/drbd/by-res/cs-vol-0/0,/dev/drbd/by-res/cs-vol-1/0", argv.get(argv.indexOf("-d") + 1));
        Assert.assertFalse(argv.contains("--scratch-devs"));
        Assert.assertFalse(argv.contains("--extents-files"));
        // A volume the storage does not track has an empty change id, the positions stay those of the volumes.
        Assert.assertEquals(Arrays.asList("cbt-a", ""), answer.get(0).getChangeIds());
        Assert.assertFalse(answer.get(0).getIncrementalFallback());
        InOrder inOrder = Mockito.inOrder(snapshot);
        inOrder.verify(snapshot).create();
        inOrder.verify(snapshot).open();
        inOrder.verify(snapshot).delete();
    }

    @Test
    public void executeNamesSnapshotVolumesLikeConnectedDisks() throws LibvirtException {
        command.setMode("full");
        mockVmOnSnapshotPool(false, "cbt-a", "cbt-b");
        KVMStoragePool pool = libvirtComputingResource.getStoragePoolMgr()
                .getStoragePool(Storage.StoragePoolType.Linstor, SNAPSHOT_POOL_UUID);

        runAndCaptureCalls(new ArrayList<>());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Pair<KVMStoragePool, String>>> volumes = ArgumentCaptor.forClass(List.class);
        Mockito.verify(pool).prepareBackupSnapshot(volumes.capture());
        Assert.assertEquals(Arrays.asList("vol-0", "vol-1"),
                volumes.getValue().stream().map(Pair::second).collect(Collectors.toList()));
        Assert.assertSame(pool, volumes.getValue().get(1).first());
    }

    @Test
    public void executeFreezesGuestOnlyWhileStorageSnapshotIsTaken() throws LibvirtException {
        command.setMode("full");
        command.setQuiesce(true);
        command.setQuiesceTimeout(30);
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a");
        List<String> order = new ArrayList<>();
        Mockito.doAnswer(invocation -> order.add("create")).when(snapshot).create();
        when(snapshot.open()).thenAnswer(invocation -> {
            order.add("open");
            return Collections.singletonList(new KVMBackupSnapshot.Volume("/dev/drbd/snapshot-0", "cbt-a"));
        });
        List<BackupAnswer> answer = new ArrayList<>();
        List<List<String>> calls = new ArrayList<>();
        try (MockedStatic<Script> scriptMock = mockStatic(Script.class)) {
            scriptMock.when(() -> Script.executePipedCommands(anyList(), anyLong())).thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                List<String> argv = Arrays.asList(((List<String[]>) invocation.getArgument(0)).get(0));
                calls.add(argv);
                order.add(operationOf(argv));
                return new Pair<>(0, "1024");
            });
            answer.add((BackupAnswer) wrapper.execute(command, libvirtComputingResource));
        }

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertEquals(Arrays.asList("freeze", "create", "thaw", "open", "backup"), order);
        Assert.assertEquals("30", calls.get(0).get(calls.get(0).indexOf("--quiesce-timeout") + 1));
        Assert.assertEquals("1", calls.get(1).get(calls.get(1).indexOf("--frozen") + 1));
    }

    @Test
    public void executeThawsAndBacksUpAfterFailedFreeze() throws LibvirtException {
        command.setMode("full");
        command.setQuiesce(true);
        mockVmOnSnapshotPool(true, "cbt-a");
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer, "freeze");

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertEquals(Arrays.asList("freeze", "thaw", "backup"),
                calls.stream().map(LibvirtTakeBackupCommandWrapperTest::operationOf).collect(Collectors.toList()));
        Assert.assertEquals("0", calls.get(1).get(calls.get(1).indexOf("--frozen") + 1));
    }

    @Test
    public void executeFailsAndDeletesStorageSnapshotWhenThawFails() throws LibvirtException {
        command.setMode("full");
        command.setQuiesce(true);
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a");
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer, "thaw");

        Assert.assertFalse(answer.get(0).getResult());
        Assert.assertEquals("thaw failed", answer.get(0).getDetails());
        Assert.assertEquals(2, calls.size());
        Mockito.verify(snapshot, never()).open();
        Mockito.verify(snapshot).delete();
    }

    @Test
    public void executeDoesNotFreezeStoppedVmForStorageSnapshot() throws LibvirtException {
        command.setMode("full");
        command.setQuiesce(true);
        mockVmOnSnapshotPool(false, "cbt-a");
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertEquals(1, calls.size());
        Assert.assertTrue(calls.get(0).contains("--snapshot-devs"));
    }

    @Test
    public void executePassesChangedExtentsOfStorageSnapshot() throws LibvirtException {
        command.setMode("incremental");
        command.setParentPaths(Arrays.asList("p/root.vol-0.qcow2", "p/datadisk.vol-1.qcow2", "p/datadisk.vol-2.qcow2"));
        // The storage knows the changes of the first volume, not those of the second, and the parent backup has
        // no change id for the third.
        command.setParentChangeIds(Arrays.asList("cbt-a", "cbt-b", ""));
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a2", "cbt-b2", "cbt-c2");
        when(snapshot.writeChangedExtents(Mockito.eq(0), Mockito.eq("cbt-a"), anyString())).thenReturn(true);
        when(snapshot.writeChangedExtents(Mockito.eq(1), Mockito.eq("cbt-b"), anyString())).thenReturn(false);
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        List<String> argv = calls.get(0);
        String[] extentsFiles = argv.get(argv.indexOf("--extents-files") + 1).split(",");
        Assert.assertEquals(3, extentsFiles.length);
        Assert.assertTrue(extentsFiles[0].contains("csbackup-extents-"));
        Assert.assertEquals("-", extentsFiles[1]);
        Assert.assertEquals("-", extentsFiles[2]);
        Assert.assertFalse("the extents file is removed after the backup", new File(extentsFiles[0]).exists());
        Mockito.verify(snapshot, never()).writeChangedExtents(Mockito.eq(2), Mockito.any(), anyString());
        Assert.assertEquals(Arrays.asList("cbt-a2", "cbt-b2", "cbt-c2"), answer.get(0).getChangeIds());
        Assert.assertFalse(answer.get(0).getIncrementalFallback());
    }

    @Test
    public void executePassesUnwrittenExtentsOfStorageSnapshot() throws LibvirtException {
        // Also for a full backup. The storage knows the never written extents of the first volume only.
        command.setMode("full");
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a", "cbt-b");
        when(snapshot.writeUnwrittenExtents(Mockito.eq(0), anyString())).thenReturn(true);
        when(snapshot.writeUnwrittenExtents(Mockito.eq(1), anyString())).thenReturn(false);
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        List<String> argv = calls.get(0);
        Assert.assertFalse(argv.contains("--extents-files"));
        String[] unwrittenFiles = argv.get(argv.indexOf("--unwritten-files") + 1).split(",");
        Assert.assertEquals(2, unwrittenFiles.length);
        Assert.assertTrue(unwrittenFiles[0].contains("csbackup-extents-"));
        Assert.assertEquals("-", unwrittenFiles[1]);
        Assert.assertFalse("the extents file is removed after the backup", new File(unwrittenFiles[0]).exists());
    }

    @Test
    public void executeFallsBackToPullModeWithoutStorageSnapshot() throws LibvirtException {
        command.setMode("full");
        mockVmOnSnapshotPool(true, "cbt-a");
        KVMStoragePool pool = libvirtComputingResource.getStoragePoolMgr()
                .getStoragePool(Storage.StoragePoolType.Linstor, SNAPSHOT_POOL_UUID);
        when(pool.prepareBackupSnapshot(anyList())).thenReturn(null);
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertEquals(1, calls.size());
        Assert.assertFalse(calls.get(0).contains("--snapshot-devs"));
        Assert.assertNull(answer.get(0).getChangeIds());
        Mockito.verify(pool).createBackupScratch(Mockito.eq("i-2-3-VM"), anyList());
        Mockito.verify(pool).deleteBackupScratch("cs-bkscratch-1");
    }

    @Test
    public void executeFallsBackToPullModeWhenStorageSnapshotFails() throws LibvirtException {
        command.setMode("full");
        command.setQuiesce(true);
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a");
        Mockito.doThrow(new CloudRuntimeException("CBT is not supported")).when(snapshot).create();
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        // The guest is thawed before the pull-mode backup, which quiesces on its own.
        Assert.assertEquals(Arrays.asList("freeze", "thaw", "backup"),
                calls.stream().map(LibvirtTakeBackupCommandWrapperTest::operationOf).collect(Collectors.toList()));
        Assert.assertFalse(calls.get(2).contains("--snapshot-devs"));
        Assert.assertEquals("true", calls.get(2).get(calls.get(2).indexOf("-q") + 1));
        Assert.assertNull(answer.get(0).getChangeIds());
        Mockito.verify(snapshot).delete();
    }

    @Test
    public void executeFallsBackToPullModeWhenStorageSnapshotCannotBeOpened() throws LibvirtException {
        command.setMode("full");
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a");
        when(snapshot.open()).thenThrow(new CloudRuntimeException("no session"));
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertFalse(calls.get(0).contains("--snapshot-devs"));
        Mockito.verify(snapshot).delete();
    }

    @Test
    public void executeReportsFullForStoppedVmIncrementalWithoutStorageSnapshot() throws LibvirtException {
        command.setMode("incremental");
        command.setParentPaths(Collections.singletonList("p/root.vol-0.qcow2"));
        command.setParentChangeIds(Collections.singletonList("cbt-a"));
        mockVmOnSnapshotPool(false, "cbt-a2");
        KVMStoragePool pool = libvirtComputingResource.getStoragePoolMgr()
                .getStoragePool(Storage.StoragePoolType.Linstor, SNAPSHOT_POOL_UUID);
        when(pool.prepareBackupSnapshot(anyList())).thenReturn(null);
        List<BackupAnswer> answer = new ArrayList<>();

        runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertTrue("a stopped VM is copied in full", answer.get(0).getIncrementalFallback());
        Mockito.verify(pool, never()).createBackupScratch(anyString(), anyList());
    }

    @Test
    public void executeDeletesStorageSnapshotAndFailsWhenBackupFromItFails() throws LibvirtException {
        command.setMode("full");
        KVMBackupSnapshot snapshot = mockVmOnSnapshotPool(true, "cbt-a");

        // No pull-mode backup job was started, so there is none to abort on a timeout.
        runFailing(new Pair<>(-1, Script.ERR_TIMEOUT), false);

        Mockito.verify(snapshot).delete();
    }

    @Test
    public void executeTakesNoStorageSnapshotUnlessAsked() throws LibvirtException {
        command.setMode("full");
        mockVmOnSnapshotPool(true, "cbt-a");
        command.setStorageSnapshot(null);
        KVMStoragePool pool = libvirtComputingResource.getStoragePoolMgr()
                .getStoragePool(Storage.StoragePoolType.Linstor, SNAPSHOT_POOL_UUID);
        Mockito.lenient().when(pool.prepareBackupSnapshot(anyList())).thenReturn(null);
        List<BackupAnswer> answer = new ArrayList<>();

        List<List<String>> calls = runAndCaptureCalls(answer);

        Assert.assertTrue(answer.get(0).getResult());
        Assert.assertFalse(calls.get(0).contains("--snapshot-devs"));
        Mockito.verify(pool, never()).prepareBackupSnapshot(anyList());
    }
}
