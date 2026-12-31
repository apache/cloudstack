/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.cloudstack.storage.vmsnapshot;

import static org.apache.cloudstack.storage.vmsnapshot.KvmFileBasedStorageVmSnapshotStrategy.KVM_FILE_BASED_STORAGE_SNAPSHOT;
import static org.apache.cloudstack.storage.vmsnapshot.KvmFileBasedStorageVmSnapshotStrategy.KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM;
import static org.apache.cloudstack.storage.vmsnapshot.KvmFileBasedStorageVmSnapshotStrategy.KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.apache.cloudstack.backup.InternalBackupService;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.StrategyPriority;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeService;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.api.ApiConstants;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.CreateDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.DeleteDiskOnlyVmSnapshotCommand;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotCommand;
import com.cloud.alert.AlertManager;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.Storage;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.user.ResourceLimitService;
import com.cloud.uservm.UserVm;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.snapshot.VMSnapshot;
import com.cloud.vm.snapshot.VMSnapshotDetailsVO;
import com.cloud.vm.snapshot.VMSnapshotVO;
import com.cloud.vm.snapshot.dao.VMSnapshotDao;
import com.cloud.vm.snapshot.dao.VMSnapshotDetailsDao;

public class KvmFileBasedStorageVmSnapshotStrategyTest {

    private KvmFileBasedStorageVmSnapshotStrategy strategy;
    private VMSnapshotDetailsDao vmSnapshotDetailsDao;
    private VMSnapshotDao vmSnapshotDao;
    private VMSnapshotHelper vmSnapshotHelper;
    private AgentManager agentMgr;
    private SnapshotDataStoreDao snapshotDataStoreDao;
    private HostDetailsDao hostDetailsDao;
    private HostDao hostDao;
    private PrimaryDataStoreDao storagePoolDao;
    private VolumeService volumeService;
    private VolumeDataFactory volumeDataFactory;

    @Before
    public void setup() {
        strategy = Mockito.spy(new KvmFileBasedStorageVmSnapshotStrategy());
        vmSnapshotDetailsDao = mock(VMSnapshotDetailsDao.class);
        vmSnapshotDao = mock(VMSnapshotDao.class);
        vmSnapshotHelper = mock(VMSnapshotHelper.class);
        agentMgr = mock(AgentManager.class);
        snapshotDataStoreDao = mock(SnapshotDataStoreDao.class);
        hostDetailsDao = mock(HostDetailsDao.class);
        hostDao = mock(HostDao.class);
        storagePoolDao = mock(PrimaryDataStoreDao.class);

        strategy.vmSnapshotDetailsDao = vmSnapshotDetailsDao;
        strategy.vmSnapshotDao = vmSnapshotDao;
        strategy.vmSnapshotHelper = vmSnapshotHelper;
        strategy.agentMgr = agentMgr;
        strategy.snapshotDataStoreDao = snapshotDataStoreDao;
        strategy.hostDao = hostDao;
        strategy.storagePool = storagePoolDao;
        volumeService = mock(VolumeService.class);
        volumeDataFactory = mock(VolumeDataFactory.class);
        strategy.volumeService = volumeService;
        strategy.volumeDataFactory = volumeDataFactory;
        strategy.resourceLimitManager = mock(ResourceLimitService.class);
        strategy.snapshotDataFactory = mock(SnapshotDataFactory.class);
        strategy.userVmDao = mock(UserVmDao.class);
        strategy.volumeDao = mock(VolumeDao.class);
        strategy.vmInstanceDetailsDao = mock(VMInstanceDetailsDao.class);
        strategy.hostDetailsDao = hostDetailsDao;
        strategy.alertManager = mock(AlertManager.class);
        strategy.internalBackupService = mock(InternalBackupService.class);
        doNothing().when(strategy).publishUsageEvent(anyString(), any(VMSnapshot.class), any(UserVm.class), anyLong(), anyLong());
        doNothing().when(strategy).publishUsageEvent(anyString(), any(VMSnapshot.class), any(UserVm.class), any(VolumeObjectTO.class));
    }

    @Test
    public void testProcessCreateVmSnapshotAnswerPersistsNvramPath() throws Exception {
        VMSnapshot vmSnapshot = mock(VMSnapshot.class);
        CreateDiskOnlyVmSnapshotAnswer answer = mock(CreateDiskOnlyVmSnapshotAnswer.class);
        UserVm userVm = mock(UserVm.class);
        VMSnapshotVO vmSnapshotVO = mock(VMSnapshotVO.class);

        when(vmSnapshot.getId()).thenReturn(42L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(answer.getMapVolumeToSnapshotSize()).thenReturn(Collections.emptyMap());
        when(answer.getNvramSnapshotPath()).thenReturn("nvram/42.fd");

        Method method = KvmFileBasedStorageVmSnapshotStrategy.class.getDeclaredMethod("processCreateVmSnapshotAnswer", VMSnapshot.class, java.util.Map.class,
                CreateDiskOnlyVmSnapshotAnswer.class, UserVm.class, VMSnapshotVO.class, long.class, VMSnapshotVO.class);
        method.setAccessible(true);
        method.invoke(strategy, vmSnapshot, Collections.emptyMap(), answer, userVm, vmSnapshotVO, 0L, null);

        verify(vmSnapshotDetailsDao).addDetail(42L, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);
    }

    @Test
    public void testProcessCreateVmSnapshotAnswerPersistsMemoryPath() throws Exception {
        VMSnapshot vmSnapshot = mock(VMSnapshot.class);
        CreateDiskOnlyVmSnapshotAnswer answer = mock(CreateDiskOnlyVmSnapshotAnswer.class);
        UserVm userVm = mock(UserVm.class);
        VMSnapshotVO vmSnapshotVO = mock(VMSnapshotVO.class);

        when(vmSnapshot.getId()).thenReturn(42L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(answer.getMapVolumeToSnapshotSize()).thenReturn(Collections.emptyMap());
        when(answer.getMemorySnapshotPath()).thenReturn("memory/42.img");

        Method method = KvmFileBasedStorageVmSnapshotStrategy.class.getDeclaredMethod("processCreateVmSnapshotAnswer", VMSnapshot.class, java.util.Map.class,
                CreateDiskOnlyVmSnapshotAnswer.class, UserVm.class, VMSnapshotVO.class, long.class, VMSnapshotVO.class);
        method.setAccessible(true);
        method.invoke(strategy, vmSnapshot, Collections.emptyMap(), answer, userVm, vmSnapshotVO, 0L, null);

        verify(vmSnapshotDetailsDao).addDetail(42L, "kvmFileBasedStorageSnapshotMemory", "memory/42.img", false);
    }

    @Test
    public void testRevertVMSnapshotWithMemoryFailsForStoppedVm() {
        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(10L);
        when(vmSnapshot.getType()).thenReturn(VMSnapshot.Type.DiskAndMemory);
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(strategy.userVmDao.findById(10L)).thenReturn(userVm);

        try {
            strategy.revertVMSnapshot(vmSnapshot);
            fail("Expected the revert to be refused.");
        } catch (CloudRuntimeException e) {
            assertEquals("VM must be running to revert a VM snapshot with memory.", e.getMessage());
        }
    }

    @Test
    public void testDeleteSidecarsIfNeededPassesMemoryPathToAgentCommand() {
        long hostId = 40L;

        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VMSnapshotDetailsVO memoryDetail = new VMSnapshotDetailsVO(20L, "kvmFileBasedStorageSnapshotMemory", "memory/20.img", false);
        PrimaryDataStoreTO primaryDataStore = mock(PrimaryDataStoreTO.class);

        when(vmSnapshot.getId()).thenReturn(20L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshotDetailsDao.findDetail(20L, "kvmFileBasedStorageSnapshotMemory")).thenReturn(memoryDetail);
        when(agentMgr.easySend(eq(hostId), any())).thenReturn(new Answer(null, true, null));

        strategy.deleteNvramSnapshotIfNeeded(vmSnapshot, hostId, primaryDataStore);

        verify(agentMgr).easySend(eq(hostId), argThat(command -> command instanceof DeleteDiskOnlyVmSnapshotCommand
                && "memory/20.img".equals(((DeleteDiskOnlyVmSnapshotCommand) command).getMemorySnapshotPath())
                && ((DeleteDiskOnlyVmSnapshotCommand) command).getNvramSnapshotPath() == null));
    }

    @Test
    public void testHasInternalMemorySnapshotIgnoresFileBasedMemorySnapshots() {
        VMSnapshotVO fileBased = mock(VMSnapshotVO.class);
        VMSnapshotVO internal = mock(VMSnapshotVO.class);
        VMSnapshotVO beingCreated = mock(VMSnapshotVO.class);
        when(fileBased.getId()).thenReturn(1L);
        when(internal.getId()).thenReturn(2L);
        when(beingCreated.getId()).thenReturn(3L);
        when(fileBased.getState()).thenReturn(VMSnapshot.State.Ready);
        when(internal.getState()).thenReturn(VMSnapshot.State.Ready);
        when(beingCreated.getState()).thenReturn(VMSnapshot.State.Allocated);
        when(vmSnapshotDetailsDao.findDetails(3L, "kvmFileBasedStorageSnapshot")).thenReturn(Collections.emptyList());
        when(vmSnapshotDetailsDao.findDetails(1L, "kvmFileBasedStorageSnapshot")).thenReturn(List.of(new VMSnapshotDetailsVO(1L, "kvmFileBasedStorageSnapshot", "1", true)));
        when(vmSnapshotDetailsDao.findDetails(2L, "kvmFileBasedStorageSnapshot")).thenReturn(Collections.emptyList());

        when(vmSnapshotDao.findByVmAndByType(10L, VMSnapshot.Type.DiskAndMemory)).thenReturn(List.of(fileBased, beingCreated));
        assertFalse(strategy.hasInternalMemorySnapshot(10L));

        when(vmSnapshotDao.findByVmAndByType(10L, VMSnapshot.Type.DiskAndMemory)).thenReturn(List.of(fileBased, internal));
        assertTrue(strategy.hasInternalMemorySnapshot(10L));
    }

    @Test
    public void testIsExternalMemorySnapshotSupportedRequiresARunningVmAndTheZoneSetting() {
        VirtualMachine stopped = mock(VirtualMachine.class);
        when(stopped.getState()).thenReturn(VirtualMachine.State.Stopped);

        assertFalse(strategy.isExternalMemorySnapshotSupported(stopped));
    }

    @Test
    public void testRevertVMSnapshotPassesNvramPathToAgentCommand() {
        long vmId = 10L;
        long snapshotId = 20L;
        long dataStoreId = 30L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VMSnapshotVO currentVmSnapshot = mock(VMSnapshotVO.class);
        SnapshotDataStoreVO snapshotDataStoreVO = mock(SnapshotDataStoreVO.class);
        SnapshotInfo snapshotInfo = mock(SnapshotInfo.class);
        SnapshotObjectTO snapshotObjectTO = mock(SnapshotObjectTO.class);
        VMSnapshotDetailsVO volumeSnapshotDetail = new VMSnapshotDetailsVO(snapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT, String.valueOf(snapshotId), true);
        VMSnapshotDetailsVO nvramDetail = new VMSnapshotDetailsVO(snapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(vmSnapshot.getId()).thenReturn(snapshotId);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVm.getName()).thenReturn("i-10-VM");
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getLastHostId()).thenReturn(39L);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(hostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));
        when(vmSnapshotDetailsDao.findDetails(snapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of(volumeSnapshotDetail));
        when(vmSnapshotDetailsDao.findDetail(snapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(nvramDetail);
        when(snapshotDataStoreDao.findOneBySnapshotAndDatastoreRole(snapshotId, DataStoreRole.Primary)).thenReturn(snapshotDataStoreVO);
        when(snapshotDataStoreVO.getSnapshotId()).thenReturn(snapshotId);
        when(snapshotDataStoreVO.getDataStoreId()).thenReturn(dataStoreId);
        when(strategy.snapshotDataFactory.getSnapshot(snapshotId, dataStoreId, DataStoreRole.Primary)).thenReturn(snapshotInfo);
        when(snapshotInfo.getTO()).thenReturn(snapshotObjectTO);
        when(vmSnapshotDao.findCurrentSnapshotByVmId(vmId)).thenReturn(currentVmSnapshot);
        when(agentMgr.easySend(eq(hostId), any())).thenAnswer(invocation ->
                new RevertDiskOnlyVmSnapshotAnswer((RevertDiskOnlyVmSnapshotCommand) invocation.getArgument(1), Collections.emptyList()));

        ArgumentCaptor<RevertDiskOnlyVmSnapshotCommand> commandCaptor = ArgumentCaptor.forClass(RevertDiskOnlyVmSnapshotCommand.class);

        strategy.revertVMSnapshot(vmSnapshot);

        verify(agentMgr).easySend(eq(hostId), commandCaptor.capture());
        verify(userVm).setLastHostId(hostId);
        verify(strategy.userVmDao).update(vmId, userVm);
        assertEquals("vm-uuid", commandCaptor.getValue().getVmUuid());
        assertEquals(true, commandCaptor.getValue().isUefiEnabled());
        assertEquals("nvram/42.fd", commandCaptor.getValue().getNvramSnapshotPath());
    }

    @Test
    public void testPickHostForUefiNvramAwareDiskOnlySnapshotUsesCapableCandidateForRevertWhenDefaultHostLacksSupport() {
        long vmId = 10L;
        long defaultHostId = 40L;
        long capableHostId = 41L;
        long poolId = 50L;
        long clusterId = 60L;
        long podId = 70L;
        long dataCenterId = 80L;

        UserVmVO userVm = mock(UserVmVO.class);
        VolumeVO rootVolume = mock(VolumeVO.class);
        StoragePoolVO storagePool = mock(StoragePoolVO.class);
        HostVO defaultHost = mock(HostVO.class);
        HostVO capableHost = mock(HostVO.class);

        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(defaultHostId);
        when(rootVolume.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(rootVolume.getPoolId()).thenReturn(poolId);
        when(strategy.volumeDao.findByInstance(vmId)).thenReturn(List.of(rootVolume));
        when(storagePoolDao.findById(poolId)).thenReturn(storagePool);
        when(storagePool.getClusterId()).thenReturn(clusterId);
        when(storagePool.getPodId()).thenReturn(podId);
        when(storagePool.getDataCenterId()).thenReturn(dataCenterId);
        when(defaultHost.getId()).thenReturn(defaultHostId);
        when(capableHost.getId()).thenReturn(capableHostId);
        when(hostDao.listAllUpAndEnabledNonHAHosts(Host.Type.Routing, clusterId, podId, dataCenterId, null))
                .thenReturn(List.of(defaultHost, capableHost));
        when(hostDetailsDao.findDetail(defaultHostId, Host.HOST_UEFI_ENABLE)).thenReturn(null);
        when(hostDetailsDao.findDetail(defaultHostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);
        when(hostDetailsDao.findDetail(capableHostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(capableHostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(capableHostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(capableHostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));

        Long hostId = strategy.pickHostForUefiNvramAwareDiskOnlySnapshot(userVm, "revert");

        assertEquals(Long.valueOf(capableHostId), hostId);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testPickHostForUefiNvramAwareDiskOnlySnapshotFailsCreateWhenSelectedHostIsNotLastHost() {
        long vmId = 10L;
        long lastHostId = 39L;
        long selectedHostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);

        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(userVm.getLastHostId()).thenReturn(lastHostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(selectedHostId);
        when(hostDetailsDao.findDetail(selectedHostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(selectedHostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(selectedHostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(selectedHostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));

        strategy.pickHostForUefiNvramAwareDiskOnlySnapshot(userVm, "create");
    }

    @Test
    public void testDeleteNvramSnapshotIfNeededPassesPrimaryDataStoreToAgentCommand() {
        long hostId = 40L;

        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VMSnapshotDetailsVO nvramDetail = new VMSnapshotDetailsVO(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);
        PrimaryDataStoreTO primaryDataStore = mock(PrimaryDataStoreTO.class);

        when(vmSnapshot.getId()).thenReturn(20L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshotDetailsDao.findDetail(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(nvramDetail);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));
        when(agentMgr.easySend(eq(hostId), any())).thenReturn(new Answer(null, true, null));

        strategy.deleteNvramSnapshotIfNeeded(vmSnapshot, hostId, primaryDataStore);

        verify(agentMgr).easySend(eq(hostId), argThat(command -> {
            if (!(command instanceof DeleteDiskOnlyVmSnapshotCommand)) {
                return false;
            }

            DeleteDiskOnlyVmSnapshotCommand deleteCommand = (DeleteDiskOnlyVmSnapshotCommand) command;
            return deleteCommand.getSnapshots().isEmpty()
                    && "nvram/42.fd".equals(deleteCommand.getNvramSnapshotPath())
                    && deleteCommand.getPrimaryDataStore() == primaryDataStore;
        }));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testValidateHostSupportsNvramSidecarCleanupFailsWhenHostLacksNvramAwareCleanupCapability() {
        long hostId = 40L;

        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VMSnapshotDetailsVO nvramDetail = new VMSnapshotDetailsVO(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);

        when(vmSnapshot.getId()).thenReturn(20L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshotDetailsDao.findDetail(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(nvramDetail);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);

        try {
            strategy.validateHostSupportsNvramSidecarCleanup(vmSnapshot, hostId, "delete");
        } finally {
            verify(agentMgr, never()).easySend(eq(hostId), any());
        }
    }

    @Test
    public void testGetRootVolumePrimaryDataStoreForCleanupReturnsNullWhenRootVolumeIsMissing() {
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VolumeObjectTO dataVolume = mock(VolumeObjectTO.class);

        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(dataVolume.getVolumeType()).thenReturn(Volume.Type.DATADISK);

        PrimaryDataStoreTO primaryDataStore = strategy.getRootVolumePrimaryDataStoreForCleanup(vmSnapshot, List.of(dataVolume));

        assertNull(primaryDataStore);
    }

    @Test
    public void testGetPrimaryDataStoreForNvramCleanupPrefersRootSnapshotPrimaryDataStore() {
        long vmSnapshotId = 20L;
        long rootSnapshotId = 30L;
        long dataStoreId = 40L;

        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VolumeObjectTO rootVolume = mock(VolumeObjectTO.class);
        PrimaryDataStoreTO liveRootVolumePrimaryDataStore = mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO rootSnapshotPrimaryDataStore = mock(PrimaryDataStoreTO.class);
        SnapshotDataStoreVO rootSnapshotDataStore = mock(SnapshotDataStoreVO.class);
        SnapshotInfo rootSnapshotInfo = mock(SnapshotInfo.class);
        SnapshotObjectTO rootSnapshotObjectTo = mock(SnapshotObjectTO.class);
        VolumeObjectTO rootSnapshotVolume = mock(VolumeObjectTO.class);

        when(vmSnapshot.getId()).thenReturn(vmSnapshotId);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(vmSnapshotId)).thenReturn(List.of(rootSnapshotDataStore));
        when(rootSnapshotDataStore.getSnapshotId()).thenReturn(rootSnapshotId);
        when(rootSnapshotDataStore.getDataStoreId()).thenReturn(dataStoreId);
        when(strategy.snapshotDataFactory.getSnapshot(rootSnapshotId, dataStoreId, DataStoreRole.Primary)).thenReturn(rootSnapshotInfo);
        when(rootSnapshotInfo.getTO()).thenReturn(rootSnapshotObjectTo);
        when(rootSnapshotObjectTo.getVolume()).thenReturn(rootSnapshotVolume);
        when(rootSnapshotVolume.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(rootSnapshotObjectTo.getDataStore()).thenReturn(rootSnapshotPrimaryDataStore);
        when(rootVolume.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(rootVolume.getDataStore()).thenReturn(liveRootVolumePrimaryDataStore);

        PrimaryDataStoreTO primaryDataStore = strategy.getPrimaryDataStoreForNvramCleanup(vmSnapshot, List.of(rootVolume));

        assertSame(rootSnapshotPrimaryDataStore, primaryDataStore);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testTakeVmSnapshotInternalFailsWhenHostLacksNvramAwareSnapshotCapabilityForUefiVm() throws Exception {
        long vmId = 10L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(hostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);

        strategy.takeVmSnapshotInternal(vmSnapshot, Collections.emptyMap());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testTakeVMSnapshotMarksSnapshotFailedWhenHostCapabilityValidationFails() throws Exception {
        long vmId = 10L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(hostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);

        try {
            strategy.takeVMSnapshot(vmSnapshot);
        } finally {
            InOrder inOrder = inOrder(vmSnapshotHelper);
            inOrder.verify(vmSnapshotHelper).vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.CreateRequested);
            inOrder.verify(vmSnapshotHelper).vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.OperationFailed);
            verify(agentMgr, never()).easySend(eq(hostId), any());
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDeleteVMSnapshotFailsWhenHostLacksNvramAwareCleanupCapabilityForSidecarSnapshot() {
        long vmId = 10L;
        long vmSnapshotId = 20L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VMSnapshotDetailsVO volumeSnapshotDetail = new VMSnapshotDetailsVO(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT, "30", true);
        VMSnapshotDetailsVO nvramDetail = new VMSnapshotDetailsVO(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(vmSnapshot.getId()).thenReturn(vmSnapshotId);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(vmSnapshotDetailsDao.findDetails(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of(volumeSnapshotDetail));
        when(vmSnapshotDetailsDao.findDetail(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(nvramDetail);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);

        strategy.deleteVMSnapshot(vmSnapshot);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testTakeVmSnapshotInternalFailsWhenHostLacksUefiCapabilityForUefiVm() throws Exception {
        long vmId = 10L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE)).thenReturn(null);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));

        strategy.takeVmSnapshotInternal(vmSnapshot, Collections.emptyMap());
    }

    @Test
    public void testTakeVmSnapshotInternalPersistsStrategyMarkerBeforeHostValidation() throws Exception {
        long vmId = 10L;
        long vmSnapshotId = 20L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getId()).thenReturn(vmSnapshotId);
        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE)).thenReturn(null);

        try {
            strategy.takeVmSnapshotInternal(vmSnapshot, Collections.emptyMap());
        } catch (CloudRuntimeException expected) {
            // creation is expected to fail; the marker must already be persisted
        }

        InOrder inOrder = inOrder(vmSnapshotHelper, vmSnapshotDetailsDao);
        inOrder.verify(vmSnapshotHelper).vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.CreateRequested);
        inOrder.verify(vmSnapshotDetailsDao).addDetail(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY, Boolean.TRUE.toString(), false);
        verifyNoInteractions(agentMgr);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testRevertVMSnapshotFailsWhenHostLacksNvramAwareSnapshotCapabilityForUefiVm() {
        long vmId = 10L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        mockCandidateHostScope(vmId, hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE))
                .thenReturn(new DetailVO(hostId, Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(null);

        strategy.revertVMSnapshot(vmSnapshot);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testRevertVMSnapshotFailsWhenHostLacksUefiCapabilityForUefiVm() {
        long vmId = 10L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(userVm.getId()).thenReturn(vmId);
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        mockCandidateHostScope(vmId, hostId);
        when(strategy.vmInstanceDetailsDao.findDetail(vmId, ApiConstants.BootType.UEFI.toString()))
                .thenReturn(new VMInstanceDetailVO(vmId, ApiConstants.BootType.UEFI.toString(), "SECURE", true));
        when(hostDetailsDao.findDetail(hostId, Host.HOST_UEFI_ENABLE)).thenReturn(null);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));

        strategy.revertVMSnapshot(vmSnapshot);
    }

    @Test
    public void testNotifyGuestRecoveryIssueIfNeededSendsAlert() {
        CreateDiskOnlyVmSnapshotAnswer answer = mock(CreateDiskOnlyVmSnapshotAnswer.class);
        UserVm userVm = mock(UserVm.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);

        when(answer.getDetails()).thenReturn("VM could not be thawed");
        when(userVm.getUuid()).thenReturn("vm-uuid");
        when(userVm.getDataCenterId()).thenReturn(1L);
        when(userVm.getPodIdToDeployIn()).thenReturn(2L);
        when(vmSnapshot.getUuid()).thenReturn("snapshot-uuid");

        strategy.notifyGuestRecoveryIssueIfNeeded(answer, userVm, vmSnapshot);

        verify(strategy.alertManager).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_VM_SNAPSHOT), eq(1L), eq(2L), anyString(), anyString());
    }

    @Test
    public void testCanHandleReturnsHighestForSnapshotWithVolumeSnapshotDetails() {
        VMSnapshotVO vmSnapshot = mockVmSnapshotForCanHandle(VMSnapshot.State.Error);
        when(vmSnapshotDetailsDao.findDetails(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT))
                .thenReturn(List.of(new VMSnapshotDetailsVO(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT, "30", true)));

        assertEquals(StrategyPriority.HIGHEST, strategy.canHandle(vmSnapshot));

        verify(strategy, never()).canHandle(anyLong(), any(), anyBoolean());
    }

    @Test
    public void testCanHandleReturnsHighestForErrorSnapshotWithStrategyMarker() {
        VMSnapshotVO vmSnapshot = mockVmSnapshotForCanHandle(VMSnapshot.State.Error);
        when(vmSnapshotDetailsDao.findDetails(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of());
        when(vmSnapshotDetailsDao.findDetail(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY))
                .thenReturn(new VMSnapshotDetailsVO(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY, Boolean.TRUE.toString(), false));

        assertEquals(StrategyPriority.HIGHEST, strategy.canHandle(vmSnapshot));

        verify(strategy, never()).canHandle(anyLong(), any(), anyBoolean());
    }

    @Test
    public void testCanHandleReturnsCantHandleForReadySnapshotWithoutVolumeSnapshotDetails() {
        VMSnapshotVO vmSnapshot = mockVmSnapshotForCanHandle(VMSnapshot.State.Ready);
        when(vmSnapshotDetailsDao.findDetails(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of());

        assertEquals(StrategyPriority.CANT_HANDLE, strategy.canHandle(vmSnapshot));

        verify(strategy, never()).canHandle(anyLong(), any(), anyBoolean());
    }

    @Test
    public void testCanHandleReturnsCantHandleForErrorSnapshotWithoutVolumeSnapshotDetailsOrStrategyMarker() {
        VMSnapshotVO vmSnapshot = mockVmSnapshotForCanHandle(VMSnapshot.State.Error);
        when(vmSnapshotDetailsDao.findDetails(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of());
        when(vmSnapshotDetailsDao.findDetail(20L, KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY)).thenReturn(null);

        assertEquals(StrategyPriority.CANT_HANDLE, strategy.canHandle(vmSnapshot));

        verify(strategy, never()).canHandle(anyLong(), any(), anyBoolean());
    }

    @Test
    public void testDeleteVMSnapshotRemovesOnlyMetadataWhenSnapshotHasNoPrimaryStorageArtifacts() throws Exception {
        long vmId = 10L;
        long vmSnapshotId = 20L;

        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(vmSnapshot.getId()).thenReturn(vmSnapshotId);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshotDetailsDao.findDetails(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of());
        when(vmSnapshotDetailsDao.findDetail(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(null);

        assertTrue(strategy.deleteVMSnapshot(vmSnapshot));

        InOrder inOrder = inOrder(vmSnapshotHelper, vmSnapshotDetailsDao, vmSnapshot, vmSnapshotDao);
        inOrder.verify(vmSnapshotHelper).vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.ExpungeRequested);
        inOrder.verify(vmSnapshotHelper).vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.OperationSucceeded);
        inOrder.verify(vmSnapshotDetailsDao).removeDetails(vmSnapshotId);
        inOrder.verify(vmSnapshot).setRemoved(any(Date.class));
        inOrder.verify(vmSnapshotDao).update(vmSnapshotId, vmSnapshot);

        verifyNoInteractions(agentMgr);
        verify(vmSnapshotHelper, never()).pickRunningHost(anyLong());
        verify(vmSnapshotHelper, never()).getVolumeTOList(anyLong());
        verify(strategy, never()).publishUsageEvent(anyString(), any(VMSnapshot.class), any(UserVm.class), any(VolumeObjectTO.class));
        verify(strategy, never()).publishUsageEvent(anyString(), any(VMSnapshot.class), any(UserVm.class), anyLong(), anyLong());
    }

    @Test
    public void testDeleteVMSnapshotCleansUpNvramSidecarOnHostWhenSnapshotHasNoVolumeSnapshotDetails() throws Exception {
        long vmId = 10L;
        long vmSnapshotId = 20L;
        long hostId = 40L;

        UserVmVO userVm = mock(UserVmVO.class);
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        VolumeObjectTO rootVolume = mock(VolumeObjectTO.class);
        PrimaryDataStoreTO primaryDataStore = mock(PrimaryDataStoreTO.class);
        VMSnapshotDetailsVO nvramDetail = new VMSnapshotDetailsVO(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, "nvram/42.fd", false);

        when(vmSnapshot.getVmId()).thenReturn(vmId);
        when(vmSnapshot.getId()).thenReturn(vmSnapshotId);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshot.getState()).thenReturn(VMSnapshot.State.Error);
        when(vmSnapshot.getCurrent()).thenReturn(false);
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(strategy.userVmDao.findById(vmId)).thenReturn(userVm);
        when(vmSnapshotHelper.pickRunningHost(vmId)).thenReturn(hostId);
        when(rootVolume.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(rootVolume.getDataStore()).thenReturn(primaryDataStore);
        when(vmSnapshotHelper.getVolumeTOList(vmId)).thenReturn(List.of(rootVolume));
        when(vmSnapshotDetailsDao.findDetails(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT)).thenReturn(List.of());
        when(vmSnapshotDetailsDao.findDetail(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY)).thenReturn(null);
        when(vmSnapshotDetailsDao.findDetail(vmSnapshotId, KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM)).thenReturn(nvramDetail);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM))
                .thenReturn(new DetailVO(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString()));
        when(agentMgr.easySend(eq(hostId), any())).thenReturn(new Answer(null, true, null));

        assertTrue(strategy.deleteVMSnapshot(vmSnapshot));

        verify(strategy, never()).deleteVMSnapshotMetadataOnly(any(VMSnapshotVO.class));
        verify(agentMgr).easySend(eq(hostId), argThat(command -> command instanceof DeleteDiskOnlyVmSnapshotCommand
                && ((DeleteDiskOnlyVmSnapshotCommand) command).getSnapshots().isEmpty()
                && "nvram/42.fd".equals(((DeleteDiskOnlyVmSnapshotCommand) command).getNvramSnapshotPath())
                && ((DeleteDiskOnlyVmSnapshotCommand) command).getPrimaryDataStore() == null));
        verify(agentMgr).easySend(eq(hostId), argThat(command -> command instanceof DeleteDiskOnlyVmSnapshotCommand
                && "nvram/42.fd".equals(((DeleteDiskOnlyVmSnapshotCommand) command).getNvramSnapshotPath())
                && ((DeleteDiskOnlyVmSnapshotCommand) command).getPrimaryDataStore() == primaryDataStore));
        verify(vmSnapshotDetailsDao).removeDetails(vmSnapshotId);
        verify(vmSnapshotDao).update(vmSnapshotId, vmSnapshot);
    }

    private VMSnapshotVO mockVmSnapshotForCanHandle(VMSnapshot.State state) {
        VMSnapshotVO vmSnapshot = mock(VMSnapshotVO.class);
        when(vmSnapshot.getId()).thenReturn(20L);
        when(vmSnapshot.getVmId()).thenReturn(10L);
        when(vmSnapshot.getUuid()).thenReturn("vm-snapshot");
        when(vmSnapshot.getState()).thenReturn(state);
        when(vmSnapshot.getType()).thenReturn(VMSnapshot.Type.Disk);
        return vmSnapshot;
    }

    private void mockCandidateHostScope(long vmId, long hostId) {
        long poolId = 50L;
        long clusterId = 60L;
        long podId = 70L;
        long dataCenterId = 80L;

        VolumeVO rootVolume = mock(VolumeVO.class);
        StoragePoolVO storagePool = mock(StoragePoolVO.class);
        HostVO host = mock(HostVO.class);

        when(rootVolume.getVolumeType()).thenReturn(Volume.Type.ROOT);
        when(rootVolume.getPoolId()).thenReturn(poolId);
        when(strategy.volumeDao.findByInstance(vmId)).thenReturn(List.of(rootVolume));
        when(storagePoolDao.findById(poolId)).thenReturn(storagePool);
        when(storagePool.getClusterId()).thenReturn(clusterId);
        when(storagePool.getPodId()).thenReturn(podId);
        when(storagePool.getDataCenterId()).thenReturn(dataCenterId);
        when(host.getId()).thenReturn(hostId);
        when(hostDao.listAllUpAndEnabledNonHAHosts(Host.Type.Routing, clusterId, podId, dataCenterId, null)).thenReturn(List.of(host));
    }

    @Test
    public void pickHostForVmStoppedUsesLockHolderAndMovesOtherLocks() {
        UserVm userVm = Mockito.mock(UserVm.class);
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);
        when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM_NG);
        when(storagePoolDao.findById(5L)).thenReturn(pool);
        VolumeVO volume1 = Mockito.mock(VolumeVO.class);
        VolumeInfo info1 = Mockito.mock(VolumeInfo.class);
        when(volume1.getId()).thenReturn(1L);
        when(volume1.getPoolId()).thenReturn(5L);
        when(volumeDataFactory.getVolume(1L)).thenReturn(info1);
        when(volumeService.queryVolumeLockHost(info1)).thenReturn(7L);
        VolumeVO volume2 = Mockito.mock(VolumeVO.class);
        VolumeInfo info2 = Mockito.mock(VolumeInfo.class);
        when(volume2.getId()).thenReturn(2L);
        when(volume2.getPoolId()).thenReturn(5L);
        when(volumeDataFactory.getVolume(2L)).thenReturn(info2);
        when(volumeService.queryVolumeLockHost(info2)).thenReturn(8L);
        when(strategy.volumeDao.findByInstance(3L)).thenReturn(List.of(volume1, volume2));
        when(volumeService.transferVolumeLock(info2, 8L, 7L)).thenReturn(true);
        when(hostDao.findById(7L)).thenReturn(mock(HostVO.class));

        assertEquals(Long.valueOf(7L), strategy.pickHostForVm(userVm, 3L));

        Mockito.verify(volumeService).transferVolumeLock(info2, 8L, 7L);
        Mockito.verify(vmSnapshotHelper, Mockito.never()).pickRunningHost(3L);
    }

    @Test
    public void pickHostForVmRunningDoesNotQueryLocks() {
        UserVm userVm = Mockito.mock(UserVm.class);
        when(userVm.getState()).thenReturn(VirtualMachine.State.Running);
        when(vmSnapshotHelper.pickRunningHost(3L)).thenReturn(9L);

        assertEquals(Long.valueOf(9L), strategy.pickHostForVm(userVm, 3L));

        Mockito.verifyNoInteractions(volumeService);
    }

    @Test
    public void pickHostForVmStoppedMovesLocksOffHostInMaintenance() {
        UserVm userVm = Mockito.mock(UserVm.class);
        when(userVm.getState()).thenReturn(VirtualMachine.State.Stopped);
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);
        when(pool.getPoolType()).thenReturn(Storage.StoragePoolType.CLVM_NG);
        when(storagePoolDao.findById(5L)).thenReturn(pool);
        VolumeVO volume1 = Mockito.mock(VolumeVO.class);
        VolumeInfo info1 = Mockito.mock(VolumeInfo.class);
        when(volume1.getId()).thenReturn(1L);
        when(volume1.getPoolId()).thenReturn(5L);
        when(volumeDataFactory.getVolume(1L)).thenReturn(info1);
        when(volumeService.queryVolumeLockHost(info1)).thenReturn(7L);
        VolumeVO volume2 = Mockito.mock(VolumeVO.class);
        VolumeInfo info2 = Mockito.mock(VolumeInfo.class);
        when(volume2.getId()).thenReturn(2L);
        when(volume2.getPoolId()).thenReturn(5L);
        when(volumeDataFactory.getVolume(2L)).thenReturn(info2);
        when(volumeService.queryVolumeLockHost(info2)).thenReturn(8L);
        when(strategy.volumeDao.findByInstance(3L)).thenReturn(List.of(volume1, volume2));
        HostVO holder = mock(HostVO.class);
        when(holder.isInMaintenanceStates()).thenReturn(true);
        when(hostDao.findById(7L)).thenReturn(holder);
        when(vmSnapshotHelper.pickRunningHost(3L)).thenReturn(9L);
        when(volumeService.transferVolumeLock(info1, 7L, 9L)).thenReturn(true);
        when(volumeService.transferVolumeLock(info2, 8L, 9L)).thenReturn(true);

        assertEquals(Long.valueOf(9L), strategy.pickHostForVm(userVm, 3L));

        Mockito.verify(volumeService).transferVolumeLock(info1, 7L, 9L);
        Mockito.verify(volumeService).transferVolumeLock(info2, 8L, 9L);
    }
}
