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
package org.apache.cloudstack.storage.volume;

import java.util.Date;

import jakarta.inject.Inject;

import com.cloud.configuration.Resource.ResourceType;
import com.cloud.dc.VsphereStoragePolicyVO;
import com.cloud.dc.dao.VsphereStoragePolicyDao;
import com.cloud.storage.StorageManager;
import com.cloud.storage.clvm.ClvmPoolManager;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallbackNoReturn;
import com.cloud.utils.db.TransactionStatus;
import org.apache.cloudstack.engine.orchestration.service.VolumeOrchestrationService;
import org.apache.cloudstack.framework.kms.KMSException;
import org.apache.cloudstack.secret.dao.PassphraseDao;
import org.apache.cloudstack.secret.PassphraseVO;
import com.cloud.service.dao.ServiceOfferingDetailsDao;
import com.cloud.storage.MigrationOptions;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.user.ResourceLimitService;
import com.cloud.vm.VmDetailConstants;

import org.apache.cloudstack.resourcedetail.dao.DiskOfferingDetailsDao;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.engine.subsystem.api.storage.DataObjectInStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.kms.KMSManager;
import org.apache.cloudstack.kms.dao.KMSWrappedKeyDao;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import org.apache.cloudstack.storage.command.CreateObjectAnswer;
import org.apache.cloudstack.storage.datastore.ObjectInDataStoreManager;
import org.apache.cloudstack.storage.datastore.db.VolumeDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.VolumeDataStoreVO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.storage.DownloadAnswer;
import com.cloud.agent.api.to.DataObjectType;
import com.cloud.agent.api.to.DataTO;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.offering.DiskOffering.DiskCacheMode;
import com.cloud.offering.DiskOffering.DiskErrorPolicy;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.ImageFormat;
import com.cloud.storage.Storage.ProvisioningType;
import com.cloud.storage.Snapshot;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.utils.storage.encoding.EncodingType;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.apache.cloudstack.utils.reflectiontostringbuilderutils.ReflectionToStringBuilderUtils;

public class VolumeObject implements VolumeInfo {
    protected Logger logger = LogManager.getLogger(getClass());
    protected VolumeVO volumeVO;
    private StateMachine2<Volume.State, Volume.Event, Volume> _volStateMachine;
    protected DataStore dataStore;
    @Inject
    VolumeDao volumeDao;
    @Inject
    VolumeDataStoreDao volumeStoreDao;
    @Inject
    KMSManager kmsManager;
    @Inject
    KMSWrappedKeyDao kmsWrappedKeyDao;
    @Inject
    ObjectInDataStoreManager objectInStoreMgr;
    @Inject
    ResourceLimitService resourceLimitMgr;
    @Inject
    VMInstanceDao vmInstanceDao;
    @Inject
    DiskOfferingDao diskOfferingDao;
    @Inject
    VMTemplateDao templateDao;
    @Inject
    VolumeDetailsDao volumeDetailsDao;
    @Inject
    ServiceOfferingDetailsDao serviceOfferingDetailsDao;
    @Inject
    DiskOfferingDetailsDao diskOfferingDetailsDao;
    @Inject
    VsphereStoragePolicyDao vsphereStoragePolicyDao;
    @Inject
    PassphraseDao passphraseDao;
    @Inject
    SnapshotDao snapshotDao;
    @Inject
    VolumeOrchestrationService
    orchestrationService;

    private Object payload;
    private MigrationOptions migrationOptions;
    private boolean directDownload;
    private String vSphereStoragePolicyId;
    private boolean followRedirects;
    private Long destinationHostId;  // For CLVM: hints where volume should be created

    private List<String> checkpointPaths;
    private Set<String> checkpointImageStoreUrls;

    private final List<Volume.State> volumeStatesThatShouldNotTransitWhenDataStoreRoleIsImage = Arrays.asList(Volume.State.Migrating, Volume.State.Uploaded, Volume.State.Copying,
      Volume.State.Expunged);

    private final List<Volume.State> volumeStatesThatShouldNotDeleteEntry = Arrays.asList(Volume.State.UploadError, Volume.State.Uploaded, Volume.State.Copying);

    private final List<DataStoreRole> imageAndImageCacheRoles = Arrays.asList(DataStoreRole.Image, DataStoreRole.ImageCache);

    public VolumeObject() {
        _volStateMachine = Volume.State.getStateMachine();
        this.followRedirects = StorageManager.DataStoreDownloadFollowRedirects.value();
    }

    protected void configure(DataStore dataStore, VolumeVO volumeVO) {
        this.volumeVO = volumeVO;
        this.dataStore = dataStore;
        Pair<List<String>, Set<String>> volumeCheckPointPathsAndImageStoreUrls = orchestrationService.getVolumeCheckpointPathsAndImageStoreUrls(volumeVO.getId(), getHypervisorType());
        this.checkpointPaths = volumeCheckPointPathsAndImageStoreUrls.first();
        this.checkpointImageStoreUrls = volumeCheckPointPathsAndImageStoreUrls.second();
    }

    public static VolumeObject getVolumeObject(DataStore dataStore, VolumeVO volumeVO) {
        VolumeObject vo = ComponentContext.inject(VolumeObject.class);
        vo.configure(dataStore, volumeVO);
        return vo;
    }

    @Override
    public String getAttachedVmName() {
        Long vmId = volumeVO.getInstanceId();
        VMInstanceVO vm = null;

        if (vmId != null) {
            vm = vmInstanceDao.findById(vmId);
        }

        return vm == null ? null : vm.getInstanceName();
    }

    @Override
    public VirtualMachine getAttachedVM() {
        Long vmId = volumeVO.getInstanceId();
        return vmId == null ? null : vmInstanceDao.findById(vmId);
    }

    @Override
    public String getUuid() {
        return volumeVO.getUuid();
    }

    public void setUuid(String uuid) {
        volumeVO.setUuid(uuid);
    }

    @Override
    public String get_iScsiName() {
        return volumeVO.get_iScsiName();
    }

    public void setSize(Long size) {
        volumeVO.setSize(size);
    }

    @Override
    public Volume.State getState() {
        return volumeVO.getState();
    }

    @Override
    public DataStore getDataStore() {
        return dataStore;
    }

    @Override
    public Long getSize() {
        return volumeVO.getSize();
    }

    @Override
    public Long getMinIops() {
        return volumeVO.getMinIops();
    }

    @Override
    public Long getMaxIops() {
        return volumeVO.getMaxIops();
    }

    @Override
    public Integer getHypervisorSnapshotReserve() {
        return volumeVO.getHypervisorSnapshotReserve();
    }

    @Override
    public boolean isDisplayVolume() {
        return volumeVO.isDisplayVolume();
    }

    @Override
    public boolean isDisplay() {
        return volumeVO.isDisplay();
    }

    public long getVolumeId() {
        return volumeVO.getId();
    }

    @Override
    public boolean stateTransit(Volume.Event event) {
        boolean result = false;
        try {
            volumeVO = volumeDao.findById(volumeVO.getId());
            if (volumeVO != null) {
                result = _volStateMachine.transitTo(volumeVO, event, null, volumeDao);
                volumeVO = volumeDao.findById(volumeVO.getId());
            }
        } catch (NoTransitionException e) {
            String errorMessage = String.format("Failed to transit volume %s to [%s] due to [%s].", volumeVO.getVolumeDescription(), event, e.getMessage());
            logger.warn(errorMessage, e);
            throw new CloudRuntimeException(errorMessage, e);
        }
        return result;
    }

    protected DiskOfferingVO getDiskOfferingVO() {
        Long diskOfferingId = getDiskOfferingId();
        return diskOfferingId == null ? null : diskOfferingDao.findById(diskOfferingId);
    }

    @Override
    public long getPhysicalSize() {
        VolumeDataStoreVO volumeDataStoreVO = volumeStoreDao.findByVolume(volumeVO.getId());
        if (volumeDataStoreVO != null) {
            return volumeDataStoreVO.getPhysicalSize();
        }
        return volumeVO.getSize();
    }

    @Override
    public Long getBytesReadRate() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesReadRate);
    }

    @Override
    public Long getBytesReadRateMax() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesReadRateMax);
    }

    @Override
    public Long getBytesReadRateMaxLength() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesReadRateMaxLength);
    }

    @Override
    public Long getBytesWriteRate() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesWriteRate);
    }

    @Override
    public Long getBytesWriteRateMax() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesWriteRateMax);
    }

    @Override
    public Long getBytesWriteRateMaxLength() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getBytesWriteRateMaxLength);
    }

    @Override
    public Long getIopsReadRate() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsReadRate);
    }

    @Override
    public Long getIopsReadRateMax() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsReadRateMax);
    }

    @Override
    public Long getIopsReadRateMaxLength() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsReadRateMaxLength);
    }

    @Override
    public Long getIopsWriteRate() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsWriteRate);
    }

    @Override
    public Long getIopsWriteRateMax() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsWriteRateMax);
    }

    @Override
    public Long getIopsWriteRateMaxLength() {
        return getLongValueFromDiskOfferingVoMethod(DiskOfferingVO::getIopsWriteRateMaxLength);
    }

    protected Long getLongValueFromDiskOfferingVoMethod(Function<DiskOfferingVO, Long> method){
        DiskOfferingVO diskOfferingVO = getDiskOfferingVO();
        if (diskOfferingVO != null) {
            return method.apply(diskOfferingVO);
        }
        return null;
    }

    @Override
    public DiskCacheMode getCacheMode() {
        DiskOfferingVO diskOfferingVO = getDiskOfferingVO();
        return diskOfferingVO == null ? null : diskOfferingVO.getCacheMode();
    }

    @Override
    public DiskErrorPolicy getErrorPolicy() {
        DiskOfferingVO diskOfferingVO = getDiskOfferingVO();
        return diskOfferingVO == null ? null : diskOfferingVO.getErrorPolicy();
    }

    @Override
    public MigrationOptions getMigrationOptions() {
        return migrationOptions;
    }

    @Override
    public void setMigrationOptions(MigrationOptions migrationOptions) {
        this.migrationOptions = migrationOptions;
    }

    @Override
    public boolean isDirectDownload() {
        return directDownload;
    }

    @Override
    public void setDirectDownload(boolean directDownload) {
        this.directDownload = directDownload;
    }

    @Override
    public Long getDestinationHostId() {
        // If not in memory, try to load from the database (volume_details table)
        // For CLVM volumes, this uses the CLVM_LOCK_HOST_ID, which serves a dual purpose:
        // 1. During creation: hints where to create the volume
        // 2. After creation: tracks which host holds the exclusive lock
        if (destinationHostId == null && volumeVO != null) {
            VolumeDetailVO detail = volumeDetailsDao.findDetail(volumeVO.getId(), ClvmPoolManager.CLVM_LOCK_HOST_ID);
            if (detail != null && detail.getValue() != null && !detail.getValue().isEmpty()) {
                try {
                    destinationHostId = Long.parseLong(detail.getValue());
                } catch (NumberFormatException e) {
                    logger.warn("Invalid CLVM lock host ID value in volume_details for volume {}: {}", volumeVO.getUuid(), detail.getValue());
                }
            }
        }
        return destinationHostId;
    }

    @Override
    public void setDestinationHostId(Long hostId) {
        this.destinationHostId = hostId;
    }

    public void update() {
        volumeDao.update(volumeVO.getId(), volumeVO);
        volumeVO = volumeDao.findById(volumeVO.getId());
    }

    @Override
    public long getId() {
        return volumeVO.getId();
    }

    @Override
    public boolean isAttachedVM() {
        return volumeVO.getInstanceId() != null;
    }

    @Override
    public String getUri() {
        if (dataStore == null) {
            throw new CloudRuntimeException("datastore must be set before using this object");
        }
        DataObjectInStore obj = objectInStoreMgr.findObject(volumeVO.getId(), DataObjectType.VOLUME, dataStore.getId(), dataStore.getRole(), null);
        if (obj.getState() != ObjectInDataStoreStateMachine.State.Ready) {
            return dataStore.getUri() + "&" + EncodingType.OBJTYPE + "=" + DataObjectType.VOLUME + "&" + EncodingType.SIZE + "=" + volumeVO.getSize() + "&" +
                EncodingType.NAME + "=" + volumeVO.getName();
        } else {
            return dataStore.getUri() + "&" + EncodingType.OBJTYPE + "=" + DataObjectType.VOLUME + "&" + EncodingType.PATH + "=" + obj.getInstallPath();
        }
    }

    @Override
    public DataObjectType getType() {
        return DataObjectType.VOLUME;
    }

    @Override
    public void processEvent(ObjectInDataStoreStateMachine.Event event) {
        if (dataStore == null) {
            return;
        }

        if (imageAndImageCacheRoles.contains(dataStore.getRole())) {
            updateObjectInDataStoreManager(event, volumeVO != null && !volumeStatesThatShouldNotDeleteEntry.contains(volumeVO.getState()));

            if (dataStore.getRole() == DataStoreRole.ImageCache || volumeStatesThatShouldNotTransitWhenDataStoreRoleIsImage.contains(volumeVO.getState())
              || event == ObjectInDataStoreStateMachine.Event.MigrateDataRequested) {
                return;
            }
        }

        stateTransit(getMapOfEvents().get(event));
    }

    protected Map<ObjectInDataStoreStateMachine.Event, Volume.Event> getMapOfEvents() {
        Map<ObjectInDataStoreStateMachine.Event, Volume.Event> mapOfEvents = new HashMap<>();
        if (dataStore.getRole() == DataStoreRole.Image) {
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.CreateOnlyRequested, Volume.Event.UploadRequested);
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.MigrationRequested, Volume.Event.CopyRequested);
        } else {
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.CreateRequested, Volume.Event.CreateRequested);
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.CreateOnlyRequested, Volume.Event.CreateRequested);
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.CopyingRequested, Volume.Event.CopyRequested);
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.MigrationRequested, Volume.Event.MigrationRequested);
            mapOfEvents.put(ObjectInDataStoreStateMachine.Event.MigrationCopyRequested, Volume.Event.MigrationCopyRequested);
        }
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.DestroyRequested, Volume.Event.DestroyRequested);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.ExpungeRequested, Volume.Event.ExpungingRequested);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.OperationSucceeded, Volume.Event.OperationSucceeded);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.MigrationCopySucceeded, Volume.Event.MigrationCopySucceeded);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.OperationFailed, Volume.Event.OperationFailed);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.MigrationCopyFailed, Volume.Event.MigrationCopyFailed);
        mapOfEvents.put(ObjectInDataStoreStateMachine.Event.ResizeRequested, Volume.Event.ResizeRequested);
        return mapOfEvents;
    }

    @Override
    public boolean isDeployAsIs() {
        VMTemplateVO template = templateDao.findById(getTemplateId());
        return template != null && template.isDeployAsIs();
    }

    @Override
    public String getDeployAsIsConfiguration() {
        VolumeDetailVO detail = volumeDetailsDao.findDetail(getId(), VmDetailConstants.DEPLOY_AS_IS_CONFIGURATION);
        return detail != null ? detail.getValue() : null;
    }

    @Override
    public void processEventOnly(ObjectInDataStoreStateMachine.Event event) {
        updateObjectInDataStoreManager(event, true);
    }

    protected void updateObjectInDataStoreManager(ObjectInDataStoreStateMachine.Event event, boolean callExpungeEntry){
        try {
            objectInStoreMgr.update(this, event);
        } catch (ConcurrentOperationException | NoTransitionException e) {
            String message = String.format("Failed to update %sto state [%s] due to [%s].", volumeVO == null ? "" : String.format("volume %s ", volumeVO.getVolumeDescription()),
              getMapOfEvents().get(event), e.getMessage());
            logger.warn(message, e);
            throw new CloudRuntimeException(message, e);
        } finally {
            expungeEntryOnOperationFailed(event, callExpungeEntry);
        }
    }

    protected void expungeEntryOnOperationFailed(ObjectInDataStoreStateMachine.Event event) {
        expungeEntryOnOperationFailed(event, true);
    }

    protected void expungeEntryOnOperationFailed(ObjectInDataStoreStateMachine.Event event, boolean callExpungeEntry) {
        if (event == ObjectInDataStoreStateMachine.Event.OperationFailed && callExpungeEntry) {
            objectInStoreMgr.deleteIfNotReady(this);
        }
    }

    @Override
    public String getName() {
        return volumeVO.getName();
    }

    @Override
    public Long getInstanceId() {
        return volumeVO.getInstanceId();
    }

    @Override
    public String getFolder() {
        return volumeVO.getFolder();
    }

    @Override
    public String getPath() {
        if (dataStore.getRole() == DataStoreRole.Primary) {
            return volumeVO.getPath();
        } else {
            DataObjectInStore objInStore = objectInStoreMgr.findObject(this, dataStore);
            if (objInStore != null) {
                return objInStore.getInstallPath();
            } else {
                return null;
            }
        }
    }

    @Override
    public Long getPodId() {
        return volumeVO.getPodId();
    }

    @Override
    public long getDataCenterId() {
        return volumeVO.getDataCenterId();
    }

    @Override
    public Type getVolumeType() {
        return volumeVO.getVolumeType();
    }

    @Override
    public Long getPoolId() {
        return volumeVO.getPoolId();
    }

    @Override
    public Date getAttached() {
        return volumeVO.getAttached();
    }

    @Override
    public Long getDeviceId() {
        return volumeVO.getDeviceId();
    }

    @Override
    public Date getCreated() {
        return volumeVO.getCreated();
    }

    @Override
    public Long getDiskOfferingId() {
        return volumeVO.getDiskOfferingId();
    }

    @Override
    public String getChainInfo() {
        return volumeVO.getChainInfo();
    }

    @Override
    public boolean isRecreatable() {
        return volumeVO.isRecreatable();
    }

    @Override
    public long getUpdatedCount() {
        return volumeVO.getUpdatedCount();
    }

    @Override
    public void incrUpdatedCount() {
        volumeVO.incrUpdatedCount();
    }

    @Override
    public Date getUpdated() {
        return volumeVO.getUpdated();
    }

    @Override
    public String getReservationId() {
        return volumeVO.getReservationId();
    }

    @Override
    public void setReservationId(String reserv) {
        volumeVO.setReservationId(reserv);
    }

    @Override
    public long getAccountId() {
        return volumeVO.getAccountId();
    }

    @Override
    public long getDomainId() {
        return volumeVO.getDomainId();
    }

    @Override
    public Long getTemplateId() {
        return volumeVO.getTemplateId();
    }

    @Override
    public void addPayload(Object data) {
        payload = data;
    }

    @Override
    public Object getpayload() {
        return payload;
    }

    public VolumeVO getVolume() {
        return volumeVO;
    }

    @Override
    public HypervisorType getHypervisorType() {
        return volumeDao.getHypervisorType(volumeVO.getId());
    }

    @Override
    public Storage.StoragePoolType getStoragePoolType() {
        return volumeVO.getPoolType();
    }

    @Override
    public Long getLastPoolId() {
        return volumeVO.getLastPoolId();
    }

    @Override
    public DataTO getTO() {
        DataTO to = getDataStore().getDriver().getTO(this);
        if (to == null) {
            to = new VolumeObjectTO(this);
        }
        return to;
    }

    @Override
    public void processEvent(ObjectInDataStoreStateMachine.Event event, Answer answer) {
        if (answer != null) {
            handleProcessEventAnswer(event, answer);
        }

        this.processEvent(event);
    }

    protected void handleProcessEventAnswer(ObjectInDataStoreStateMachine.Event event, Answer answer) throws RuntimeException {
        try {
            if (answer instanceof CopyCmdAnswer) {
                handleProcessEventAnswer((CopyCmdAnswer)answer);
            } else if (answer instanceof CreateObjectAnswer) {
                handleProcessEventAnswer((CreateObjectAnswer)answer);
            } else if (answer instanceof DownloadAnswer) {
                handleProcessEventAnswer((DownloadAnswer) answer);
            }
        } catch (RuntimeException ex) {
            expungeEntryOnOperationFailed(event);
            throw ex;
        }
    }

    protected boolean isPrimaryDataStore(){
        return dataStore.getRole() == DataStoreRole.Primary;
    }

    protected void setVolumeFormat(VolumeObjectTO newVolume, boolean setFormat, VolumeVO volumeVo) {
        if (newVolume.getFormat() != null && setFormat) {
            volumeVo.setFormat(newVolume.getFormat());
        }
    }

    protected void handleProcessEventAnswer(CopyCmdAnswer copyAnswer) {
        handleProcessEventAnswer(copyAnswer, true, true);
    }

    protected void handleProcessEventAnswer(CopyCmdAnswer copyAnswer, boolean validateVolumeSize, boolean setFormat) {
        VolumeObjectTO newVolume = (VolumeObjectTO)copyAnswer.getNewData();

        if (this.isPrimaryDataStore()) {
            handleProcessEventCopyCmdAnswerPrimaryStore(newVolume, validateVolumeSize, setFormat);
        } else {
            handleProcessEventCopyCmdAnswerNotPrimaryStore(newVolume);
        }
    }

    protected void handleProcessEventCopyCmdAnswerPrimaryStore(VolumeObjectTO newVolume, boolean validateVolumeSize, boolean setFormat) {
        VolumeVO volumeVo = volumeDao.findById(getId());
        updateVolumeInfo(newVolume, volumeVo, (!validateVolumeSize || newVolume.getSize() == null || volumeVo.getSize() == null || volumeVo.getSize() < newVolume.getSize()),
          setFormat);
    }

    protected void updateVolumeInfo(VolumeObjectTO newVolume, VolumeVO volumeVo, boolean setVolumeSize, boolean setFormat) {
        String previousValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volumeVo, "path", "size", "format", "encryptFormat", "poolId");

        volumeVo.setPath(newVolume.getPath());
        Long newVolumeSize = newVolume.getSize();

        volumeVo.setEncryptFormat(newVolume.getEncryptFormat());

        if (newVolumeSize != null && setVolumeSize) {
            volumeVo.setSize(newVolumeSize);
        }

        setVolumeFormat(newVolume, setFormat, volumeVo);

        volumeVo.setPoolId(getDataStore().getId());
        volumeDao.update(volumeVo.getId(), volumeVo);

        String newValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volumeVo, "path", "size", "format", "encryptFormat", "poolId");
        logger.debug(String.format("Updated %s from %s to %s ", volumeVo.getVolumeDescription(), previousValues, newValues));
    }

    protected void updateResourceCount(VolumeObjectTO newVolume, VolumeVO oldVolume) {
        if (newVolume == null || newVolume.getSize() == null || oldVolume == null || oldVolume.getSize() == null) {
            return;
        }

        long newVolumeSize = newVolume.getSize();
        long oldVolumeSize = oldVolume.getSize();
        if (newVolumeSize != oldVolumeSize) {
            if (oldVolumeSize < newVolumeSize) {
                resourceLimitMgr.incrementResourceCount(oldVolume.getAccountId(), ResourceType.primary_storage, oldVolume.isDisplayVolume(), newVolumeSize - oldVolumeSize);
            } else {
                resourceLimitMgr.decrementResourceCount(oldVolume.getAccountId(), ResourceType.primary_storage, oldVolume.isDisplayVolume(), oldVolumeSize - newVolumeSize);
            }
        }
    }

   protected void handleProcessEventCopyCmdAnswerNotPrimaryStore(VolumeObjectTO newVolume) {
        VolumeDataStoreVO volStore = volumeStoreDao.findByStoreVolume(dataStore.getId(), getId());

        String previousValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volStore, "installPath", "size");

        volStore.setInstallPath(newVolume.getPath());
        Long newVolumeSize = newVolume.getSize();

        if (newVolumeSize != null) {
            volStore.setSize(newVolumeSize);
        }

        volumeStoreDao.update(volStore.getId(), volStore);

        String newValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volStore, "installPath", "size");
        logger.debug(String.format("Updated volume_store_ref %s from %s to %s.", ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volStore, "id", "volumeId"),
          previousValues, newValues));
    }

    protected void handleProcessEventAnswer(CreateObjectAnswer createObjectAnswer) {
        handleProcessEventAnswer(createObjectAnswer, true);
    }

    protected void handleProcessEventAnswer(CreateObjectAnswer createObjectAnswer, boolean setFormat) {
        if (!isPrimaryDataStore()) {
            return;
        }

        VolumeObjectTO newVolume = (VolumeObjectTO)createObjectAnswer.getData();
        VolumeVO volumeVo = volumeDao.findById(getId());
        updateVolumeInfo(newVolume, volumeVo, true, setFormat);
        updateResourceCount(newVolume, volumeVo);
    }

    protected void handleProcessEventAnswer(DownloadAnswer downloadAnswer) {
        if (isPrimaryDataStore()) {
            return;
        }

        VolumeDataStoreVO volumeDataStoreVo = volumeStoreDao.findByStoreVolume(dataStore.getId(), getId());
        String previousValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volumeDataStoreVo, "installPath", "checksum");

        volumeDataStoreVo.setInstallPath(downloadAnswer.getInstallPath());
        volumeDataStoreVo.setChecksum(downloadAnswer.getCheckSum());
        volumeStoreDao.update(volumeDataStoreVo.getId(), volumeDataStoreVo);

        String newValues = ReflectionToStringBuilderUtils.reflectOnlySelectedFields(volumeDataStoreVo, "installPath", "checksum");
        logger.debug(String.format("Updated volume_store_ref %s from %s to %s.", ReflectionToStringBuilderUtils.
          reflectOnlySelectedFields(volumeDataStoreVo, "id", "volumeId"), previousValues, newValues));
    }
    @Override
    public void incRefCount() {
        updateRefCount(true);
    }

    @Override
    public void decRefCount() {
        updateRefCount(false);
    }

    protected void updateRefCount(boolean increase){
        if (dataStore == null) {
            return;
        }

        if (imageAndImageCacheRoles.contains(dataStore.getRole())) {
            VolumeDataStoreVO store = volumeStoreDao.findByStoreVolume(dataStore.getId(), getId());

            if (increase) {
                store.incrRefCnt();
            } else {
                store.decrRefCnt();
            }

            store.setLastUpdated(new Date());
            volumeStoreDao.update(store.getId(), store);
        }
    }

    @Override
    public Long getRefCount() {
        if (dataStore == null) {
            return null;
        }

        if (imageAndImageCacheRoles.contains(dataStore.getRole())) {
            VolumeDataStoreVO store = volumeStoreDao.findByStoreVolume(dataStore.getId(), getId());
            return store.getRefCnt();
        }
        return null;
    }

    @Override
    public void processEventOnly(ObjectInDataStoreStateMachine.Event event, Answer answer) {
        try {
            if (answer instanceof CopyCmdAnswer){
                handleProcessEventAnswer((CopyCmdAnswer) answer, false, false);
            } else if (answer instanceof CreateObjectAnswer) {
                handleProcessEventAnswer((CreateObjectAnswer) answer, false);
            } else if (answer instanceof DownloadAnswer) {
                handleProcessEventAnswer((DownloadAnswer) answer);
            }
        } catch (RuntimeException ex) {
            expungeEntryOnOperationFailed(event);
            throw ex;
        }

        this.processEventOnly(event);
    }

    public String getvSphereStoragePolicyId() {
        if (StringUtils.isEmpty(vSphereStoragePolicyId)) {
            String storagePolicyVOid = null;
            if (Volume.Type.ROOT == getVolumeType()) {
                Long vmId = volumeVO.getInstanceId();
                if (vmId != null) {
                    VMInstanceVO vm = vmInstanceDao.findByIdIncludingRemoved(vmId);
                    storagePolicyVOid = serviceOfferingDetailsDao.getDetail(vm.getServiceOfferingId(),
                            ApiConstants.STORAGE_POLICY);
                }
            } else {
                storagePolicyVOid = diskOfferingDetailsDao.getDetail(volumeVO.getDiskOfferingId(),
                        ApiConstants.STORAGE_POLICY);
            }
            if (storagePolicyVOid != null) {
                VsphereStoragePolicyVO vsphereStoragePolicyVO = vsphereStoragePolicyDao.findById(Long.parseLong(storagePolicyVOid));
                vSphereStoragePolicyId = vsphereStoragePolicyVO.getPolicyId();
            }
        }
        return vSphereStoragePolicyId;
    }

    @Override
    public ImageFormat getFormat() {
        return volumeVO.getFormat();
    }

    @Override
    public ProvisioningType getProvisioningType(){
        return this.volumeVO.getProvisioningType();
    }

    @Override
    public boolean delete() {
        return dataStore == null || dataStore.delete(this);
    }

    @Override
    public Long getVmSnapshotChainSize() {
        return volumeVO.getVmSnapshotChainSize();
    }

    @Override
    public Class<?> getEntityType() {
        return Volume.class;
    }

    @Override
    public String getExternalUuid() {
        return volumeVO.getExternalUuid();
    }

    @Override
    public void setExternalUuid(String externalUuid) {
        volumeVO.setExternalUuid(externalUuid);
    }

    @Override
    public Long getPassphraseId() {
        return volumeVO.getPassphraseId();
    }

    @Override
    public void setPassphraseId(Long id) {
        volumeVO.setPassphraseId(id);
    }

    @Override
    public Long getKmsKeyId() {
        return volumeVO.getKmsKeyId();
    }

    @Override
    public void setKmsKeyId(Long id) {
        volumeVO.setKmsKeyId(id);
    }

    @Override
    public Long getKmsWrappedKeyId() {
        return volumeVO.getKmsWrappedKeyId();
    }

    @Override
    public void setKmsWrappedKeyId(Long id) {
        volumeVO.setKmsWrappedKeyId(id);
    }

    /**
     * Removes passphrase reference from underlying volume. Also removes the associated passphrase entry if it is the last user.
     * A volume that still has snapshots keeps its reference, as restoring or deleting a snapshot needs the passphrase
     * of its volume; the storage garbage collector calls this again for such a volume once its snapshots are gone.
     */
    public void deletePassphrase() {
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                Long passphraseId = volumeVO.getPassphraseId();
                if (passphraseId != null) {
                    if (snapshotDao.listByVolumeId(volumeVO.getId()).stream()
                            .anyMatch(snapshot -> snapshot.getState() != Snapshot.State.Destroyed)) {
                        logger.debug("Volume {} still has snapshots, keeping its passphrase", volumeVO);
                        return;
                    }
                    volumeVO.setPassphraseId(null);
                    volumeDao.persist(volumeVO);

                    logger.debug("Checking to see if we can delete passphrase id {} for volume {}", passphraseId, volumeVO);
                    if (isPassphraseUsedByAnyVolume(passphraseId)) {
                        logger.debug("Other volumes use this passphrase, skipping deletion");
                        return;
                    }

                    logger.debug(String.format("Deleting passphrase %s", passphraseId));
                    passphraseDao.remove(passphraseId);
                }
            }
        });
    }

    /**
     * Whether any volume refers to the passphrase. Removed volumes count too, as they keep their reference while
     * they have snapshots.
     */
    private boolean isPassphraseUsedByAnyVolume(long passphraseId) {
        return !volumeDao.listIncludingRemovedByPassphraseId(passphraseId).isEmpty();
    }

    /**
     * Looks up passphrase from underlying volume.
     * Supports both legacy passphrase-based encryption and KMS-based encryption.
     * @return passphrase/DEK as base64-encoded bytes (UTF-8 bytes of base64 string)
     */
    public byte[] getPassphrase() {
        if (volumeVO.getKmsWrappedKeyId() != null) {
            return getKmsPassphrase();
        }
        return getLegacyPassphrase();
    }

    /**
     * Unwraps the KMS key of the volume and returns it base64-encoded, like a legacy passphrase and as qemu-img
     * expects it. Encoding straight to bytes avoids an immutable String copy of the key.
     *
     * @return the passphrase, or an empty one if the volume is removed and its key is gone
     * @throws KMSException if the key can't be unwrapped, unless {@link #isKeyOfRemovedVolumeGone(KMSException)}
     */
    private byte[] getKmsPassphrase() {
        byte[] dekBytes;
        try {
            dekBytes = kmsManager.unwrapKey(volumeVO.getKmsWrappedKeyId());
        } catch (KMSException e) {
            if (isKeyOfRemovedVolumeGone(e)) {
                logger.warn("Failed to unwrap KMS key for removed volume {}: {}", volumeVO, e.getMessage());
                return new byte[0];
            }
            logger.error("Failed to unwrap KMS key for volume {}: {}", volumeVO, e.getMessage(), e);
            throw e;
        }
        byte[] passphrase = Base64.getEncoder().encode(dekBytes);
        Arrays.fill(dekBytes, (byte) 0);
        return passphrase;
    }

    /**
     * Whether the unwrap failed because the volume is removed and its key is gone, e.g. released by an older release
     * while snapshots of the volume still existed. Deleting such a snapshot doesn't need the key, so it must not fail.
     * Any other error (e.g. the HSM is unreachable) must not make the volume look unencrypted.
     */
    private boolean isKeyOfRemovedVolumeGone(KMSException e) {
        return volumeVO.getRemoved() != null && e.getErrorType() == KMSException.ErrorType.KEK_NOT_FOUND;
    }

    /**
     * @return the legacy passphrase of the volume, or an empty one if the volume has none
     */
    private byte[] getLegacyPassphrase() {
        PassphraseVO passphrase = passphraseDao.findById(volumeVO.getPassphraseId());
        if (passphrase != null) {
            return passphrase.getPassphrase();
        }
        return new byte[0];
    }

    @Override
    public String getEncryptFormat() { return volumeVO.getEncryptFormat(); }

    @Override
    public void setEncryptFormat(String encryptFormat) {
        volumeVO.setEncryptFormat(encryptFormat);
    }

    @Override
    public boolean isDeleteProtection() {
        return volumeVO.isDeleteProtection();
    }

    @Override
    public boolean isFollowRedirects() {
        return followRedirects;
    }

    @Override
    public List<String> getCheckpointPaths() {
        return checkpointPaths;
    }

    @Override
    public Set<String> getCheckpointImageStoreUrls() {
        return checkpointImageStoreUrls;
    }

    @Override
    public String toString() {
        return String.format("VolumeObject %s",
                ReflectionToStringBuilderUtils.reflectOnlySelectedFields(
                        this, "volumeVO", "dataStore"));
    }
}
