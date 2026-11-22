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
package org.apache.cloudstack.storage.motion;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import javax.inject.Inject;

import com.cloud.agent.api.to.DiskTO;
import com.cloud.storage.clvm.ClvmPoolManager;
import com.cloud.storage.Storage;
import org.apache.cloudstack.engine.subsystem.api.storage.ClusterScope;
import org.apache.cloudstack.engine.subsystem.api.storage.CopyCommandResult;
import org.apache.cloudstack.engine.subsystem.api.storage.DataMotionStrategy;
import org.apache.cloudstack.engine.subsystem.api.storage.DataObject;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreManager;
import org.apache.cloudstack.engine.subsystem.api.storage.EndPoint;
import org.apache.cloudstack.engine.subsystem.api.storage.EndPointSelector;
import org.apache.cloudstack.engine.subsystem.api.storage.HostScope;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine.Event;
import org.apache.cloudstack.engine.subsystem.api.storage.Scope;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.StorageAction;
import org.apache.cloudstack.engine.subsystem.api.storage.StorageCacheManager;
import org.apache.cloudstack.engine.subsystem.api.storage.StrategyPriority;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.ZoneScope;
import org.apache.cloudstack.framework.async.AsyncCompletionCallback;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.secstorage.heuristics.HeuristicType;
import org.apache.cloudstack.storage.RemoteHostEndPoint;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import org.apache.cloudstack.storage.command.CopyCommand;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.VolumeDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.VolumeDataStoreVO;
import org.apache.cloudstack.storage.heuristics.HeuristicRuleHelper;
import org.apache.cloudstack.storage.image.datastore.ImageStoreEntity;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.springframework.stereotype.Component;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.MigrateVolumeAnswer;
import com.cloud.agent.api.storage.MigrateVolumeCommand;
import com.cloud.agent.api.to.DataObjectType;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.NfsTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.configuration.Config;
import com.cloud.host.Host;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Snapshot.Type;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.StorageManager;
import com.cloud.storage.Storage.ImageFormat;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.StoragePool;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.NumbersUtil;
import com.cloud.utils.db.DB;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VirtualMachineManager;

@Component
public class AncientDataMotionStrategy implements DataMotionStrategy {
    protected Logger logger = LogManager.getLogger(getClass());
    private static final String NO_REMOTE_ENDPOINT_SSVM = "No remote endpoint to send command, check if host or ssvm is down?";
    private static final String NO_REMOTE_ENDPOINT_WITH_ENCRYPTION = "No remote endpoint to send command, unable to find a valid endpoint. Requires encryption support: %s";
    private static final List<StoragePoolType> SUPPORTED_POOL_TYPES_TO_BYPASS_SECONDARY_STORE = Arrays.asList(
            StoragePoolType.NetworkFilesystem,
            StoragePoolType.Filesystem,
            StoragePoolType.SharedMountPoint,
            StoragePoolType.RBD,
            StoragePoolType.CLVM,
            StoragePoolType.CLVM_NG
    );

    @Inject
    EndPointSelector selector;
    @Inject
    ConfigurationDao configDao;
    @Inject
    VolumeDao volDao;
    @Inject
    DataStoreManager dataStoreMgr;
    @Inject
    StorageCacheManager cacheMgr;
    @Inject
    VolumeDataStoreDao volumeDataStoreDao;
    @Inject
    ClvmPoolManager clvmPoolManager;

    @Inject
    StorageManager storageManager;
    @Inject
    SnapshotDao snapshotDao;
    @Inject
    SnapshotDataStoreDao snapshotDataStoreDao;
    @Inject
    AgentManager agentManager;

    @Inject
    HeuristicRuleHelper heuristicRuleHelper;

    @Override
    public StrategyPriority canHandle(DataObject srcData, DataObject destData) {
        return StrategyPriority.DEFAULT;
    }

    @Override
    public StrategyPriority canHandle(Map<VolumeInfo, DataStore> volumeMap, Host srcHost, Host destHost) {
        return StrategyPriority.CANT_HANDLE;
    }

    protected boolean needCacheStorage(DataObject srcData, DataObject destData) {
        DataTO srcTO = srcData.getTO();
        DataStoreTO srcStoreTO = srcTO.getDataStore();

        if (srcStoreTO instanceof NfsTO || srcStoreTO.getRole() == DataStoreRole.ImageCache) {
            return false;
        }
        DataTO destTO = destData.getTO();
        DataStoreTO destStoreTO = destTO.getDataStore();

        if (destStoreTO instanceof NfsTO || destStoreTO.getRole() == DataStoreRole.ImageCache) {
            return false;
        }
        if (logger.isDebugEnabled()) {
            logger.debug("needCacheStorage true, dest at " + destTO.getPath() + " dest role " + destStoreTO.getRole().toString() + srcTO.getPath() + " src role " +
                srcStoreTO.getRole().toString());
        }
        return true;
    }

    private Scope getZoneScope(Scope destScope) {
        ZoneScope zoneScope = null;
        if (destScope instanceof ClusterScope) {
            ClusterScope clusterScope = (ClusterScope)destScope;
            zoneScope = new ZoneScope(clusterScope.getZoneId());
        } else if (destScope instanceof HostScope) {
            HostScope hostScope = (HostScope)destScope;
            zoneScope = new ZoneScope(hostScope.getZoneId());
        } else {
            zoneScope = (ZoneScope)destScope;
        }
        return zoneScope;
    }

    private Scope pickCacheScopeForCopy(DataObject srcData, DataObject destData) {
        Scope srcScope = srcData.getDataStore().getScope();
        Scope destScope = destData.getDataStore().getScope();

        Scope selectedScope = null;
        if (srcScope.getScopeId() != null) {
            selectedScope = getZoneScope(srcScope);
        } else if (destScope.getScopeId() != null) {
            selectedScope = getZoneScope(destScope);
        } else {
            logger.warn("Cannot find a zone-wide scope for movement that needs a cache storage");
        }
        return selectedScope;
    }

    protected Answer copyObject(DataObject srcData, DataObject destData, Host destHost) {
        int primaryStorageDownloadWait = StorageManager.PRIMARY_STORAGE_DOWNLOAD_WAIT.value();
        Answer answer = null;
        DataObject cacheData = null;
        DataObject srcForCopy = srcData;
        try {
            if (needCacheStorage(srcData, destData)) {
                Scope destScope = pickCacheScopeForCopy(srcData, destData);
                srcForCopy = cacheData = cacheMgr.createCacheObject(srcData, destScope);
            }

            CopyCommand cmd = new CopyCommand(srcForCopy.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(destData.getTO()), primaryStorageDownloadWait,
                    VirtualMachineManager.ExecuteInSequence.value());
            EndPoint ep = destHost != null ? RemoteHostEndPoint.getHypervisorHostEndPoint(destHost) : selector.select(srcForCopy, destData);
            if (ep == null) {
                logger.error(NO_REMOTE_ENDPOINT_SSVM);
                answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
            } else {
                answer = ep.sendMessage(cmd);
            }

            if (cacheData != null) {
                final Long cacheId = cacheData.getId();
                final String cacheType = cacheData.getType().toString();
                final String cacheUuid = cacheData.getUuid().toString();

                if (srcData.getType() == DataObjectType.VOLUME &&
                    (destData.getType() == DataObjectType.VOLUME ||
                     destData.getType() == DataObjectType.TEMPLATE)) {
                    // volume transfer from primary to secondary. Volume transfer between primary pools are already handled by copyVolumeBetweenPools
                    // Delete cache in order to certainly transfer a latest image.
                    if (logger.isDebugEnabled()) logger.debug("Delete " + cacheType + " cache(id: " + cacheId +
                                   ", uuid: " + cacheUuid + ")");
                    cacheMgr.deleteCacheObject(srcForCopy);
                } else {
                    // for template, we want to leave it on cache for performance reason
                    if ((answer == null || !answer.getResult()) && srcForCopy.getRefCount() < 2) {
                        // cache object created by this copy, not already there
                        logger.warn("Copy may not be handled correctly by agent(id: " + (ep != null ? ep.getId() : "\"unspecified\"") + ")." +
                                      " Delete " + cacheType + " cache(id: " + cacheId +
                                      ", uuid: " + cacheUuid + ")");
                        cacheMgr.deleteCacheObject(srcForCopy);
                    } else {
                        if (logger.isDebugEnabled()) logger.debug("Decrease reference count of " + cacheType +
                                       " cache(id: " + cacheId + ", uuid: " + cacheUuid + ")");
                        cacheMgr.releaseCacheObject(srcForCopy);
                    }
                }
            }
            return answer;
        } catch (Exception e) {
            if (logger.isDebugEnabled()) logger.debug("copy object failed: ", e);
            if (cacheData != null) {
                cacheMgr.deleteCacheObject(cacheData);
            }
            throw new CloudRuntimeException(e.toString());
        }
    }

    /**
     * Adds {@code 'vmware.create.full.clone'} value for a given primary storage, whose HV is VMware, on datastore's {@code fullCloneFlag} field
     * @param dataTO Dest data store TO
     * @return dataTO including fullCloneFlag, if provided
     */
    protected DataTO addFullCloneAndDiskprovisiongStrictnessFlagOnVMwareDest(DataTO dataTO) {
        if (dataTO != null && dataTO.getHypervisorType().equals(Hypervisor.HypervisorType.VMware)){
            DataStoreTO dataStoreTO = dataTO.getDataStore();
            if (dataStoreTO != null && dataStoreTO instanceof PrimaryDataStoreTO){
                PrimaryDataStoreTO primaryDataStoreTO = (PrimaryDataStoreTO) dataStoreTO;
                primaryDataStoreTO.setFullCloneFlag(StorageManager.VmwareCreateCloneFull.valueIn(primaryDataStoreTO.getId()));
                StoragePool pool = storageManager.getStoragePool(primaryDataStoreTO.getId());
                primaryDataStoreTO.setDiskProvisioningStrictnessFlag(storageManager.DiskProvisioningStrictness.valueIn(pool.getDataCenterId()));
            }
        }
        return dataTO;
    }

    /**
     * Adds {@code 'xenserver.create.full.clone'} value for a given primary storage, whose HV is XenServer, on datastore's {@code fullCloneFlag} field
     * @param dataTO Dest data store TO
     * @return dataTO including fullCloneFlag, if provided
     */
    protected DataTO addFullCloneAndDiskprovisiongStrictnessFlagOnXenServerDest(DataTO dataTO) {
        if (dataTO != null && dataTO.getHypervisorType().equals(Hypervisor.HypervisorType.XenServer)){
            DataStoreTO dataStoreTO = dataTO.getDataStore();
            if (dataStoreTO != null && dataStoreTO instanceof PrimaryDataStoreTO){
                PrimaryDataStoreTO primaryDataStoreTO = (PrimaryDataStoreTO) dataStoreTO;
                primaryDataStoreTO.setFullCloneFlag(StorageManager.XenserverCreateCloneFull.valueIn(primaryDataStoreTO.getId()));
            }
        }
        return dataTO;
    }

    /**
     * Dispatches to the per-hypervisor {@code addFullCloneAndDiskprovisiongStrictnessFlagOn*Dest} helper
     * based on {@code dataTO.getHypervisorType()}. Returns {@code dataTO} unchanged for hypervisors
     * that do not have a full-clone toggle.
     * @param dataTO Dest data store TO
     * @return dataTO including fullCloneFlag, if provided
     */
    protected DataTO addFullCloneAndDiskprovisiongStrictnessFlagOnDest(DataTO dataTO) {
        if (dataTO == null) {
            return dataTO;
        }
        Hypervisor.HypervisorType hypervisorType = dataTO.getHypervisorType();
        if (Hypervisor.HypervisorType.VMware.equals(hypervisorType)) {
            return addFullCloneAndDiskprovisiongStrictnessFlagOnVMwareDest(dataTO);
        }
        if (Hypervisor.HypervisorType.XenServer.equals(hypervisorType)) {
            return addFullCloneAndDiskprovisiongStrictnessFlagOnXenServerDest(dataTO);
        }
        return dataTO;
    }

    protected Answer copyObject(DataObject srcData, DataObject destData) {
        return copyObject(srcData, destData, null);
    }

    protected DataObject cacheSnapshotChain(SnapshotInfo snapshot, Scope scope) {
        DataObject leafData = null;
        DataStore store = cacheMgr.getCacheStorage(snapshot, scope);
        while (snapshot != null) {
            DataObject cacheData = cacheMgr.createCacheObject(snapshot, store);
            if (leafData == null) {
                leafData = cacheData;
            }
            snapshot = snapshot.getParent();
        }
        return leafData;
    }


    protected void deleteSnapshotCacheChain(SnapshotInfo snapshot) {
        while (snapshot != null) {
            cacheMgr.deleteCacheObject(snapshot);
            snapshot = snapshot.getParent();
        }
    }

    protected void releaseSnapshotCacheChain(SnapshotInfo snapshot) {
        while (snapshot != null) {
            cacheMgr.releaseCacheObject(snapshot);
            snapshot = snapshot.getParent();
        }
    }

    protected Answer copyVolumeFromSnapshot(DataObject snapObj, DataObject volObj) {
        SnapshotInfo snapshot = (SnapshotInfo)snapObj;
        StoragePool pool = (StoragePool)volObj.getDataStore();

        String basicErrMsg = "Failed to create volume from " + snapshot.getName() + " on pool " + pool;
        DataStore store = snapObj.getDataStore();
        DataStoreTO storTO = store.getTO();
        DataObject srcData = snapObj;
        try {
            if (!(storTO instanceof NfsTO)) {
                // cache snapshot to zone-wide staging store for the volume to be created
                srcData = cacheSnapshotChain(snapshot, new ZoneScope(pool.getDataCenterId()));
            }

            String value = configDao.getValue(Config.CreateVolumeFromSnapshotWait.toString());
            int _createVolumeFromSnapshotWait = NumbersUtil.parseInt(value, Integer.parseInt(Config.CreateVolumeFromSnapshotWait.getDefaultValue()));

            EndPoint ep = null;
            if (srcData.getDataStore().getRole() == DataStoreRole.Primary) {
                ep = selector.select(volObj);
            } else {
                ep = selector.select(srcData, volObj);
            }

            updateLockHostForVolume(ep, volObj);

            CopyCommand cmd = new CopyCommand(srcData.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(volObj.getTO()), _createVolumeFromSnapshotWait, VirtualMachineManager.ExecuteInSequence.value());

            Answer answer = null;
            if (ep == null) {
                logger.error(NO_REMOTE_ENDPOINT_SSVM);
                answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
            } else {
                answer = ep.sendMessage(cmd);
            }

            return answer;
        } catch (Exception e) {
            logger.error(basicErrMsg, e);
            throw new CloudRuntimeException(basicErrMsg);
        } finally {
            if (!(storTO instanceof NfsTO)) {
                // still keep snapshot on cache which may be migrated from previous secondary storage
                releaseSnapshotCacheChain((SnapshotInfo)srcData);
            }
        }
    }

    private void updateLockHostForVolume(EndPoint ep, DataObject volObj) {
        if (ep == null || !(volObj instanceof VolumeInfo)) {
            return;
        }
        VolumeInfo volumeInfo = (VolumeInfo) volObj;
        StoragePool destPool = (StoragePool) volObj.getDataStore();
        if (destPool == null || !ClvmPoolManager.isClvmPoolType(destPool.getPoolType())) {
            return;
        }
        Long hostId = ep.getId();
        Long existingHostId = clvmPoolManager.getClvmLockHostId(
                volumeInfo.getId(),
                volumeInfo.getUuid(),
                volumeInfo.getPath(),
                destPool,
                true
        );
        if (existingHostId == null) {
            clvmPoolManager.setClvmLockHostId(volumeInfo.getId(), hostId);
            logger.debug("Set lock host ID {} for CLVM volume {} being created from snapshot", hostId, volumeInfo.getId());
        }
    }

    protected Answer cloneVolume(DataObject template, DataObject volume) {
        CopyCommand cmd = new CopyCommand(template.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(volume.getTO()), 0, VirtualMachineManager.ExecuteInSequence.value());
        try {
            EndPoint ep = selector.select(volume, anyVolumeRequiresEncryption(volume));
            Answer answer = null;
            if (ep == null) {
                logger.error(NO_REMOTE_ENDPOINT_SSVM);
                answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
            } else {
                answer = ep.sendMessage(cmd);
            }
            return answer;
        } catch (Exception e) {
            if (logger.isDebugEnabled()) logger.debug("Failed to send to storage pool", e);
            throw new CloudRuntimeException("Failed to send to storage pool", e);
        }
    }

    private void deleteVolumeOnSecondaryStore(DataObject objectInStore) {
        ImageStoreEntity store = (ImageStoreEntity) objectInStore.getDataStore();
        store.delete(objectInStore);
        List<VolumeDataStoreVO> volumesOnStore =  volumeDataStoreDao.listByVolume(objectInStore.getId(), store.getId());
        for (VolumeDataStoreVO volume : volumesOnStore) {
            volumeDataStoreDao.remove(volume.getId());
        }
    }

    /**
     * Whether a KVM volume moved from one RBD pool to another has a ready snapshot with no copy on
     * secondary storage. The move then has to keep the volume's RBD snapshots (rbd migration), or
     * that snapshot is lost.
     */
    protected boolean mustKeepPrimarySnapshots(DataObject srcData, DataObject destData) {
        if (!isKvmVolumeBetweenRbdPools(srcData, destData)) {
            return false;
        }
        Map<Long, List<SnapshotDataStoreVO>> refsBySnapshot = snapshotDataStoreDao.listReadyByVolumeId(srcData.getId()).stream()
                .collect(Collectors.groupingBy(SnapshotDataStoreVO::getSnapshotId));
        return refsBySnapshot.values().stream().anyMatch(refs -> refs.stream().noneMatch(ref -> ref.getRole() == DataStoreRole.Image));
    }

    private static boolean isKvmVolumeBetweenRbdPools(DataObject srcData, DataObject destData) {
        return srcData instanceof VolumeInfo && destData instanceof VolumeInfo
                && ((VolumeInfo) srcData).getHypervisorType() == Hypervisor.HypervisorType.KVM
                && ((VolumeInfo) srcData).getStoragePoolType() == StoragePoolType.RBD
                && ((VolumeInfo) destData).getStoragePoolType() == StoragePoolType.RBD;
    }

    private static String newPath(Answer answer) {
        if (!(answer instanceof CopyCmdAnswer) || ((CopyCmdAnswer) answer).getNewData() == null) {
            return null;
        }
        return ((CopyCmdAnswer) answer).getNewData().getPath();
    }

    /**
     * Copies the volume from one pool to the other without secondary storage. A volume whose snapshots must be kept
     * is always copied this way, even when the zone has a cache store.
     */
    private Answer copyVolumeBetweenPoolsDirectly(DataObject srcData, DataObject destData, int copyVolumeWait,
            boolean encryptionRequired, boolean keepPrimarySnapshots) {
        logger.debug("Secondary storage is bypassed, copy volume between pools directly");
        CopyCommand cmd = new CopyCommand(srcData.getTO(), destData.getTO(), copyVolumeWait, VirtualMachineManager.ExecuteInSequence.value());
        cmd.getOptions().put(CopyCommand.VOLUME_MIGRATION, Boolean.TRUE.toString());
        if (isKvmVolumeBetweenRbdPools(srcData, destData)) {
            setConsumeSourceDeadline(cmd);
        }
        if (keepPrimarySnapshots) {
            cmd.getOptions().put(CopyCommand.KEEP_PRIMARY_SNAPSHOTS, Boolean.TRUE.toString());
        }
        EndPoint ep = selector.select(srcData, destData, encryptionRequired);
        Answer answer = null;
        if (ep == null) {
            String errMsg = String.format(NO_REMOTE_ENDPOINT_WITH_ENCRYPTION, encryptionRequired);
            logger.error(errMsg);
            answer = new Answer(cmd, false, errMsg);
        } else {
            answer = ep.sendMessage(cmd);
            if (answer != null && answer.getResult()) {
                setClvmLockHostIdIfApplicable(destData, ep);
            }
        }
        if (keepPrimarySnapshots) {
            answer = failCopyWithoutSnapshots(srcData, destData, cmd, answer);
        }
        return answer;
    }

    /**
     * Sets the time by which the agent must have started to consume the source. The agent may move the image with rbd
     * migration, which consumes the source, so it must give up before this server does, counting the time the command
     * waits for the agent; the last fifth of the wait is for the commit.
     */
    private void setConsumeSourceDeadline(CopyCommand cmd) {
        int wait = agentManager.getTimeout(cmd);
        if (wait > 0) {
            cmd.setWait(wait);
            cmd.getOptions().put(CopyCommand.CONSUME_SOURCE_BEFORE, String.valueOf(System.currentTimeMillis() + wait * 800L));
        }
    }

    /**
     * Fails a successful copy that had to keep the volume's snapshots but went to a new image. An agent that does not
     * know the option copied the volume to a new image without its snapshots, so the copy fails before the source
     * volume, and the snapshots with it, are removed. The copy is left in place rather than removed: deleting an image
     * on a guess risks the only copy of the volume.
     */
    private Answer failCopyWithoutSnapshots(DataObject srcData, DataObject destData, CopyCommand cmd, Answer answer) {
        String newPath = newPath(answer);
        if (answer == null || !answer.getResult() || Objects.equals(((VolumeInfo) srcData).getPath(), newPath)) {
            return answer;
        }
        String errMsg = String.format("%s was copied without its snapshots by an agent that cannot keep them; the copy %s on %s is not used "
                + "and has to be removed by hand", srcData, newPath, destData.getDataStore().getName());
        logger.error(errMsg);
        return new Answer(cmd, false, errMsg);
    }

    protected Answer copyVolumeBetweenPools(DataObject srcData, DataObject destData) {
        String value = configDao.getValue(Config.CopyVolumeWait.key());
        int _copyvolumewait = NumbersUtil.parseInt(value, Integer.parseInt(Config.CopyVolumeWait.getDefaultValue()));

        Scope destScope = getZoneScope(destData.getDataStore().getScope());
        DataStore cacheStore = cacheMgr.getCacheStorage(destScope);
        boolean bypassSecondaryStorage = canBypassSecondaryStorage(srcData, destData);
        boolean encryptionRequired = anyVolumeRequiresEncryption(srcData, destData);
        boolean keepPrimarySnapshots = mustKeepPrimarySnapshots(srcData, destData);

        if (keepPrimarySnapshots && !bypassSecondaryStorage) {
            String errMsg = String.format("%s has snapshots that exist only on its primary storage, they would be lost by a copy through secondary storage", srcData);
            logger.error(errMsg);
            return new Answer(null, false, errMsg);
        }

        if (bypassSecondaryStorage && (cacheStore == null || keepPrimarySnapshots)) {
            return copyVolumeBetweenPoolsDirectly(srcData, destData, _copyvolumewait, encryptionRequired, keepPrimarySnapshots);
        }

        if (cacheStore == null) {
            // need to find a nfs or cifs image store, assuming that can't copy volume
            // directly to s3
            Long zoneId = destScope.getScopeId();
            ImageStoreEntity imageStore = (ImageStoreEntity) heuristicRuleHelper.getImageStoreIfThereIsHeuristicRule(zoneId, HeuristicType.VOLUME, destData);
            if (imageStore == null) {
                logger.debug("Secondary storage selector did not direct volume migration to a specific secondary storage; using secondary storage with the most free capacity.");
                imageStore = (ImageStoreEntity) dataStoreMgr.getImageStoreWithFreeCapacity(zoneId);
            }

            if (imageStore == null || !imageStore.getProtocol().equalsIgnoreCase("nfs") && !imageStore.getProtocol().equalsIgnoreCase("cifs")) {
                String errMsg = "can't find a nfs (or cifs) image store to satisfy the need for a staging store";
                Answer answer = new Answer(null, false, errMsg);
                return answer;
            }

            DataObject objOnImageStore = imageStore.create(srcData);
            Answer answer = null;
            try {
                objOnImageStore.processEvent(Event.CreateOnlyRequested);
                answer = copyObject(srcData, objOnImageStore);

                if (answer == null || !answer.getResult()) {
                    if (answer != null && logger.isDebugEnabled()) {
                        logger.debug("copy to image store failed: {}", answer.getDetails());
                    }
                    objOnImageStore.processEvent(Event.OperationFailed);
                    imageStore.delete(objOnImageStore);
                    return answer;
                }

                objOnImageStore.processEvent(Event.OperationSucceeded, answer);

                objOnImageStore.processEvent(Event.CopyingRequested);

                CopyCommand cmd = new CopyCommand(objOnImageStore.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(destData.getTO()), _copyvolumewait, VirtualMachineManager.ExecuteInSequence.value());
                EndPoint ep = selector.select(objOnImageStore, destData, encryptionRequired);
                if (ep == null) {
                    String errMsg = String.format(NO_REMOTE_ENDPOINT_WITH_ENCRYPTION, encryptionRequired);
                    logger.error(errMsg);
                    answer = new Answer(cmd, false, errMsg);
                } else {
                    answer = ep.sendMessage(cmd);
                }

                if (answer == null || !answer.getResult()) {
                    if (answer != null && logger.isDebugEnabled()) {
                        logger.debug("copy to primary store failed: {}", answer.getDetails());
                    }
                    objOnImageStore.processEvent(Event.OperationFailed);
                    imageStore.delete(objOnImageStore);
                    return answer;
                }
                setClvmLockHostIdIfApplicable(destData, ep);
            } catch (Exception e) {
                if (imageStore.exists(objOnImageStore)) {
                    objOnImageStore.processEvent(Event.OperationFailed);
                    imageStore.delete(objOnImageStore);
                }
                logger.error("Failed to perform operation: {}", e.getLocalizedMessage());
                throw e;
            }

            objOnImageStore.processEvent(Event.OperationSucceeded);
            deleteVolumeOnSecondaryStore(objOnImageStore);
            return answer;
        } else {
            DataObject cacheData = cacheMgr.createCacheObject(srcData, destScope);
            CopyCommand cmd = new CopyCommand(cacheData.getTO(), destData.getTO(), _copyvolumewait, VirtualMachineManager.ExecuteInSequence.value());
            EndPoint ep = selector.select(cacheData, destData, encryptionRequired);
            Answer answer = null;
            if (ep == null) {
                String errMsg = String.format(NO_REMOTE_ENDPOINT_WITH_ENCRYPTION, encryptionRequired);
                logger.error(errMsg);
                answer = new Answer(cmd, false, errMsg);
            } else {
                answer = ep.sendMessage(cmd);
                if (answer != null && answer.getResult()) {
                    setClvmLockHostIdIfApplicable(destData, ep);
                }
            }
            // delete volume on cache store
            if (cacheData != null) {
                cacheMgr.deleteCacheObject(cacheData);
            }
            return answer;
        }
    }

    private void setClvmLockHostIdIfApplicable(DataObject destData, EndPoint ep) {
        if (ep == null || !(destData instanceof VolumeInfo)) {
            return;
        }
        VolumeInfo destVolume = (VolumeInfo) destData;
        if (ClvmPoolManager.isClvmPoolType(destVolume.getStoragePoolType())) {
            clvmPoolManager.setClvmLockHostId(destVolume.getId(), ep.getId());
            logger.debug("Set CLVM lock host {} for migrated volume {}", ep.getId(), destVolume.getUuid());
        }
    }

    private boolean canBypassSecondaryStorage(DataObject srcData, DataObject destData) {
        if (srcData instanceof VolumeInfo) {
            if (((VolumeInfo)srcData).isDirectDownload()) {
                return true;
            }

            if (Hypervisor.HypervisorType.XenServer.equals(((VolumeInfo) srcData).getHypervisorType())) {
                return false;
            }

            if (destData instanceof VolumeInfo) {
                if (Hypervisor.HypervisorType.XenServer.equals(((VolumeInfo) destData).getHypervisorType())) {
                    return false;
                }

                Scope srcDataStoreScope = srcData.getDataStore().getScope();
                Scope destDataStoreScope = destData.getDataStore().getScope();
                logger.info("srcDataStoreScope: {}, srcData pool type: {}; destDataStoreScope: {}, destData pool type: {}",
                        srcDataStoreScope, ((VolumeInfo)srcData).getStoragePoolType(), destDataStoreScope, ((VolumeInfo)destData).getStoragePoolType());

                if (srcDataStoreScope != null && destDataStoreScope != null &&
                        SUPPORTED_POOL_TYPES_TO_BYPASS_SECONDARY_STORE.contains(((VolumeInfo)srcData).getStoragePoolType()) &&
                        SUPPORTED_POOL_TYPES_TO_BYPASS_SECONDARY_STORE.contains(((VolumeInfo)destData).getStoragePoolType())) {

                    return canDirectlyCopyBetweenDataStoreScopes(srcDataStoreScope, destDataStoreScope);
                }
            }
        }

        return false;
    }

    private boolean canDirectlyCopyBetweenDataStoreScopes(Scope srcDataStoreScope, Scope destDataStoreScope) {
        if (srcDataStoreScope == null || destDataStoreScope == null) {
            return false;
        }

        if (srcDataStoreScope.isSameScope(destDataStoreScope)) {
            return true;
        }

        if (srcDataStoreScope.getScopeType() == ScopeType.HOST) {
            if (destDataStoreScope.getScopeType() == ScopeType.CLUSTER &&
                    (Objects.equals(((HostScope) srcDataStoreScope).getClusterId(), ((ClusterScope) destDataStoreScope).getScopeId()))) {
                return true;
            }
            if (destDataStoreScope.getScopeType() == ScopeType.ZONE &&
                    (Objects.equals(((HostScope) srcDataStoreScope).getZoneId(), ((ZoneScope) destDataStoreScope).getScopeId()))) {
                return true;
            }
        }

        if (destDataStoreScope.getScopeType() == ScopeType.HOST) {
            if (srcDataStoreScope.getScopeType() == ScopeType.CLUSTER &&
                    (Objects.equals(((ClusterScope) srcDataStoreScope).getScopeId(), ((HostScope) destDataStoreScope).getClusterId()))) {
                return true;
            }
            if (srcDataStoreScope.getScopeType() == ScopeType.ZONE &&
                    (Objects.equals(((ZoneScope) srcDataStoreScope).getScopeId(), ((HostScope) destDataStoreScope).getZoneId()))) {
                return true;
            }
        }

        if (srcDataStoreScope.getScopeType() == ScopeType.CLUSTER) {
            if (destDataStoreScope.getScopeType() == ScopeType.ZONE &&
                    (Objects.equals(((ClusterScope) srcDataStoreScope).getZoneId(), ((ZoneScope) destDataStoreScope).getScopeId()))) {
                return true;
            }
        }

        if (destDataStoreScope.getScopeType() == ScopeType.CLUSTER) {
            if (srcDataStoreScope.getScopeType() == ScopeType.ZONE &&
                    (Objects.equals(((ZoneScope) srcDataStoreScope).getScopeId(), ((ClusterScope) destDataStoreScope).getZoneId()))) {
                return true;
            }
        }

        return false;
    }

    protected Answer migrateVolumeToPool(DataObject srcData, DataObject destData) {
        String value = configDao.getValue(Config.MigrateWait.key());
        int waitInterval = NumbersUtil.parseInt(value, Integer.parseInt(Config.MigrateWait.getDefaultValue()));

        VolumeInfo volume = (VolumeInfo)srcData;
        StoragePool srcPool = (StoragePool)dataStoreMgr.getDataStore(srcData.getDataStore().getId(), DataStoreRole.Primary);
        StoragePool destPool = (StoragePool)dataStoreMgr.getDataStore(destData.getDataStore().getId(), DataStoreRole.Primary);
        MigrateVolumeCommand command = new MigrateVolumeCommand(volume.getId(), volume.getPath(), destPool, volume.getAttachedVmName(), volume.getVolumeType(), waitInterval, volume.getChainInfo());
        if (srcPool.getParent() != 0) {
            command.setContextParam(DiskTO.PROTOCOL_TYPE, Storage.StoragePoolType.DatastoreCluster.toString());
        }

        command.setSrcData(srcData.getTO());
        command.setDestData(destData.getTO());
        boolean encryptionRequired = anyVolumeRequiresEncryption(srcData, destData);

        EndPoint ep = selector.select(srcData, StorageAction.MIGRATEVOLUME);
        Answer answer = null;
        if (ep == null) {
            String errMsg = String.format(NO_REMOTE_ENDPOINT_WITH_ENCRYPTION, encryptionRequired);
            logger.error(errMsg);
            answer = new Answer(command, false, errMsg);
        } else {
            if (logger.isDebugEnabled()) logger.debug("Sending MIGRATE_COPY request to node " + ep);
            answer = ep.sendMessage(command);
            if (logger.isDebugEnabled()) logger.debug("Received MIGRATE_COPY response from node with answer: " + answer);
        }

        if (answer == null || !answer.getResult()) {
            throw new CloudRuntimeException("Failed to migrate volume " + volume + " to storage pool " + destPool);
        } else {
            // Update the volume details after migration.
            if (logger.isDebugEnabled()) logger.debug("MIGRATE_COPY updating volume");

            VolumeVO volumeVo = volDao.findById(volume.getId());
            Long oldPoolId = volume.getPoolId();
            volumeVo.setPath(((MigrateVolumeAnswer)answer).getVolumePath());
            String chainInfo = ((MigrateVolumeAnswer)answer).getVolumeChainInfo();
            if (chainInfo != null) {
                volumeVo.setChainInfo(chainInfo);
            }
            volumeVo.setPodId(destPool.getPodId());
            volumeVo.setPoolId(destPool.getId());
            volumeVo.setPoolType(destPool.getPoolType());
            volumeVo.setLastPoolId(oldPoolId);
            if (destPool.getPoolType() == StoragePoolType.CLVM) {
                volumeVo.setFormat(ImageFormat.RAW);
            } else if (destPool.getPoolType() == StoragePoolType.RBD) {
                // RBD only ever stores raw images; keep the volume's format metadata consistent
                // regardless of what format it had on the source pool (e.g. QCOW2 on NFS).
                volumeVo.setFormat(ImageFormat.RAW);
            } else if (srcPool.getPoolType() == StoragePoolType.RBD && volumeVo.getFormat() == ImageFormat.RAW
                    && Storage.KVM_FILE_BASED_POOL_TYPES.contains(destPool.getPoolType())) {
                // The KVM agent (LibvirtMigrateVolumeCommandWrapper) writes a real QCOW2 file when the
                // destination is file-based; without updating this, the volume keeps looking RAW to
                // LibvirtComputingResource, which then (mis)treats a plain qcow2 file on NFS as a raw
                // block device the next time the Instance is started.
                volumeVo.setFormat(ImageFormat.QCOW2);
            }
            if (volumeVo.getEncryptFormat() != null && (srcPool.getPoolType() == StoragePoolType.RBD) != (destPool.getPoolType() == StoragePoolType.RBD)) {
                // The KVM agent encrypts an RBD volume natively with librbd (LUKS2), and a volume on any other pool with qemu (LUKS)
                volumeVo.setEncryptFormat(destPool.getPoolType() == StoragePoolType.RBD ? "luks2" : "luks");
            }
            if (ClvmPoolManager.isClvmPoolType(destPool.getPoolType())) {
                clvmPoolManager.setClvmLockHostId(volume.getId(), ep.getId());
            }
            // For SMB, pool credentials are also stored in the uri query string.  We trim the query string
            // part  here to make sure the credentials do not get stored in the db unencrypted.
            String folder = destPool.getPath();
            if (destPool.getPoolType() == StoragePoolType.SMB && folder != null && folder.contains("?")) {
                folder = folder.substring(0, folder.indexOf("?"));
            }
            volumeVo.setFolder(folder);
            volDao.update(volume.getId(), volumeVo);
            if (logger.isDebugEnabled()) logger.debug("MIGRATE_COPY update volume data complete");

        }

        return answer;
    }

    // Note: destHost is currently only used if the copyObject method is invoked
    @Override
    public void copyAsync(DataObject srcData, DataObject destData, Host destHost, AsyncCompletionCallback<CopyCommandResult> callback) {
        Answer answer = null;
        String errMsg = null;
        try {
            if (logger.isDebugEnabled()) logger.debug("copyAsync inspecting src type " + srcData.getType().toString() + " copyAsync inspecting dest type " + destData.getType().toString());
            if (srcData.getType() == DataObjectType.SNAPSHOT && destData.getType() == DataObjectType.VOLUME) {
                answer = copyVolumeFromSnapshot(srcData, destData);
            } else if (srcData.getType() == DataObjectType.SNAPSHOT && destData.getType() == DataObjectType.TEMPLATE) {
                answer = createTemplateFromSnapshot(srcData, destData);
            } else if (srcData.getType() == DataObjectType.TEMPLATE && destData.getType() == DataObjectType.VOLUME) {
                answer = cloneVolume(srcData, destData);
            } else if (destData.getType() == DataObjectType.VOLUME && srcData.getType() == DataObjectType.VOLUME &&
                srcData.getDataStore().getRole() == DataStoreRole.Primary && destData.getDataStore().getRole() == DataStoreRole.Primary) {
                if (logger.isDebugEnabled()) logger.debug("About to MIGRATE copy between datasources");
                if (srcData.getId() == destData.getId()) {
                    // The volume has to be migrated across storage pools.
                    if (logger.isDebugEnabled()) logger.debug("MIGRATE copy using migrateVolumeToPool STARTING");
                    answer = migrateVolumeToPool(srcData, destData);
                    if (logger.isDebugEnabled()) logger.debug("MIGRATE copy using migrateVolumeToPool DONE: " + answer.getResult());
                } else {
                    if (logger.isDebugEnabled()) logger.debug("MIGRATE copy using copyVolumeBetweenPools STARTING");
                    answer = copyVolumeBetweenPools(srcData, destData);
                    if (logger.isDebugEnabled()) logger.debug("MIGRATE copy using copyVolumeBetweenPools DONE: " + answer.getResult());
                }
            } else if (srcData.getType() == DataObjectType.SNAPSHOT && destData.getType() == DataObjectType.SNAPSHOT) {
                answer = copySnapshot(srcData, destData);
            } else {
                answer = copyObject(srcData, destData, destHost);
            }

            if (answer != null && !answer.getResult()) {
                errMsg = answer.getDetails();
            }
        } catch (Exception e) {
            if (logger.isDebugEnabled()) logger.debug("copy failed", e);
            errMsg = e.toString();
        }
        CopyCommandResult result = new CopyCommandResult(null, answer);
        result.setResult(errMsg);
        callback.complete(result);
    }

    @DB
    protected Answer createTemplateFromSnapshot(DataObject srcData, DataObject destData) {

        String value = configDao.getValue(Config.CreatePrivateTemplateFromSnapshotWait.toString());
        int _createprivatetemplatefromsnapshotwait = NumbersUtil.parseInt(value, Integer.parseInt(Config.CreatePrivateTemplateFromSnapshotWait.getDefaultValue()));

        boolean needCache = false;
        if (needCacheStorage(srcData, destData)) {
            needCache = true;
            SnapshotInfo snapshot = (SnapshotInfo) srcData;
            srcData = cacheSnapshotChain(snapshot, snapshot.getDataStore().getScope());
        }

        EndPoint ep = null;
        if (srcData.getDataStore().getRole() == DataStoreRole.Primary) {
            ep = selector.select(destData);
        } else {
            ep = selector.select(srcData, destData);
        }

        CopyCommand cmd = new CopyCommand(srcData.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(destData.getTO()), _createprivatetemplatefromsnapshotwait, VirtualMachineManager.ExecuteInSequence.value());
        Answer answer = null;
        if (ep == null) {
            logger.error(NO_REMOTE_ENDPOINT_SSVM);
            answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
        } else {
            answer = ep.sendMessage(cmd);
        }

        // clean up snapshot copied to staging
        if (needCache && srcData != null) {
            cacheMgr.releaseCacheObject(srcData);  // reduce ref count, but keep it there on cache which is converted from previous secondary storage
        }
        return answer;
    }

    protected Answer copySnapshot(DataObject srcData, DataObject destData) {
        String value = configDao.getValue(Config.BackupSnapshotWait.toString());
        int _backupsnapshotwait = NumbersUtil.parseInt(value, Integer.parseInt(Config.BackupSnapshotWait.getDefaultValue()));

        DataObject cacheData = null;
        SnapshotInfo snapshotInfo = (SnapshotInfo)srcData;
        Boolean snapshotFullBackup = snapshotInfo.getFullBackup();
        Boolean fullSnapshot = true;
        if (snapshotFullBackup != null) {
            fullSnapshot = snapshotFullBackup;
        }
        Map<String, String> options = new HashMap<String, String>();

        addCommandOptions(snapshotInfo, fullSnapshot, options);
        boolean encryptionRequired = anyVolumeRequiresEncryption(srcData, destData);

        Answer answer = null;
        try {
            if (needCacheStorage(srcData, destData)) {
                Scope selectedScope = pickCacheScopeForCopy(srcData, destData);
                cacheData = cacheMgr.getCacheObject(srcData, selectedScope);

                CopyCommand cmd = new CopyCommand(srcData.getTO(), addFullCloneAndDiskprovisiongStrictnessFlagOnDest(destData.getTO()), _backupsnapshotwait, VirtualMachineManager.ExecuteInSequence.value());
                cmd.setCacheTO(cacheData.getTO());
                cmd.setOptions(options);
                EndPoint ep = selector.select(srcData, destData, encryptionRequired);
                if (ep == null) {
                    logger.error(NO_REMOTE_ENDPOINT_SSVM);
                    answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
                } else {
                    answer = ep.sendMessage(cmd);
                }
            } else {
                addFullCloneAndDiskprovisiongStrictnessFlagOnDest(destData.getTO());
                CopyCommand cmd = new CopyCommand(srcData.getTO(), destData.getTO(), _backupsnapshotwait, VirtualMachineManager.ExecuteInSequence.value());
                cmd.setOptions(options);
                EndPoint ep = selector.select(srcData, destData, StorageAction.BACKUPSNAPSHOT, encryptionRequired);
                if (ep == null) {
                    logger.error(NO_REMOTE_ENDPOINT_SSVM);
                    answer = new Answer(cmd, false, NO_REMOTE_ENDPOINT_SSVM);
                } else {
                    answer = ep.sendMessage(cmd);
                }

            }
            // clean up cache entry
            if (cacheData != null) {
                cacheMgr.deleteCacheObject(cacheData);
            }
            return answer;
        } catch (Exception e) {
            if (logger.isDebugEnabled()) logger.debug("copy snasphot failed: ", e);
            if (cacheData != null) {
                cacheMgr.deleteCacheObject(cacheData);
            }
            throw new CloudRuntimeException(e.toString());
        }

    }

    private void addCommandOptions(SnapshotInfo snapshotInfo, Boolean fullSnapshot, Map<String, String> options) {
        SnapshotVO snap = snapshotDao.findById(snapshotInfo.getSnapshotId());
        if (snap != null && Type.FROM_GROUP.name().equals(snap.getTypeDescription())) {
            options.put("typeDescription", snap.getTypeDescription());
        }
        options.put("fullSnapshot", fullSnapshot.toString());
        options.put(SnapshotInfo.BackupSnapshotAfterTakingSnapshot.key(), String.valueOf(SnapshotInfo.BackupSnapshotAfterTakingSnapshot.value()));
    }

    @Override
    public void copyAsync(Map<VolumeInfo, DataStore> volumeMap, VirtualMachineTO vmTo, Host srcHost, Host destHost, AsyncCompletionCallback<CopyCommandResult> callback) {
        CopyCommandResult result = new CopyCommandResult(null, null);
        result.setResult("Unsupported operation requested for copying data.");
        callback.complete(result);
    }

    /**
     * Does any object require encryption support?
     */
    private boolean anyVolumeRequiresEncryption(DataObject ... objects) {
        for (DataObject o : objects) {
            // this fails code smell for returning true twice, but it is more readable than combining all tests into one statement
            if (o instanceof VolumeInfo && (((VolumeInfo) o).getPassphraseId() != null || ((VolumeInfo) o).getKmsKeyId() != null)) {
                return true;
            } else if (o instanceof SnapshotInfo && (((SnapshotInfo) o).getBaseVolume().getPassphraseId() != null || ((SnapshotInfo) o).getBaseVolume().getKmsKeyId() != null)) {
                return true;
            }
        }
        return false;
    }
}
