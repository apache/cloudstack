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

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.inject.Inject;

import com.cloud.storage.clvm.ClvmPoolManager;
import com.cloud.utils.StringUtils;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.backup.BackupManagerImpl;
import org.apache.cloudstack.backup.BackupOfferingVO;
import org.apache.cloudstack.backup.InternalBackupService;
import org.apache.cloudstack.backup.InternalBackupStoragePoolVO;
import org.apache.cloudstack.backup.dao.BackupOfferingDao;
import org.apache.cloudstack.backup.dao.InternalBackupStoragePoolDao;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProvider;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.StrategyPriority;
import org.apache.cloudstack.engine.subsystem.api.storage.VMSnapshotOptions;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeService;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.snapshot.SnapshotObject;
import org.apache.cloudstack.storage.to.BackupDeltaTO;
import org.apache.cloudstack.storage.to.DeltaMergeTreeTO;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.commons.collections.CollectionUtils;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.VMSnapshotTO;
import com.cloud.agent.api.storage.CreateDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.CreateDiskOnlyVmSnapshotCommand;
import com.cloud.agent.api.storage.DeleteDiskOnlyVmSnapshotCommand;
import com.cloud.agent.api.storage.MergeDiskOnlyVmSnapshotCommand;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.RevertDiskOnlyVmSnapshotCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.alert.AlertManager;
import com.cloud.configuration.Resource;
import com.cloud.event.EventTypes;
import com.cloud.event.UsageEventUtils;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.Snapshot;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.Storage;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.user.ResourceLimitService;
import com.cloud.uservm.UserVm;
import com.cloud.utils.DateUtil;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.snapshot.VMSnapshot;
import com.cloud.vm.snapshot.VMSnapshotManager;
import com.cloud.vm.snapshot.VMSnapshotDetailsVO;
import com.cloud.vm.snapshot.VMSnapshotVO;

public class KvmFileBasedStorageVmSnapshotStrategy extends StorageVMSnapshotStrategy {

    private static final List<Storage.StoragePoolType> supportedStoragePoolTypes = List.of(Storage.StoragePoolType.Filesystem, Storage.StoragePoolType.NetworkFilesystem, Storage.StoragePoolType.SharedMountPoint, Storage.StoragePoolType.CLVM_NG);
    protected static final String KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM = "kvmFileBasedStorageSnapshotNvram";
    private static final String KVM_FILE_BASED_STORAGE_SNAPSHOT_MEMORY = "kvmFileBasedStorageSnapshotMemory";
    protected static final String KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY = "kvmFileBasedStorageSnapshotStrategy";
    private static final int DEFAULT_MERGE_TIMEOUT = 10800;

    @Inject
    protected SnapshotDataStoreDao snapshotDataStoreDao;

    @Inject
    protected ResourceLimitService resourceLimitManager;

    @Inject
    protected BackupOfferingDao backupOfferingDao;

    @Inject
    protected InternalBackupService internalBackupService;

    @Inject
    private InternalBackupStoragePoolDao internalBackupStoragePoolDao;

    @Inject
    private SnapshotDao snapshotDao;


    @Inject
    protected VMInstanceDetailsDao vmInstanceDetailsDao;

    @Inject
    protected HostDetailsDao hostDetailsDao;

    @Inject
    protected AlertManager alertManager;

    @Inject
    protected VolumeService volumeService;

    @Override
    public VMSnapshot takeVMSnapshot(VMSnapshot vmSnapshot) {
        Map<VolumeInfo, SnapshotObject> volumeInfoToSnapshotObjectMap = new HashMap<>();
        try {
            return takeVmSnapshotInternal(vmSnapshot, volumeInfoToSnapshotObjectMap);
        } catch (CloudRuntimeException | NullPointerException | NoTransitionException ex) {
            for (VolumeInfo volumeInfo : volumeInfoToSnapshotObjectMap.keySet()) {
                volumeInfo.stateTransit(Volume.Event.OperationFailed);
                SnapshotObject snapshot = volumeInfoToSnapshotObjectMap.get(volumeInfo);
                try {
                    snapshot.processEvent(Snapshot.Event.OperationFailed);
                } catch (NoTransitionException e) {
                    logger.error("Failed to change snapshot [{}] state due to [{}].", snapshot.getUuid(), e.getMessage(), e);
                }
                snapshot.processEvent(ObjectInDataStoreStateMachine.Event.OperationFailed);
            }
            try {
                vmSnapshotHelper.vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.OperationFailed);
            } catch (NoTransitionException e) {
                throw new CloudRuntimeException(e);
            }
            throw new CloudRuntimeException(ex);
        }
    }

    @Override
    public boolean deleteVMSnapshot(VMSnapshot vmSnapshot) {
        logger.info("Starting VM snapshot delete process for snapshot [{}].", vmSnapshot.getUuid());
        VMSnapshotVO vmSnapshotBeingDeleted = (VMSnapshotVO) vmSnapshot;
        if (!hasRelevantVmSnapshotDetails(vmSnapshotBeingDeleted)) {
            return deleteVMSnapshotMetadataOnly(vmSnapshotBeingDeleted);
        }

        UserVmVO userVm = userVmDao.findById(vmSnapshot.getVmId());
        Long hostId = pickHostForNvramSidecarCleanup(vmSnapshotBeingDeleted, userVm, "delete");
        validateHostSupportsNvramSidecarCleanup(vmSnapshotBeingDeleted, hostId, "delete");
        long virtualSize = 0;
        boolean isCurrent = vmSnapshotBeingDeleted.getCurrent();

        transitStateWithoutThrow(vmSnapshotBeingDeleted, VMSnapshot.Event.ExpungeRequested);

        List<VolumeObjectTO> volumeTOs = vmSnapshotHelper.getVolumeTOList(vmSnapshotBeingDeleted.getVmId());
        List<VMSnapshotVO> snapshotChildren = vmSnapshotDao.listByParentAndStateIn(vmSnapshotBeingDeleted.getId(), VMSnapshot.State.Ready, VMSnapshot.State.Hidden);
        PrimaryDataStoreTO nvramPrimaryDataStore = getPrimaryDataStoreForNvramCleanup(vmSnapshotBeingDeleted, volumeTOs);

        long realSize = getVMSnapshotRealSize(vmSnapshotBeingDeleted);
        int numberOfChildren = snapshotChildren.size();

        List<SnapshotVO> volumeSnapshotVos = new ArrayList<>();
        if (isCurrent && numberOfChildren == 0) {
            volumeSnapshotVos = mergeCurrentDeltaOnSnapshot(vmSnapshotBeingDeleted, userVm, hostId, volumeTOs);
        } else if (numberOfChildren == 0) {
            logger.debug("Deleting VM snapshot [{}] as no snapshots/volumes depend on it.", vmSnapshot.getUuid());
            volumeSnapshotVos = deleteSnapshot(vmSnapshotBeingDeleted, hostId);
            mergeOldSiblingWithOldParentIfOldParentIsDead(vmSnapshotDao.findByIdIncludingRemoved(vmSnapshotBeingDeleted.getParent()), userVm, hostId, volumeTOs);
        } else if (!isCurrent && numberOfChildren == 1) {
            VMSnapshotVO childSnapshot = snapshotChildren.get(0);
            volumeSnapshotVos = mergeSnapshots(vmSnapshotBeingDeleted, childSnapshot, userVm, hostId);
        }

        Date removedDate = DateUtil.now();
        for (SnapshotVO snapshotVO : volumeSnapshotVos) {
            snapshotVO.setState(Snapshot.State.Destroyed);
            snapshotVO.setRemoved(removedDate);
            snapshotDao.update(snapshotVO.getId(), snapshotVO);
        }

        for (VolumeObjectTO volumeTo : volumeTOs) {
            publishUsageEvent(EventTypes.EVENT_VM_SNAPSHOT_DELETE, vmSnapshotBeingDeleted, userVm, volumeTo);
            virtualSize += volumeTo.getSize();
        }

        publishUsageEvent(EventTypes.EVENT_VM_SNAPSHOT_OFF_PRIMARY, vmSnapshotBeingDeleted, userVm, realSize, virtualSize);

        if (numberOfChildren > 1 || (isCurrent && numberOfChildren == 1)) {
            transitStateWithoutThrow(vmSnapshotBeingDeleted, VMSnapshot.Event.Hide);
            return true;
        }

        deleteNvramSnapshotIfNeeded(vmSnapshotBeingDeleted, hostId, nvramPrimaryDataStore);

        transitStateWithoutThrow(vmSnapshotBeingDeleted, VMSnapshot.Event.OperationSucceeded);

        vmSnapshotDetailsDao.removeDetails(vmSnapshotBeingDeleted.getId());

        vmSnapshotBeingDeleted.setRemoved(DateUtil.now());
        vmSnapshotDao.update(vmSnapshotBeingDeleted.getId(), vmSnapshotBeingDeleted);

        return true;
    }

    @Override
    public boolean revertVMSnapshot(VMSnapshot vmSnapshot) {
        UserVmVO userVm = userVmDao.findById(vmSnapshot.getVmId());
        boolean memorySnapshot = VMSnapshot.Type.DiskAndMemory.equals(vmSnapshot.getType());
        if (!(memorySnapshot ? VirtualMachine.State.Running : VirtualMachine.State.Stopped).equals(userVm.getState())) {
            throw new CloudRuntimeException(memorySnapshot ? "VM must be running to revert a VM snapshot with memory." : "VM must be stopped to revert disk-only VM snapshot.");
        }

        VMSnapshotVO vmSnapshotBeingReverted = (VMSnapshotVO) vmSnapshot;
        Long hostId = pickHostForUefiNvramAwareDiskOnlySnapshot(userVm, "revert");
        validateHostSupportsUefiNvramAwareDiskOnlySnapshots(hostId, userVm, "revert");

        transitStateWithoutThrow(vmSnapshotBeingReverted, VMSnapshot.Event.RevertRequested);

        internalBackupService.prepareVmForSnapshotRevert(vmSnapshot);

        List<SnapshotDataStoreVO> volumeSnapshots = vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(vmSnapshotBeingReverted.getId());
        List<SnapshotObjectTO> volumeSnapshotTos = volumeSnapshots.stream()
                .map(snapshot -> (SnapshotObjectTO) snapshotDataFactory.getSnapshot(snapshot.getSnapshotId(), snapshot.getDataStoreId(), DataStoreRole.Primary).getTO())
                .collect(Collectors.toList());

        RevertDiskOnlyVmSnapshotCommand revertDiskOnlyVMSnapshotCommand =
                new RevertDiskOnlyVmSnapshotCommand(volumeSnapshotTos, userVm.getName(), userVm.getUuid(), isUefiVm(userVm),
                        getNvramSnapshotPath(vmSnapshotBeingReverted), getMemorySnapshotPath(vmSnapshotBeingReverted));
        Answer answer = agentMgr.easySend(hostId, revertDiskOnlyVMSnapshotCommand);

        if (answer == null || !answer.getResult()) {
            transitStateWithoutThrow(vmSnapshotBeingReverted, VMSnapshot.Event.OperationFailed);
            logger.error(answer != null ? answer.getDetails() : String.format("Communication failure with host [%s].", hostId));
            throw new CloudRuntimeException(String.format("Error reverting VM snapshot [%s].", vmSnapshot.getUuid()));
        }

        RevertDiskOnlyVmSnapshotAnswer revertDiskOnlyVMSnapshotAnswer = (RevertDiskOnlyVmSnapshotAnswer) answer;

        for (VolumeObjectTO volumeObjectTo : revertDiskOnlyVMSnapshotAnswer.getVolumeObjectTos()) {
            VolumeVO volumeVO = volumeDao.findById(volumeObjectTo.getVolumeId());
            volumeVO.setPath(volumeObjectTo.getPath());
            updateSizeIfNeeded(volumeSnapshots, volumeVO, volumeObjectTo);

            volumeDao.update(volumeVO.getId(), volumeVO);
            publishUsageEvent(EventTypes.EVENT_VM_SNAPSHOT_REVERT, vmSnapshotBeingReverted, userVm, volumeObjectTo);
        }

        if (isUefiVm(userVm) && !Objects.equals(userVm.getLastHostId(), hostId)) {
            logger.debug("Updating last host of UEFI VM [{}] to [{}] after disk-only snapshot revert because the NVRAM state was restored on that host.",
                    userVm.getUuid(), hostId);
            userVm.setLastHostId(hostId);
            userVmDao.update(userVm.getId(), userVm);
        }

        transitStateWithoutThrow(vmSnapshotBeingReverted, VMSnapshot.Event.OperationSucceeded);

        VMSnapshotVO currentVmSnapshot = vmSnapshotDao.findCurrentSnapshotByVmId(userVm.getId());
        currentVmSnapshot.setCurrent(false);
        vmSnapshotBeingReverted.setCurrent(true);

        vmSnapshotDao.update(currentVmSnapshot.getId(), currentVmSnapshot);
        vmSnapshotDao.update(vmSnapshotBeingReverted.getId(), vmSnapshotBeingReverted);

        mergeOldSiblingWithOldParentIfOldParentIsDead(currentVmSnapshot, userVm, hostId, vmSnapshotHelper.getVolumeTOList(userVm.getId()));
        return true;
    }

    /**
     * Updates the volume size if it changed due to the snapshot reversion.
     * */
    private void updateSizeIfNeeded(List<SnapshotDataStoreVO> volumeSnapshots, VolumeVO volumeVO, VolumeObjectTO volumeObjectTO) {
        SnapshotDataStoreVO snapshotRef = volumeSnapshots.stream().filter(snapshotDataStoreVO -> snapshotDataStoreVO.getVolumeId() == volumeVO.getId()).
                findFirst().
                orElseThrow(() -> new CloudRuntimeException(String.format("Unable to map any snapshot to volume [%s].", volumeVO)));

        if (volumeVO.getSize() == snapshotRef.getSize()) {
            logger.debug("No need to update the volume size and launch a resize event as the snapshot [{}] and volume [{}] size are equal.", snapshotRef.getSnapshotId(), volumeVO.getUuid());
            return;
        }

        long delta = volumeVO.getSize() - snapshotRef.getSize();
        if (delta < 0) {
            resourceLimitManager.incrementResourceCount(volumeVO.getAccountId(), Resource.ResourceType.primary_storage, -delta);
        } else {
            resourceLimitManager.decrementResourceCount(volumeVO.getAccountId(), Resource.ResourceType.primary_storage, delta);
        }
        volumeVO.setSize(snapshotRef.getSize());
        volumeObjectTO.setSize(snapshotRef.getSize());
        volumeDao.update(volumeVO.getId(), volumeVO);
        UsageEventUtils.publishUsageEvent(EventTypes.EVENT_VOLUME_RESIZE, volumeVO.getAccountId(), volumeVO.getDataCenterId(), volumeVO.getId(), volumeVO.getName(),
                volumeVO.getDiskOfferingId(), volumeVO.getTemplateId(), volumeVO.getSize(), Volume.class.getName(), volumeVO.getUuid());
    }

    private void mergeOldSiblingWithOldParentIfOldParentIsDead(VMSnapshotVO oldParent, UserVmVO userVm, Long hostId, List<VolumeObjectTO> volumeTOs) {
        if (oldParent == null || oldParent.getRemoved() != null || !VMSnapshot.State.Hidden.equals(oldParent.getState())) {
            return;
        }

        validateHostSupportsNvramSidecarCleanup(oldParent, hostId, "clean up");
        PrimaryDataStoreTO nvramPrimaryDataStore = getPrimaryDataStoreForNvramCleanup(oldParent, volumeTOs);
        List<SnapshotVO> snapshotVos;

        if (oldParent.getCurrent()) {
            snapshotVos = mergeCurrentDeltaOnSnapshot(oldParent, userVm, hostId, volumeTOs);
        } else {
            List<VMSnapshotVO> oldSiblings = vmSnapshotDao.listByParentAndStateIn(oldParent.getId(), VMSnapshot.State.Ready, VMSnapshot.State.Hidden);

            if (oldSiblings.size() > 1) {
                logger.debug("The old snapshot [{}] is dead and still has more than one live child snapshot. We will keep it on storage still.", oldParent.getUuid());
                return;
            }

            if (oldSiblings.isEmpty()) {
                logger.warn("The old snapshot [{}] is dead, but it only had one child. This is an inconsistency and should be analysed/reported.", oldParent.getUuid());
                return;
            }

            VMSnapshotVO oldSibling = oldSiblings.get(0);
            logger.debug("Merging VM snapshot [{}] with [{}] as the former was hidden and only the latter depends on it.", oldParent.getUuid(), oldSibling.getUuid());

            snapshotVos = mergeSnapshots(oldParent, oldSibling, userVm, hostId);
        }

        for (SnapshotVO snapshotVO : snapshotVos) {
            snapshotVO.setState(Snapshot.State.Destroyed);
            snapshotDao.update(snapshotVO.getId(), snapshotVO);
        }

        deleteNvramSnapshotIfNeeded(oldParent, hostId, nvramPrimaryDataStore);

        vmSnapshotDetailsDao.removeDetails(oldParent.getId());

        oldParent.setRemoved(DateUtil.now());
        vmSnapshotDao.update(oldParent.getId(), oldParent);

        transitStateWithoutThrow(oldParent, VMSnapshot.Event.ExpungeRequested);
        transitStateWithoutThrow(oldParent, VMSnapshot.Event.OperationSucceeded);
    }

    protected boolean deleteVMSnapshotMetadataOnly(VMSnapshotVO vmSnapshot) {
        logger.info("VM snapshot [{}] has no volume snapshots or NVRAM sidecar on primary storage; removing only its metadata.", vmSnapshot.getUuid());

        transitStateWithoutThrow(vmSnapshot, VMSnapshot.Event.ExpungeRequested);
        transitStateWithoutThrow(vmSnapshot, VMSnapshot.Event.OperationSucceeded);

        vmSnapshotDetailsDao.removeDetails(vmSnapshot.getId());

        vmSnapshot.setRemoved(DateUtil.now());
        vmSnapshotDao.update(vmSnapshot.getId(), vmSnapshot);

        return true;
    }

    protected boolean hasKVMFileBasedStorageSnapshotDetailInVmSnapshotDetails(VMSnapshot vmSnapshot) {
        return CollectionUtils.isNotEmpty(vmSnapshotDetailsDao.findDetails(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT));
    }

    protected boolean hasRelevantVmSnapshotDetails(VMSnapshotVO vmSnapshot) {
        return hasKVMFileBasedStorageSnapshotDetailInVmSnapshotDetails(vmSnapshot) || StringUtils.isNotBlank(getNvramSnapshotPath(vmSnapshot));
    }

    protected boolean isCreatedByThisStrategy(VMSnapshot vmSnapshot) {
        return vmSnapshotDetailsDao.findDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY) != null;
    }

    @Override
    public StrategyPriority canHandle(VMSnapshot vmSnapshot) {
        if (!VMSnapshot.State.Allocated.equals(vmSnapshot.getState())) {
            if (hasKVMFileBasedStorageSnapshotDetailInVmSnapshotDetails(vmSnapshot) || isCreatedByThisStrategy(vmSnapshot)) {
                return StrategyPriority.HIGHEST;
            }
            logger.debug("KVM file based storage VM snapshot strategy cannot handle [{}] as it is not a KVM file based storage VM snapshot.",
                    vmSnapshot.getUuid());
            return StrategyPriority.CANT_HANDLE;
        }

        long vmId = vmSnapshot.getVmId();
        boolean memorySnapshot = VMSnapshot.Type.DiskAndMemory.equals(vmSnapshot.getType());
        return canHandle(vmId, null, memorySnapshot);
    }

    @Override
    public StrategyPriority canHandle(Long vmId, Long rootPoolId, boolean snapshotMemory) {
        VirtualMachine vm = userVmDao.findById(vmId);

        String cantHandleLog = String.format("KVM file based storage VM snapshot strategy cannot handle VM snapshot for [%s]", vm);
        if (snapshotMemory && !isExternalMemorySnapshotSupported(vm)) {
            logger.debug("{} as a snapshot with memory was requested and it is only supported for running VMs with all volumes on CLVM_NG storage, when enabled for the zone.",
                    cantHandleLog);
            return StrategyPriority.CANT_HANDLE;
        }

        if (!Hypervisor.HypervisorType.KVM.equals(vm.getHypervisorType())) {
            logger.debug("{} as the hypervisor is not KVM.", cantHandleLog);
            return StrategyPriority.CANT_HANDLE;
        }

        if (hasInternalMemorySnapshot(vmId)) {
            logger.debug("{} as there is already a VM snapshot with disk and memory which is not file based.", cantHandleLog);
            return StrategyPriority.CANT_HANDLE;
        }

        List<VolumeVO> volumes = volumeDao.findByInstance(vmId);
        for (VolumeVO volume : volumes) {
            StoragePoolVO storagePoolVO = storagePool.findById(volume.getPoolId());
            if (storagePoolVO.isManaged() && DataStoreProvider.ONTAP_PLUGIN_NAME.equals(storagePoolVO.getStorageProviderName())) {
                logger.debug("{} as the VM has a volume on ONTAP managed storage pool [{}]. " +
                        "ONTAP managed storage has its own dedicated VM snapshot strategy.", cantHandleLog, storagePoolVO.getName());
                return StrategyPriority.CANT_HANDLE;
            }
            if (!supportedStoragePoolTypes.contains(storagePoolVO.getPoolType())) {
                logger.debug("{} as the VM has a volume that is in a storage with unsupported type [{}].", cantHandleLog, storagePoolVO.getPoolType());
                return StrategyPriority.CANT_HANDLE;
            }
            List<SnapshotVO> snapshots = snapshotDao.listByVolumeIdAndTypeNotInAndStateNotRemoved(volume.getId(), Snapshot.Type.GROUP);
            if (CollectionUtils.isNotEmpty(snapshots)) {
                logger.debug("{} as VM has a volume with snapshots {}. Volume snapshots and KvmFileBasedStorageVmSnapshotStrategy are not compatible, as restoring volume snapshots will erase VM " +
                        "snapshots and cause data loss.", cantHandleLog, snapshots);
                return StrategyPriority.CANT_HANDLE;
            }
        }

        BackupOfferingVO backupOffering = backupOfferingDao.findById(vm.getBackupOfferingId());
        if (backupOffering != null && !backupOffering.getProvider().equals(BackupManagerImpl.KBOSS_BACKUP_PROVIDER)) {
            logger.debug("{} as the VM has a backup offering for a provider that is not supported. This strategy only supports the KBOSS backup provider.", cantHandleLog);
            return StrategyPriority.CANT_HANDLE;
        }

        return StrategyPriority.HIGHEST;
    }

    /** Memory snapshots are external only for running VMs whose volumes are all on CLVM_NG, and when enabled for the zone. */
    protected boolean isExternalMemorySnapshotSupported(VirtualMachine vm) {
        if (!VirtualMachine.State.Running.equals(vm.getState()) || !VMSnapshotManager.VMSnapshotClvmNgMemoryEnabled.valueIn(vm.getDataCenterId())) {
            return false;
        }
        List<VolumeVO> volumes = volumeDao.findByInstance(vm.getId());
        return CollectionUtils.isNotEmpty(volumes)
                && volumes.stream().allMatch(volume -> Storage.StoragePoolType.CLVM_NG.equals(storagePool.findById(volume.getPoolId()).getPoolType()));
    }

    /**
     * Snapshots with memory taken by another strategy keep the memory inside the qcow2 files, and cannot be mixed with this one.
     * Only snapshots that already exist count, as the snapshot being created has no details yet.
     */
    protected boolean hasInternalMemorySnapshot(long vmId) {
        return vmSnapshotDao.findByVmAndByType(vmId, VMSnapshot.Type.DiskAndMemory).stream()
                .filter(vmSnapshot -> VMSnapshot.State.Ready.equals(vmSnapshot.getState()) || VMSnapshot.State.Hidden.equals(vmSnapshot.getState()))
                .anyMatch(vmSnapshot -> CollectionUtils.isEmpty(vmSnapshotDetailsDao.findDetails(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT)));
    }

    private List<SnapshotVO> deleteSnapshot(VMSnapshotVO vmSnapshotVO, Long hostId) {
        validateHostSupportsNvramSidecarCleanup(vmSnapshotVO, hostId, "delete");
        List<SnapshotDataStoreVO> volumeSnapshots = vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot((vmSnapshotVO.getId()));
        List<DataTO> volumeSnapshotTOList = volumeSnapshots.stream()
                .map(snapshotDataStoreVO -> snapshotDataFactory.getSnapshot(snapshotDataStoreVO.getSnapshotId(), snapshotDataStoreVO.getDataStoreId(), DataStoreRole.Primary).getTO())
                .collect(Collectors.toList());

        DeleteDiskOnlyVmSnapshotCommand deleteSnapshotCommand = new DeleteDiskOnlyVmSnapshotCommand(volumeSnapshotTOList, getNvramSnapshotPath(vmSnapshotVO), null, getMemorySnapshotPath(vmSnapshotVO));
        Answer answer = agentMgr.easySend(hostId, deleteSnapshotCommand);
        if (answer == null || !answer.getResult()) {
            logger.error("Failed to delete VM snapshot [{}] due to {}.", vmSnapshotVO.getUuid(), answer != null ? answer.getDetails() : "Communication failure");
            throw new CloudRuntimeException(String.format("Failed to delete VM snapshot [%s].", vmSnapshotVO.getUuid()));
        }

        logger.debug("Updating metadata of VM snapshot [{}].", vmSnapshotVO.getUuid());
        List<SnapshotVO> snapshotVOList = new ArrayList<>();
        for (SnapshotDataStoreVO snapshotDataStoreVO : volumeSnapshots) {
            snapshotDataStoreDao.remove(snapshotDataStoreVO.getId());
            snapshotVOList.add(snapshotDao.findById(snapshotDataStoreVO.getSnapshotId()));
        }
        return snapshotVOList;
    }

    protected void deleteNvramSnapshotIfNeeded(VMSnapshotVO vmSnapshotVO, Long hostId, PrimaryDataStoreTO primaryDataStore) {
        String nvramSnapshotPath = getNvramSnapshotPath(vmSnapshotVO);
        String memorySnapshotPath = getMemorySnapshotPath(vmSnapshotVO);
        if ((StringUtils.isBlank(nvramSnapshotPath) && StringUtils.isBlank(memorySnapshotPath)) || primaryDataStore == null) {
            return;
        }

        DeleteDiskOnlyVmSnapshotCommand deleteSnapshotCommand = new DeleteDiskOnlyVmSnapshotCommand(List.of(), nvramSnapshotPath, primaryDataStore, memorySnapshotPath);
        Answer answer = agentMgr.easySend(hostId, deleteSnapshotCommand);
        if (answer == null || !answer.getResult()) {
            logger.warn("Failed to delete the NVRAM and memory sidecars of VM snapshot [{}] due to {}.", vmSnapshotVO.getUuid(),
                    answer != null ? answer.getDetails() : "communication failure");
        }
    }

    private List<SnapshotVO> mergeSnapshots(VMSnapshotVO vmSnapshotVO, VMSnapshotVO childSnapshot, UserVmVO userVm, Long hostId) {
        logger.debug("Merging VM snapshot [{}] with its child [{}].", vmSnapshotVO.getUuid(), childSnapshot.getUuid());

        List<VMSnapshotVO> snapshotGrandChildren = vmSnapshotDao.listByParentAndStateIn(childSnapshot.getId(), VMSnapshot.State.Ready, VMSnapshot.State.Hidden);

        if (VirtualMachine.State.Running.equals(userVm.getState()) && !snapshotGrandChildren.isEmpty()) {
            logger.debug("Removing VM snapshots that are part of the VM's [{}] current backing chain from the list of snapshots to be rebased.", userVm.getUuid());
            removeCurrentBackingChainSnapshotFromVmSnapshotList(snapshotGrandChildren, userVm);
        }

        List<DeltaMergeTreeTO> deltaMergeTreeTOs = generateDeltaMergeTrees(vmSnapshotVO, childSnapshot, snapshotGrandChildren,
                !userVm.getState().equals(VirtualMachine.State.Running));

        MergeDiskOnlyVmSnapshotCommand mergeDiskOnlyVMSnapshotCommand = new MergeDiskOnlyVmSnapshotCommand(deltaMergeTreeTOs, userVm.getState().equals(VirtualMachine.State.Running), userVm.getName());
        mergeDiskOnlyVMSnapshotCommand.setWait(DEFAULT_MERGE_TIMEOUT);
        Answer answer = agentMgr.easySend(hostId, mergeDiskOnlyVMSnapshotCommand);
        if (answer == null || !answer.getResult()) {
            throw new CloudRuntimeException(String.format("Failed to merge VM snapshot [%s] due to %s. Consider trying again later to make sure the VM metadata is synchronized.",
                    vmSnapshotVO.getUuid(), answer != null ? answer.getDetails() : "Communication failure"));
        }

        logger.debug("Updating metadata of VM snapshot [{}] and its child [{}].", vmSnapshotVO.getUuid(), childSnapshot.getUuid());
        List<SnapshotVO> snapshotVOList = new ArrayList<>();
        for (DeltaMergeTreeTO deltaMergeTreeTO : deltaMergeTreeTOs) {
            DataTO childTO =  deltaMergeTreeTO.getChild();
            SnapshotObjectTO parentTO = (SnapshotObjectTO) deltaMergeTreeTO.getParent();

            if (childTO instanceof BackupDeltaTO) {
                InternalBackupStoragePoolVO backupDelta = internalBackupStoragePoolDao.findOneByVolumeId(parentTO.getVolume().getVolumeId());
                backupDelta.setBackupDeltaParentPath(parentTO.getPath());
                logger.debug("The child was also a KBOSS backup delta, will update the backup delta metadata. Updating backupDeltaParentPath of backupDelta [{}] to [{}].", backupDelta.getId(), parentTO.getPath());
                internalBackupStoragePoolDao.update(backupDelta.getId(), backupDelta);
            } else {
                SnapshotDataStoreVO childSnapshotDataStoreVO = snapshotDataStoreDao.findBySnapshotIdInAnyState(childTO.getId(), DataStoreRole.Primary);
                childSnapshotDataStoreVO.setInstallPath(parentTO.getPath());
                logger.debug("Updating the child path [{}] to [{}].", childSnapshotDataStoreVO.getId(), parentTO.getPath());
                snapshotDataStoreDao.update(childSnapshotDataStoreVO.getId(), childSnapshotDataStoreVO);
            }

            snapshotDataStoreDao.expungeBySnapshotIdAndStoreRole(parentTO.getId(), DataStoreRole.Primary);
            snapshotVOList.add(snapshotDao.findById(parentTO.getId()));
        }

        childSnapshot.setParent(vmSnapshotVO.getParent());
        vmSnapshotDao.update(childSnapshot.getId(), childSnapshot);

        return snapshotVOList;
    }

    private List<SnapshotVO> mergeCurrentDeltaOnSnapshot(VMSnapshotVO vmSnapshotVo, UserVmVO userVmVO, Long hostId, List<VolumeObjectTO> volumeObjectTOS) {
        logger.debug("Merging VM snapshot [{}] with the current volume delta.", vmSnapshotVo.getUuid());
        List<DeltaMergeTreeTO> deltaMergeTreeTOs = new ArrayList<>();
        List<SnapshotDataStoreVO> volumeSnapshots = vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(vmSnapshotVo.getId());

        for (VolumeObjectTO volumeObjectTO : volumeObjectTOS) {
            SnapshotDataStoreVO volumeParentSnapshot = volumeSnapshots.stream().filter(snapshot -> Objects.equals(snapshot.getVolumeId(), volumeObjectTO.getId()))
                    .findFirst()
                    .orElseThrow(() -> new CloudRuntimeException(String.format("Failed to find volume snapshot for volume [%s].", volumeObjectTO.getUuid())));
            DataTO parentSnapshot = snapshotDataFactory.getSnapshot(volumeParentSnapshot.getSnapshotId(), volumeParentSnapshot.getDataStoreId(), DataStoreRole.Primary).getTO();

            InternalBackupStoragePoolVO backupDelta = internalBackupStoragePoolDao.findOneByVolumeId(volumeObjectTO.getVolumeId());

            if (backupDelta != null && backupDelta.getBackupDeltaPath().equals(volumeObjectTO.getPath())) {
                logger.debug("The current volume delta is also a KBOSS backup delta. Will merge the snapshot delta of volume [{}] with the parent backup delta at [{}].",
                        volumeObjectTO.getUuid(), backupDelta.getBackupDeltaParentPath());
                BackupDeltaTO childTo =  new BackupDeltaTO(volumeObjectTO.getDataStore(), Hypervisor.HypervisorType.KVM, backupDelta.getBackupDeltaParentPath());
                ArrayList<DataTO> grandChildren = new ArrayList<>();
                if (userVmVO.getState().equals(VirtualMachine.State.Stopped)) {
                    grandChildren.add(new BackupDeltaTO(volumeObjectTO.getDataStore(), Hypervisor.HypervisorType.KVM, backupDelta.getBackupDeltaPath()));
                }
                deltaMergeTreeTOs.add(new DeltaMergeTreeTO(volumeObjectTO, parentSnapshot, childTo, grandChildren));
            } else {
                deltaMergeTreeTOs.add(new DeltaMergeTreeTO(volumeObjectTO, parentSnapshot, volumeObjectTO, new ArrayList<>()));
            }
        }

        MergeDiskOnlyVmSnapshotCommand mergeDiskOnlyVMSnapshotCommand = new MergeDiskOnlyVmSnapshotCommand(deltaMergeTreeTOs, userVmVO.getState().equals(VirtualMachine.State.Running), userVmVO.getName());
        mergeDiskOnlyVMSnapshotCommand.setWait(DEFAULT_MERGE_TIMEOUT);

        Answer answer = agentMgr.easySend(hostId, mergeDiskOnlyVMSnapshotCommand);
        if (answer == null || !answer.getResult()) {
            throw new CloudRuntimeException(String.format("Failed to delete VM snapshot [%s] due to %s.", vmSnapshotVo.getUuid(), answer != null ? answer.getDetails() : "Communication failure"));
        }

        logger.debug("Updating metadata of VM snapshot [{}].", vmSnapshotVo.getUuid());
        List<SnapshotVO> snapshotVOList = new ArrayList<>();
        for (DeltaMergeTreeTO deltaMergeTreeTO : deltaMergeTreeTOs) {
            DataTO dataTO = deltaMergeTreeTO.getChild();
            SnapshotObjectTO parentTO = (SnapshotObjectTO) deltaMergeTreeTO.getParent();
            VolumeVO volumeVO = volumeDao.findById(parentTO.getVolume().getId());

            if (dataTO instanceof BackupDeltaTO) {
                logger.debug("The child of deltaMergeTree [{}] is a backupDeltaTO, thus, we will update the backup delta metadata.", deltaMergeTreeTO);
                InternalBackupStoragePoolVO backupDelta = internalBackupStoragePoolDao.findOneByVolumeId(parentTO.getVolume().getVolumeId());
                backupDelta.setBackupDeltaParentPath(parentTO.getPath());
                internalBackupStoragePoolDao.update(backupDelta.getId(), backupDelta);
            } else {
                volumeVO.setPath(parentTO.getPath());
                volumeDao.update(volumeVO.getId(), volumeVO);
            }

            snapshotDataStoreDao.expungeReferenceBySnapshotIdAndDataStoreRole(parentTO.getId(), volumeVO.getPoolId(), DataStoreRole.Primary);
            snapshotVOList.add(snapshotDao.findById(parentTO.getId()));
        }

        vmSnapshotVo.setCurrent(false);
        if (vmSnapshotVo.getParent() != null) {
            VMSnapshotVO parentSnapshot = vmSnapshotDao.findById(vmSnapshotVo.getParent());
            parentSnapshot.setCurrent(true);
            vmSnapshotDao.update(parentSnapshot.getId(), parentSnapshot);
        }

        return snapshotVOList;
    }

    /**
     * Takes a disk-only VM snapshot, exceptions thrown will be caught deeper in the stack and treated there.
     * @param vmSnapshot the definition of the VM Snapshot that will be created.
     * @param volumeInfoToSnapshotObjectMap Empty map of VolumeInfo to SnapshotObject, will be populated within the method, used for treating the exceptions thrown.
     * @return the VM Snapshot created.
     * */
    protected VMSnapshot takeVmSnapshotInternal(VMSnapshot vmSnapshot, Map<VolumeInfo, SnapshotObject> volumeInfoToSnapshotObjectMap) throws NoTransitionException {
        UserVm userVm = userVmDao.findById(vmSnapshot.getVmId());

        logger.info("Starting disk-only VM snapshot process for VM [{}].", userVm.getUuid());

        transitStateWithoutThrow(vmSnapshot, VMSnapshot.Event.CreateRequested);
        vmSnapshotDetailsDao.addDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_STRATEGY, Boolean.TRUE.toString(), false);

        Long hostId = pickHostForUefiNvramAwareDiskOnlySnapshot(userVm, "create");
        validateHostSupportsUefiNvramAwareDiskOnlySnapshots(hostId, userVm, "create");
        VMSnapshotVO vmSnapshotVO = (VMSnapshotVO) vmSnapshot;
        List<VolumeObjectTO> volumeTOs = vmSnapshotHelper.getVolumeTOList(userVm.getId());

        VMSnapshotTO parentSnapshotTo = null;
        VMSnapshotVO parentSnapshotVo = vmSnapshotDao.findCurrentSnapshotByVmId(userVm.getId());
        if (parentSnapshotVo != null) {
            parentSnapshotTo = vmSnapshotHelper.getSnapshotWithParents(parentSnapshotVo);
            vmSnapshotVO.setParent(parentSnapshotTo.getId());
        }

        VMSnapshotOptions options = ((VMSnapshotVO) vmSnapshot).getOptions();
        boolean quiesceVm = false;
        if (options != null) {
            quiesceVm = options.needQuiesceVM();
        }

        List<Pair<VolumeObjectTO, String>> volumeTosAndNewPaths = volumeTOs.stream().map(volume -> new Pair<>(volume, UUID.randomUUID().toString())).collect(Collectors.toList());
        long virtualSize = createVolumeSnapshotMetadataAndCalculateVirtualSize(vmSnapshot, volumeInfoToSnapshotObjectMap, volumeTosAndNewPaths);

        VMSnapshotTO target = new VMSnapshotTO(vmSnapshot.getId(), vmSnapshot.getName(), vmSnapshot.getType(), null, vmSnapshot.getDescription(), false, parentSnapshotTo, quiesceVm);

        CreateDiskOnlyVmSnapshotCommand ccmd =
                new CreateDiskOnlyVmSnapshotCommand(userVm.getInstanceName(), userVm.getUuid(), target, volumeTosAndNewPaths, null, userVm.getState(), isUefiVm(userVm),
                        VMSnapshot.Type.DiskAndMemory.equals(vmSnapshot.getType()));

        logger.info("Sending disk-only VM snapshot creation of VM Snapshot [{}] command for host [{}].", vmSnapshot.getUuid(), hostId);
        Answer answer = agentMgr.easySend(hostId, ccmd);

        if (answer != null && answer.getResult()) {
            CreateDiskOnlyVmSnapshotAnswer createDiskOnlyVMSnapshotAnswer = (CreateDiskOnlyVmSnapshotAnswer) answer;
            VMSnapshot createdVmSnapshot = processCreateVmSnapshotAnswer(vmSnapshot, volumeInfoToSnapshotObjectMap, createDiskOnlyVMSnapshotAnswer, userVm, vmSnapshotVO,
                    virtualSize, parentSnapshotVo);
            notifyGuestRecoveryIssueIfNeeded(createDiskOnlyVMSnapshotAnswer, userVm, vmSnapshotVO);
            return createdVmSnapshot;
        }

        String details = answer != null ? answer.getDetails() : String.format("No answer received from host [%s]. The host may be unreachable.", hostId);
        logger.error("Disk-only VM snapshot for VM [{}] failed due to: {}.", userVm.getUuid(), details);
        throw new CloudRuntimeException(String.format("Disk-only VM snapshot for VM [%s] failed due to: %s.", userVm.getUuid(), details));
    }

    /**
     * Updates the needed metadata of the given VM Snapshot and its associated volume snapshots.
     * */
    private VMSnapshot processCreateVmSnapshotAnswer(VMSnapshot vmSnapshot, Map<VolumeInfo, SnapshotObject> volumeInfoToSnapshotObjectMap, CreateDiskOnlyVmSnapshotAnswer answer, UserVm userVm, VMSnapshotVO vmSnapshotVO, long virtualSize, VMSnapshotVO parentSnapshotVo) throws NoTransitionException {
        logger.debug("Processing CreateDiskOnlyVMSnapshotCommand answer for disk-only VM snapshot [{}].", vmSnapshot.getUuid());
        Map<String, Long> volumeUuidToSnapshotSize = answer.getMapVolumeToSnapshotSize();
        long vmSnapshotSize = 0;

        for (VolumeInfo volumeInfo : volumeInfoToSnapshotObjectMap.keySet()) {
            VolumeVO volumeVO = (VolumeVO) volumeInfo.getVolume();
            Long snapSize = volumeUuidToSnapshotSize.get(volumeVO.getUuid());

            SnapshotObject snapshot = volumeInfoToSnapshotObjectMap.get(volumeInfo);
            snapshot.markBackedUp();

            logger.debug("Updating metadata for volume [{}] and its corresponding snapshot [{}].", volumeVO, snapshot.getSnapshotVO());

            SnapshotDataStoreVO snapshotDataStoreVO = snapshotDataStoreDao.findBySnapshotId(snapshot.getId()).get(0);
            String newVolumePath = snapshotDataStoreVO.getInstallPath();
            snapshotDataStoreVO.setInstallPath(volumeVO.getPath());
            snapshotDataStoreVO.setPhysicalSize(snapSize);
            snapshotDataStoreVO.setState(ObjectInDataStoreStateMachine.State.Ready);
            snapshotDataStoreDao.update(snapshotDataStoreVO.getId(), snapshotDataStoreVO);

            vmSnapshotSize += snapSize;

            volumeVO.setPath(newVolumePath);
            volumeDao.update(volumeVO.getId(), volumeVO);
            volumeInfo.stateTransit(Volume.Event.OperationSucceeded);

            vmSnapshotDetailsDao.persist(new VMSnapshotDetailsVO(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT, String.valueOf(snapshot.getId()), true));

            publishUsageEvent(EventTypes.EVENT_VM_SNAPSHOT_CREATE, vmSnapshot, userVm, (VolumeObjectTO) volumeInfo.getTO());
        }

        if (StringUtils.isNotBlank(answer.getNvramSnapshotPath())) {
            vmSnapshotDetailsDao.addDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM, answer.getNvramSnapshotPath(), false);
        } else if (isUefiVm(userVm)) {
            logger.warn("Disk-only snapshot [{}] for UEFI VM [{}] was created without an NVRAM sidecar and cannot be safely reverted. "
                    + "Upgrade the KVM agent and take a new snapshot.",
                    vmSnapshot.getUuid(), userVm.getUuid());
        }

        if (StringUtils.isNotBlank(answer.getMemorySnapshotPath())) {
            vmSnapshotDetailsDao.addDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_MEMORY, answer.getMemorySnapshotPath(), false);
        }

        vmSnapshotVO.setCurrent(true);
        vmSnapshotDao.persist(vmSnapshotVO);

        if (parentSnapshotVo != null) {
            parentSnapshotVo.setCurrent(false);
            vmSnapshotDao.persist(parentSnapshotVo);
        }

        vmSnapshotHelper.vmSnapshotStateTransitTo(vmSnapshot, VMSnapshot.Event.OperationSucceeded);

        publishUsageEvent(EventTypes.EVENT_VM_SNAPSHOT_ON_PRIMARY, vmSnapshot, userVm, vmSnapshotSize, virtualSize);

        return vmSnapshot;
    }

    private long createVolumeSnapshotMetadataAndCalculateVirtualSize(VMSnapshot vmSnapshot, Map<VolumeInfo, SnapshotObject> volumeInfoToSnapshotObjectMap,
            List<Pair<VolumeObjectTO, String>> volumeToAndNewPaths) throws NoTransitionException {
        long virtualSize = 0;
        for (Pair<VolumeObjectTO, String> volumeToAndPath : volumeToAndNewPaths) {
            VolumeObjectTO volumeObjectTO = volumeToAndPath.first();
            VolumeInfo volumeInfo = volumeDataFactory.getVolume(volumeObjectTO.getId());
            volumeInfo.stateTransit(Volume.Event.SnapshotRequested);
            virtualSize += volumeInfo.getSize();

            String snapshotName = String.format("%s_%s", vmSnapshot.getId(), volumeObjectTO.getUuid());
            SnapshotVO snapshot = new SnapshotVO(volumeInfo.getDataCenterId(), volumeInfo.getAccountId(), volumeInfo.getDomainId(), volumeInfo.getId(),
                    volumeInfo.getDiskOfferingId(), snapshotName, (short) Snapshot.Type.GROUP.ordinal(), Snapshot.Type.GROUP.name(), volumeInfo.getSize(), volumeInfo.getMinIops(),
                    volumeInfo.getMaxIops(), Hypervisor.HypervisorType.KVM, null);

            logger.debug("Creating snapshot metadata [{}] as part of the disk-only snapshot process for VM [{}].", snapshot, volumeObjectTO.getVmName());

            snapshot = snapshotDao.persist(snapshot);

            SnapshotInfo snapshotInfo = snapshotDataFactory.getSnapshot(snapshot.getId(), volumeInfo.getDataStore());
            SnapshotObject snapshotOnPrimary = (SnapshotObject) snapshotInfo.getDataStore().create(snapshotInfo);

            snapshotOnPrimary.processEvent(Snapshot.Event.CreateRequested);
            snapshotOnPrimary.processEvent(ObjectInDataStoreStateMachine.Event.CreateOnlyRequested);
            SnapshotDataStoreVO snapshotDataStoreVO = snapshotDataStoreDao.findBySnapshotId(snapshot.getId()).get(0);
            snapshotDataStoreVO.setInstallPath(volumeToAndPath.second());
            snapshotDataStoreDao.update(snapshotDataStoreVO.getId(), snapshotDataStoreVO);

            volumeInfoToSnapshotObjectMap.put(volumeInfo, snapshotOnPrimary);
        }
        return virtualSize;
    }

    /**
     * Generates the delta merge trees, taking internal backups into account.
     * */
    private List<DeltaMergeTreeTO> generateDeltaMergeTrees(VMSnapshotVO parent, VMSnapshotVO child, List<VMSnapshotVO> grandChildren, boolean stoppedVm) throws NoSuchElementException {
        logger.debug("Generating list of Snapshot Merge Trees for the merge process of VM Snapshot [{}].", parent.getUuid());

        List<DeltaMergeTreeTO> snapshotMergeTrees = new ArrayList<>();
        List<SnapshotDataStoreVO> parentVolumeSnapshots = vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(parent.getId());
        List<SnapshotDataStoreVO> childVolumeSnapshots = vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(child.getId());
        List<SnapshotDataStoreVO> grandChildrenVolumeSnapshots = new ArrayList<>();

        for (VMSnapshotVO grandChild : grandChildren) {
            grandChildrenVolumeSnapshots.addAll(vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(grandChild.getId()));
        }

        for (SnapshotDataStoreVO parentSnapshotDataStoreVO : parentVolumeSnapshots) {
            SnapshotObjectTO parentTO = (SnapshotObjectTO) snapshotDataFactory.getSnapshot(parentSnapshotDataStoreVO.getSnapshotId(), parentSnapshotDataStoreVO.getDataStoreId(), DataStoreRole.Primary).getTO();
            VolumeObjectTO volumeObjectTO = parentTO.getVolume();

            SnapshotDataStoreVO childVO = childVolumeSnapshots.stream()
                    .filter(childSnapshot -> Objects.equals(parentSnapshotDataStoreVO.getVolumeId(), childSnapshot.getVolumeId()))
                    .findFirst().orElseThrow(() -> new CloudRuntimeException(String.format("Could not find child snapshot of parent [%s].", parentSnapshotDataStoreVO.getSnapshotId())));

            InternalBackupStoragePoolVO backupDelta = internalBackupStoragePoolDao.findOneByVolumeId(childVO.getVolumeId());
            List<DataTO> grandChildrenTOList = new ArrayList<>();
            DataTO childTO = getChildAndGrandChildren(child, stoppedVm, parentSnapshotDataStoreVO, backupDelta, childVO, volumeObjectTO, grandChildrenTOList,
                    grandChildrenVolumeSnapshots);

            snapshotMergeTrees.add(new DeltaMergeTreeTO(volumeObjectTO, parentTO, childTO, grandChildrenTOList));
        }

        logger.debug(String.format("Generated the following list of Snapshot Merge Trees for the VM snapshot [%s]: [%s].", parent.getUuid(), snapshotMergeTrees));
        return snapshotMergeTrees;
    }

    /**
     * Gets the correct children and grandchildren, taking KBOSS backups into account.
     * */
    private DataTO getChildAndGrandChildren(VMSnapshotVO child, boolean stoppedVm, SnapshotDataStoreVO parentSnapshotDataStoreVO, InternalBackupStoragePoolVO backupDelta,
            SnapshotDataStoreVO childVO, VolumeObjectTO volumeObjectTO, List<DataTO> grandChildrenTOList, List<SnapshotDataStoreVO> grandChildrenVolumeSnapshots) {

        DataTO childTO;
        if (backupDelta != null && backupDelta.getBackupDeltaPath().equals(childVO.getInstallPath())) {
            logger.debug("The child snapshot delta is also a backup delta. We will set the backup delta parent path [{}] as the child and the backup delta path [{}] " +
                    "as the grand-child.", backupDelta.getBackupDeltaParentPath(), backupDelta.getBackupDeltaPath());
            childTO = new BackupDeltaTO(volumeObjectTO.getDataStore(), Hypervisor.HypervisorType.KVM, backupDelta.getBackupDeltaParentPath());
            if (!child.getCurrent() && stoppedVm) {
                grandChildrenTOList.add(new BackupDeltaTO(volumeObjectTO.getDataStore(), Hypervisor.HypervisorType.KVM, backupDelta.getBackupDeltaPath()));
            }
        } else {
            childTO = snapshotDataFactory.getSnapshot(childVO.getSnapshotId(), childVO.getDataStoreId(), DataStoreRole.Primary).getTO();
            grandChildrenTOList.addAll(grandChildrenVolumeSnapshots.stream()
                    .filter(grandChildSnapshot -> Objects.equals(parentSnapshotDataStoreVO.getVolumeId(), grandChildSnapshot.getVolumeId()))
                    .map(snapshotDataStoreVO -> snapshotDataFactory.getSnapshot(snapshotDataStoreVO.getSnapshotId(), snapshotDataStoreVO.getDataStoreId(), DataStoreRole.Primary).getTO())
                    .collect(Collectors.toList()));
        }

        if (child.getCurrent() && stoppedVm) {
            grandChildrenTOList.add(volumeObjectTO);
        }

        return childTO;
    }

    /**
     * For a given {@code VMSnapshotVO}, returns the real size of the snapshot.
     * @param vmSnapshot the VMSnapshotVO that will have its size calculated
     * */
    private long getVMSnapshotRealSize(VMSnapshotVO vmSnapshot) {
        long realSize = 0;
        List<VMSnapshotDetailsVO> snapshotDetailList = vmSnapshotDetailsDao.findDetails(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT);
        for (VMSnapshotDetailsVO vmSnapshotDetailsVO : snapshotDetailList) {
            SnapshotDataStoreVO snapshot = snapshotDataStoreDao.findOneBySnapshotAndDatastoreRole(Long.parseLong(vmSnapshotDetailsVO.getValue()), DataStoreRole.Primary);
            if (snapshot == null) {
                throw new CloudRuntimeException(String.format("Could not find snapshot for VM snapshot [%s].", vmSnapshot.getUuid()));
            }
            realSize += snapshot.getPhysicalSize();
        }
        return realSize;
    }

    protected boolean isUefiVm(UserVm userVm) {
        return vmInstanceDetailsDao.findDetail(userVm.getId(), ApiConstants.BootType.UEFI.toString()) != null;
    }

    protected PrimaryDataStoreTO getRootVolumePrimaryDataStore(List<VolumeObjectTO> volumeTOs) {
        return (PrimaryDataStoreTO) volumeTOs.stream()
                .filter(volumeObjectTO -> Volume.Type.ROOT.equals(volumeObjectTO.getVolumeType()))
                .findFirst()
                .orElseThrow(() -> new CloudRuntimeException("Failed to locate the root volume while handling the VM snapshot."))
                .getDataStore();
    }

    protected PrimaryDataStoreTO getRootVolumePrimaryDataStoreForCleanup(VMSnapshotVO vmSnapshot, List<VolumeObjectTO> volumeTOs) {
        try {
            return getRootVolumePrimaryDataStore(volumeTOs);
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to locate the root volume while cleaning up the NVRAM sidecar for VM snapshot [{}].", vmSnapshot.getUuid(), e);
            return null;
        }
    }

    protected PrimaryDataStoreTO getPrimaryDataStoreForNvramCleanup(VMSnapshotVO vmSnapshot, List<VolumeObjectTO> volumeTOs) {
        PrimaryDataStoreTO rootSnapshotPrimaryDataStore = getRootSnapshotPrimaryDataStoreForCleanup(vmSnapshot);
        return rootSnapshotPrimaryDataStore != null ? rootSnapshotPrimaryDataStore : getRootVolumePrimaryDataStoreForCleanup(vmSnapshot, volumeTOs);
    }

    protected PrimaryDataStoreTO getRootSnapshotPrimaryDataStoreForCleanup(VMSnapshotVO vmSnapshot) {
        try {
            return (PrimaryDataStoreTO) vmSnapshotHelper.getVolumeSnapshotsAssociatedWithKvmDiskOnlyVmSnapshot(vmSnapshot.getId()).stream()
                    .map(snapshotDataStoreVO -> (SnapshotObjectTO) snapshotDataFactory.getSnapshot(snapshotDataStoreVO.getSnapshotId(),
                            snapshotDataStoreVO.getDataStoreId(), DataStoreRole.Primary).getTO())
                    .filter(snapshotObjectTO -> Volume.Type.ROOT.equals(snapshotObjectTO.getVolume().getVolumeType()))
                    .findFirst()
                    .orElseThrow(() -> new CloudRuntimeException("Failed to locate the root volume snapshot while handling the VM snapshot."))
                    .getDataStore();
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to locate the root volume snapshot while cleaning up the NVRAM sidecar for VM snapshot [{}].", vmSnapshot.getUuid(), e);
            return null;
        }
    }

    protected String getMemorySnapshotPath(VMSnapshotVO vmSnapshot) {
        VMSnapshotDetailsVO memoryDetail = vmSnapshotDetailsDao.findDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_MEMORY);
        return memoryDetail != null ? memoryDetail.getValue() : null;
    }

    protected String getNvramSnapshotPath(VMSnapshotVO vmSnapshot) {
        VMSnapshotDetailsVO nvramDetail = vmSnapshotDetailsDao.findDetail(vmSnapshot.getId(), KVM_FILE_BASED_STORAGE_SNAPSHOT_NVRAM);
        return nvramDetail != null ? nvramDetail.getValue() : null;
    }

    /** A stopped VM keeps its CLVM LVs active, so the operation has to run on the host that holds them. */
    protected Long pickHostForVm(UserVm userVm, long vmId) {
        Map<VolumeInfo, Long> lockHolders = VirtualMachine.State.Running.equals(userVm.getState()) ? Map.of() : findClvmLockHolders(vmId);
        if (lockHolders.isEmpty()) {
            return vmSnapshotHelper.pickRunningHost(vmId);
        }
        Long hostId = lockHolders.values().iterator().next();
        if (hostDao.findById(hostId).isInMaintenanceStates()) {
            hostId = vmSnapshotHelper.pickRunningHost(vmId);
        }
        transferLocksToHost(lockHolders, hostId);
        return hostId;
    }

    private Map<VolumeInfo, Long> findClvmLockHolders(long vmId) {
        Map<VolumeInfo, Long> lockHolders = new LinkedHashMap<>();
        for (VolumeVO volume : volumeDao.findByInstance(vmId)) {
            StoragePoolVO pool = storagePool.findById(volume.getPoolId());
            if (pool == null || !ClvmPoolManager.isClvmPoolType(pool.getPoolType())) {
                continue;
            }
            VolumeInfo volumeInfo = volumeDataFactory.getVolume(volume.getId());
            Long lockHostId = volumeService.queryVolumeLockHost(volumeInfo);
            if (lockHostId != null) {
                lockHolders.put(volumeInfo, lockHostId);
            }
        }
        return lockHolders;
    }

    private void transferLocksToHost(Map<VolumeInfo, Long> lockHolders, Long hostId) {
        lockHolders.forEach((volumeInfo, lockHostId) -> {
            if (!lockHostId.equals(hostId) && !volumeService.transferVolumeLock(volumeInfo, lockHostId, hostId)) {
                throw new CloudRuntimeException(String.format("Unable to move the CLVM lock of volume [%s] from host [%s] to host [%s].",
                        volumeInfo.getUuid(), lockHostId, hostId));
            }
        });
    }

    protected Long pickHostForUefiNvramAwareDiskOnlySnapshot(UserVm userVm, String operation) {
        Long selectedHostId = pickHostForVm(userVm, userVm.getId());
        if (!isUefiVm(userVm)) {
            return selectedHostId;
        }

        boolean isCreate = "create".equals(operation);
        if (isCreate) {
            validateUefiSnapshotCreateHostOwnsActiveNvram(userVm, selectedHostId);
        }

        return pickHostWithRequiredCapabilities(userVm, selectedHostId, operation, !isCreate,
                List.of(Host.HOST_UEFI_ENABLE, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM));
    }

    protected void validateUefiSnapshotCreateHostOwnsActiveNvram(UserVm userVm, Long selectedHostId) {
        if (VirtualMachine.State.Running.equals(userVm.getState())) {
            return;
        }

        Long lastHostId = userVm.getLastHostId();
        if (lastHostId == null || !Objects.equals(lastHostId, selectedHostId)) {
            throw new CloudRuntimeException(String.format("Cannot create a disk-only snapshot for stopped UEFI VM [%s] on host [%s] because the active NVRAM "
                    + "state is expected on last host [%s]. Make the last host available or start the VM on a UEFI-capable KVM host before retrying.",
                    userVm.getUuid(), selectedHostId, lastHostId));
        }
    }

    protected Long pickHostForNvramSidecarCleanup(VMSnapshotVO vmSnapshotVO, UserVm userVm, String operation) {
        Long selectedHostId = pickHostForVm(userVm, vmSnapshotVO.getVmId());
        List<String> requiredCapabilities = new ArrayList<>();
        if (StringUtils.isNotBlank(getNvramSnapshotPath(vmSnapshotVO))) {
            requiredCapabilities.add(Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM);
        }
        if (requiredCapabilities.isEmpty()) {
            return selectedHostId;
        }

        return pickHostWithRequiredCapabilities(userVm, selectedHostId, operation, true, requiredCapabilities);
    }

    protected Long pickHostWithRequiredCapabilities(UserVm userVm, Long selectedHostId, String operation, boolean canFallbackFromSelectedHost,
            List<String> requiredCapabilities) {
        if (hostSupportsCapabilities(selectedHostId, requiredCapabilities)) {
            return selectedHostId;
        }

        if (VirtualMachine.State.Running.equals(userVm.getState()) || !canFallbackFromSelectedHost) {
            return selectedHostId;
        }

        return listCandidateHostsForVmSnapshot(userVm).stream()
                .filter(host -> hostSupportsCapabilities(host.getId(), requiredCapabilities))
                .findFirst()
                .map(HostVO::getId)
                .orElseThrow(() -> new CloudRuntimeException(String.format("Cannot %s disk-only snapshot state for VM [%s] because no Up and Enabled host in the "
                        + "VM storage scope advertises [%s].", operation, userVm.getUuid(), String.join(", ", requiredCapabilities))));
    }

    protected List<HostVO> listCandidateHostsForVmSnapshot(UserVm userVm) {
        List<VolumeVO> volumes = volumeDao.findByInstance(userVm.getId());
        if (CollectionUtils.isEmpty(volumes)) {
            throw new CloudRuntimeException(String.format("Cannot find a host for VM snapshot operation because VM [%s] has no volumes.", userVm.getUuid()));
        }

        VolumeVO volume = volumes.stream()
                .filter(volumeVO -> Volume.Type.ROOT.equals(volumeVO.getVolumeType()))
                .findFirst()
                .orElse(volumes.get(0));
        Long poolId = volume.getPoolId();
        if (poolId == null) {
            throw new CloudRuntimeException(String.format("Cannot find a host for VM snapshot operation because volume [%s] has no pool.", volume.getUuid()));
        }

        StoragePoolVO storagePoolVO = storagePool.findById(poolId);
        if (storagePoolVO == null) {
            throw new CloudRuntimeException(String.format("Cannot find a host for VM snapshot operation because storage pool [%s] was not found.", poolId));
        }

        List<HostVO> hosts = hostDao.listAllUpAndEnabledNonHAHosts(Host.Type.Routing, storagePoolVO.getClusterId(), storagePoolVO.getPodId(),
                storagePoolVO.getDataCenterId(), null);
        if (CollectionUtils.isEmpty(hosts)) {
            throw new CloudRuntimeException(String.format("Cannot find a host for VM snapshot operation because no Up and Enabled host was found in storage pool [%s] scope.",
                    storagePoolVO.getUuid()));
        }
        return hosts;
    }

    protected boolean hostSupportsCapabilities(Long hostId, List<String> requiredCapabilities) {
        if (hostId == null || CollectionUtils.isEmpty(requiredCapabilities)) {
            return false;
        }
        return requiredCapabilities.stream().allMatch(capability -> isHostCapabilityEnabled(hostId, capability));
    }

    protected void validateHostSupportsUefiNvramAwareDiskOnlySnapshots(Long hostId, UserVm userVm, String operation) {
        if (!isUefiVm(userVm)) {
            return;
        }

        if (!isHostCapabilityEnabled(hostId, Host.HOST_UEFI_ENABLE)) {
            throw new CloudRuntimeException(String.format("Cannot %s a disk-only snapshot for UEFI VM [%s] on host [%s] because the host does not advertise "
                    + "UEFI support. Ensure the host is configured with UEFI support and retry.", operation, userVm.getUuid(), hostId));
        }

        if (!isHostCapabilityEnabled(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)) {
            throw new CloudRuntimeException(String.format("Cannot %s a disk-only snapshot for UEFI VM [%s] on host [%s] because the KVM agent does not advertise "
                    + "NVRAM-aware disk-only snapshot support. Upgrade the host and retry.", operation, userVm.getUuid(), hostId));
        }
    }

    protected boolean isHostCapabilityEnabled(Long hostId, String capabilityName) {
        DetailVO hostCapability = hostDetailsDao.findDetail(hostId, capabilityName);
        return hostCapability != null && Boolean.parseBoolean(hostCapability.getValue());
    }

    protected void validateHostSupportsNvramSidecarCleanup(VMSnapshotVO vmSnapshotVO, Long hostId, String operation) {
        if (StringUtils.isBlank(getNvramSnapshotPath(vmSnapshotVO))) {
            return;
        }

        if (!isHostCapabilityEnabled(hostId, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)) {
            throw new CloudRuntimeException(String.format("Cannot %s VM snapshot [%s] on host [%s] because the KVM agent does not advertise "
                    + "NVRAM-aware disk-only snapshot support and the snapshot has an NVRAM sidecar that must be cleaned up. Upgrade the host and retry.",
                    operation, vmSnapshotVO.getUuid(), hostId));
        }
    }

    protected void notifyGuestRecoveryIssueIfNeeded(CreateDiskOnlyVmSnapshotAnswer answer, UserVm userVm, VMSnapshotVO vmSnapshot) {
        if (StringUtils.isBlank(answer.getDetails())) {
            return;
        }

        String subject = String.format("Disk-only VM snapshot [%s] completed with guest recovery warnings", vmSnapshot.getUuid());
        String message = String.format("Disk-only VM snapshot [%s] for UEFI VM [%s] completed, but post-snapshot guest recovery reported: %s",
                vmSnapshot.getUuid(), userVm.getUuid(), answer.getDetails());
        logger.error(message);
        try {
            alertManager.sendAlert(AlertManager.AlertType.ALERT_TYPE_VM_SNAPSHOT, userVm.getDataCenterId(), userVm.getPodIdToDeployIn(), subject, message);
        } catch (Exception e) {
            logger.warn("Failed to send post-snapshot guest recovery alert for VM snapshot [{}].", vmSnapshot.getUuid(), e);
        }
    }

    /**
     * Given a list of VM snapshots, will remove any that are part of the current direct backing chain (all the direct ancestors of the current vm snapshot).
     * This is done because, when using <a href="https://libvirt.org/html/libvirt-libvirt-domain.html#virDomainBlockCommit">virDomainBlockCommit</a>}, Libvirt will maintain
     * the current backing chain consistent; thus we only need to rebase the snapshots that are not on the current backing chain.
     * */
    private void removeCurrentBackingChainSnapshotFromVmSnapshotList(List<VMSnapshotVO> vmSnapshotList, UserVm userVm) {
        VMSnapshotVO currentSnapshotVO = vmSnapshotDao.findCurrentSnapshotByVmId(vmSnapshotList.get(0).getVmId());
        VMSnapshotTO currentSnapshotTO = vmSnapshotHelper.getSnapshotWithParents(currentSnapshotVO);

        List<VMSnapshotTO> currentBranch = new ArrayList<>();
        currentBranch.add(currentSnapshotTO);
        VMSnapshotTO parent = currentSnapshotTO.getParent();
        while (parent != null) {
            currentBranch.add(parent);
            parent = parent.getParent();
        }

        for (VMSnapshotVO vmSnapshotVO : vmSnapshotList) {
            if (currentBranch.stream().anyMatch(currentBranchSnap -> Objects.equals(currentBranchSnap.getId(), vmSnapshotVO.getId()))) {
                logger.trace("Removing snapshot [{}] from the list of VM snapshots of VM [{}] being rebased.", vmSnapshotVO.getUuid(), userVm.getUuid());
                vmSnapshotList.remove(vmSnapshotVO);
                return;
            }
        }
    }

    private void transitStateWithoutThrow(VMSnapshot vmSnapshot, VMSnapshot.Event event) {
        try {
            vmSnapshotHelper.vmSnapshotStateTransitTo(vmSnapshot, event);
        } catch (NoTransitionException e) {
            String msg = String.format("Failed to change VM snapshot [%s] state with event [%s].", vmSnapshot, event.toString());
            logger.error(msg, e);
            throw new CloudRuntimeException(msg, e);
        }
    }
}
