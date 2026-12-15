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

package org.apache.cloudstack.storage.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.inject.Inject;

import org.apache.cloudstack.engine.subsystem.api.storage.TemplateInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.feign.model.CliSnapshotRestoreRequest;
import org.apache.cloudstack.storage.feign.model.Igroup;
import org.apache.cloudstack.storage.feign.model.Initiator;
import org.apache.cloudstack.storage.feign.model.Lun;
import org.apache.cloudstack.storage.feign.model.LunMap;
import org.apache.cloudstack.storage.feign.model.LunSpace;
import org.apache.cloudstack.storage.feign.model.OntapStorage;
import org.apache.cloudstack.storage.feign.model.Svm;
import org.apache.cloudstack.storage.feign.model.VolumeQosPolicy;
import org.apache.cloudstack.storage.feign.model.response.JobResponse;
import org.apache.cloudstack.storage.feign.model.response.OntapResponse;
import org.apache.cloudstack.storage.service.model.AccessGroup;
import org.apache.cloudstack.storage.service.model.CloudStackVolume;
import org.apache.cloudstack.storage.service.model.ProtocolType;
import org.apache.cloudstack.storage.utils.OntapStorageConstants;
import org.apache.cloudstack.storage.utils.OntapStorageUtils;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.exception.CloudRuntimeException;

import feign.FeignException;

public class UnifiedSANStrategy extends SANStrategy {

    private static final Logger logger = LogManager.getLogger(UnifiedSANStrategy.class);
    private static final int LUN_COPY_POLL_INTERVAL_MS = 2000;
    private static final Map<String, Object> LUN_COPY_STATUS_QUERY = Map.of("fields", "copy,name,uuid");
    private static final String LUN_COPY_ALREADY_EXISTS_ERROR_CODE = "7018919";
    private static final String LUN_COPY_SOURCE_BUSY_ERROR_CODE = "5375060";
    // How long ONTAP may keep returning 404 or no copy object for the new LUN before the copy fails. Package-private so tests can shorten it.
    long lunCopyStatusGraceMs = 60_000L;
    @Inject
    private StoragePoolDetailsDao storagePoolDetailsDao;
    @Inject
    private VolumeDetailsDao volumeDetailsDao;
    @Inject
    private HostDetailsDao hostDetailsDao;

    public UnifiedSANStrategy(OntapStorage ontapStorage) {
        super(ontapStorage);
        String baseURL = OntapStorageConstants.HTTPS + ontapStorage.getStorageIP();
    }

    public void setOntapStorage(OntapStorage ontapStorage) {
        this.storage = ontapStorage;
    }

    @Override
    public CloudStackVolume createCloudStackVolume(CloudStackVolume cloudstackVolume) {
        logger.trace("createCloudStackVolume : Creating Lun with cloudstackVolume request {} ", cloudstackVolume);
        if (cloudstackVolume == null || cloudstackVolume.getLun() == null) {
            logger.error("createCloudStackVolume: LUN creation failed. Invalid request: {}", cloudstackVolume);
            throw new CloudRuntimeException(" Failed to create Lun, invalid request");
        }
        try {
            // Get AuthHeader
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            // Create URI for lun creation
            //TODO: It is possible that Lun creation will take time and we may need to handle through async job.
            OntapResponse<Lun> createdLun = sanFeignClient.createLun(authHeader, true, cloudstackVolume.getLun());
            if (createdLun == null || createdLun.getRecords() == null || createdLun.getRecords().size() == 0) {
                logger.error("createCloudStackVolume: LUN creation failed for Lun {}", cloudstackVolume.getLun().getName());
                throw new CloudRuntimeException("Failed to create Lun: " + cloudstackVolume.getLun().getName());
            }
            Lun lun = createdLun.getRecords().get(0);
            validateCreatedLun(lun, cloudstackVolume.getLun().getName(), "createCloudStackVolume");
            logger.debug("createCloudStackVolume: LUN created successfully. Lun: {}", lun);

            CloudStackVolume createdCloudStackVolume = new CloudStackVolume();
            createdCloudStackVolume.setLun(lun);
            return createdCloudStackVolume;
        } catch (FeignException e) {
            logger.error("FeignException occurred while creating LUN: {}, Status: {}, Exception: {}",
                    cloudstackVolume.getLun().getName(), e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to create Lun: " + e.getMessage(), e);
        } catch (CloudRuntimeException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Exception occurred while creating LUN: {}, Exception: {}", cloudstackVolume.getLun().getName(), e.getMessage());
            throw new CloudRuntimeException("Failed to create Lun: " + e.getMessage(), e);
        }
    }

    /**
     * Creates an empty LUN that caches a template on this pool's FlexVolume.
     *
     * <p>Sized to the template virtual disk size (what KVM writes after {@code qemu-img convert}
     * to RAW). On create failure, best-effort deletes any leftover LUN before rethrowing.</p>
     */
    @Override
    public CloudStackVolume createTemplateCache(StoragePoolVO storagePool, TemplateInfo templateInfo,
                                                Map<String, String> details, long sizeInBytes) {
        if (sizeInBytes <= 0) {
            throw new CloudRuntimeException("Unknown virtual size for template [" + templateInfo.getId()
                    + "]; cannot size the template LUN on pool [" + storagePool.getId() + "]. The template size in vm_template"
                    + " is unset; verify the template was registered/seeded with its virtual size (virtualsize in"
                    + " template.properties on secondary storage).");
        }

        CloudStackVolume request = buildTemplateLunRequest(storagePool, details, templateInfo.getId(), sizeInBytes);
        String lunName = request.getLun().getName();
        CloudStackVolume created = null;
        try {
            created = createCloudStackVolume(request);
            Lun lun = created.getLun();
            logger.info("createTemplateCache: Created template cache LUN [{}] (uuid [{}], {} bytes) on pool [{}] for template [{}]",
                    lun.getName(), lun.getUuid(), sizeInBytes, storagePool.getId(), templateInfo.getId());
            return created;
        } catch (Exception e) {
            bestEffortDeleteTemplateCacheLun(details.get(OntapStorageConstants.SVM_NAME), lunName,
                    created != null && created.getLun() != null ? created.getLun().getUuid() : null);
            if (e instanceof CloudRuntimeException) {
                throw (CloudRuntimeException) e;
            }
            throw new CloudRuntimeException("Failed to create template cache LUN for template [" + templateInfo.getId()
                    + "]: " + e.getMessage(), e);
        }
    }

    private CloudStackVolume buildTemplateLunRequest(StoragePoolVO storagePool, Map<String, String> details,
                                                     long templateId, long sizeInBytes) {
        Svm svm = new Svm();
        svm.setName(details.get(OntapStorageConstants.SVM_NAME));

        Lun lunRequest = new Lun();
        lunRequest.setSvm(svm);
        lunRequest.setName(OntapStorageUtils.getLunName(storagePool.getName(),
                OntapStorageConstants.TEMPLATE_LUN_PREFIX + templateId));
        lunRequest.setOsType(Lun.OsTypeEnum.valueOf(
                OntapStorageUtils.getOSTypeFromHypervisor(storagePool.getHypervisor().name())));
        LunSpace lunSpace = new LunSpace();
        lunSpace.setSize(sizeInBytes);
        lunRequest.setSpace(lunSpace);

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lunRequest);
        return request;
    }

    private void bestEffortDeleteTemplateCacheLun(String svmName, String lunName, String lunUuid) {
        try {
            String uuid = lunUuid;
            if (uuid == null || uuid.isEmpty()) {
                Map<String, String> lookup = Map.of(
                        OntapStorageConstants.NAME, lunName,
                        OntapStorageConstants.SVM_DOT_NAME, svmName);
                CloudStackVolume existing = getCloudStackVolume(lookup);
                if (existing == null || existing.getLun() == null || existing.getLun().getUuid() == null) {
                    logger.warn("bestEffortDeleteTemplateCacheLun: LUN [{}] not found on SVM [{}]; nothing to delete",
                            lunName, svmName);
                    return;
                }
                uuid = existing.getLun().getUuid();
            }
            Lun lun = new Lun();
            lun.setUuid(uuid);
            lun.setName(lunName);
            CloudStackVolume deleteRequest = new CloudStackVolume();
            deleteRequest.setLun(lun);
            deleteCloudStackVolume(deleteRequest);
            logger.info("bestEffortDeleteTemplateCacheLun: Removed leftover template cache LUN [{}] on SVM [{}]",
                    lunName, svmName);
        } catch (Exception cleanupEx) {
            logger.warn("bestEffortDeleteTemplateCacheLun: Failed to remove leftover template cache LUN [{}] on SVM [{}]: {}",
                    lunName, svmName, cleanupEx.getMessage());
        }
    }

    @Override
    public CloudStackVolume updateCloudStackVolume(CloudStackVolume cloudstackVolume) {
        if (cloudstackVolume == null || cloudstackVolume.getLun() == null
                || cloudstackVolume.getLun().getUuid() == null) {
            throw new CloudRuntimeException("Invalid iSCSI volume request");
        }
        VolumeQosPolicy qosPolicy = cloudstackVolume.getLun().getQosPolicy();
        if (qosPolicy == null) {
            return cloudstackVolume;
        }
        Lun lunUpdate = new Lun();
        lunUpdate.setQosPolicy(qosPolicy);
        try {
            JobResponse response = sanFeignClient.updateLun(
                    getAuthHeader(), cloudstackVolume.getLun().getUuid(), lunUpdate);
            pollJobIfPresent(response, "update LUN [" + cloudstackVolume.getLun().getUuid() + "]");
        } catch (FeignException e) {
            throw new CloudRuntimeException("Failed to update LUN: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to update LUN: " + e.getMessage(), e);
        }
        logger.info("Updated LUN [{}] with QoS policy [{}]",
                cloudstackVolume.getLun().getUuid(), qosPolicy.getName());
        return cloudstackVolume;
    }

    @Override
    public void deleteCloudStackVolume(CloudStackVolume cloudstackVolume) {
        if (cloudstackVolume == null || cloudstackVolume.getLun() == null) {
            logger.error("deleteCloudStackVolume: Lun deletion failed. Invalid request: {}", cloudstackVolume);
            throw new CloudRuntimeException(" Failed to delete Lun, invalid request");
        }
        logger.trace("deleteCloudStackVolume : Deleting Lun: {}", cloudstackVolume.getLun().getName());
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            Map<String, Object> queryParams = Map.of("allow_delete_while_mapped", "true");
            try {
                JobResponse response = sanFeignClient.deleteLun(authHeader, cloudstackVolume.getLun().getUuid(), queryParams);
                pollJobIfPresent(response, "delete Lun [" + cloudstackVolume.getLun().getName() + "]");
            } catch (FeignException feignEx) {
                if (feignEx.status() == 404) {
                    logger.warn("deleteCloudStackVolume: Lun {} does not exist (status 404), skipping deletion", cloudstackVolume.getLun().getName());
                    return;
                }
                throw feignEx;
            }
            logger.trace("deleteCloudStackVolume: Lun deleted successfully. LunName: {}", cloudstackVolume.getLun().getName());
        } catch (Exception e) {
            logger.error("Exception occurred while deleting Lun: {}, Exception: {}", cloudstackVolume.getLun().getName(), e.getMessage());
            throw new CloudRuntimeException("Failed to delete Lun: " + e.getMessage());
        }
    }

    /**
     * Clones a LUN inside the FlexVolume using ONTAP's {@code clone.source} form of LUN create.
     *
     * <p>The resulting LUN shares blocks with its source and is created in constant time.
     * It is a sis-clone, so it stays readable after the source LUN is deleted.</p>
     *
     * <p>The create response includes the LUN uuid. That uuid is confirmed with repeated
     * {@code GET /api/storage/luns?uuid=} calls until the response contains a record.</p>
     */
    @Override
    public CloudStackVolume cloneCloudStackVolume(CloudStackVolume cloudstackVolume) {
        if (cloudstackVolume == null || cloudstackVolume.getLun() == null) {
            logger.error("cloneCloudStackVolume: LUN clone failed. Invalid request: {}", cloudstackVolume);
            throw new CloudRuntimeException("Failed to clone Lun, invalid request");
        }
        Lun lunRequest = cloudstackVolume.getLun();
        if (lunRequest.getClone() == null || lunRequest.getClone().getSource() == null) {
            logger.error("cloneCloudStackVolume: LUN clone failed. No clone source in request for Lun {}", lunRequest.getName());
            throw new CloudRuntimeException("Failed to clone Lun, no clone source provided");
        }
        logger.trace("cloneCloudStackVolume: Cloning Lun {} from source name={} uuid={}",
                lunRequest.getName(),
                lunRequest.getClone().getSource().getName(),
                lunRequest.getClone().getSource().getUuid());
        String lunUuid = null;
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            OntapResponse<Lun> clonedLun = sanFeignClient.createLun(authHeader, true, lunRequest);
            if (clonedLun == null || CollectionUtils.isEmpty(clonedLun.getRecords())
                    || clonedLun.getRecords().get(0) == null
                    || StringUtils.isBlank(clonedLun.getRecords().get(0).getUuid())) {
                logger.error("cloneCloudStackVolume: LUN clone returned no records for Lun {}", lunRequest.getName());
                throw new CloudRuntimeException("Failed to clone Lun: " + lunRequest.getName());
            }
            lunUuid = clonedLun.getRecords().get(0).getUuid();
            Lun lun = getLunByUuidUntilVisible(authHeader, lunUuid, lunRequest.getName());
            validateCreatedLun(lun, lunRequest.getName(), "cloneCloudStackVolume");
            logger.debug("cloneCloudStackVolume: LUN cloned successfully. Lun: {}", lun);

            CloudStackVolume clonedCloudStackVolume = new CloudStackVolume();
            clonedCloudStackVolume.setLun(lun);
            clonedCloudStackVolume.setVolumeInfo(cloudstackVolume.getVolumeInfo());
            return clonedCloudStackVolume;
        } catch (FeignException e) {
            bestEffortDeleteClonedLun(lunUuid, lunRequest.getName());
            logger.error("FeignException occurred while cloning LUN: {}, Status: {}, Exception: {}",
                    lunRequest.getName(), e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to clone Lun: " + e.getMessage());
        } catch (CloudRuntimeException e) {
            bestEffortDeleteClonedLun(lunUuid, lunRequest.getName());
            throw e;
        } catch (Exception e) {
            bestEffortDeleteClonedLun(lunUuid, lunRequest.getName());
            logger.error("Exception occurred while cloning LUN: {}, Exception: {}", lunRequest.getName(), e.getMessage());
            throw new CloudRuntimeException("Failed to clone Lun: " + e.getMessage());
        }
    }

    /**
     * Copies a LUN onto another FlexVol with ONTAP's {@code copy.source} form of LUN create.
     *
     * <p>Unlike {@code clone.source}, this is a full independent copy and can cross FlexVols on the
     * same SVM. The create call returns before the copy finishes, so this waits for progress.
     * Create retries and status polling share one deadline of {@code timeoutSeconds}.</p>
     */
    @Override
    public CloudStackVolume copyCloudStackVolume(VolumeInfo srcVolumeInfo, VolumeInfo destVolumeInfo,
            StoragePoolVO destStoragePool, Map<String, String> destDetails, int timeoutSeconds) {
        CloudStackVolume request = buildLunCopyRequest(srcVolumeInfo, destVolumeInfo, destStoragePool, destDetails);
        Lun lunRequest = request.getLun();
        String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
        long deadline = System.currentTimeMillis() + Math.max(0, timeoutSeconds) * 1000L;
        Lun copiedLun = null;
        try {
            OntapResponse<Lun> copiedLunResponse = createLunCopyWithRetry(authHeader, lunRequest, deadline);
            if (copiedLunResponse == null || CollectionUtils.isEmpty(copiedLunResponse.getRecords())) {
                throw new CloudRuntimeException("Failed to copy Lun: " + lunRequest.getName());
            }

            copiedLun = copiedLunResponse.getRecords().get(0);
            validateCreatedLun(copiedLun, lunRequest.getName(), "copyCloudStackVolume");
            waitForLunCopy(authHeader, copiedLun.getUuid(), deadline);

            CloudStackVolume copiedCloudStackVolume = new CloudStackVolume();
            copiedCloudStackVolume.setLun(copiedLun);
            return copiedCloudStackVolume;
        } catch (FeignException e) {
            bestEffortDeleteCopiedLun(copiedLun);
            throw new CloudRuntimeException("Failed to copy Lun: " + e.getMessage(), e);
        } catch (CloudRuntimeException e) {
            bestEffortDeleteCopiedLun(copiedLun);
            throw e;
        }
    }

    private CloudStackVolume buildLunCopyRequest(VolumeInfo srcVolumeInfo, VolumeInfo destVolumeInfo,
            StoragePoolVO destStoragePool, Map<String, String> destDetails) {
        VolumeDetailVO srcLunUuid = volumeDetailsDao.findDetail(srcVolumeInfo.getId(), OntapStorageConstants.LUN_DOT_UUID);
        VolumeDetailVO srcLunName = volumeDetailsDao.findDetail(srcVolumeInfo.getId(), OntapStorageConstants.LUN_DOT_NAME);
        if (srcLunUuid == null || StringUtils.isBlank(srcLunUuid.getValue())) {
            throw new CloudRuntimeException("Source volume [" + srcVolumeInfo.getId() + "] has no ONTAP LUN UUID");
        }

        String destLunName = destVolumeInfo.getName().replace(OntapStorageConstants.HYPHEN, OntapStorageConstants.UNDERSCORE);
        if (!OntapStorageUtils.isValidName(destLunName)) {
            throw new InvalidParameterValueException("Invalid dataObject name [" + destLunName
                    + "]. It must start with a letter and can only contain letters, digits, and underscores, and be up to 200 characters long.");
        }

        Lun.Source source = new Lun.Source();
        source.setUuid(srcLunUuid.getValue());
        if (srcLunName != null) {
            source.setName(srcLunName.getValue());
        }
        Lun.Copy copy = new Lun.Copy();
        copy.setSource(source);

        String svmName = destDetails.get(OntapStorageConstants.SVM_NAME);
        if (StringUtils.isBlank(svmName)) {
            throw new CloudRuntimeException("Destination storage pool has no ONTAP SVM name");
        }
        Svm svm = new Svm();
        svm.setName(svmName);
        Lun lun = new Lun();
        lun.setSvm(svm);
        lun.setName(OntapStorageUtils.getLunName(destStoragePool.getName(), destLunName));
        lun.setCopy(copy);
        // ONTAP rejects qos_policy.name on a copy.source create. The driver patches the
        // policy onto the new LUN after this copy returns.

        CloudStackVolume request = new CloudStackVolume();
        request.setLun(lun);
        return request;
    }

    private OntapResponse<Lun> createLunCopyWithRetry(String authHeader, Lun lunRequest, long deadline) {
        boolean sourceBusyObserved = false;
        while (true) {
            try {
                return sanFeignClient.createLun(authHeader, true, lunRequest);
            } catch (FeignException e) {
                if (sourceBusyObserved && isLunCopyAlreadyExists(e)) {
                    OntapResponse<Lun> existingCopy = findLunByName(authHeader, lunRequest);
                    if (existingCopy != null) {
                        logger.info("ONTAP copy for destination LUN [{}] was already started; resuming it", lunRequest.getName());
                        return existingCopy;
                    }
                } else if (!isLunCopySourceBusy(e)) {
                    throw e;
                }
                if (System.currentTimeMillis() >= deadline) {
                    throw e;
                }
                sourceBusyObserved = true;
                logger.warn("ONTAP source LUN for [{}] is still settling from a previous copy; retrying", lunRequest.getName());
                sleepForLunCopyRetry(lunRequest.getName(), deadline);
            }
        }
    }

    private boolean isLunCopySourceBusy(FeignException exception) {
        return exception.status() == 500 && exception.contentUTF8().contains(LUN_COPY_SOURCE_BUSY_ERROR_CODE);
    }

    private boolean isLunCopyAlreadyExists(FeignException exception) {
        return exception.status() == 409 && exception.contentUTF8().contains(LUN_COPY_ALREADY_EXISTS_ERROR_CODE);
    }

    private OntapResponse<Lun> findLunByName(String authHeader, Lun lunRequest) {
        String svmName = lunRequest.getSvm() != null ? lunRequest.getSvm().getName() : storage.getSvmName();
        Map<String, Object> queryParams = Map.of(
                OntapStorageConstants.SVM_DOT_NAME, svmName,
                OntapStorageConstants.NAME, lunRequest.getName());
        OntapResponse<Lun> response = sanFeignClient.getLunResponse(authHeader, queryParams);
        return response != null && !CollectionUtils.isEmpty(response.getRecords()) ? response : null;
    }

    private void sleepForLunCopyRetry(String lunName, long deadline) {
        try {
            Thread.sleep(Math.min(LUN_COPY_POLL_INTERVAL_MS, Math.max(1, deadline - System.currentTimeMillis())));
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            throw new CloudRuntimeException("Interrupted while retrying ONTAP LUN copy for [" + lunName + "]", interruptedException);
        }
    }

    private void bestEffortDeleteCopiedLun(Lun copiedLun) {
        if (copiedLun == null || copiedLun.getUuid() == null) {
            return;
        }
        try {
            CloudStackVolume copiedVolume = new CloudStackVolume();
            copiedVolume.setLun(copiedLun);
            deleteCloudStackVolume(copiedVolume);
        } catch (Exception e) {
            logger.warn("Failed to clean up partial copied Lun [{}]: {}", copiedLun.getUuid(), e.getMessage());
        }
    }

    protected void waitForLunCopy(String authHeader, String lunUuid, long deadline) {
        long startTime = System.currentTimeMillis();
        while (true) {
            Lun lun = null;
            FeignException notFoundException = null;
            try {
                lun = sanFeignClient.getLunByUUID(authHeader, lunUuid, LUN_COPY_STATUS_QUERY);
            } catch (FeignException e) {
                if (e.status() != 404) {
                    throw e;
                }
                notFoundException = e;
            }
            if (lun == null && notFoundException == null) {
                throw new CloudRuntimeException("Unable to retrieve ONTAP LUN copy status for Lun [" + lunUuid + "]");
            }
            // ONTAP may take a while to expose a new LUN or its copy details. Tolerate that for a limited time.
            if (lun == null || lun.getCopy() == null) {
                if (System.currentTimeMillis() - startTime >= lunCopyStatusGraceMs) {
                    throw new CloudRuntimeException("ONTAP did not return copy details for Lun [" + lunUuid + "] within "
                            + (lunCopyStatusGraceMs / 1000) + "s", notFoundException);
                }
                logger.warn("ONTAP has not returned copy details for Lun [{}] yet, will retry", lunUuid);
            }
            Lun.Source source = lun != null && lun.getCopy() != null ? lun.getCopy().getSource() : null;
            Lun.Progress progress = source != null ? source.getProgress() : null;
            // A missing progress object means ONTAP has not reported the copy yet. Keep waiting.
            if (progress != null && Integer.valueOf(100).equals(progress.getPercentComplete())) {
                return;
            }
            if (progress != null && ("failed".equalsIgnoreCase(progress.getState()) || "failure".equalsIgnoreCase(progress.getState())
                    || "error".equalsIgnoreCase(progress.getState()))) {
                throw new CloudRuntimeException("ONTAP LUN copy failed for Lun [" + lunUuid + "]");
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new CloudRuntimeException("Timed out waiting for ONTAP LUN copy for Lun [" + lunUuid + "]");
            }
            try {
                Thread.sleep(Math.min(LUN_COPY_POLL_INTERVAL_MS, Math.max(1, deadline - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudRuntimeException("Interrupted while waiting for ONTAP LUN copy for Lun [" + lunUuid + "]", e);
            }
        }
    }

    /**
     * Removes a clone that was created but could not be confirmed.
     *
     * <p>The LUN is already on ONTAP once create returns a uuid. Leaving it in place makes the
     * next clone of the same name fail as a duplicate.</p>
     */
    private void bestEffortDeleteClonedLun(String lunUuid, String lunName) {
        if (StringUtils.isBlank(lunUuid)) {
            return;
        }
        try {
            Lun lun = new Lun();
            lun.setUuid(lunUuid);
            lun.setName(lunName);
            CloudStackVolume deleteRequest = new CloudStackVolume();
            deleteRequest.setLun(lun);
            deleteCloudStackVolume(deleteRequest);
            logger.info("bestEffortDeleteClonedLun: Removed leftover cloned LUN [{}] uuid [{}]",
                    lunName, lunUuid);
        } catch (Exception cleanupEx) {
            logger.warn("bestEffortDeleteClonedLun: Failed to remove leftover cloned LUN [{}] uuid [{}]: {}",
                    lunName, lunUuid, cleanupEx.getMessage());
        }
    }

    /**
     * Confirms a clone uuid from the collection GET record.
     *
     * <p>{@code GET /api/storage/luns?uuid=} returns no records until the clone is visible.
     * Empty responses and 404s are retried. Any other GET failure is returned to the caller.</p>
     */
    private Lun getLunByUuidUntilVisible(String authHeader, String lunUuid, String lunName) {
        Map<String, Object> queryParams = Map.of(OntapStorageConstants.UUID, lunUuid);
        for (int attempt = 1; attempt <= OntapStorageConstants.ONTAP_LUN_CLONE_GET_MAX_RETRIES; attempt++) {
            try {
                OntapResponse<Lun> lunResponse = sanFeignClient.getLunResponse(authHeader, queryParams);
                if (lunResponse != null && !CollectionUtils.isEmpty(lunResponse.getRecords())
                        && lunResponse.getRecords().get(0) != null) {
                    Lun lun = lunResponse.getRecords().get(0);
                    if (StringUtils.isBlank(lun.getUuid())) {
                        lun.setUuid(lunUuid);
                    }
                    if (lun.getName() == null) {
                        lun.setName(lunName);
                    }
                    logger.debug("cloneCloudStackVolume: LUN uuid [{}] is visible on attempt {}/{}",
                            lunUuid, attempt, OntapStorageConstants.ONTAP_LUN_CLONE_GET_MAX_RETRIES);
                    return lun;
                }
                logger.info("cloneCloudStackVolume: LUN uuid [{}] is not visible yet (attempt {}/{})",
                        lunUuid, attempt, OntapStorageConstants.ONTAP_LUN_CLONE_GET_MAX_RETRIES);
            } catch (FeignException e) {
                if (e.status() != 404) {
                    logger.error("cloneCloudStackVolume: GET LUN uuid [{}] failed, Status: {}, Exception: {}",
                            lunUuid, e.status(), e.getMessage());
                    throw new CloudRuntimeException("Failed to fetch cloned Lun: " + e.getMessage());
                }
                logger.info("cloneCloudStackVolume: GET LUN uuid [{}] returned 404 (attempt {}/{})",
                        lunUuid, attempt, OntapStorageConstants.ONTAP_LUN_CLONE_GET_MAX_RETRIES);
            }
            if (attempt < OntapStorageConstants.ONTAP_LUN_CLONE_GET_MAX_RETRIES) {
                try {
                    Thread.sleep(OntapStorageConstants.ONTAP_LUN_CLONE_GET_POLL_INTERVAL_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CloudRuntimeException("Interrupted while waiting for cloned Lun " + lunName, interrupted);
                }
            }
        }
        throw new CloudRuntimeException("Failed to read cloned Lun " + lunName);
    }

    /**
     * Ensures ONTAP returned a usable LUN identity from create/clone. Callers in the datastore
     * driver rely on non-null name and uuid, so reject incomplete records at the Feign boundary.
     */
    private void validateCreatedLun(Lun lun, String requestName, String operation) {
        if (lun == null || lun.getName() == null || lun.getUuid() == null) {
            logger.error("{}: ONTAP returned incomplete LUN for {}", operation, requestName);
            throw new CloudRuntimeException("ONTAP returned incomplete LUN for: " + requestName);
        }
    }

    /**
     * Grows an existing LUN to {@code sizeInBytes}.
     *
     * <p>Needed after cloning a cached template, because a clone inherits the size of its source
     * while the service offering may ask for a larger disk.</p>
     */
    @Override
    public void resizeCloudStackVolume(CloudStackVolume cloudstackVolume, long sizeInBytes) {
        if (cloudstackVolume == null || cloudstackVolume.getVolumeInfo() == null) {
            logger.error("resizeCloudStackVolume: Lun resize failed. Invalid request: {}", cloudstackVolume);
            throw new CloudRuntimeException("Failed to resize Lun, invalid request");
        }
        if (sizeInBytes <= 0) {
            throw new CloudRuntimeException("Failed to resize Lun, invalid size " + sizeInBytes);
        }

        // Resolve LUN UUID from volume details when not pre-populated on the cloudstackVolume
        // Keep a QoS policy already set on the request so size and QoS go out in one LUN update.
        VolumeQosPolicy qosPolicy = cloudstackVolume.getLun() != null ? cloudstackVolume.getLun().getQosPolicy() : null;
        if (cloudstackVolume.getLun() == null || cloudstackVolume.getLun().getUuid() == null) {
            logger.debug("LUN details not present on cloudstackVolume, resolving UUID from volume details");
            long volumeId = cloudstackVolume.getVolumeInfo().getId();
            VolumeDetailVO lunUuidDetail = volumeDetailsDao.findDetail(volumeId, OntapStorageConstants.LUN_DOT_UUID);
            if (lunUuidDetail == null || StringUtils.isBlank(lunUuidDetail.getValue())) {
                throw new CloudRuntimeException("LUN UUID not found in volume details for volume " + volumeId);
            }
            Lun resolvedLun = new Lun();
            resolvedLun.setUuid(lunUuidDetail.getValue());
            cloudstackVolume.setLun(resolvedLun);
        } else {
            logger.debug("resizeCloudStackVolume: LUN UUID [{}] already present on cloudstackVolume, skipping volume details lookup", cloudstackVolume.getLun().getUuid());
        }

        String lunUuid = cloudstackVolume.getLun().getUuid();
        logger.trace("resizeCloudStackVolume: Resizing Lun {} to {} bytes", lunUuid, sizeInBytes);
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            LunSpace lunSpace = new LunSpace();
            lunSpace.setSize(sizeInBytes);
            Lun lunPatch = new Lun();
            lunPatch.setSpace(lunSpace);
            if (qosPolicy != null) {
                lunPatch.setQosPolicy(qosPolicy);
            }
            JobResponse response = sanFeignClient.updateLun(authHeader, lunUuid, lunPatch);
            pollJobIfPresent(response, "resize Lun [" + lunUuid + "]");
            logger.debug("resizeCloudStackVolume: Lun {} resized to {} bytes", lunUuid, sizeInBytes);
        } catch (FeignException e) {
            logger.error("FeignException occurred while resizing LUN [{}], Status: {}, Exception: {}",
                    lunUuid, e.status(), e.getMessage());
            if (OntapStorageUtils.isOntapObjectNotFoundError(e)) {
                throw new CloudRuntimeException(String.format(
                        "LUN [%s] no longer exists on ONTAP; it may have been deleted externally. " +
                        "Verify the LUN is present before retrying the resize.", lunUuid));
            }
            throw new CloudRuntimeException(String.format(
                    "Failed to resize LUN [%s]: %s",lunUuid, e.getMessage()));
        } catch (Exception e) {
            logger.error("Exception occurred while resizing LUN [{}]: {}", lunUuid, e.getMessage());
            throw new CloudRuntimeException(String.format(
                    "Unexpected error while resizing LUN [%s]: %s", lunUuid, e.getMessage()));
        }
    }

    @Override
    public CloudStackVolume getCloudStackVolume(Map<String, String> values) {
        logger.trace("getCloudStackVolume : fetching Lun with params {} ", values);
        if (values == null || values.isEmpty()) {
            logger.error("getCloudStackVolume: get Lun failed. Invalid request: {}", values);
            throw new CloudRuntimeException(" get Lun Failed, invalid request");
        }
        String svmName = values.get(OntapStorageConstants.SVM_DOT_NAME);
        String lunName = values.get(OntapStorageConstants.NAME);
        if (svmName == null || lunName == null || svmName.isEmpty() || lunName.isEmpty()) {
            logger.error("getCloudStackVolume: get Lun failed. Invalid svm:{} or Lun name: {}", svmName, lunName);
            throw new CloudRuntimeException("Failed to get Lun, invalid request");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            Map<String, Object> queryParams = Map.of(OntapStorageConstants.SVM_DOT_NAME, svmName, OntapStorageConstants.NAME, lunName);
            OntapResponse<Lun> lunResponse = sanFeignClient.getLunResponse(authHeader, queryParams);
            if (lunResponse == null || lunResponse.getRecords() == null || lunResponse.getRecords().isEmpty()) {
                logger.warn("getCloudStackVolume: Lun '{}' on SVM '{}' not found. Returning null.", lunName, svmName);
                return null;
            }
            Lun lun = lunResponse.getRecords().get(0);
            logger.debug("getCloudStackVolume: Lun Details : {}", lun);

            CloudStackVolume cloudStackVolume = new CloudStackVolume();
            cloudStackVolume.setLun(lun);
            return cloudStackVolume;
        } catch (FeignException e) {
            if (e.status() == 404) {
                logger.warn("getCloudStackVolume: Lun '{}' on SVM '{}' not found (status 404). Returning null.", lunName, svmName);
                return null;
            }
            logger.error("FeignException occurred while fetching Lun, Status: {}, Exception: {}", e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to fetch Lun poolDetails: " + e.getMessage());
        } catch (Exception e) {
            logger.error("Exception occurred while fetching Lun, Exception: {}", e.getMessage());
            throw new CloudRuntimeException("Failed to fetch Lun poolDetails: " + e.getMessage());
        }
    }

    public String getLunSerialNumber(String svmName, String lunName) {
        logger.trace("getLunSerialNumber: fetching serial number of LUN [{}] on SVM [{}]", lunName, svmName);
        if (svmName == null || svmName.isEmpty() || lunName == null || lunName.isEmpty()) {
            throw new CloudRuntimeException("Failed to get LUN serial number, invalid svm or LUN name");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            Map<String, Object> queryParams = Map.of(
                    OntapStorageConstants.SVM_DOT_NAME, svmName,
                    OntapStorageConstants.NAME, lunName,
                    OntapStorageConstants.FIELDS, OntapStorageConstants.SERIAL_NUMBER);
            OntapResponse<Lun> lunResponse = sanFeignClient.getLunResponse(authHeader, queryParams);
            if (lunResponse == null || lunResponse.getRecords() == null || lunResponse.getRecords().isEmpty()) {
                logger.warn("getLunSerialNumber: LUN [{}] on SVM [{}] not found", lunName, svmName);
                return null;
            }
            return lunResponse.getRecords().get(0).getSerialNumber();
        } catch (FeignException e) {
            if (e.status() == 404) {
                logger.warn("getLunSerialNumber: LUN [{}] on SVM [{}] not found (status 404)", lunName, svmName);
                return null;
            }
            logger.error("FeignException while fetching serial number of LUN [{}], Status: {}, Exception: {}",
                    lunName, e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to fetch LUN serial number: " + e.getMessage());
        } catch (Exception e) {
            logger.error("Exception while fetching serial number of LUN [{}]: {}", lunName, e.getMessage());
            throw new CloudRuntimeException("Failed to fetch LUN serial number: " + e.getMessage());
        }
    }

    @Override
    public AccessGroup createAccessGroup(AccessGroup accessGroup) {
        logger.trace("createAccessGroup : Creating Igroup with access group request {} ", accessGroup);
        if (accessGroup == null) {
            logger.error("createAccessGroup: Igroup creation failed. Invalid request: {}", accessGroup);
            throw new CloudRuntimeException("Failed to create Igroup, invalid request");
        }
        // Get StoragePool poolDetails
        if (accessGroup.getStoragePoolId() == null) {
            throw new CloudRuntimeException("Failed to create Igroup, invalid datastore poolDetails in the request");
        }
        if (accessGroup.getHostsToConnect() == null || accessGroup.getHostsToConnect().isEmpty()) {
            throw new CloudRuntimeException("Failed to create Igroup, no hosts to connect provided in the request");
        }

        String igroupName = null;
        try {
            Map<String, String> dataStoreDetails = storagePoolDetailsDao.listDetailsKeyPairs(accessGroup.getStoragePoolId());
            logger.trace("createAccessGroup: Successfully fetched datastore poolDetails.");

            // Generate Igroup request
            Igroup igroupRequest = new Igroup();
            String svmName = dataStoreDetails.get(OntapStorageConstants.SVM_NAME);
            ProtocolType protocol = ProtocolType.valueOf(dataStoreDetails.get(OntapStorageConstants.PROTOCOL));

            // Check if all hosts support the protocol
            if (!validateProtocolSupport(accessGroup.getHostsToConnect(), protocol)) {
                String errMsg = "Not all hosts " + " support the protocol: " + protocol.name();
                throw new CloudRuntimeException(errMsg);
            }

            if (svmName != null && !svmName.isEmpty()) {
                Svm svm = new Svm();
                svm.setName(svmName);
                igroupRequest.setSvm(svm);
            }
            // TODO: Defaulting to LINUX for zone scope for now, this has to be revisited when we support other hypervisors
            igroupRequest.setOsType(Igroup.OsTypeEnum.Linux);

            for (HostVO host : accessGroup.getHostsToConnect()) {
                igroupName = OntapStorageUtils.getIgroupName(svmName, host.getUuid());
                igroupRequest.setName(igroupName);

                List<Initiator> initiators = new ArrayList<>();
                for (String initiatorName : getHostInitiators(host, protocol)) {
                    Initiator initiator = new Initiator();
                    initiator.setName(initiatorName);
                    initiators.add(initiator);
                }
                igroupRequest.setInitiators(initiators);
                igroupRequest.setDeleteOnUnmap(true);
            }
            igroupRequest.setProtocol(protocol == ProtocolType.FC
                    ? Igroup.ProtocolEnum.fcp
                    : Igroup.ProtocolEnum.iscsi);
            // Create Igroup
            logger.debug("createAccessGroup: About to call sanFeignClient.createIgroup with igroupName: {}", igroupName);
            AccessGroup createdAccessGroup = new AccessGroup();
            OntapResponse<Igroup> createdIgroup = null;
            try {
                // Get AuthHeader
                String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
                createdIgroup = sanFeignClient.createIgroup(authHeader, true, igroupRequest);
            } catch (FeignException feignEx) {
                if (feignEx.status() == 409) {
                    logger.warn("createAccessGroup: Igroup with name {} already exists (status 409). Fetching existing Igroup.", igroupName);
                    String lookupAuth = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
                    Map<String, Object> igroupParams = Map.of(
                            OntapStorageConstants.SVM_DOT_NAME, svmName,
                            OntapStorageConstants.NAME, igroupName);
                    OntapResponse<Igroup> existing = sanFeignClient.getIgroupResponse(lookupAuth, igroupParams);
                    if (existing == null || existing.getRecords() == null || existing.getRecords().isEmpty()) {
                        String ontapError = feignEx.contentUTF8();
                        if (StringUtils.isBlank(ontapError)) {
                            ontapError = feignEx.getMessage();
                        }
                        throw new CloudRuntimeException("Igroup [" + igroupName + "] already exists but was not returned: " + ontapError, feignEx);
                    }
                    createdAccessGroup.setIgroup(existing.getRecords().get(0));
                    return createdAccessGroup;
                }
                logger.error("createAccessGroup: FeignException during Igroup creation: Status: {}, Exception: {}", feignEx.status(), feignEx.getMessage(), feignEx);
                throw feignEx;
            }

            logger.debug("createAccessGroup: createdIgroup Records: {}", createdIgroup.getRecords());
            if (createdIgroup.getRecords() == null || createdIgroup.getRecords().isEmpty()) {
                logger.error("createAccessGroup: Igroup creation failed for Igroup Name {}", igroupName);
                throw new CloudRuntimeException("Failed to create Igroup: " + igroupName);
            }
            Igroup igroup = createdIgroup.getRecords().get(0);
            logger.debug("createAccessGroup: Successfully extracted igroup from response: {}", igroup);

            createdAccessGroup.setIgroup(igroup);
            logger.trace("createAccessGroup: Returning createdAccessGroup");
            return createdAccessGroup;
        } catch (Exception e) {
            logger.error("Exception occurred while creating Igroup: {}, Exception: {}", igroupName, e.getMessage(), e);
            throw new CloudRuntimeException("Failed to create Igroup: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteAccessGroup(AccessGroup accessGroup) {
        logger.trace("deleteAccessGroup: Deleting iGroup");

        if (accessGroup == null) {
            logger.error("deleteAccessGroup: Igroup deletion failed. Invalid request: {}", accessGroup);
            throw new CloudRuntimeException("Failed to delete Igroup, invalid request");
        }
        // Get StoragePool poolDetails
        if (accessGroup.getStoragePoolId() == null) {
            throw new CloudRuntimeException("Failed to delete Igroup, invalid datastore poolDetails in the request");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            String svmName = storage.getSvmName();
            //Get iGroup name per host
            if(!CollectionUtils.isEmpty(accessGroup.getHostsToConnect())) {
                for (HostVO host : accessGroup.getHostsToConnect()) {
                    String igroupName = OntapStorageUtils.getIgroupName(svmName, host.getUuid());
                    logger.info("deleteAccessGroup: iGroup name '{}'", igroupName);

                    // Get the iGroup to retrieve its UUID
                    Map<String, Object> igroupParams = Map.of(
                            OntapStorageConstants.SVM_DOT_NAME, svmName,
                            OntapStorageConstants.NAME, igroupName
                    );

                    try {
                        OntapResponse<Igroup> igroupResponse = sanFeignClient.getIgroupResponse(authHeader, igroupParams);
                        if (igroupResponse == null || igroupResponse.getRecords() == null || igroupResponse.getRecords().isEmpty()) {
                            logger.warn("deleteAccessGroup: iGroup '{}' not found, may have been already deleted", igroupName);
                            return;
                        }

                        Igroup igroup = igroupResponse.getRecords().get(0);
                        String igroupUuid = igroup.getUuid();

                        if (igroupUuid == null || igroupUuid.isEmpty()) {
                            throw new CloudRuntimeException("iGroup UUID is null or empty for iGroup: " + igroupName);
                        }

                        logger.info("deleteAccessGroup: Deleting iGroup '{}' with UUID '{}'", igroupName, igroupUuid);

                        // Delete the iGroup using the UUID
                        sanFeignClient.deleteIgroup(authHeader, igroupUuid);

                        logger.info("deleteAccessGroup: Successfully deleted iGroup '{}'", igroupName);

                    } catch (FeignException e) {
                        if (e.status() == 404) {
                            logger.warn("deleteAccessGroup: iGroup '{}' does not exist (status 404), skipping deletion", igroupName);
                        } else {
                            logger.error("deleteAccessGroup: FeignException occurred: Status: {}, Exception: {}", e.status(), e.getMessage(), e);
                            throw e;
                        }
                    } catch (Exception e) {
                        logger.error("deleteAccessGroup: Exception occurred: {}", e.getMessage(), e);
                        throw e;
                    }
                }
            }
        } catch (FeignException e) {
            logger.error("deleteAccessGroup: FeignException occurred while deleting iGroup. Status: {}, Exception: {}", e.status(), e.getMessage(), e);
            throw new CloudRuntimeException("Failed to delete iGroup: " + e.getMessage(), e);
        } catch (Exception e) {
            logger.error("deleteAccessGroup: Failed to delete iGroup. Exception: {}", e.getMessage(), e);
            throw new CloudRuntimeException("Failed to delete iGroup: " + e.getMessage(), e);
        }
    }

    private boolean validateProtocolSupport(List<HostVO> hosts, ProtocolType protocolType) {
        for (HostVO host : hosts) {
            if (host == null || getHostInitiators(host, protocolType).isEmpty()) {
                return false;
            }
        }
        logger.trace("validateProtocolSupportAndFetchHostsIdentifier: All hosts support the protocol: " + protocolType.name());
        return true;
    }

    /**
     * Resolves and validates SAN host initiators for the given protocol:
     * IQN from {@code host.getStorageUrl()} for {@link ProtocolType#ISCSI}, or
     * comma-separated colon-hex WWPNs from {@code host_details} ({@link Host#HOST_FC_WWPNS}) for {@link ProtocolType#FC}.
     */
    List<String> getHostInitiators(HostVO host, ProtocolType protocolType) {
        if (host == null || protocolType == null) {
            return Collections.emptyList();
        }
        if (protocolType == ProtocolType.ISCSI) {
            String storageUrl = host.getStorageUrl();
            if (storageUrl == null || storageUrl.trim().isEmpty() || !storageUrl.startsWith(OntapStorageConstants.IQN)) {
                return Collections.emptyList();
            }
            return Collections.singletonList(storageUrl);
        }
        if (protocolType == ProtocolType.FC) {
            if (hostDetailsDao == null) {
                return Collections.emptyList();
            }
            DetailVO detail = hostDetailsDao.findDetail(host.getId(), Host.HOST_FC_WWPNS);
            if (detail == null || detail.getValue() == null || detail.getValue().trim().isEmpty()) {
                return Collections.emptyList();
            }
            Set<String> wwpns = new LinkedHashSet<>();
            for (String token : detail.getValue().split(OntapStorageConstants.COMMA)) {
                String trimmed = token.trim().toLowerCase(Locale.ROOT);
                if (!trimmed.matches(OntapStorageConstants.WWPN_REGEX)) {
                    logger.warn("Invalid FC WWPN [{}] for host [{}]", token, host.getUuid());
                    return Collections.emptyList();
                }
                wwpns.add(trimmed);
            }
            return new ArrayList<>(wwpns);
        }
        return Collections.emptyList();
    }

    @Override
    public AccessGroup updateAccessGroup(AccessGroup accessGroup) {
        return null;
    }

    @Override
    public AccessGroup getAccessGroup(Map<String, String> values) {
        logger.trace("getAccessGroup : fetching Igroup with params {} ", values);
        if (values == null || values.isEmpty()) {
            logger.error("getAccessGroup: get Igroup failed. Invalid request: {}", values);
            throw new CloudRuntimeException("get Igroup Failed, invalid request");
        }
        String svmName = values.get(OntapStorageConstants.SVM_DOT_NAME);
        String igroupName = values.get(OntapStorageConstants.NAME);
        if (svmName == null || igroupName == null || svmName.isEmpty() || igroupName.isEmpty()) {
            logger.error("getAccessGroup: get Igroup failed. Invalid svm:{} or igroup name: {}", svmName, igroupName);
            throw new CloudRuntimeException("Failed to get Igroup, invalid request");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            Map<String, Object> queryParams = Map.of(OntapStorageConstants.SVM_DOT_NAME, svmName, OntapStorageConstants.NAME, igroupName, OntapStorageConstants.FIELDS, OntapStorageConstants.INITIATORS);
            OntapResponse<Igroup> igroupResponse = sanFeignClient.getIgroupResponse(authHeader, queryParams);
            if (igroupResponse == null || igroupResponse.getRecords() == null || igroupResponse.getRecords().isEmpty()) {
                logger.warn("getAccessGroup: Igroup '{}' not found on SVM '{}'. Returning null.", igroupName, svmName);
                return null;
            }
            Igroup igroup = igroupResponse.getRecords().get(0);
            AccessGroup accessGroup = new AccessGroup();
            accessGroup.setIgroup(igroup);
            return accessGroup;
        } catch (FeignException e) {
            if (e.status() == 404) {
                logger.warn("getAccessGroup: Igroup '{}' not found on SVM '{}' (status 404). Returning null.", igroupName, svmName);
                return null;
            }
            logger.error("FeignException occurred while fetching Igroup, Status: {}, Exception: {}", e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to fetch Igroup poolDetails: " + e.getMessage());
        } catch (Exception e) {
            logger.error("Exception occurred while fetching Igroup, Exception: {}", e.getMessage());
            throw new CloudRuntimeException("Failed to fetch Igroup poolDetails: " + e.getMessage());
        }
    }

    @Override
    public void enableLogicalAccess(Map<String, String> values) {
        logger.trace("enableLogicalAccess : Creating LunMap with values {} ", values);
        if (values == null) {
            logger.error("enableLogicalAccess: LunMap creation failed. Invalid request values: null");
            throw new CloudRuntimeException("Failed to create LunMap, invalid request");
        }
        String svmName = values.get(OntapStorageConstants.SVM_DOT_NAME);
        String lunName = values.get(OntapStorageConstants.LUN_DOT_NAME);
        String igroupName = values.get(OntapStorageConstants.IGROUP_DOT_NAME);
        if (svmName == null || lunName == null || igroupName == null || svmName.isEmpty() || lunName.isEmpty() || igroupName.isEmpty()) {
            logger.error("enableLogicalAccess: LunMap creation failed. Invalid request values: {}", values);
            throw new CloudRuntimeException("Failed to create LunMap, invalid request");
        }
        try {
            // Get AuthHeader
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            // Create LunMap
            LunMap lunMapRequest = new LunMap();
            Svm svm = new Svm();
            svm.setName(svmName);
            lunMapRequest.setSvm(svm);
            //Set Lun name
            Lun lun = new Lun();
            lun.setName(lunName);
            lunMapRequest.setLun(lun);
            //Set Igroup name
            Igroup igroup = new Igroup();
            igroup.setName(igroupName);
            lunMapRequest.setIgroup(igroup);
            try {
                // return_records is false. The host path comes from the LUN serial number, not this response.
                sanFeignClient.createLunMap(authHeader, false, lunMapRequest);
            } catch (Exception feignEx) {
                String errMsg = feignEx.getMessage();
                if (errMsg != null && errMsg.contains(("LUN already mapped to this group"))) {
                    logger.warn("enableLogicalAccess: LunMap for Lun: {} and igroup: {} already exists.", lunName, igroupName);
                } else {
                    logger.error("enableLogicalAccess: Exception during Feign call: {}", feignEx.getMessage(), feignEx);
                    throw feignEx;
                }
            }
            logger.trace("enableLogicalAccess: LunMap ensured for Lun: {} and igroup: {}", lunName, igroupName);
        } catch (Exception e) {
            logger.error("Exception occurred while creating LunMap", e);
            throw new CloudRuntimeException("Failed to create LunMap: " + e.getMessage());
        }
    }

    public void disableLogicalAccess(Map<String, String> values) {
        logger.trace("disableLogicalAccess : Deleting LunMap with values {} ", values);
        if (values == null) {
            logger.error("disableLogicalAccess: LunMap deletion failed. Invalid request values: null");
            throw new CloudRuntimeException(" Failed to delete LunMap, invalid request");
        }
        String lunUUID = values.get(OntapStorageConstants.LUN_DOT_UUID);
        String igroupUUID = values.get(OntapStorageConstants.IGROUP_DOT_UUID);
        if (lunUUID == null || igroupUUID == null || lunUUID.isEmpty() || igroupUUID.isEmpty()) {
            logger.error("disableLogicalAccess: LunMap deletion failed. Invalid request values: {}", values);
            throw new CloudRuntimeException(" Failed to delete LunMap, invalid request");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            sanFeignClient.deleteLunMap(authHeader, lunUUID, igroupUUID);
            logger.info("disableLogicalAccess: LunMap deleted successfully.");
        } catch (FeignException e) {
            if (e.status() == 404) {
                logger.warn("disableLogicalAccess: LunMap with Lun UUID: {} and igroup UUID: {} does not exist, skipping deletion", lunUUID, igroupUUID);
                return;
            }
            logger.error("FeignException occurred while deleting LunMap, Status: {}, Exception: {}", e.status(), e.getMessage());
            throw new CloudRuntimeException("Failed to delete LunMap: " + e.getMessage());
        } catch (Exception e) {
            logger.error("Exception occurred while deleting LunMap, Exception: {}", e.getMessage());
            throw new CloudRuntimeException("Failed to delete LunMap: " + e.getMessage());
        }
    }

    // GET-only helper: returns true if the LUN-map exists; otherwise false
    @Override
    public boolean getLogicalAccess(Map<String, String> values) {
        logger.trace("getLogicalAccess : Fetching LunMap with values {} ", values);
        if (values == null) {
            logger.error("getLogicalAccess: Invalid request values: null");
            throw new CloudRuntimeException(" Invalid request");
        }
        String svmName = values.get(OntapStorageConstants.SVM_DOT_NAME);
        String lunName = values.get(OntapStorageConstants.LUN_DOT_NAME);
        String igroupName = values.get(OntapStorageConstants.IGROUP_DOT_NAME);
        if (svmName == null || lunName == null || igroupName == null || svmName.isEmpty() || lunName.isEmpty() || igroupName.isEmpty()) {
            logger.error("getLogicalAccess: Invalid request values: {}", values);
            throw new CloudRuntimeException(" Invalid request");
        }
        try {
            String authHeader = OntapStorageUtils.generateAuthHeader(storage.getUsername(), storage.getPassword());
            OntapResponse<LunMap> lunMapResponse = sanFeignClient.getLunMapResponse(authHeader,
                    Map.of(
                            OntapStorageConstants.SVM_DOT_NAME, svmName,
                            OntapStorageConstants.LUN_DOT_NAME, lunName,
                            OntapStorageConstants.IGROUP_DOT_NAME, igroupName
                    ));
            return lunMapResponse != null && lunMapResponse.getRecords() != null && !lunMapResponse.getRecords().isEmpty();
        } catch (Exception e) {
            logger.warn("getLogicalAccess: LunMap not found for Lun: {} and igroup: {} ({}).", lunName, igroupName, e.getMessage());
            return false;
        }
    }

    @Override
    public void ensureLunMapped(String svmName, String lunName, String accessGroupName) {
        logger.trace("ensureLunMapped: Ensuring LUN [{}] is mapped to igroup [{}] on SVM [{}]", lunName, accessGroupName, svmName);

        Map<String, String> mapRequest = Map.of(
                OntapStorageConstants.LUN_DOT_NAME, lunName,
                OntapStorageConstants.SVM_DOT_NAME, svmName,
                OntapStorageConstants.IGROUP_DOT_NAME, accessGroupName
        );
        if (getLogicalAccess(mapRequest)) {
            logger.info("ensureLunMapped: Existing LunMap found for LUN [{}] in igroup [{}]", lunName, accessGroupName);
            return;
        }

        enableLogicalAccess(mapRequest);
        logger.trace("ensureLunMapped: Successfully mapped LUN [{}] to igroup [{}]", lunName, accessGroupName);
    }

    /**
     * Reverts a LUN to a snapshot using the ONTAP CLI-based snapshot file restore API.
     *
     * <p>ONTAP REST API (CLI passthrough):
     * {@code POST /api/private/cli/volume/snapshot/restore-file}</p>
     *
     * <p>This method uses the CLI native API which is more reliable and works
     * consistently for both NFS files and iSCSI LUNs.</p>
     *
     * @param snapshotName  The ONTAP FlexVolume snapshot name
     * @param flexVolUuid   The FlexVolume UUID (not used in CLI API, kept for interface consistency)
     * @param snapshotUuid  The ONTAP snapshot UUID (not used in CLI API, kept for interface consistency)
     * @param volumePath    The LUN name (used to construct the path)
     * @param lunUuid       The LUN UUID (not used in CLI API, kept for interface consistency)
     * @param flexVolName   The FlexVolume name (required for CLI API)
     * @return JobResponse for the async restore operation
     */
    @Override
    public JobResponse revertSnapshotForCloudStackVolume(String snapshotName, String flexVolUuid,
                                                          String snapshotUuid, String volumePath,
                                                          String lunUuid, String flexVolName) {
        logger.trace("revertSnapshotForCloudStackVolume [iSCSI]: Restoring LUN [{}] from snapshot [{}] on FlexVol [{}]",
                volumePath, snapshotName, flexVolName);

        if (snapshotName == null || snapshotName.isEmpty()) {
            throw new CloudRuntimeException("Snapshot name is required for iSCSI snapshot revert");
        }
        if (flexVolName == null || flexVolName.isEmpty()) {
            throw new CloudRuntimeException("FlexVolume name is required for iSCSI snapshot revert");
        }
        if (volumePath == null || volumePath.isEmpty()) {
            throw new CloudRuntimeException("LUN path is required for iSCSI snapshot revert");
        }

        String authHeader = getAuthHeader();
        String svmName = storage.getSvmName();

        // Prepare the LUN path for ONTAP CLI API (ensure it starts with "/")
        String ontapLunPath = volumePath.startsWith("/") ? volumePath : "/" + volumePath;

        // Create CLI snapshot restore request
        CliSnapshotRestoreRequest restoreRequest = new CliSnapshotRestoreRequest(
                svmName, flexVolName, snapshotName, ontapLunPath);

        logger.trace("revertSnapshotForCloudStackVolume: Calling CLI file restore API with vserver={}, volume={}, snapshot={}, path={}",
                svmName, flexVolName, snapshotName, ontapLunPath);

        return getSnapshotFeignClient().restoreFileFromSnapshotCli(authHeader, restoreRequest);
    }
}
