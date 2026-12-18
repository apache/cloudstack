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
package com.cloud.storage.dao;

import java.util.Date;
import java.util.List;

import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Storage.ImageFormat;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.utils.Pair;
import com.cloud.utils.db.GenericDao;
import com.cloud.utils.fsm.StateDao;

public interface VolumeDao extends GenericDao<VolumeVO, Long>, StateDao<Volume.State, Volume.Event, Volume> {

    List<VolumeVO> findDetachedByAccount(long accountId);

    List<VolumeVO> findByAccount(long accountId);

    /**
     * Lists IDs of volumes that are detached or attached to user VMs, leaving out system VM and router volumes.
     */
    List<Long> listUserVolumeIdsByAccountOrDomainsAndState(Long accountId, List<Long> domainIds, Volume.State state);

    List<VolumeVO> findIncludingRemovedByAccount(long accountId);

    Pair<Long, Long> getCountAndTotalByPool(long poolId);

    Pair<Long, Long> getNonDestroyedCountAndTotalByPool(long poolId);

    long getVMSnapshotSizeByPool(long poolId);

    List<VolumeVO> findByInstance(long id);

    List<VolumeVO> findByInstanceAndType(long id, Volume.Type vType);

    List<VolumeVO> findByInstanceAndNotStates(long id, Volume.State...states);

    List<VolumeVO> findIncludingRemovedByInstanceAndType(long id, Volume.Type vType);

    List<VolumeVO> findNonDestroyedVolumesByInstanceIdAndPoolId(long instanceId, long poolId);

    List<VolumeVO> findByInstanceIdDestroyed(long vmId);

    List<VolumeVO> findByPod(long podId);

    List<VolumeVO> findByDc(long dcId);

    List<VolumeVO> findByAccountAndPod(long accountId, long podId);

    List<VolumeVO> findByTemplateAndZone(long templateId, long zoneId);

    void deleteVolumesByInstance(long instanceId);

    void attachVolume(long volumeId, long vmId, long deviceId);

    void detachVolume(long volumeId);

    /**
     * Clears the attachment of the volume only if it is still attached to the given VM.
     *
     * @return true if the attachment was cleared; false if the volume is no longer attached to vmId
     */
    boolean detachVolume(long volumeId, long vmId);

    boolean isAnyVolumeActivelyUsingTemplateOnPool(long templateId, long poolId);

    List<VolumeVO> findCreatedByInstance(long id);

    List<VolumeVO> findNonDestroyedVolumesByPoolId(long poolId);

    VolumeVO findByPoolIdName(long poolId, String name);

    List<VolumeVO> findNonDestroyedVolumesByPoolId(long poolId, Volume.Type volumeType);

    List<VolumeVO> findByPoolIdAndState(long poolid, Volume.State state);

    List<VolumeVO> findByInstanceAndDeviceId(long instanceId, long deviceId);

    List<VolumeVO> findUsableVolumesForInstance(long instanceId);

    Long countAllocatedVolumesForAccount(long accountId);

    HypervisorType getHypervisorType(long volumeId);

    List<VolumeVO> listVolumesToBeDestroyed();

    List<VolumeVO> listVolumesToBeDestroyed(Date date);

    ImageFormat getImageFormat(Long volumeId);

    List<VolumeVO> findReadyRootVolumesByInstance(long instanceId);

    List<VolumeVO> findReadyAndAllocatedRootVolumesByInstance(long instanceId);

    List<Long> listPoolIdsByVolumeCount(long dcId, Long podId, Long clusterId, long accountId);

    List<Long> listZoneWidePoolIdsByVolumeCount(long dcId, long accountId);

    List<VolumeVO> findIncludingRemovedByZone(long zoneId);

    /**
     * Lists all volumes using a given passphrase ID
     * @param passphraseId
     * @return list of volumes
     */
    List<VolumeVO> listVolumesByPassphraseId(long passphraseId);

    /**
     * List volumes with passphrase_id for migration to KMS
     *
     * @param zoneId    Zone ID (required)
     * @param accountId Account ID filter (optional, null for all accounts)
     * @param domainId  Domain ID filter (optional, null for all domains)
     * @param limit     Maximum number of volumes to return
     * @return list of volumes that need migration
     */
    Pair<List<VolumeVO>, Integer> listVolumesForKMSMigration(Long zoneId, Long accountId, Long domainId, Integer limit);

    /**
     * Gets the Total Primary Storage space allocated for an account
     *
     * @param accountId
     * @param virtualRouters list of ids of virtual router VMs under this account
     * @return total Primary Storage space (in bytes) used
     */
    long primaryStorageUsedForAccount(long accountId, List<Long> virtualRouters);

    /**
     * Gets the Total Secondary Storage space used by volumes allocated for an account
     * @return total Secondary Storage space (in bytes) used
     */
    long secondaryStorageUsedForAccount(long accountId);

    /***
     * @return the scope of the storage pool where the volume is present (ZONE/CLUSTER)
     */
    ScopeType getVolumeStoragePoolScope(long volumeId);

    /***
     * Updates the destVol uuid with srcVol uuid and sets the srcVol uuid as null.
     * @return returns true if transaction is successful.
     */
    boolean updateUuid(long srcVolId, long destVolId);

    /**
     *  Updates the disk offering for the given volume.
     */
    void updateDiskOffering(long volumeId, long diskOfferingId);

    /**
     *  Retrieves volumes that use the disk offering passed as parameter.
     *
     * @param diskOfferingId the disk offering ID.
     * @return the list of volumes that uses that disk offering.
     */
    List<VolumeVO> findByDiskOfferingId(long diskOfferingId);
    VolumeVO getInstanceRootVolume(long instanceId);

    void updateAndRemoveVolume(VolumeVO volume);

    List<VolumeVO> listByPoolIdAndPaths(long id, List<String> pathList);

    VolumeVO findByPoolIdAndPath(long id, String path);

    List<VolumeVO> listByIds(List<Long> ids);

    List<VolumeVO> listAllocatedVolumesForAccountDiskOfferingIdsAndNotForVms(long accountId, List<Long> diskOfferingIds, List<Long> vmIds);

    List<VolumeVO> searchRemovedByVms(List<Long> vmIds, Long batchSize);

    VolumeVO findOneByIScsiName(String iScsiName);

    int getVolumeCountByOfferingId(long diskOfferingId);

    VolumeVO findByLastIdAndState(long lastVolumeId, Volume.State...states);

    boolean existsWithKmsKey(long kmsKeyId);

    /**
     * Returns true if any VM with a Ready ROOT volume on poolId also has an attached
     * Ready DATADISK on a different primary storage pool. Existence check only
     * ({@code LIMIT 1}); does not load volumes into memory.
     */
    boolean hasMultiPrimaryStoragePoolVm(long poolId);

    /**
     *  Retrieves volume by its externalId
     *
     * @param externalUuid
     * @return Volume Object of matching search criteria
     */
    VolumeVO findByExternalUuid(String externalUuid);

    List<VolumeVO> findByKmsWrappedKeyId(Long kmsWrappedKeyId);

    /**
     * All volumes that reference the given KMS wrapped key, including removed ones. Snapshots of a removed volume
     * still need the key of that volume.
     */
    List<VolumeVO> listIncludingRemovedByKmsWrappedKeyId(long kmsWrappedKeyId);

    /**
     * All volumes that reference the given passphrase, including removed ones.
     */
    List<VolumeVO> listIncludingRemovedByPassphraseId(long passphraseId);

    /**
     * Removed or expunged volumes whose KMS wrapped key has not been removed yet. Their key may no longer be needed
     * once their snapshots are gone; used by the storage garbage collector to release it.
     */
    List<VolumeVO> listRemovedOrExpungedWithKmsWrappedKey();

    /**
     * Removed or expunged volumes that still reference a passphrase. Used by the storage garbage collector to release
     * the passphrase once it is no longer needed.
     */
    List<VolumeVO> listRemovedOrExpungedWithPassphrase();
}
