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
package org.apache.cloudstack.storage.datastore.driver;

import com.linbit.linstor.api.ApiException;
import org.apache.cloudstack.storage.datastore.util.LinstorImportHelper;
import com.linbit.linstor.api.CloneWaiter;
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.ApiCallRc;
import com.linbit.linstor.api.model.ApiCallRcList;
import com.linbit.linstor.api.model.AutoSelectFilter;
import com.linbit.linstor.api.model.CbtExtents;
import com.linbit.linstor.api.model.CbtSession;
import com.linbit.linstor.api.model.CbtSessionStart;
import com.linbit.linstor.api.model.CbtSessionVolume;
import com.linbit.linstor.api.model.CreateMultiSnapshotRequest;
import com.linbit.linstor.api.model.LayerType;
import com.linbit.linstor.api.model.ProviderKind;
import com.linbit.linstor.api.model.ResourceDefinition;
import com.linbit.linstor.api.model.ResourceDefinitionCloneRequest;
import com.linbit.linstor.api.model.ResourceDefinitionCloneStarted;
import com.linbit.linstor.api.model.ResourceDefinitionCreate;
import com.linbit.linstor.api.model.ResourceDefinitionModify;
import com.linbit.linstor.api.model.ResourceGroupSpawn;
import com.linbit.linstor.api.model.ResourceMakeAvailable;
import com.linbit.linstor.api.model.ResourceWithVolumes;
import com.linbit.linstor.api.model.Snapshot;
import com.linbit.linstor.api.model.SnapshotRestore;
import com.linbit.linstor.api.model.SnapshotRollback;
import com.linbit.linstor.api.model.VolumeDefinitionModify;

import javax.annotation.Nonnull;
import javax.inject.Inject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.ResizeVolumeAnswer;
import com.cloud.agent.api.storage.ResizeVolumeCommand;
import com.cloud.agent.api.to.DataObjectType;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.StorageFilerTO;
import com.cloud.api.storage.LinstorBackupSnapshotCommand;
import com.cloud.api.storage.LinstorRevertBackupSnapshotCommand;
import com.cloud.configuration.Config;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.resource.ResourceState;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.ResizeVolumePayload;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.StorageManager;
import com.cloud.storage.StoragePool;
import com.cloud.storage.VMTemplateStoragePoolVO;
import com.cloud.storage.VMTemplateStorageResourceAssoc;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.SnapshotDetailsDao;
import com.cloud.storage.dao.SnapshotDetailsVO;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VMTemplatePoolDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.NumbersUtil;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VirtualMachineManager;
import org.apache.cloudstack.engine.subsystem.api.storage.ChapInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.CopyCommandResult;
import org.apache.cloudstack.engine.subsystem.api.storage.CreateCmdResult;
import org.apache.cloudstack.engine.subsystem.api.storage.DataObject;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreCapabilities;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreDriver;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeBackupExport;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.framework.async.AsyncCompletionCallback;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.storage.RemoteHostEndPoint;
import org.apache.cloudstack.storage.command.CommandResult;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import org.apache.cloudstack.storage.command.CopyCommand;
import org.apache.cloudstack.storage.command.CreateObjectAnswer;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.datastore.util.LinstorConfigurationManager;
import org.apache.cloudstack.storage.datastore.util.LinstorUtil;
import org.apache.cloudstack.storage.snapshot.SnapshotObject;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.storage.volume.VolumeObject;
import org.apache.commons.collections.CollectionUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;

public class LinstorPrimaryDataStoreDriverImpl implements PrimaryDataStoreDriver {
    private static final String SNAPSHOT_FLAG_CBT = "CBT";
    private static final int CBT_SESSION_FINISH_ATTEMPTS = 3;
    private static final long CBT_SESSION_FINISH_RETRY_MILLIS = 2000L;
    private static final int HTTP_NOT_FOUND = 404;
    /** the backup export support is asked for every disk listed to backup software, so cache the controller's answer */
    private static final long CBT_SUPPORT_CACHE_MILLIS = 60000L;

    protected Logger logger = LogManager.getLogger(getClass());
    @Inject private PrimaryDataStoreDao _storagePoolDao;
    @Inject private VolumeDao _volumeDao;
    @Inject private VolumeDetailsDao _volumeDetailsDao;
    @Inject private VMTemplatePoolDao _vmTemplatePoolDao;
    @Inject private SnapshotDao _snapshotDao;
    @Inject private SnapshotDetailsDao _snapshotDetailsDao;
    @Inject private SnapshotDataStoreDao _snapshotStoreDao;
    @Inject private StorageManager _storageMgr;
    @Inject
    ConfigurationDao _configDao;
    @Inject
    private HostDao _hostDao;
    @Inject private VMTemplateDao _vmTemplateDao;

    private final Map<Long, Pair<Boolean, Long>> cbtSupportCache = new ConcurrentHashMap<>();
    private final Map<String, Long> volumeStatsLastUpdate = new HashMap<>();
    private final Map<String, Pair<Long, Long>> volumeStats = new HashMap<>();

    public LinstorPrimaryDataStoreDriverImpl()
    {
    }

    @Override
    public Map<String, String> getCapabilities()
    {
        Map<String, String> mapCapabilities = new HashMap<>();

        // Linstor will be restricted to only run on LVM-THIN and ZFS storage pools with ACS
        // This enables template caching on our primary storage
        mapCapabilities.put(DataStoreCapabilities.CAN_CREATE_VOLUME_FROM_VOLUME.toString(), Boolean.TRUE.toString());

        // fetch if lvm-thin or ZFS
        boolean system_snapshot = !LinstorConfigurationManager.BackupSnapshots.value();
        mapCapabilities.put(DataStoreCapabilities.STORAGE_SYSTEM_SNAPSHOT.toString(), Boolean.toString(system_snapshot));

        // CAN_CREATE_VOLUME_FROM_SNAPSHOT see note from CAN_CREATE_VOLUME_FROM_VOLUME
        mapCapabilities.put(DataStoreCapabilities.CAN_CREATE_VOLUME_FROM_SNAPSHOT.toString(), Boolean.TRUE.toString());
        mapCapabilities.put(DataStoreCapabilities.CAN_REVERT_VOLUME_TO_SNAPSHOT.toString(), Boolean.TRUE.toString());
        mapCapabilities.put(DataStoreCapabilities.CAN_CREATE_TEMPLATE_FROM_SNAPSHOT.toString(),
            Boolean.toString(system_snapshot));

        return mapCapabilities;
    }

    @Override
    public DataTO getTO(DataObject data)
    {
        return null;
    }

    @Override
    public DataStoreTO getStoreTO(DataStore store)
    {
        return null;
    }

    @Override
    public ChapInfo getChapInfo(DataObject dataObject)
    {
        return null;
    }

    @Override
    public boolean grantAccess(DataObject dataObject, Host host, DataStore dataStore)
    {
        return false;
    }

    @Override
    public void revokeAccess(DataObject dataObject, Host host, DataStore dataStore)
    {
    }

    @Override
    public long getUsedBytes(StoragePool storagePool)
    {
        return 0;
    }

    @Override
    public long getUsedIops(StoragePool storagePool)
    {
        return 0;
    }

    @Override
    public long getDataObjectSizeIncludingHypervisorSnapshotReserve(DataObject dataObject, StoragePool pool)
    {
        return dataObject.getSize();
    }

    @Override
    public long getBytesRequiredForTemplate(TemplateInfo templateInfo, StoragePool storagePool)
    {
        return 0;
    }

    private String getSnapshotName(String snapshotUuid) {
        return LinstorUtil.RSC_PREFIX + snapshotUuid;
    }

    protected DevelopersApi getLinstorAPI(StoragePool pool) {
        return LinstorUtil.getLinstorAPI(pool.getHostAddress(),
                LinstorConfigurationManager.ApiToken.valueIn(pool.getId()),
                Boolean.TRUE.equals(LinstorConfigurationManager.InsecureSsl.valueIn(pool.getId())));
    }

    @Override
    public void validateVolumeForImport(StoragePool pool, String path) {
        LinstorImportHelper.validateResourceGroup(
                getLinstorAPI(pool), pool.getPath(), path);
    }

    private void deleteResourceDefinition(StoragePoolVO storagePoolVO, String rscDefName)
    {
        DevelopersApi linstorApi = getLinstorAPI(storagePoolVO);

        try
        {
            ApiCallRcList answers = linstorApi.resourceDefinitionDelete(rscDefName);
            if (answers.hasError())
            {
                for (ApiCallRc answer : answers)
                {
                    logger.error(answer.getMessage());
                }
                throw new CloudRuntimeException("Linstor: Unable to delete resource definition: " + rscDefName);
            }
            logger.info("Linstor: Deleted resource {}", rscDefName);

            // LINSTOR can return success on the delete API call while the resource lingers in
            // DELETING state (peer issues, lost quorum, satellite down). Verify the resource is
            // actually gone — if not, log a WARN so operators see it. We deliberately do NOT
            // throw here: the volume is already considered gone on the CloudStack side, and
            // throwing would leave the CS DB and LINSTOR in different states.
            if (!LinstorUtil.waitForResourceDefinitionDeleted(linstorApi, rscDefName,
                    LinstorUtil.DEFAULT_RD_DELETE_VERIFY_TIMEOUT_MILLIS))
            {
                logger.warn("Linstor: resource {} still present {}ms after delete returned success — " +
                        "may be stuck in DELETING. Check the LINSTOR controller (linstor resource list) " +
                        "and clear manually if the resource has no live peers.",
                        rscDefName, LinstorUtil.DEFAULT_RD_DELETE_VERIFY_TIMEOUT_MILLIS);
            }
        } catch (ApiException apiEx)
        {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    private void deleteSnapshot(@Nonnull DataStore dataStore, @Nonnull String rscDefName, @Nonnull String snapshotName)
    {
        StoragePoolVO storagePool = _storagePoolDao.findById(dataStore.getId());
        DevelopersApi linstorApi = getLinstorAPI(storagePool);

        try
        {
            ApiCallRcList answers = linstorApi.resourceSnapshotDelete(rscDefName, snapshotName, Collections.emptyList(), null);
            if (answers.hasError())
            {
                for (ApiCallRc answer : answers)
                {
                    logger.error(answer.getMessage());
                }
                throw new CloudRuntimeException("Linstor: Unable to delete snapshot: " + rscDefName);
            }
            logger.info("Linstor: Deleted snapshot " + snapshotName + " for resource " + rscDefName);
        } catch (ApiException apiEx)
        {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    private long getCsIdForCloning(long volumeId, String cloneOf) {
        VolumeDetailVO volumeDetail = _volumeDetailsDao.findDetail(volumeId, cloneOf);

        if (volumeDetail != null && volumeDetail.getValue() != null) {
            return Long.parseLong(volumeDetail.getValue());
        }

        return Long.MIN_VALUE;
    }

    @Override
    public void deleteAsync(DataStore dataStore, DataObject dataObject, AsyncCompletionCallback<CommandResult> callback)
    {
        logger.debug("deleteAsync: " + dataObject.getType() + ";" + dataObject.getUuid());
        String errMsg = null;

        final long storagePoolId = dataStore.getId();
        final StoragePoolVO storagePool = _storagePoolDao.findById(storagePoolId);

        switch (dataObject.getType()) {
            case VOLUME:
            {
                final VolumeInfo volumeInfo = (VolumeInfo) dataObject;
                // if volume creation wasn't completely done .setPath wasn't called, so we fallback to vol.getUuid()
                final String volUuid = volumeInfo.getPath() != null ? volumeInfo.getPath() : volumeInfo.getUuid();
                final String rscName = LinstorUtil.RSC_PREFIX + volUuid;
                deleteResourceDefinition(storagePool, rscName);

                long usedBytes = storagePool.getUsedBytes();
                Long capacityIops = storagePool.getCapacityIops();

                if (capacityIops != null)
                {
                    if (volumeInfo.getMaxIops() != null)
                        capacityIops += volumeInfo.getMaxIops();
                    storagePool.setCapacityIops(Math.max(0, capacityIops));
                }

                usedBytes -= volumeInfo.getSize();
                storagePool.setUsedBytes(Math.max(0, usedBytes));

                _storagePoolDao.update(storagePoolId, storagePool);
            }
                break;
            case SNAPSHOT:
                final SnapshotInfo snapshotInfo = (SnapshotInfo) dataObject;
                final String rscName = LinstorUtil.RSC_PREFIX + snapshotInfo.getBaseVolume().getPath();
                deleteSnapshot(dataStore, rscName, getSnapshotName(snapshotInfo.getUuid()));
                long usedBytes = storagePool.getUsedBytes() - snapshotInfo.getSize();
                storagePool.setUsedBytes(Math.max(0, usedBytes));
                _storagePoolDao.update(storagePoolId, storagePool);
                break;
            default:
                errMsg = "Invalid DataObjectType (" + dataObject.getType() + ") passed to deleteAsync";
                logger.error(errMsg);
        }

        if (callback != null) {
            CommandResult result = new CommandResult();
            result.setResult(errMsg);

            callback.complete(result);
        }
    }

    private String checkLinstorAnswers(@Nonnull ApiCallRcList answers) {
        LinstorUtil.logLinstorAnswers(answers);
        return answers.stream().filter(ApiCallRc::isError).findFirst().map(ApiCallRc::getMessage).orElse(null);
    }

    private void resizeResource(DevelopersApi api, String resourceName, long sizeByte) throws ApiException {
        VolumeDefinitionModify dfm = new VolumeDefinitionModify();
        dfm.setSizeKib(sizeByte / 1024);

        ApiCallRcList answers = api.volumeDefinitionModify(resourceName, 0, dfm);
        if (answers.hasError()) {
            logger.error("Resize error: " + answers.get(0).getMessage());
            throw new CloudRuntimeException(answers.get(0).getMessage());
        } else {
            logger.info(String.format("Successfully resized %s to %d kib", resourceName, dfm.getSizeKib()));
        }
    }

    /**
     * Update resource-definitions resource-group to the correct one if it isn't already the intended.
     * @param api Linstor api
     * @param rscName resource name to check the resource group
     * @param tgtRscGrp resource group name to set
     * @throws ApiException exception if any api error occurred
     */
    private void updateRscGrpIfNecessary(DevelopersApi api, String rscName, String tgtRscGrp) throws ApiException {
        List<ResourceDefinition> rscDfns = api.resourceDefinitionList(
                Collections.singletonList(rscName), false, null, null, null);
        if (rscDfns != null && !rscDfns.isEmpty()) {
            ResourceDefinition rscDfn = rscDfns.get(0);

            if (!rscDfn.getResourceGroupName().equalsIgnoreCase(tgtRscGrp)) {
                ResourceDefinitionModify rdm = new ResourceDefinitionModify();
                rdm.setResourceGroup(tgtRscGrp);
                ApiCallRcList answers = api.resourceDefinitionModify(rscName, rdm);

                if (answers.hasError()) {
                    String bestError = LinstorUtil.getBestErrorMessage(answers);
                    logger.error("Update resource group on {} error: {}", rscName, bestError);
                    throw new CloudRuntimeException(bestError);
                } else {
                    logger.info("Successfully changed resource group to {} on {}", tgtRscGrp, rscName);
                }
            }
        }
    }

    /**
     * If a resource is cloned, all properties are cloned too, but the _cs-template-for properties,
     * should only stay on the template resource, so delete them in this method.
     * @param api
     * @param rscName
     * @throws ApiException
     */
    private void deleteTemplateForProps(
            DevelopersApi api, String rscName) throws ApiException {
        List<ResourceDefinition> rdList = api.resourceDefinitionList(
                Collections.singletonList(rscName), false, null, null, null);

        if (CollectionUtils.isNotEmpty(rdList)) {
            ResourceDefinitionModify rdm = new ResourceDefinitionModify();
            List<String> deleteProps = rdList.get(0).getProps().keySet().stream()
                    .filter(key -> key.startsWith("Aux/" + LinstorUtil.CS_TEMPLATE_FOR_PREFIX))
                    .collect(Collectors.toList());
            rdm.deleteProps(deleteProps);
            ApiCallRcList answers = api.resourceDefinitionModify(rscName, rdm);
            checkLinstorAnswers(answers);
        }
    }

    /**
     * Request the target size as part of the clone if the controller supports it.
     *
     * A clone reports COMPLETE as soon as every replica can access UpToDate data, which with
     * Clone/BalanceAfterClone is while the additional replica is still syncing. A resize issued at that
     * point is rejected with "Cannot resize volume, because we have a non-UpToDate DRBD device".
     * Controllers with REST API 1.29.1+ take the size in the clone request and grow the volume inside the
     * clone before the balance placement, so the race cannot occur. Older controllers keep the
     * clone-then-resize sequence.
     *
     * @return true if the caller still has to resize the resource after the clone finished
     */
    static boolean applyCloneSize(DevelopersApi api, ResourceDefinitionCloneRequest cloneRequest, Long sizeByte) {
        if (sizeByte == null || sizeByte <= 0) {
            return false;
        }
        if (LinstorUtil.supportsCloneVolumeSizes(api)) {
            cloneRequest.setVolumeSizes(Collections.singletonList(sizeByte / 1024));
            return false;
        }
        return true;
    }

    private String cloneResource(long csCloneId, VolumeInfo volumeInfo, StoragePoolVO storagePoolVO) {
        // get the cached template on this storage
        VMTemplateStoragePoolVO tmplPoolRef = _vmTemplatePoolDao.findByPoolTemplate(
            storagePoolVO.getId(), csCloneId, null);

        if (tmplPoolRef != null) {
            final String templateRscName;
            if (tmplPoolRef.getLocalDownloadPath() == null) {
                VMTemplateVO vmTemplateVO = _vmTemplateDao.findById(tmplPoolRef.getTemplateId());
                templateRscName = LinstorUtil.RSC_PREFIX + vmTemplateVO.getUuid();
            } else {
                templateRscName = LinstorUtil.RSC_PREFIX + tmplPoolRef.getLocalDownloadPath();
            }
            final String rscName = LinstorUtil.RSC_PREFIX + volumeInfo.getUuid();

            final DevelopersApi linstorApi = getLinstorAPI(storagePoolVO);

            try {
                ResourceDefinition templateRD = LinstorUtil.findResourceDefinition(
                        linstorApi, templateRscName, LinstorUtil.getRscGrp(storagePoolVO));
                final String cloneRes = templateRD != null ? templateRD.getName() : templateRscName;
                logger.info("Clone resource definition {} to {}", cloneRes, rscName);
                ResourceDefinitionCloneRequest cloneRequest = new ResourceDefinitionCloneRequest();
                cloneRequest.setName(rscName);
                if (volumeInfo.getPassphraseId() != null || volumeInfo.getKmsKeyId() != null) {
                    List<LayerType> encryptionLayer = LinstorUtil.getEncryptedLayerList(
                            linstorApi, LinstorUtil.getRscGrp(storagePoolVO));
                    cloneRequest.setLayerList(encryptionLayer);
                    if (volumeInfo.getPassphrase() != null) {
                        String utf8Passphrase = new String(volumeInfo.getPassphrase(), StandardCharsets.UTF_8);
                        cloneRequest.setVolumePassphrases(Collections.singletonList(utf8Passphrase));
                    }
                } else {
                    // pin the clone target to the resource group's layer stack (e.g. STORAGE on
                    // shared pools); otherwise the target can end up with a default DRBD stack
                    // that has no common clone strategy with the source
                    List<LayerType> rgLayers = LinstorUtil.getRscGrpLayerList(
                            linstorApi, LinstorUtil.getRscGrp(storagePoolVO));
                    if (!rgLayers.isEmpty()) {
                        cloneRequest.setLayerList(rgLayers);
                    }
                }
                // Shared storage pool templates are INACTIVE while unused (e.g. after a node
                // reboot) and the clone source selection skips inactive resources. Activate one
                // diskful resource and leave it active: concurrent clones share the source, so
                // deactivating after a clone would race with other clones still using it.
                final String activateNode = LinstorUtil.getDiskfulNodeToActivate(linstorApi, cloneRes);
                if (activateNode != null) {
                    logger.info("Linstor: activating template resource {} on {} for cloning",
                            cloneRes, activateNode);
                    LinstorUtil.checkLinstorAnswersThrow(linstorApi.activateRsc(cloneRes, activateNode));
                }
                final boolean resizeAfterClone = applyCloneSize(linstorApi, cloneRequest, volumeInfo.getSize());
                ResourceDefinitionCloneStarted cloneStarted = linstorApi.resourceDefinitionClone(
                    cloneRes, cloneRequest);

                LinstorUtil.checkLinstorAnswersThrow(cloneStarted.getMessages());

                if (!CloneWaiter.waitFor(linstorApi, cloneStarted)) {
                    throw new CloudRuntimeException("Clone for resource " + rscName + " failed.");
                }

                logger.info("Clone resource definition " + cloneRes + " to " + rscName + " finished");

                if (resizeAfterClone) {
                    resizeResource(linstorApi, rscName, volumeInfo.getSize());
                }

                updateRscGrpIfNecessary(linstorApi, rscName, LinstorUtil.getRscGrp(storagePoolVO));

                deleteTemplateForProps(linstorApi, rscName);
                LinstorUtil.applyAuxProps(linstorApi, rscName, volumeInfo.getName(), volumeInfo.getAttachedVmName());
                LinstorUtil.applyQoSSettings(
                        _storagePoolDao, storagePoolVO, linstorApi, rscName, volumeInfo.getMaxIops());

                return LinstorUtil.getDevicePath(linstorApi, rscName);
            } catch (ApiException apiEx) {
                logger.error("Linstor: ApiEx - " + apiEx.getMessage());
                throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
            }
        } else {
            throw new CloudRuntimeException(
                "Unable to find Linstor resource for the following template data-object ID: " + csCloneId);
        }
    }

    private ResourceDefinitionCreate createResourceDefinitionCreate(String rscName, String rscGrpName)
            throws ApiException {
        ResourceDefinitionCreate rdCreate = new ResourceDefinitionCreate();
        ResourceDefinition rd = new ResourceDefinition();
        rd.setName(rscName);
        rd.setResourceGroupName(rscGrpName);
        rdCreate.setResourceDefinition(rd);
        return rdCreate;
    }

    private String createResourceFromSnapshot(long csSnapshotId, String rscName, StoragePoolVO storagePoolVO) {
        final String rscGrp = LinstorUtil.getRscGrp(storagePoolVO);
        final DevelopersApi linstorApi = getLinstorAPI(storagePoolVO);

        SnapshotVO snapshotVO = _snapshotDao.findById(csSnapshotId);
        String snapName = LinstorUtil.RSC_PREFIX + snapshotVO.getUuid();
        VolumeVO volumeVO = _volumeDao.findById(snapshotVO.getVolumeId());
        String cloneRes = LinstorUtil.RSC_PREFIX + volumeVO.getPath();

        try
        {
            logger.debug("Create new resource definition: " + rscName);
            ResourceDefinitionCreate rdCreate = createResourceDefinitionCreate(rscName, rscGrp);
            ApiCallRcList answers = linstorApi.resourceDefinitionCreate(rdCreate);
            LinstorUtil.checkLinstorAnswersThrow(answers);

            SnapshotRestore snapshotRestore = new SnapshotRestore();
            snapshotRestore.toResource(rscName);

            logger.debug("Create new volume definition for snapshot: " + cloneRes + ":" + snapName);
            answers = linstorApi.resourceSnapshotsRestoreVolumeDefinition(cloneRes, snapName, snapshotRestore);
            LinstorUtil.checkLinstorAnswersThrow(answers);

            // restore snapshot to new resource
            logger.info("Restore resource from snapshot: " + cloneRes + ":" + snapName);
            answers = linstorApi.resourceSnapshotRestore(cloneRes, snapName, snapshotRestore);
            LinstorUtil.checkLinstorAnswersThrow(answers);

            LinstorUtil.applyAuxProps(linstorApi, rscName, volumeVO.getName(), null);
            LinstorUtil.applyQoSSettings(_storagePoolDao, storagePoolVO, linstorApi, rscName, volumeVO.getMaxIops());

            return LinstorUtil.getDevicePath(linstorApi, rscName);
        } catch (ApiException apiEx) {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    private String createVolume(VolumeInfo volumeInfo, StoragePoolVO storagePoolVO) {
        long csSnapshotId = getCsIdForCloning(volumeInfo.getId(), "cloneOfSnapshot");
        long csTemplateId = getCsIdForCloning(volumeInfo.getId(), "cloneOfTemplate");

        if (csSnapshotId > 0) {
            return createResourceFromSnapshot(csSnapshotId, LinstorUtil.RSC_PREFIX + volumeInfo.getUuid(), storagePoolVO);
        } else if (csTemplateId > 0) {
            return cloneResource(csTemplateId, volumeInfo, storagePoolVO);
        } else {
            return LinstorUtil.createResource(volumeInfo, storagePoolVO, _storagePoolDao);
        }
    }

    private void handleSnapshotDetails(long csSnapshotId, String name, String value) {
        _snapshotDetailsDao.removeDetail(csSnapshotId, name);
        SnapshotDetailsVO snapshotDetails = new SnapshotDetailsVO(csSnapshotId, name, value, false);
        _snapshotDetailsDao.persist(snapshotDetails);
    }

    private void addTempVolumeToDb(long csSnapshotId, String tempVolumeName) {
        // TEMP_VOLUME_ID is needed, to find which temporary resource should be deleted after copying it on agent side
        handleSnapshotDetails(csSnapshotId, LinstorUtil.TEMP_VOLUME_ID, LinstorUtil.RSC_PREFIX + tempVolumeName);
        // the iqn will be used on the agent side to copy from, even though linstor doesn't have anything to do with IQN
        handleSnapshotDetails(csSnapshotId, DiskTO.IQN, tempVolumeName);
    }

    private void removeTempVolumeFromDb(long csSnapshotId) {
        SnapshotDetailsVO snapshotDetails = _snapshotDetailsDao.findDetail(csSnapshotId, LinstorUtil.TEMP_VOLUME_ID);

        if (snapshotDetails == null || snapshotDetails.getValue() == null) {
            throw new CloudRuntimeException(
                "'removeTempVolumeId' should not be invoked unless " + LinstorUtil.TEMP_VOLUME_ID + " exists.");
        }

        String originalVolumeId = snapshotDetails.getValue();

        handleSnapshotDetails(csSnapshotId, LinstorUtil.TEMP_VOLUME_ID, originalVolumeId);

        _snapshotDetailsDao.remove(snapshotDetails.getId());
    }

    private void createVolumeFromSnapshot(SnapshotInfo snapshotInfo, StoragePoolVO storagePoolVO) {
        long csSnapshotId = snapshotInfo.getId();

        SnapshotDetailsVO snapshotDetails = _snapshotDetailsDao.findDetail(csSnapshotId, "tempVolume");

        if (snapshotDetails != null && snapshotDetails.getValue() != null &&
            snapshotDetails.getValue().equalsIgnoreCase("create"))
        {
            final String csName = "Temp-" + snapshotInfo.getUuid();
            final String tempRscName = LinstorUtil.RSC_PREFIX + csName;
            createResourceFromSnapshot(csSnapshotId, tempRscName, storagePoolVO);

            logger.debug("Temp resource created: " + tempRscName);
            addTempVolumeToDb(csSnapshotId, csName);
        }
        else if (snapshotDetails != null && snapshotDetails.getValue() != null &&
            snapshotDetails.getValue().equalsIgnoreCase("delete"))
        {
            snapshotDetails = _snapshotDetailsDao.findDetail(csSnapshotId, LinstorUtil.TEMP_VOLUME_ID);

            deleteResourceDefinition(storagePoolVO, snapshotDetails.getValue());

            logger.debug("Temp resource deleted: " + snapshotDetails.getValue());
            removeTempVolumeFromDb(csSnapshotId);
        }
        else {
            throw new CloudRuntimeException("Invalid state in 'createVolumeFromSnapshot(SnapshotInfo, StoragePoolVO)'");
        }
    }

    @Override
    public void createAsync(DataStore dataStore, DataObject vol, AsyncCompletionCallback<CreateCmdResult> callback)
    {
        String devPath = null;
        String errMsg = null;
        StoragePoolVO storagePool = _storagePoolDao.findById(dataStore.getId());

        try
        {
            switch (vol.getType())
            {
                case VOLUME:
                    VolumeInfo volumeInfo = (VolumeInfo) vol;
                    VolumeVO volume = _volumeDao.findById(volumeInfo.getId());
                    logger.debug("createAsync - creating volume");
                    devPath = createVolume(volumeInfo, storagePool);
                    volume.setFolder("/dev/");
                    volume.setPoolId(storagePool.getId());
                    volume.setPoolType(storagePool.getPoolType());
                    volume.setUuid(vol.getUuid());
                    volume.setPath(vol.getUuid());

                    _volumeDao.update(volume.getId(), volume);
                    break;
                case SNAPSHOT:
                    logger.debug("createAsync - SNAPSHOT");
                    createVolumeFromSnapshot((SnapshotInfo) vol, storagePool);
                    break;
                case TEMPLATE:
                    errMsg = "creating template - not supported";
                    logger.error("createAsync - " + errMsg);
                    break;
                default:
                    errMsg = "Invalid DataObjectType (" + vol.getType() + ") passed to createAsync";
                    logger.error(errMsg);
            }
        } catch (Exception ex)
        {
            errMsg = ex.getMessage();

            logger.error("createAsync: " + errMsg);
            if (callback == null)
            {
                throw ex;
            }
        }

        if (callback != null)
        {
            CreateCmdResult result = new CreateCmdResult(devPath, new Answer(null, errMsg == null, errMsg));
            result.setResult(errMsg);
            callback.complete(result);
        }
    }

    private String revertSnapshotFromImageStore(
        final SnapshotInfo snapshot,
        final VolumeInfo volumeInfo,
        final DevelopersApi linstorApi,
        final String rscName)
    throws ApiException {
        String resultMsg = null;
        String value = _configDao.getValue(Config.BackupSnapshotWait.toString());
        int _backupsnapshotwait = NumbersUtil.parseInt(
            value, Integer.parseInt(Config.BackupSnapshotWait.getDefaultValue()));

        LinstorRevertBackupSnapshotCommand cmd = new LinstorRevertBackupSnapshotCommand(
            snapshot.getTO(),
            volumeInfo.getTO(),
            _backupsnapshotwait,
            VirtualMachineManager.ExecuteInSequence.value());

        final StoragePool pool = (StoragePool) volumeInfo.getDataStore();
        Host diskfulHost = getDiskfulHost(linstorApi, pool, rscName);
        Answer answer;
        if (diskfulHost != null) {
            answer = sendWithRscActivated(linstorApi, rscName, diskfulHost, cmd);
        } else {
            Optional<RemoteHostEndPoint> optEP = getLinstorEP(linstorApi, pool, rscName);
            if (optEP.isEmpty()) {
                return "Unable to get matching Linstor endpoint.";
            }
            answer = optEP.get().sendMessage(cmd);
        }
        if (!answer.getResult()) {
            resultMsg = answer.getDetails();
        }
        return resultMsg;
    }

    private String doRevertSnapshot(final SnapshotInfo snapshot, final VolumeInfo volumeInfo) {
        final StoragePool pool = (StoragePool) volumeInfo.getDataStore();
        final DevelopersApi linstorApi = getLinstorAPI(pool);
        final String rscName = LinstorUtil.RSC_PREFIX + volumeInfo.getPath();
        String resultMsg;
        try {
            if (snapshot.getDataStore().getRole() == DataStoreRole.Primary) {
                final String snapName = LinstorUtil.RSC_PREFIX + snapshot.getUuid();

                ApiCallRcList answers = linstorApi.resourceSnapshotRollback(rscName, snapName, new SnapshotRollback());
                resultMsg = checkLinstorAnswers(answers);
            } else if (snapshot.getDataStore().getRole() == DataStoreRole.Image) {
                resultMsg = revertSnapshotFromImageStore(snapshot, volumeInfo, linstorApi, rscName);
            } else {
                resultMsg = "Linstor: Snapshot revert datastore not supported";
            }
        } catch (ApiException apiEx) {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            resultMsg = apiEx.getBestMessage();
        }

        return resultMsg;
    }

    @Override
    public void revertSnapshot(
        SnapshotInfo snapshot,
        SnapshotInfo snapshotOnPrimaryStore,
        AsyncCompletionCallback<CommandResult> callback)
    {
        logger.debug("Linstor: revertSnapshot");
        final VolumeInfo volumeInfo = snapshot.getBaseVolume();
        VolumeVO volumeVO = _volumeDao.findById(volumeInfo.getId());
        if (volumeVO == null || volumeVO.getRemoved() != null) {
            CommandResult commandResult = new CommandResult();
            commandResult.setResult("The volume that the snapshot belongs to no longer exists.");
            callback.complete(commandResult);
            return;
        }

        String resultMsg = doRevertSnapshot(snapshot, volumeInfo);

        if (callback != null)
        {
            CommandResult result = new CommandResult();
            result.setResult(resultMsg);
            callback.complete(result);
        }
    }

    private static boolean canCopySnapshotToVolumeCond(DataObject srcData, DataObject dstData) {
        return srcData.getType() == DataObjectType.SNAPSHOT && dstData.getType() == DataObjectType.VOLUME
            && srcData.getDataStore().getRole() == DataStoreRole.Primary
            && dstData.getDataStore().getRole() == DataStoreRole.Primary
            && srcData.getDataStore().getId() == dstData.getDataStore().getId();
    }

    private static boolean canCopySnapshotCond(DataObject srcData, DataObject dstData) {
        return srcData.getType() == DataObjectType.SNAPSHOT && dstData.getType() == DataObjectType.SNAPSHOT
            && (dstData.getDataStore().getRole() == DataStoreRole.Image
            || dstData.getDataStore().getRole() == DataStoreRole.ImageCache);
    }

    private static boolean canCopyTemplateCond(DataObject srcData, DataObject dstData) {
        return srcData.getType() == DataObjectType.TEMPLATE && dstData.getType() == DataObjectType.TEMPLATE
            && dstData.getDataStore().getRole() == DataStoreRole.Primary
            && (srcData.getDataStore().getRole() == DataStoreRole.Image
            || srcData.getDataStore().getRole() == DataStoreRole.ImageCache);
    }

    private static boolean canCopyVolumeCond(DataObject srcData, DataObject dstData) {
        // Volume download from Linstor primary storage
        return srcData.getType() == DataObjectType.VOLUME
                && (dstData.getType() == DataObjectType.VOLUME || dstData.getType() == DataObjectType.TEMPLATE)
                && srcData.getDataStore().getRole() == DataStoreRole.Primary
                && (dstData.getDataStore().getRole() == DataStoreRole.Image
                || dstData.getDataStore().getRole() == DataStoreRole.ImageCache);
    }

    @Override
    public boolean canCopy(DataObject srcData, DataObject dstData)
    {
        logger.debug("LinstorPrimaryDataStoreDriverImpl.canCopy: " + srcData.getType() + " -> " + dstData.getType());

        if (canCopySnapshotToVolumeCond(srcData, dstData)) {
            StoragePoolVO storagePool = _storagePoolDao.findById(srcData.getDataStore().getId());
            return storagePool.getStorageProviderName().equals(LinstorUtil.PROVIDER_NAME);
        } else if (canCopySnapshotCond(srcData, dstData)) {
            SnapshotInfo sinfo = (SnapshotInfo) srcData;
            VolumeInfo volume = sinfo.getBaseVolume();
            StoragePoolVO storagePool = _storagePoolDao.findById(volume.getPoolId());
            return storagePool.getStorageProviderName().equals(LinstorUtil.PROVIDER_NAME);
        } else if (canCopyTemplateCond(srcData, dstData)) {
            TemplateInfo tInfo = (TemplateInfo) dstData;
            StoragePoolVO storagePoolVO = _storagePoolDao.findById(dstData.getDataStore().getId());
            return storagePoolVO != null
                && storagePoolVO.getPoolType() == Storage.StoragePoolType.Linstor
                && tInfo.getSize() != null;
        } else if (canCopyVolumeCond(srcData, dstData)) {
            VolumeInfo srcVolInfo = (VolumeInfo) srcData;
            StoragePoolVO storagePool = _storagePoolDao.findById(srcVolInfo.getPoolId());
            return storagePool.getStorageProviderName().equals(LinstorUtil.PROVIDER_NAME);
        }
        return false;
    }

    private CopyCommandResult copySnapshotToVolume(SnapshotInfo snapshotInfo, VolumeInfo volumeInfo) {
        StoragePoolVO storagePoolVO = _storagePoolDao.findById(snapshotInfo.getDataStore().getId());
        String rscName = LinstorUtil.RSC_PREFIX + volumeInfo.getUuid();
        createResourceFromSnapshot(snapshotInfo.getId(), rscName, storagePoolVO);

        VolumeObjectTO volumeTO = (VolumeObjectTO) volumeInfo.getTO();
        volumeTO.setPath(volumeInfo.getUuid());
        volumeTO.setSize(volumeInfo.getSize());

        return new CopyCommandResult(null, new CopyCmdAnswer(volumeTO));
    }

    @Override
    public void copyAsync(DataObject srcData, DataObject dstData, AsyncCompletionCallback<CopyCommandResult> callback)
    {
        logger.debug("LinstorPrimaryDataStoreDriverImpl.copyAsync: "
            + srcData.getType() + " -> " + dstData.getType());

        final CopyCommandResult res;
        if (canCopySnapshotToVolumeCond(srcData, dstData)) {
            res = copySnapshotToVolume((SnapshotInfo) srcData, (VolumeInfo) dstData);
        } else if (canCopySnapshotCond(srcData, dstData)) {
            String errMsg = null;
            Answer answer = copySnapshot(srcData, dstData);
            if (answer != null && !answer.getResult()) {
                errMsg = answer.getDetails();
            } else {
                // delete primary storage snapshot
                SnapshotInfo sinfo = (SnapshotInfo) srcData;
                VolumeInfo volume = sinfo.getBaseVolume();
                deleteSnapshot(
                    srcData.getDataStore(),
                    LinstorUtil.RSC_PREFIX + volume.getPath(),
                    LinstorUtil.RSC_PREFIX + sinfo.getUuid());
            }
            res = new CopyCommandResult(null, answer);
            res.setResult(errMsg);
        } else if (canCopyTemplateCond(srcData, dstData)) {
            Answer answer = copyTemplate(srcData, dstData);
            res = new CopyCommandResult(null, answer);
        } else if (canCopyVolumeCond(srcData, dstData)) {
            Answer answer = copyVolume(srcData, dstData);
            res = new CopyCommandResult(null, answer);
        } else {
            throw new CloudRuntimeException("Not implemented for Linstor primary storage.");
        }
        callback.complete(res);
    }

    private Host getEnabledClusterHost(StoragePool storagePool, List<String> linstorNodeNames) {
        List<HostVO> csHosts;
        if (storagePool.getClusterId() != null) {
            csHosts = _hostDao.findByClusterId(storagePool.getClusterId());
        } else {
            csHosts = _hostDao.findByDataCenterId(storagePool.getDataCenterId());
        }
        Collections.shuffle(csHosts); // so we do not always pick the same host for operations
        for (HostVO host : csHosts) {
            if (host.getResourceState() == ResourceState.Enabled &&
                    host.getStatus() == Status.Up &&
                    linstorNodeNames.contains(host.getName())) {
                return host;
            }
        }
        return null;
    }

    /**
     * Tries to get a Linstor cloudstack end point, that is at least diskless.
     *
     * @param api Linstor java api object
     * @param rscName resource name to make available on node
     * @return Optional RemoteHostEndPoint if one could get found.
     * @throws ApiException
     */
    private Optional<RemoteHostEndPoint> getLinstorEP(DevelopersApi api, StoragePool storagePool, String rscName)
            throws ApiException {
        List<String> linstorNodeNames = LinstorUtil.getLinstorNodeNames(api);
        Host host = getEnabledClusterHost(storagePool, linstorNodeNames);
        if (host != null) {
            logger.info("Linstor: Make resource {} available on node {} ...", rscName, host.getName());
            ApiCallRcList answers = api.resourceMakeAvailableOnNode(
                    rscName, host.getName(), new ResourceMakeAvailable());
            if (answers.hasError()) {
                logger.error("Linstor: Unable to make resource {} on node {} available: {}",
                        rscName, host.getName(), LinstorUtil.getBestErrorMessage(answers));
                return Optional.empty();
            } else {
                return Optional.of(RemoteHostEndPoint.getHypervisorHostEndPoint(host));
            }
        }

        logger.error("Linstor: Couldn't create a resource on any cloudstack host.");
        return Optional.empty();
    }

    /**
     * The enabled host with the best suited diskful copy of the resource, null if there is none.
     */
    protected Host getDiskfulHost(DevelopersApi api, StoragePool storagePool, String rscName) throws ApiException {
        // Take the first diskful copy whose host can be used: the copies are ordered by how
        // suited they are (in use, then active, then inactive), and for shared storage pools
        // only the active node may be read, so the order must not be broken here.
        for (com.linbit.linstor.api.model.StoragePool linSP
                : LinstorUtil.getDiskfulStoragePoolsByPreference(api, rscName)) {
            Host host = getEnabledClusterHost(storagePool, Collections.singletonList(linSP.getNodeName()));
            if (host != null) {
                return host;
            }
            logger.debug("Linstor: no usable cloudstack host for diskful node {}, trying next copy",
                    linSP.getNodeName());
        }
        logger.error("Linstor: No diskful host found.");
        return null;
    }

    /**
     * Send the given command to the host, temporarily activating the resource there if it is
     * inactive (e.g. a shared storage pool resource of a stopped VM). Activation goes through
     * the Linstor controller, so the shared-space activation lock is honored; the agent itself
     * must only activate/deactivate the snapshot LV, never the resource.
     */
    private Answer sendWithRscActivated(DevelopersApi api, String rscName, Host host, CopyCommand cmd)
            throws ApiException {
        boolean activated = false;
        if (LinstorUtil.isResourceInactiveOnNode(api, rscName, host.getName())) {
            ApiCallRcList answers = api.activateRsc(rscName, host.getName());
            if (answers.hasError()) {
                throw new CloudRuntimeException(String.format(
                        "Linstor: Unable to activate resource %s on node %s: %s",
                        rscName, host.getName(), LinstorUtil.getBestErrorMessage(answers)));
            }
            activated = true;
        }
        try {
            return RemoteHostEndPoint.getHypervisorHostEndPoint(host).sendMessage(cmd);
        } finally {
            if (activated) {
                ApiCallRcList answers = api.deactivateRsc(rscName, host.getName());
                if (answers.hasError()) {
                    // don't fail the copy over cleanup, but a stray active resource on a shared
                    // storage pool must be visible in the logs
                    logger.error("Linstor: Unable to deactivate resource {} on node {}: {}",
                            rscName, host.getName(), LinstorUtil.getBestErrorMessage(answers));
                }
            }
        }
    }

    private String restoreResourceFromSnapshot(
            DevelopersApi api,
            StoragePoolVO storagePoolVO,
            String rscName,
            String snapshotName,
            String restoredName) throws ApiException {
        final String rscGrp = LinstorUtil.getRscGrp(storagePoolVO);
        // try to delete -rst resource, could happen if the copy failed and noone deleted it.
        deleteResourceDefinition(storagePoolVO, restoredName);
        ResourceDefinitionCreate rdc = createResourceDefinitionCreate(restoredName, rscGrp);
        api.resourceDefinitionCreate(rdc);

        SnapshotRestore sr = new SnapshotRestore();
        sr.toResource(restoredName);
        api.resourceSnapshotsRestoreVolumeDefinition(rscName, snapshotName, sr);

        api.resourceSnapshotRestore(rscName, snapshotName, sr);

        return LinstorUtil.getDevicePath(api, restoredName);
    }

    /**
     * Updates the template_spool_ref DB entry to indicate that this template was fully downloaded and is ready.
     * @param templateId
     * @param destTemplateInfoUuid
     * @param destDataStoreId
     * @param templateSize
     */
    private void updateTemplateSpoolRef(
            long templateId, String destTemplateInfoUuid, long destDataStoreId, long templateSize) {
        VMTemplateStoragePoolVO destVolumeTemplateStoragePoolVO = _vmTemplatePoolDao.findByPoolTemplate(
                destDataStoreId, templateId, null);
        if (destVolumeTemplateStoragePoolVO == null) {
            throw new CloudRuntimeException(
                    String.format("Unable to find template_spool_ref entry for pool_id %d and template_id %d",
                            destDataStoreId, templateId));
        }
        destVolumeTemplateStoragePoolVO.setDownloadPercent(100);
        destVolumeTemplateStoragePoolVO.setDownloadState(VMTemplateStorageResourceAssoc.Status.DOWNLOADED);
        destVolumeTemplateStoragePoolVO.setState(ObjectInDataStoreStateMachine.State.Ready);
        destVolumeTemplateStoragePoolVO.setTemplateSize(templateSize);
        destVolumeTemplateStoragePoolVO.setLocalDownloadPath(destTemplateInfoUuid);
        destVolumeTemplateStoragePoolVO.setInstallPath(destTemplateInfoUuid);
        _vmTemplatePoolDao.persist(destVolumeTemplateStoragePoolVO);
    }

    private Answer copyTemplate(DataObject srcData, DataObject dstData) {
        TemplateInfo tInfo = (TemplateInfo) dstData;
        final StoragePoolVO pool = _storagePoolDao.findById(dstData.getDataStore().getId());
        final DevelopersApi api = getLinstorAPI(pool);
        Pair<String, Boolean> crResult = LinstorUtil.createResourceBase(
            LinstorUtil.RSC_PREFIX + dstData.getUuid(),
            tInfo.getSize(),
            tInfo.getName(),
            "",
            null,
            null,
            api,
            LinstorUtil.getRscGrp(pool),
            pool.getId(),
            true,
            false);

        Answer answer;
        boolean newRscCreated = crResult.second();
        if (newRscCreated) {
            String newRscName = crResult.first();
            int nMaxExecutionMinutes = NumbersUtil.parseInt(
                    _configDao.getValue(Config.SecStorageCmdExecutionTimeMax.key()), 30);
            CopyCommand cmd = new CopyCommand(
                    srcData.getTO(),
                    dstData.getTO(),
                    nMaxExecutionMinutes * 60 * 1000,
                    VirtualMachineManager.ExecuteInSequence.value());

            try {
                Optional<RemoteHostEndPoint> optEP = getLinstorEP(api, pool, newRscName);
                if (optEP.isPresent()) {
                    answer = optEP.get().sendMessage(cmd);
                } else {
                    deleteResourceDefinition(pool, newRscName);
                    throw new CloudRuntimeException("Unable to get matching Linstor endpoint.");
                }
            } catch (ApiException exc) {
                logger.error("copy template failed: ", exc);
                deleteResourceDefinition(pool, newRscName);
                throw new CloudRuntimeException(exc.getBestMessage());
            }
        } else {
            updateTemplateSpoolRef(dstData.getId(), tInfo.getUuid(), dstData.getDataStore().getId(), srcData.getSize());
            answer = new Answer(new CopyCmdAnswer(dstData.getTO()));
        }
        return answer;
    }

    private Answer copyVolume(DataObject srcData, DataObject dstData) {
        VolumeInfo srcVolInfo = (VolumeInfo) srcData;
        final StoragePoolVO pool = _storagePoolDao.findById(srcVolInfo.getDataStore().getId());
        final DevelopersApi api = getLinstorAPI(pool);
        final String rscName = LinstorUtil.RSC_PREFIX + srcVolInfo.getPath();

        VolumeObjectTO to = (VolumeObjectTO) srcVolInfo.getTO();
        // patch source format
        // Linstor volumes are stored as RAW, but we can't set the correct format as RAW (we use QCOW2)
        // otherwise create template from snapshot won't work, because this operation
        // uses the format of the base volume and we backup snapshots as QCOW2
        // https://github.com/apache/cloudstack/pull/8802#issuecomment-2024019927
        to.setFormat(Storage.ImageFormat.RAW);
        int nMaxExecutionSeconds = NumbersUtil.parseInt(
                _configDao.getValue(Config.CopyVolumeWait.key()), 10800);
        CopyCommand cmd = new CopyCommand(
                to,
                dstData.getTO(),
                nMaxExecutionSeconds,
                VirtualMachineManager.ExecuteInSequence.value());
        Answer answer;

        try {
            Optional<RemoteHostEndPoint> optEP = getLinstorEP(api, pool, rscName);
            if (optEP.isPresent()) {
                answer = optEP.get().sendMessage(cmd);
            }
            else {
                throw new CloudRuntimeException("Unable to get matching Linstor endpoint.");
            }
        } catch (ApiException exc) {
            logger.error("copy volume failed: ", exc);
            throw new CloudRuntimeException(exc.getBestMessage());
        }
        return answer;
    }

    /**
     * Create a temporary resource from the snapshot to backup, so we can copy the data on a diskless agent
     * @param api Linstor Developer api object
     * @param pool StoragePool this resource resides on
     * @param rscName rscName of the snapshotted resource
     * @param snapshotName Name of the snapshot to copy from
     * @param snapshotObject snapshot object of the origCmd, so the path can be modified
     * @param origCmd original LinstorBackupSnapshotCommand that needs to have a patched path
     * @return answer from agent operation
     * @throws ApiException if any Linstor api operation fails
     */
    private Answer copyFromTemporaryResource(
            DevelopersApi api,
            StoragePoolVO pool,
            String rscName,
            String snapshotName,
            SnapshotObject snapshotObject,
            CopyCommand origCmd)
            throws ApiException {
        Answer answer;
        String restoreName = rscName + "-rst";
        try {
            String devName = restoreResourceFromSnapshot(api, pool, rscName, snapshotName, restoreName);

            Optional<RemoteHostEndPoint> optEPAny = getLinstorEP(api, pool, restoreName);
            if (optEPAny.isPresent()) {
                // patch the src device path to the temporary linstor resource
                snapshotObject.setPath(devName);
                origCmd.setSrcTO(snapshotObject.getTO());
                answer = optEPAny.get().sendMessage(origCmd);
            } else {
                throw new CloudRuntimeException("Unable to get matching Linstor endpoint.");
            }
        } finally {
            // delete the temporary resource, noop if already gone
            api.resourceDefinitionDelete(restoreName);
        }
        return answer;
    }

    /**
     * vmsnapshots don't have our typical snapshot path set
     * instead the path is the internal snapshot name e.g.: {vm}_VS_{datestr}
     * we have to find out and modify the path here before
     * @return the original snapshotObject.getPath()
     */
    private String setCorrectSnapshotPath(DevelopersApi api, String rscName, SnapshotObject snapshotObject)
            throws ApiException {
        String originalPath = LinstorUtil.RSC_PREFIX + snapshotObject.getUuid();
        if (!(snapshotObject.getPath().startsWith("/dev/mapper/") ||
                snapshotObject.getPath().startsWith("zfs://"))) {
            originalPath = snapshotObject.getPath();
            com.linbit.linstor.api.model.StoragePool linStoragePool =
                    LinstorUtil.getDiskfulStoragePool(api, rscName);
            if (linStoragePool == null) {
                throw new CloudRuntimeException("Linstor: Unable to find storage pool for resource " + rscName);
            }
            final String path = LinstorUtil.getSnapshotPath(linStoragePool, rscName, snapshotObject.getPath());
            snapshotObject.setPath(path);
        }
        return originalPath;
    }

    protected Answer copySnapshot(DataObject srcData, DataObject destData) {
        String value = _configDao.getValue(Config.BackupSnapshotWait.toString());
        int _backupsnapshotwait = NumbersUtil.parseInt(
            value, Integer.parseInt(Config.BackupSnapshotWait.getDefaultValue()));

        SnapshotObject snapshotObject = (SnapshotObject)srcData;
        final StoragePoolVO pool = _storagePoolDao.findById(srcData.getDataStore().getId());
        final DevelopersApi api = getLinstorAPI(pool);

        // For encrypted volumes Linstor adds a LUKS layer (DRBD -> LUKS -> STORAGE). The storage
        // layer snapshot device (getSnapshotPath) therefore only exposes the raw LUKS ciphertext,
        // while restore writes onto the decrypted DRBD device (/dev/drbd/by-res/.../0). Backing up
        // the ciphertext and writing it back to the decrypted layer corrupts the volume (and the
        // shrink to the net volume size would even truncate the ciphertext). So for encrypted
        // volumes we never read the storage snapshot directly: restore the snapshot into a temporary
        // resource and back up its decrypted DRBD device instead, symmetric to the restore path.
        final boolean encrypted = snapshotObject.getBaseVolume().getPassphraseId() != null;

        SnapshotDataStoreVO destRef = _snapshotStoreDao.findByStoreSnapshot(
            destData.getDataStore().getRole(), destData.getDataStore().getId(), destData.getId());
        // encrypted volumes are always backed up as full copies: an incremental rebase would need
        // the LUKS secret for both the delta and the backing file
        String parentPath = encrypted ? null : getIncrementalParentPath(destRef);
        boolean fullSnapshot = parentPath == null;

        Map<String, String> options = new HashMap<>();
        options.put("fullSnapshot", fullSnapshot + "");
        if (parentPath != null) {
            options.put(LinstorBackupSnapshotCommand.OPTION_PARENT_PATH, parentPath);
        }
        options.put(SnapshotInfo.BackupSnapshotAfterTakingSnapshot.key(),
            String.valueOf(SnapshotInfo.BackupSnapshotAfterTakingSnapshot.value()));
        options.put("volumeSize", snapshotObject.getBaseVolume().getSize() + "");

        try {
            final String rscName = LinstorUtil.RSC_PREFIX + snapshotObject.getBaseVolume().getPath();
            String snapshotName = setCorrectSnapshotPath(api, rscName, snapshotObject);

            CopyCommand cmd = new LinstorBackupSnapshotCommand(
                snapshotObject.getTO(),
                destData.getTO(),
                _backupsnapshotwait,
                VirtualMachineManager.ExecuteInSequence.value());
            cmd.setOptions(options);

            Host diskfulHost = encrypted ? null : getDiskfulHost(api, pool, rscName);
            Answer answer;
            if (diskfulHost != null) {
                answer = sendWithRscActivated(api, rscName, diskfulHost, cmd);
            } else {
                logger.debug("No diskfull endpoint used to copy image (encrypted={}), using temporary resource",
                    encrypted);
                answer = copyFromTemporaryResource(api, pool, rscName, snapshotName, snapshotObject, cmd);
            }
            if (answer != null && answer.getResult()) {
                clearChainParentIfFullCopy(destRef, answer);
            }
            return answer;
        } catch (Exception e) {
            logger.debug("copy snapshot failed, please cleanup snapshot manually: ", e);
            throw new CloudRuntimeException(e.toString());
        }

    }

    /**
     * Returns the secondary storage install path of the parent snapshot to build an incremental
     * (content-diff) backup against, or null if a full backup has to be taken. The parent link on the
     * destination store ref was set at allocation time (honoring end_of_chain and kvm.incremental.snapshot).
     */
    protected String getIncrementalParentPath(SnapshotDataStoreVO destRef) {
        if (destRef == null || destRef.getParentSnapshotId() <= 0) {
            return null;
        }
        if (!LinstorConfigurationManager.BackupSnapshots.value()) {
            // snapshots-kept-on-primary mode: copies to secondary are only temporary (template from
            // snapshot, extract, cross-zone copy) and their refs get expunged after use. A delta
            // against such a parent would be left with a dangling backing file, so always copy full.
            logger.debug("{} is disabled, taking full backup of snapshot {}",
                LinstorConfigurationManager.BackupSnapshots.key(), destRef.getSnapshotId());
            return null;
        }
        SnapshotDataStoreVO parentRef = _snapshotStoreDao.findByStoreSnapshot(
            destRef.getRole(), destRef.getDataStoreId(), destRef.getParentSnapshotId());
        if (parentRef == null || parentRef.getInstallPath() == null
                || parentRef.getState() != ObjectInDataStoreStateMachine.State.Ready) {
            logger.debug("Parent snapshot {} of snapshot {} not ready on store, taking full backup instead",
                destRef.getParentSnapshotId(), destRef.getSnapshotId());
            return null;
        }
        if (parentRef.getSize() != destRef.getSize()) {
            // volume was resized between the two snapshots; the delta would need to cover the size
            // change through beyond-EOF backing semantics, take a full backup instead
            logger.debug("Parent snapshot {} has a different volume size than snapshot {} ({} != {}), taking full backup instead",
                destRef.getParentSnapshotId(), destRef.getSnapshotId(), parentRef.getSize(), destRef.getSize());
            return null;
        }
        return parentRef.getInstallPath();
    }

    /**
     * The parent link is only valid if the backup really was written as a delta of the parent file.
     * If a full copy was made instead (encrypted volume, missing/unready parent or agent-side
     * fallback), drop the link so chain bookkeeping (delete ordering, chain length, flattening)
     * matches what is on disk.
     */
    protected void clearChainParentIfFullCopy(SnapshotDataStoreVO destRef, Answer answer) {
        if (destRef == null || destRef.getParentSnapshotId() <= 0) {
            return;
        }
        boolean deltaWritten = false;
        if (answer instanceof CopyCmdAnswer) {
            DataTO newData = ((CopyCmdAnswer) answer).getNewData();
            deltaWritten = newData instanceof SnapshotObjectTO && ((SnapshotObjectTO) newData).isKvmIncrementalSnapshot();
        }
        if (!deltaWritten) {
            logger.debug("Snapshot {} was backed up as a full copy, clearing its chain parent {}",
                destRef.getSnapshotId(), destRef.getParentSnapshotId());
            destRef.setParentSnapshotId(0);
            _snapshotStoreDao.update(destRef.getId(), destRef);
        }
    }

    @Override
    public void copyAsync(DataObject srcData, DataObject destData, Host destHost, AsyncCompletionCallback<CopyCommandResult> callback)
    {
        // as long as canCopy is false, this isn't called
        logger.debug("Linstor: copyAsync with host");
        copyAsync(srcData, destData, callback);
    }

    private CreateCmdResult notifyResize(
        VolumeObject vol,
        long oldSize,
        ResizeVolumePayload resizeParameter)
    {
        StoragePool pool = (StoragePool) vol.getDataStore();

        ResizeVolumeCommand resizeCmd =
            new ResizeVolumeCommand(vol.getPath(), new StorageFilerTO(pool), oldSize, resizeParameter.newSize, resizeParameter.shrinkOk,
                resizeParameter.instanceName, null);
        CreateCmdResult result = new CreateCmdResult(null, null);
        try {
            ResizeVolumeAnswer answer = (ResizeVolumeAnswer) _storageMgr.sendToPool(pool, resizeParameter.hosts, resizeCmd);
            if (answer != null && answer.getResult()) {
                logger.debug("Resize: notified hosts");
            } else if (answer != null) {
                result.setResult(answer.getDetails());
            } else {
                logger.debug("return a null answer, mark it as failed for unknown reason");
                result.setResult("return a null answer, mark it as failed for unknown reason");
            }

        } catch (Exception e) {
            logger.debug("sending resize command failed", e);
            result.setResult(e.toString());
        }

        return result;
    }

    @Override
    public void resize(DataObject data, AsyncCompletionCallback<CreateCmdResult> callback)
    {
        final VolumeObject vol = (VolumeObject) data;
        final StoragePoolVO pool = _storagePoolDao.findById(data.getDataStore().getId());
        final DevelopersApi api = getLinstorAPI(pool);
        final ResizeVolumePayload resizeParameter = (ResizeVolumePayload) vol.getpayload();

        final String rscName = LinstorUtil.RSC_PREFIX + vol.getPath();
        final long oldSize = vol.getSize();

        String errMsg = null;
        VolumeDefinitionModify dfm = new VolumeDefinitionModify();
        dfm.setSizeKib(resizeParameter.newSize / 1024);
        try
        {
            resizeResource(api, rscName, resizeParameter.newSize);

            LinstorUtil.applyQoSSettings(_storagePoolDao, pool, api, rscName, resizeParameter.newMaxIops);
            {
                final VolumeVO volume = _volumeDao.findById(vol.getId());
                volume.setMinIops(resizeParameter.newMinIops);
                volume.setMaxIops(resizeParameter.newMaxIops);
                volume.setSize(resizeParameter.newSize);
                _volumeDao.update(volume.getId(), volume);
            }
        } catch (ApiException apiExc)
        {
            logger.error(apiExc);
            errMsg = apiExc.getBestMessage();
        }

        CreateCmdResult result;
        if (errMsg != null) {
            result = new CreateCmdResult(null, new Answer(null, false, errMsg));
            result.setResult(errMsg);
        } else {
            // notify guests
            result = notifyResize(vol, oldSize, resizeParameter);
        }

        callback.complete(result);
    }

    @Override
    public void handleQualityOfServiceForVolumeMigration(
        VolumeInfo volumeInfo,
        QualityOfServiceState qualityOfServiceState)
    {
        logger.debug("Linstor: handleQualityOfServiceForVolumeMigration");
    }

    private Answer createAnswerAndPerstistDetails(DevelopersApi api, SnapshotInfo snapshotInfo, String rscName)
        throws ApiException {
        SnapshotObjectTO snapshotTO = (SnapshotObjectTO)snapshotInfo.getTO();
        com.linbit.linstor.api.model.StoragePool linStoragePool = LinstorUtil.getDiskfulStoragePool(api, rscName);
        if (linStoragePool == null) {
            throw new CloudRuntimeException("Linstor: Unable to find storage pool for resource " + rscName);
        }

        final String path = LinstorUtil.getSnapshotPath(linStoragePool, rscName, LinstorUtil.RSC_PREFIX + snapshotInfo.getUuid());
        snapshotTO.setPath(path);
        SnapshotDetailsVO details = new SnapshotDetailsVO(
            snapshotInfo.getId(), snapshotInfo.getUuid(), path, false);
        _snapshotDetailsDao.persist(details);

        return new CreateObjectAnswer(snapshotTO);
    }

    @Override
    public void takeSnapshot(SnapshotInfo snapshotInfo, AsyncCompletionCallback<CreateCmdResult> callback)
    {
        logger.debug(String.format("Linstor: takeSnapshot with snapshot: %s", snapshotInfo.getSnapshotVO()));

        final VolumeInfo volumeInfo = snapshotInfo.getBaseVolume();
        final VolumeVO volumeVO = _volumeDao.findById(volumeInfo.getId());

        long storagePoolId = volumeVO.getPoolId();
        final StoragePoolVO storagePool = _storagePoolDao.findById(storagePoolId);
        final DevelopersApi api = getLinstorAPI(storagePool);
        final String rscName = LinstorUtil.RSC_PREFIX + volumeVO.getPath();

        Snapshot snapshot = new Snapshot();
        snapshot.setName(getSnapshotName(snapshotInfo.getUuid()));

        CreateCmdResult result;
        try
        {
            ApiCallRcList answers = api.resourceSnapshotCreate(rscName, snapshot);

            if (answers.hasError())
            {
                final String errMsg = answers.get(0).getMessage();
                logger.error("Snapshot error: " + errMsg);
                result = new CreateCmdResult(null, new Answer(null, false, errMsg));
                result.setResult(errMsg);
            } else
            {
                logger.info(String.format("Successfully took snapshot %s from %s", snapshot.getName(), rscName));

                Answer answer = createAnswerAndPerstistDetails(api, snapshotInfo, rscName);

                result = new CreateCmdResult(null, answer);
                result.setResult(null);
            }
        } catch (ApiException apiExc)
        {
            logger.error(apiExc);
            result = new CreateCmdResult(null, new Answer(null, false, apiExc.getBestMessage()));
            result.setResult(apiExc.getBestMessage());
        }

        callback.complete(result);
    }

    @Override
    public boolean canProvideStorageStats() {
        return true;
    }

    @Override
    public Pair<Long, Long> getStorageStats(StoragePool storagePool) {
        logger.debug(String.format("Requesting storage stats: %s", storagePool));
        return LinstorUtil.getStorageStats(storagePool.getHostAddress(), LinstorUtil.getRscGrp(storagePool),
                LinstorConfigurationManager.ApiToken.valueIn(storagePool.getId()),
                Boolean.TRUE.equals(LinstorConfigurationManager.InsecureSsl.valueIn(storagePool.getId())));
    }

    @Override
    public boolean canProvideVolumeStats() {
        return LinstorConfigurationManager.VolumeStatsCacheTime.value() > 0;
    }

    /**
     * Updates the cache map containing current allocated size data.
     * @param linstorAddr Linstor cluster api address
     */
    private void fillVolumeStatsCache(String linstorAddr, String apiToken, boolean insecureSsl) {
        final DevelopersApi api = LinstorUtil.getLinstorAPI(linstorAddr, apiToken, insecureSsl);
        try {
            logger.trace("Start volume stats cache update for " + linstorAddr);
            List<ResourceWithVolumes> resources = api.viewResources(
                    Collections.emptyList(),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    null,
                    null,
                    null);

            List<ResourceDefinition> rscDfns = api.resourceDefinitionList(
                    Collections.emptyList(), true, null, null, null);

            HashMap<String, Long> resSizeMap = new HashMap<>();
            for (ResourceDefinition rscDfn : rscDfns) {
                if (CollectionUtils.isNotEmpty(rscDfn.getVolumeDefinitions())) {
                    resSizeMap.put(rscDfn.getName(), rscDfn.getVolumeDefinitions().get(0).getSizeKib() * 1024);
                }
            }

            HashMap<String, Long> allocSizeMap = new HashMap<>();
            for (ResourceWithVolumes rsc : resources) {
                if (!LinstorUtil.isRscDiskless(rsc) && !rsc.getVolumes().isEmpty()) {
                    long allocatedBytes = allocSizeMap.getOrDefault(rsc.getName(), 0L);
                    allocSizeMap.put(rsc.getName(), Math.max(allocatedBytes, rsc.getVolumes().get(0).getAllocatedSizeKib() * 1024));
                }
            }

            volumeStats.keySet().removeIf(key -> key.startsWith(linstorAddr));
            for (Map.Entry<String, Long> entry : allocSizeMap.entrySet()) {
                Long reserved = resSizeMap.getOrDefault(entry.getKey(), 0L);
                Pair<Long, Long> volStat = new Pair<>(entry.getValue(), reserved);
                volumeStats.put(linstorAddr + "/" + entry.getKey(), volStat);
            }
            volumeStatsLastUpdate.put(linstorAddr, System.currentTimeMillis());
            logger.debug(String.format("Done volume stats cache update for %s: %d", linstorAddr, volumeStats.size()));
        } catch (ApiException e) {
            logger.error("Unable to fetch Linstor resources: {}", e.getBestMessage());
        }
    }

    @Override
    public Pair<Long, Long> getVolumeStats(StoragePool storagePool, String volumeId) {
        String linstorAddr = storagePool.getHostAddress();
        synchronized (volumeStats) {
            long invalidateCacheTime = volumeStatsLastUpdate.getOrDefault(storagePool.getHostAddress(), 0L) +
                    LinstorConfigurationManager.VolumeStatsCacheTime.value() * 1000;
            if (invalidateCacheTime < System.currentTimeMillis()) {
                fillVolumeStatsCache(storagePool.getHostAddress(),
                        LinstorConfigurationManager.ApiToken.valueIn(storagePool.getId()),
                        Boolean.TRUE.equals(LinstorConfigurationManager.InsecureSsl.valueIn(storagePool.getId())));
            }
            String volumeKey = linstorAddr + "/" + LinstorUtil.RSC_PREFIX + volumeId;
            Pair<Long, Long> sizePair = volumeStats.get(volumeKey);
            if (sizePair == null) {
                logger.warn(String.format("Volumestats for %s not found in cache", volumeKey));
            }
            return sizePair;
        }
    }

    @Override
    public boolean canHostAccessStoragePool(Host host, StoragePool pool) {
        return true;
    }

    @Override
    public boolean isVmInfoNeeded() {
        return false;
    }

    @Override
    public void provideVmInfo(long vmId, long volumeId) {
    }

    @Override
    public boolean isVmTagsNeeded(String tagKey) {
        return false;
    }

    @Override
    public void provideVmTags(long vmId, long volumeId, String tagValue) {
    }

    @Override
    public boolean isStorageSupportHA(StoragePoolType type) {
        return true;
    }

    @Override
    public void detachVolumeFromAllStorageNodes(Volume volume) {
    }

    @Override
    public boolean canExportVolumesForBackup(StoragePool pool) {
        Pair<Boolean, Long> cached = cbtSupportCache.get(pool.getId());
        if (cached != null && System.currentTimeMillis() - cached.second() < CBT_SUPPORT_CACHE_MILLIS) {
            return cached.first();
        }
        boolean supported;
        try {
            supported = LinstorUtil.supportsCbt(getLinstorAPI(pool));
        } catch (ApiException apiExc) {
            // not cached, so the controller is asked again next time
            logger.warn("Linstor: unable to query the controller API version of {}: {}", pool, apiExc.getBestMessage());
            return false;
        }
        cbtSupportCache.put(pool.getId(), new Pair<>(supported, System.currentTimeMillis()));
        return supported;
    }

    /**
     * Takes one multi snapshot of the volumes with changed block tracking (CBT) and starts a CBT session per
     * volume, which restores the snapshot into a read-only temporary resource on a host.
     */
    @Override
    public List<VolumeBackupExport> startBackupExport(
            StoragePool pool, String exportName, List<VolumeInfo> volumes, Map<Long, String> changeTrackingIds) {
        DevelopersApi api = getLinstorAPI(pool);
        try {
            CreateMultiSnapshotRequest multiSnapshot = new CreateMultiSnapshotRequest();
            for (VolumeInfo volume : volumes) {
                Snapshot snapshot = new Snapshot();
                snapshot.setName(exportName);
                snapshot.setResourceName(LinstorUtil.RSC_PREFIX + volume.getPath());
                snapshot.setFlags(Collections.singletonList(SNAPSHOT_FLAG_CBT));
                multiSnapshot.addSnapshotsItem(snapshot);
            }
            ApiCallRcList answers = api.createMultiSnapshot(multiSnapshot);
            if (answers.hasError()) {
                throw new CloudRuntimeException(String.format("Linstor: unable to snapshot the volumes for backup %s: %s",
                        exportName, LinstorUtil.getBestErrorMessage(answers)));
            }
            logger.info("Linstor: took CBT snapshot {} of {} volume(s) on {}", exportName, volumes.size(), pool);

            List<VolumeBackupExport> exports = new ArrayList<>();
            for (VolumeInfo volume : volumes) {
                exports.add(startCbtSession(api, pool, exportName, volume, changeTrackingIds.get(volume.getId())));
            }
            return exports;
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(String.format("Linstor: unable to export the volumes for backup %s: %s",
                    exportName, apiEx.getBestMessage()), apiEx);
        }
    }

    /**
     * @param lastCbtId the CBT id of the volume's last backup, null if there is none
     */
    private VolumeBackupExport startCbtSession(
            DevelopersApi api, StoragePool pool, String snapshotName, VolumeInfo volume, String lastCbtId)
            throws ApiException {
        final String rscName = LinstorUtil.RSC_PREFIX + volume.getPath();
        // on a node with a copy of the snapshot the session reads it locally, elsewhere over the network
        Host host = getDiskfulHost(api, pool, rscName);
        if (host == null) {
            host = getEnabledClusterHost(pool, LinstorUtil.getLinstorNodeNames(api));
        }
        if (host == null) {
            throw new CloudRuntimeException("Linstor: no usable host to read the snapshot of " + rscName);
        }

        CbtSessionStart sessionStart = new CbtSessionStart();
        sessionStart.setNode(host.getName());
        CbtSession session = api.snapshotCbtSessionStart(rscName, snapshotName, sessionStart);
        CbtSessionVolume sessionVolume = session.getVolumes().stream()
                .filter(vlm -> vlm.getVolumeNumber() == 0)
                .findFirst()
                .orElseThrow(() -> new CloudRuntimeException(
                        String.format("Linstor: CBT session of %s/%s has no volume 0", rscName, snapshotName)));
        logger.info("Linstor: started CBT session of {}/{} on {}: {}",
                rscName, snapshotName, host.getName(), sessionVolume.getDevicePath());

        // the device is larger than the volume (DRBD rounds up), only the volume size of it is exported
        VolumeBackupExport export = new VolumeBackupExport(
                volume.getId(), host.getId(), sessionVolume.getDevicePath(), volume.getSize());
        export.setChangeTrackingId(session.getCbtId());
        if (lastCbtId != null && isCbtSessionIncrementalTo(api, rscName, snapshotName, lastCbtId)) {
            export.setIncremental(true);
            export.setExtentsSource(cbtExtentsSource(rscName, snapshotName, LinstorUtil.CBT_EXTENTS_MODE_DIRTY, lastCbtId));
        } else if (hasCbtZeroExtents(api, rscName, snapshotName)) {
            export.setExtentsSource(cbtExtentsSource(rscName, snapshotName, LinstorUtil.CBT_EXTENTS_MODE_ZERO, null));
        }
        return export;
    }

    private static Map<String, String> cbtExtentsSource(String rscName, String snapshotName, String mode, String baseCbtId) {
        Map<String, String> source = new HashMap<>();
        source.put(LinstorUtil.CBT_EXTENTS_RESOURCE, rscName);
        source.put(LinstorUtil.CBT_EXTENTS_SNAPSHOT, snapshotName);
        source.put(LinstorUtil.CBT_EXTENTS_MODE, mode);
        if (baseCbtId != null) {
            source.put(LinstorUtil.CBT_EXTENTS_BASE_CBT_ID, baseCbtId);
        }
        return source;
    }

    /**
     * Whether the CBT session's snapshot tracked the changes since the CBT snapshot {@code lastCbtId}. If DRBD
     * restarted tracking since, e.g. for a backup that did not succeed, or tracking is not usable (anymore),
     * the volume has to be backed up in full.
     */
    private boolean isCbtSessionIncrementalTo(DevelopersApi api, String rscName, String snapshotName, String lastCbtId) {
        try {
            CbtExtents extents = api.snapshotCbtSessionExtents(
                    rscName, snapshotName, 0, 0L, 1, LinstorUtil.CBT_EXTENTS_MODE_DIRTY);
            if (lastCbtId.equals(extents.getBaseCbtId())) {
                return true;
            }
            logger.info("Linstor: {}/{} tracked the changes since {}, not since the last backup's {}, backing it up in full",
                    rscName, snapshotName, extents.getBaseCbtId(), lastCbtId);
        } catch (ApiException apiEx) {
            logger.info("Linstor: {}/{} has no changed extents to rely on, backing it up in full: {}",
                    rscName, snapshotName, apiEx.getBestMessage());
        }
        return false;
    }

    /**
     * Whether DRBD knows which extents of the CBT session's snapshot were never written, so that a full backup can
     * skip them. Without, e.g. with drbd-utils older than 9.36.0, the whole volume is read.
     */
    private boolean hasCbtZeroExtents(DevelopersApi api, String rscName, String snapshotName) {
        try {
            api.snapshotCbtSessionExtents(rscName, snapshotName, 0, 0L, 1, LinstorUtil.CBT_EXTENTS_MODE_ZERO);
            return true;
        } catch (ApiException apiEx) {
            logger.info("Linstor: {}/{} has no record of the never written extents, reading all of it: {}",
                    rscName, snapshotName, apiEx.getBestMessage());
        }
        return false;
    }

    @Override
    public void finishBackupExport(StoragePool pool, String exportName, List<VolumeInfo> volumes) {
        DevelopersApi api = getLinstorAPI(pool);
        List<String> errors = new ArrayList<>();
        for (VolumeInfo volume : volumes) {
            final String rscName = LinstorUtil.RSC_PREFIX + volume.getPath();
            // the snapshot can only be deleted once its session is finished
            String error = finishCbtSession(api, rscName, exportName);
            if (error == null) {
                error = deleteBackupExportSnapshot(api, rscName, exportName);
            }
            if (error != null) {
                errors.add(error);
            }
        }
        if (!errors.isEmpty()) {
            throw new CloudRuntimeException("Linstor: " + String.join("; ", errors));
        }
    }

    /**
     * @return null if the session is finished or there is none, else the error
     */
    private String finishCbtSession(DevelopersApi api, String rscName, String snapshotName) {
        String error = null;
        for (int attempt = 1; attempt <= CBT_SESSION_FINISH_ATTEMPTS; attempt++) {
            try {
                ApiCallRcList answers = api.snapshotCbtSessionFinish(rscName, snapshotName);
                if (!answers.hasError()) {
                    logger.info("Linstor: finished CBT session of {}/{}", rscName, snapshotName);
                    return null;
                }
                error = LinstorUtil.getBestErrorMessage(answers);
            } catch (ApiException apiEx) {
                if (apiEx.getCode() == HTTP_NOT_FOUND) {
                    return null;
                }
                error = apiEx.getBestMessage();
            }
            // the session's device may still be closing, e.g. while the qemu-nbd reading it exits
            logger.warn("Linstor: unable to finish CBT session of {}/{} (attempt {}): {}",
                    rscName, snapshotName, attempt, error);
            if (attempt < CBT_SESSION_FINISH_ATTEMPTS) {
                try {
                    Thread.sleep(CBT_SESSION_FINISH_RETRY_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return String.format("unable to finish the CBT session of %s/%s: %s", rscName, snapshotName, error);
    }

    /**
     * @return null if the snapshot is deleted or there is none, else the error
     */
    private String deleteBackupExportSnapshot(DevelopersApi api, String rscName, String snapshotName) {
        try {
            ApiCallRcList answers = api.resourceSnapshotDelete(rscName, snapshotName, Collections.emptyList(), null);
            if (!answers.hasError()) {
                logger.info("Linstor: deleted snapshot {}/{}", rscName, snapshotName);
                return null;
            }
            return String.format("unable to delete snapshot %s/%s: %s",
                    rscName, snapshotName, LinstorUtil.getBestErrorMessage(answers));
        } catch (ApiException apiEx) {
            if (apiEx.getCode() == HTTP_NOT_FOUND) {
                return null;
            }
            return String.format("unable to delete snapshot %s/%s: %s", rscName, snapshotName, apiEx.getBestMessage());
        }
    }

    @Override
    public VolumeBackupExport prepareVolumeForRestore(StoragePool pool, VolumeInfo volume) {
        DevelopersApi api = getLinstorAPI(pool);
        final String rscName = LinstorUtil.RSC_PREFIX + volume.getPath();
        try {
            // writing on a node with a diskful copy keeps the data off the network once
            Host host = getDiskfulHost(api, pool, rscName);
            if (host == null) {
                host = getEnabledClusterHost(pool, LinstorUtil.getLinstorNodeNames(api));
                if (host == null) {
                    throw new CloudRuntimeException("Linstor: no usable host to restore into " + rscName);
                }
                ApiCallRcList answers = api.resourceMakeAvailableOnNode(rscName, host.getName(), new ResourceMakeAvailable());
                if (answers.hasError()) {
                    throw new CloudRuntimeException(String.format("Linstor: unable to make %s available on %s: %s",
                            rscName, host.getName(), LinstorUtil.getBestErrorMessage(answers)));
                }
            }
            logger.info("Linstor: restoring into {} on {}", rscName, host.getName());
            return new VolumeBackupExport(volume.getId(), host.getId(),
                    LinstorUtil.getDevicePath(api, rscName), volume.getSize());
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(String.format("Linstor: unable to prepare %s for a restore: %s",
                    rscName, apiEx.getBestMessage()), apiEx);
        }
    }

    /**
     * A resource with a single diskful replica, on the host if it has storage of the resource group, else on another
     * node and diskless on the host.
     */
    @Override
    public VolumeBackupExport createUploadStaging(StoragePool pool, VolumeInfo volume, String name, long hostId,
            long sizeBytes) {
        DevelopersApi api = getLinstorAPI(pool);
        final String rscName = LinstorUtil.RSC_PREFIX + name;
        final String rscGrp = LinstorUtil.getRscGrp(pool);
        final Host host = _hostDao.findById(hostId);
        try {
            boolean local = LinstorUtil.getRscGroupStoragePools(api, rscGrp).stream()
                    .anyMatch(sp -> sp.getProviderKind() != ProviderKind.DISKLESS && host.getName().equals(sp.getNodeName()));
            AutoSelectFilter selectFilter = new AutoSelectFilter();
            selectFilter.setPlaceCount(1);
            if (local) {
                selectFilter.setNodeNameList(Collections.singletonList(host.getName()));
            }
            ResourceGroupSpawn spawn = new ResourceGroupSpawn();
            spawn.setResourceDefinitionName(rscName);
            spawn.addVolumeSizesItem((sizeBytes + 1023) / 1024);
            spawn.setSelectFilter(selectFilter);
            ApiCallRcList answers = api.resourceGroupSpawn(rscGrp, spawn);
            if (!answers.hasError() && !local) {
                answers = api.resourceMakeAvailableOnNode(rscName, host.getName(), new ResourceMakeAvailable());
            }
            if (answers.hasError()) {
                deleteFailedUploadStaging(pool, name);
                throw new CloudRuntimeException(String.format("Linstor: unable to create %s on %s for an upload to %s: %s",
                        rscName, host.getName(), volume.getUuid(), LinstorUtil.getBestErrorMessage(answers)));
            }
            String devicePath = LinstorUtil.getDevicePath(api, rscName);
            logger.info("Linstor: created {} on {} for an upload to {}: {}", rscName, host.getName(), volume.getUuid(),
                    devicePath);
            return new VolumeBackupExport(volume.getId(), hostId, devicePath, sizeBytes);
        } catch (ApiException apiEx) {
            deleteFailedUploadStaging(pool, name);
            throw new CloudRuntimeException(String.format("Linstor: unable to create %s for an upload to %s: %s",
                    rscName, volume.getUuid(), apiEx.getBestMessage()), apiEx);
        }
    }

    private void deleteFailedUploadStaging(StoragePool pool, String name) {
        try {
            deleteUploadStaging(pool, name);
        } catch (CloudRuntimeException e) {
            logger.warn("Linstor: unable to delete the failed {}: {}", LinstorUtil.RSC_PREFIX + name, e.getMessage());
        }
    }

    @Override
    public void deleteUploadStaging(StoragePool pool, String name) {
        deleteResourceDefinition(_storagePoolDao.findById(pool.getId()), LinstorUtil.RSC_PREFIX + name);
    }
}
