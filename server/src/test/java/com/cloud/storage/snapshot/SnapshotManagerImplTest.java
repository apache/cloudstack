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
package com.cloud.storage.snapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.apache.cloudstack.api.command.user.snapshot.DeleteSnapshotPoliciesCmd;
import org.apache.cloudstack.api.command.user.snapshot.ListSnapshotPoliciesCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.subsystem.api.storage.CreateCmdResult;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreManager;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotResult;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotService;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.framework.async.AsyncCallFuture;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.mockito.stubbing.Answer;

import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.event.ActionEventUtils;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.org.Grouping;
import com.cloud.server.TaggedResourceService;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Snapshot;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.SnapshotPolicyVO;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.SnapshotDetailsDao;
import com.cloud.storage.dao.SnapshotDetailsVO;
import com.cloud.storage.dao.SnapshotPolicyDao;
import com.cloud.storage.dao.SnapshotZoneDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountVO;
import com.cloud.user.ResourceLimitService;
import com.cloud.user.User;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Pair;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.vm.dao.UserVmDao;

@RunWith(MockitoJUnitRunner.class)
public class SnapshotManagerImplTest {
    @Mock
    AccountDao accountDao;
    @Mock
    SnapshotDao snapshotDao;
    @Mock
    AccountManager accountManager;
    @Mock
    SnapshotService snapshotService;
    @Mock
    SnapshotDataFactory snapshotFactory;
    @Mock
    ResourceLimitService resourceLimitService;
    @Mock
    DataCenterDao dataCenterDao;
    @Mock
    SnapshotDataStoreDao snapshotStoreDao;
    @Mock
    DataStoreManager dataStoreManager;
    @Mock
    SnapshotZoneDao snapshotZoneDao;
    @Mock
    VolumeDao volumeDao;
    @Mock
    SnapshotPolicyDao snapshotPolicyDao;
    @Mock
    SnapshotScheduler snapshotScheduler;
    @Mock
    TaggedResourceService taggedResourceService;
    @Mock
    PrimaryDataStoreDao primaryDataStoreDao;
    @Mock
    VolumeDataFactory volFactory;
    @Mock
    UserVmDao userVmDao;
    @Mock
    SnapshotDetailsDao snapshotDetailsDao;

    @InjectMocks
    SnapshotManagerImpl snapshotManager = new SnapshotManagerImpl();

    @Before
    public void setUp() {
        snapshotManager._snapshotPolicyDao = snapshotPolicyDao;
        snapshotManager._volsDao = volumeDao;
        snapshotManager._accountMgr = accountManager;
        snapshotManager._snapSchedMgr = snapshotScheduler;
        snapshotManager.taggedResourceService = taggedResourceService;
        snapshotManager._storagePoolDao = primaryDataStoreDao;
    }

    @After
    public void tearDown() {
        CallContext.unregister();
    }

    @Test
    public void testAllocSnapshotRejectsDuplicateNameForVolume() {
        long volumeId = 1L;
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        try {
            VolumeInfo volume = Mockito.mock(VolumeInfo.class);
            Mockito.when(volFactory.getVolume(volumeId)).thenReturn(volume);
            DataStore dataStore = Mockito.mock(DataStore.class);
            Mockito.when(volume.getDataStore()).thenReturn(dataStore);
            Mockito.when(dataStore.getId()).thenReturn(10L);
            StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);
            Mockito.when(primaryDataStoreDao.findById(10L)).thenReturn(pool);
            Mockito.when(pool.getScope()).thenReturn(ScopeType.ZONE);
            Mockito.when(pool.getHypervisor()).thenReturn(HypervisorType.None);
            Mockito.when(volume.getInstanceId()).thenReturn(null);
            Mockito.when(volume.getAccountId()).thenReturn(2L);

            Mockito.when(snapshotDao.findByVolumeIdAndNameNotInStatus(volumeId, "dup", Snapshot.State.Destroyed, Snapshot.State.Error))
                    .thenReturn(Mockito.mock(SnapshotVO.class));

            Assert.assertThrows(InvalidParameterValueException.class, () ->
                    snapshotManager.allocSnapshot(volumeId, Snapshot.MANUAL_POLICY_ID, "dup", null));
        } finally {
            CallContext.unregister();
        }
    }

    @Test
    public void testAllocSnapshotDoesNotCheckDuplicateForAutoGeneratedName() {
        long volumeId = 1L;
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        try {
            VolumeInfo volume = Mockito.mock(VolumeInfo.class);
            Mockito.when(volFactory.getVolume(volumeId)).thenReturn(volume);
            DataStore dataStore = Mockito.mock(DataStore.class);
            Mockito.when(volume.getDataStore()).thenReturn(dataStore);
            Mockito.lenient().when(dataStore.getId()).thenReturn(10L);
            StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);
            Mockito.lenient().when(primaryDataStoreDao.findById(10L)).thenReturn(pool);
            Mockito.lenient().when(pool.getScope()).thenReturn(ScopeType.ZONE);
            Mockito.lenient().when(pool.getHypervisor()).thenReturn(HypervisorType.None);
            Mockito.when(volume.getInstanceId()).thenReturn(null);
            Mockito.when(volume.getAccountId()).thenReturn(2L);

            // A recurring snapshot carries no caller-supplied name, so the auto-generated name must not be checked.
            Mockito.lenient().when(snapshotDao.findByVolumeIdAndNameNotInStatus(Mockito.eq(volumeId), Mockito.anyString(),
                    Mockito.eq(Snapshot.State.Destroyed), Mockito.eq(Snapshot.State.Error)))
                    .thenReturn(Mockito.mock(SnapshotVO.class));

            try {
                snapshotManager.allocSnapshot(volumeId, Snapshot.MANUAL_POLICY_ID, null, null);
            } catch (Exception e) {
                // The rest of allocSnapshot is not stubbed here; this test only asserts the duplicate-name guard is
                // not applied to an auto-generated name.
            }

            Mockito.verify(snapshotDao, Mockito.never()).findByVolumeIdAndNameNotInStatus(Mockito.eq(volumeId),
                    Mockito.anyString(), Mockito.eq(Snapshot.State.Destroyed), Mockito.eq(Snapshot.State.Error));
        } finally {
            CallContext.unregister();
        }
    }

    @Test
    public void testGetSnapshotZoneImageStoreValid() {
        final long snapshotId = 1L;
        final long zoneId = 1L;
        final long storeId = 1L;
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getDataStoreId()).thenReturn(storeId);
        Mockito.when(ref.getRole()).thenReturn(DataStoreRole.Image);
        List<SnapshotDataStoreVO> snapshotStoreList = List.of(Mockito.mock(SnapshotDataStoreVO.class), ref);
        Mockito.when(dataStoreManager.getStoreZoneId(storeId, DataStoreRole.Image)).thenReturn(zoneId);
        Mockito.when(dataStoreManager.getDataStore(storeId, DataStoreRole.Image)).thenReturn(Mockito.mock(DataStore.class));
        Mockito.when(snapshotStoreDao.listReadyBySnapshot(snapshotId, DataStoreRole.Image)).thenReturn(snapshotStoreList);
        DataStore store = snapshotManager.getSnapshotZoneImageStore(snapshotId, zoneId);
        Assert.assertNotNull(store);
    }

    @Test
    public void testGetSnapshotZoneImageStoreNull() {
        final long snapshotId = 1L;
        final long zoneId = 1L;
        final long storeId = 1L;
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getDataStoreId()).thenReturn(storeId);
        Mockito.when(ref.getRole()).thenReturn(DataStoreRole.Image);
        List<SnapshotDataStoreVO> snapshotStoreList = List.of(ref);
        Mockito.when(dataStoreManager.getStoreZoneId(storeId, DataStoreRole.Image)).thenReturn(100L);
        Mockito.when(snapshotStoreDao.listReadyBySnapshot(snapshotId, DataStoreRole.Image)).thenReturn(snapshotStoreList);
        DataStore store = snapshotManager.getSnapshotZoneImageStore(snapshotId, zoneId);
        Assert.assertNull(store);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetStoreRefsAndZonesForSnapshotDeleteException() {
        final long snapshotId = 1L;
        final long zoneId = 1L;
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(null);
        snapshotManager.getStoreRefsAndZonesForSnapshotDelete(snapshotId, zoneId);
    }

    @Test
    public void testGetStoreRefsAndZonesForSnapshotDeleteMultiZones() {
        final long snapshotId = 1L;
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getDataStoreId()).thenReturn(1L);
        Mockito.when(ref.getRole()).thenReturn(DataStoreRole.Image);
        SnapshotDataStoreVO ref1 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref1.getDataStoreId()).thenReturn(2L);
        Mockito.when(ref1.getRole()).thenReturn(DataStoreRole.Image);
        List<SnapshotDataStoreVO> snapshotStoreList = List.of(ref, ref1);
        Mockito.when(snapshotStoreDao.findBySnapshotIdWithNonDestroyedState(snapshotId)).thenReturn(snapshotStoreList);
        Mockito.when(dataStoreManager.getStoreZoneId(1L, DataStoreRole.Image)).thenReturn(100L);
        Mockito.when(dataStoreManager.getStoreZoneId(2L, DataStoreRole.Image)).thenReturn(101L);
        Pair<List<SnapshotDataStoreVO>, List<Long>> pair = snapshotManager.getStoreRefsAndZonesForSnapshotDelete(snapshotId, null);
        Assert.assertNotNull(pair.first());
        Assert.assertNotNull(pair.second());
        Assert.assertEquals(snapshotStoreList.size(), pair.first().size());
        Assert.assertEquals(2, pair.second().size());
    }

    @Test
    public void testGetStoreRefsAndZonesForSnapshotDeleteSingle() {
        final long snapshotId = 1L;
        final long zoneId = 1L;
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(Mockito.mock(DataCenterVO.class));
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getDataStoreId()).thenReturn(1L);
        Mockito.when(ref.getRole()).thenReturn(DataStoreRole.Image);
        SnapshotDataStoreVO ref1 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref1.getDataStoreId()).thenReturn(2L);
        Mockito.when(ref1.getRole()).thenReturn(DataStoreRole.Primary);
        SnapshotDataStoreVO ref2 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref2.getDataStoreId()).thenReturn(3L);
        Mockito.when(ref2.getRole()).thenReturn(DataStoreRole.Image);
        List<SnapshotDataStoreVO> snapshotStoreList = List.of(ref, ref1, ref2);
        Mockito.when(snapshotStoreDao.findBySnapshotIdWithNonDestroyedState(snapshotId)).thenReturn(snapshotStoreList);
        Mockito.when(dataStoreManager.getStoreZoneId(1L, DataStoreRole.Image)).thenReturn(zoneId);
        Mockito.when(dataStoreManager.getStoreZoneId(2L, DataStoreRole.Primary)).thenReturn(zoneId);
        Mockito.when(dataStoreManager.getStoreZoneId(3L, DataStoreRole.Image)).thenReturn(2L);
        Pair<List<SnapshotDataStoreVO>, List<Long>> pair = snapshotManager.getStoreRefsAndZonesForSnapshotDelete(snapshotId, zoneId);
        Assert.assertNotNull(pair.first());
        Assert.assertNotNull(pair.second());
        Assert.assertEquals(snapshotStoreList.size() - 1, pair.first().size());
        Assert.assertEquals(1, pair.second().size());
    }
    @Test
    public void testValidatePolicyZonesNoZones() {
        snapshotManager.validatePolicyZones(null, null, Mockito.mock(VolumeVO.class), Mockito.mock(Account.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidatePolicyZonesVolumeEdgeZone() {
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getType()).thenReturn(DataCenter.Type.Edge);
        Mockito.when(dataCenterDao.findById(1L)).thenReturn(zone);
        snapshotManager.validatePolicyZones(List.of(1L), null, volumeVO, Mockito.mock(Account.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidatePolicyZonesNullZone() {
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(dataCenterDao.findById(1L)).thenReturn(zone);
        Mockito.when(dataCenterDao.findById(2L)).thenReturn(null);
        snapshotManager.validatePolicyZones(List.of(2L), null, volumeVO, Mockito.mock(Account.class));
    }

    @Test(expected = PermissionDeniedException.class)
    public void testValidatePolicyZonesDisabledZone() {
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(dataCenterDao.findById(1L)).thenReturn(zone);
        DataCenterVO zone1 = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone1.getAllocationState()).thenReturn(Grouping.AllocationState.Disabled);
        Mockito.when(dataCenterDao.findById(2L)).thenReturn(zone1);
        Mockito.when(accountManager.isRootAdmin(Mockito.anyLong())).thenReturn(false);
        snapshotManager.validatePolicyZones(List.of(2L), null, volumeVO, Mockito.mock(Account.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidatePolicyZonesEdgeZone() {
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(dataCenterDao.findById(1L)).thenReturn(zone);
        DataCenterVO zone1 = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone1.getType()).thenReturn(DataCenter.Type.Edge);
        Mockito.when(zone1.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
        Mockito.when(dataCenterDao.findById(2L)).thenReturn(zone1);
        snapshotManager.validatePolicyZones(List.of(2L), null, volumeVO, Mockito.mock(Account.class));
    }

    @Test
    public void testValidatePolicyZonesValidZone() {
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(dataCenterDao.findById(1L)).thenReturn(zone);
        DataCenterVO zone1 = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone1.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(zone1.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
        Mockito.when(dataCenterDao.findById(2L)).thenReturn(zone1);
        snapshotManager.validatePolicyZones(List.of(2L), null, volumeVO, Mockito.mock(Account.class));
    }

    @Test
    public void testCopyNewSnapshotToZonesNoZones() {
        snapshotManager.copyNewSnapshotToZones(1L, 1L, new ArrayList<>());
    }

    @Test
    public void testCopyNewSnapshotToZones() {
        final long snapshotId = 1L;
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getId()).thenReturn(snapshotId);
        Mockito.when(snapshotVO.getAccountId()).thenReturn(1L);
        Mockito.when(snapshotDao.findById(snapshotId)).thenReturn(snapshotVO);
        final long zoneId = 1L;
        final long storeId = 1L;
        final long destZoneId = 2L;
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getId()).thenReturn(destZoneId);
        Mockito.when(dataCenterDao.findById(destZoneId)).thenReturn(zone);
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getDataStoreId()).thenReturn(storeId);
        Mockito.when(ref.getRole()).thenReturn(DataStoreRole.Image);
        List<SnapshotDataStoreVO> snapshotStoreList = List.of(Mockito.mock(SnapshotDataStoreVO.class), ref);
        Mockito.when(dataStoreManager.getStoreZoneId(storeId, DataStoreRole.Image)).thenReturn(zoneId);
        DataStore store = Mockito.mock(DataStore.class);
        Mockito.when(store.getId()).thenReturn(storeId);
        Mockito.when(dataStoreManager.getDataStore(storeId, DataStoreRole.Image)).thenReturn(store);
        Mockito.when(snapshotStoreDao.listReadyBySnapshot(snapshotId, DataStoreRole.Image)).thenReturn(snapshotStoreList);
        Mockito.when(snapshotFactory.getSnapshot(Mockito.anyLong(), Mockito.any())).thenReturn(Mockito.mock(SnapshotInfo.class));
        CreateCmdResult result = Mockito.mock(CreateCmdResult.class);
        Mockito.when(result.isFailed()).thenReturn(false);
        Mockito.when(result.getPath()).thenReturn("SOMEPATH");
        AsyncCallFuture<CreateCmdResult> future = Mockito.mock(AsyncCallFuture.class);
        Mockito.when(dataStoreManager.getImageStoresByScopeExcludingReadOnly(Mockito.any())).thenReturn(List.of(Mockito.mock(DataStore.class)));
        Mockito.when(dataStoreManager.getImageStoreWithFreeCapacity(Mockito.anyList())).thenReturn(Mockito.mock(DataStore.class));
        Mockito.when(snapshotStoreDao.findByStoreSnapshot(DataStoreRole.Image, 1L, 1L)).thenReturn(Mockito.mock(SnapshotDataStoreVO.class));
        AccountVO account = Mockito.mock(AccountVO.class);
        Mockito.when(account.getId()).thenReturn(1L);
        Mockito.when(accountDao.findById(Mockito.anyLong())).thenReturn(account);
        SnapshotResult result1 = Mockito.mock(SnapshotResult.class);
        Mockito.when(result1.isFailed()).thenReturn(false);
        AsyncCallFuture<SnapshotResult> future1 = Mockito.mock(AsyncCallFuture.class);
        try {
            Mockito.when(future.get()).thenReturn(result);
            Mockito.when(snapshotService.queryCopySnapshot(Mockito.any())).thenReturn(future);
            Mockito.when(future1.get()).thenReturn(result1);
            Mockito.when(snapshotService.copySnapshot(Mockito.any(SnapshotInfo.class), Mockito.anyString(), Mockito.any(DataStore.class))).thenReturn(future1);
        } catch (ResourceUnavailableException | ExecutionException | InterruptedException e) {
            Assert.fail(e.getMessage());
        }
        List<Long> addedZone = new ArrayList<>();
        Mockito.doAnswer((Answer<Void>) invocation -> {
            Long zoneId1 = (Long) invocation.getArguments()[1];
            addedZone.add(zoneId1);
            return null;
        }).when(snapshotZoneDao).addSnapshotToZone(Mockito.anyLong(), Mockito.anyLong());
        try (MockedStatic<ActionEventUtils> utilities = Mockito.mockStatic(ActionEventUtils.class)) {
            utilities.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyString(),
                    Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(), Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(1L);
            snapshotManager.copyNewSnapshotToZones(snapshotId, 1L, List.of(2L));
            Assert.assertEquals(1, addedZone.size());
        }
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyNoSnapshot() {
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L), null, false);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyNoSnapshotBackup() {
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L), null, false);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyNotOnSecondary() {
        final long snapshotId = 1L;
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        Mockito.when(snapshotVO.getLocationType()).thenReturn(Snapshot.LocationType.PRIMARY);
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L), null, false);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyDestNotSpecified() {
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, new ArrayList<>(), 1L, false);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyDestContainsSource() {
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        Mockito.when(snapshotVO.getVolumeId()).thenReturn(1L);
        Mockito.when(volumeDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(VolumeVO.class));
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L, 1L), 1L, false);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGetCheckedSnapshotForCopyNullSourceZone() {
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        Mockito.when(snapshotVO.getVolumeId()).thenReturn(1L);
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(1L);
        Mockito.when(volumeDao.findById(Mockito.anyLong())).thenReturn(volumeVO);
        snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L, 101L), null, false);
    }

    @Test
    public void testGetCheckedSnapshotForCopyValid() {
        final Long zoneId = 1L;
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        Mockito.when(snapshotVO.getVolumeId()).thenReturn(1L);
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(zoneId);
        Mockito.when(volumeDao.findById(Mockito.anyLong())).thenReturn(volumeVO);
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(Mockito.mock(DataCenterVO.class));
        Pair<SnapshotVO, Long> result = snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L, 101L), null, false);
        Assert.assertNotNull(result.first());
        Assert.assertEquals(zoneId, result.second());
    }

    @Test
    public void testGetCheckedSnapshotForCopyNullDest() {
        final Long zoneId = 1L;
        SnapshotVO snapshotVO = Mockito.mock(SnapshotVO.class);
        Mockito.when(snapshotVO.getState()).thenReturn(Snapshot.State.BackedUp);
        Mockito.when(snapshotVO.getVolumeId()).thenReturn(1L);
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(zoneId);
        Mockito.when(volumeDao.findById(Mockito.anyLong())).thenReturn(volumeVO);
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(Mockito.mock(DataCenterVO.class));
        Pair<SnapshotVO, Long> result = snapshotManager.getCheckedSnapshotForCopy(snapshotVO, List.of(100L, 101L), null, false);
        Assert.assertNotNull(result.first());
        Assert.assertEquals(zoneId, result.second());
    }

    @Test
    public void testGetCheckedDestinationZoneForSnapshotCopy() {
        long zoneId = 1L;
        DataCenterVO dataCenterVO = Mockito.mock(DataCenterVO.class);
        Mockito.when(dataCenterVO.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
        Mockito.when(dataCenterVO.getType()).thenReturn(DataCenter.Type.Core);
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(dataCenterVO);
        Assert.assertNotNull(snapshotManager.getCheckedDestinationZoneForSnapshotCopy(zoneId, false));
    }

    @Test
    public void testListSnapshotPolicies() {
        long volumeId = 42L;
        ListSnapshotPoliciesCmd cmd = Mockito.mock(ListSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getVolumeId()).thenReturn(volumeId);
        Mockito.when(cmd.getId()).thenReturn(null);
        Mockito.when(cmd.getStartIndex()).thenReturn(0L);
        Mockito.when(cmd.getPageSizeVal()).thenReturn(10L);

        Account caller = Mockito.mock(Account.class);
        Mockito.when(caller.getId()).thenReturn(1L);
        CallContext.register(Mockito.mock(User.class), caller);

        SnapshotPolicyVO policy1 = Mockito.mock(SnapshotPolicyVO.class);
        SnapshotPolicyVO policy2 = Mockito.mock(SnapshotPolicyVO.class);
        List<SnapshotPolicyVO> mockPolicies = List.of(policy1, policy2);

        SearchBuilder<SnapshotPolicyVO> mockSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchBuilder<VolumeVO> mockVolumeSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchCriteria<SnapshotPolicyVO> mockSearchCriteria = Mockito.mock(SearchCriteria.class);

        Mockito.when(snapshotPolicyDao.createSearchBuilder()).thenReturn(mockSearchBuilder);
        Mockito.when(mockSearchBuilder.entity()).thenReturn(Mockito.mock(SnapshotPolicyVO.class));
        Mockito.when(mockSearchBuilder.create()).thenReturn(mockSearchCriteria);
        Mockito.when(volumeDao.createSearchBuilder()).thenReturn(mockVolumeSearchBuilder);
        Mockito.when(mockVolumeSearchBuilder.entity()).thenReturn(Mockito.mock(VolumeVO.class));
        Mockito.when(snapshotPolicyDao.searchAndCount(Mockito.any(), Mockito.any())).thenReturn(new Pair<>(mockPolicies, 2));

        Pair<List<? extends SnapshotPolicy>, Integer> result = snapshotManager.listSnapshotPolicies(cmd);

        Assert.assertNotNull(result);
        Assert.assertEquals(2, result.first().size());
        Assert.assertEquals(Integer.valueOf(2), result.second());
        Assert.assertEquals(mockPolicies, result.first());
    }

    @Test
    public void testListSnapshotPolicies_NonRootAdmin() {
        ListSnapshotPoliciesCmd cmd = Mockito.mock(ListSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getVolumeId()).thenReturn(1L);
        Mockito.when(cmd.getId()).thenReturn(null);
        Mockito.when(cmd.getStartIndex()).thenReturn(0L);
        Mockito.when(cmd.getPageSizeVal()).thenReturn(10L);

        Account caller = Mockito.mock(Account.class);
        Mockito.when(caller.getId()).thenReturn(2L);
        CallContext.register(Mockito.mock(User.class), caller);

        SnapshotPolicyVO policy1 = Mockito.mock(SnapshotPolicyVO.class);
        SnapshotPolicyVO policy2 = Mockito.mock(SnapshotPolicyVO.class);
        List<SnapshotPolicyVO> mockPolicies = List.of(policy1, policy2);

        SearchBuilder<SnapshotPolicyVO> mockSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchBuilder<VolumeVO> mockVolumeSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchCriteria<SnapshotPolicyVO> mockSearchCriteria = Mockito.mock(SearchCriteria.class);

        Mockito.when(snapshotPolicyDao.createSearchBuilder()).thenReturn(mockSearchBuilder);
        Mockito.when(mockSearchBuilder.entity()).thenReturn(Mockito.mock(SnapshotPolicyVO.class));
        Mockito.when(mockSearchBuilder.create()).thenReturn(mockSearchCriteria);
        Mockito.when(volumeDao.createSearchBuilder()).thenReturn(mockVolumeSearchBuilder);
        Mockito.when(mockVolumeSearchBuilder.entity()).thenReturn(Mockito.mock(VolumeVO.class));
        Mockito.when(snapshotPolicyDao.searchAndCount(Mockito.any(), Mockito.any())).thenReturn(new Pair<>(mockPolicies, 2));

        Pair<List<? extends SnapshotPolicy>, Integer> result = snapshotManager.listSnapshotPolicies(cmd);

        Assert.assertNotNull(result);
        Assert.assertEquals(2, result.first().size());
        Assert.assertEquals(Integer.valueOf(2), result.second());
        Assert.assertEquals(mockPolicies, result.first());
    }

    @Test
    public void testListSnapshotPolicies_RootAdmin() {
        ListSnapshotPoliciesCmd cmd = Mockito.mock(ListSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getVolumeId()).thenReturn(1L);
        Mockito.when(cmd.getId()).thenReturn(null);
        Mockito.when(cmd.getStartIndex()).thenReturn(0L);
        Mockito.when(cmd.getPageSizeVal()).thenReturn(10L);

        Account caller = Mockito.mock(Account.class);
        Mockito.when(caller.getId()).thenReturn(1L);
        CallContext.register(Mockito.mock(User.class), caller);

        SnapshotPolicyVO policy = Mockito.mock(SnapshotPolicyVO.class);
        SearchBuilder<SnapshotPolicyVO> mockSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchBuilder<VolumeVO> mockVolumeSearchBuilder = Mockito.mock(SearchBuilder.class);
        SearchCriteria<SnapshotPolicyVO> mockSearchCriteria = Mockito.mock(SearchCriteria.class);

        Mockito.when(snapshotPolicyDao.createSearchBuilder()).thenReturn(mockSearchBuilder);
        Mockito.when(mockSearchBuilder.entity()).thenReturn(Mockito.mock(SnapshotPolicyVO.class));
        Mockito.when(mockSearchBuilder.create()).thenReturn(mockSearchCriteria);
        Mockito.when(volumeDao.createSearchBuilder()).thenReturn(mockVolumeSearchBuilder);
        Mockito.when(mockVolumeSearchBuilder.entity()).thenReturn(Mockito.mock(VolumeVO.class));
        Mockito.when(snapshotPolicyDao.searchAndCount(Mockito.any(), Mockito.any())).thenReturn(new Pair<>(List.of(policy), 1));

        Pair<List<? extends SnapshotPolicy>, Integer> result = snapshotManager.listSnapshotPolicies(cmd);

        Assert.assertNotNull(result);
        Assert.assertEquals(1, result.first().size());
        Assert.assertEquals(Integer.valueOf(1), result.second());
    }

    @Test
    public void testDeleteSnapshotPoliciesForRemovedVolume() {
        Long policyId = 1L;
        Long volumeId = 10L;
        Long accountId = 2L;

        DeleteSnapshotPoliciesCmd cmd = Mockito.mock(DeleteSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getId()).thenReturn(policyId);
        Mockito.when(cmd.getIds()).thenReturn(null);

        Account caller = Mockito.mock(Account.class);
        Mockito.when(caller.getId()).thenReturn(accountId);
        CallContext.register(Mockito.mock(User.class), caller);

        SnapshotPolicyVO policyVO = Mockito.mock(SnapshotPolicyVO.class);
        Mockito.when(policyVO.getId()).thenReturn(policyId);
        Mockito.when(policyVO.getVolumeId()).thenReturn(volumeId);
        Mockito.when(policyVO.getUuid()).thenReturn("policy-uuid");
        Mockito.when(snapshotPolicyDao.findById(policyId)).thenReturn(policyVO);

        // Volume is removed (expunged) but findByIdIncludingRemoved should still return it
        VolumeVO volumeVO = Mockito.mock(VolumeVO.class);
        Mockito.when(volumeDao.findByIdIncludingRemoved(volumeId)).thenReturn(volumeVO);

        Mockito.when(snapshotPolicyDao.remove(policyId)).thenReturn(true);

        boolean result = snapshotManager.deleteSnapshotPolicies(cmd);

        Assert.assertTrue(result);
        Mockito.verify(volumeDao).findByIdIncludingRemoved(volumeId);
        Mockito.verify(snapshotScheduler).removeSchedule(volumeId, policyId);
        Mockito.verify(snapshotPolicyDao).remove(policyId);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testDeleteSnapshotPoliciesNoPolicyId() {
        DeleteSnapshotPoliciesCmd cmd = Mockito.mock(DeleteSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getId()).thenReturn(null);
        Mockito.when(cmd.getIds()).thenReturn(null);

        snapshotManager.deleteSnapshotPolicies(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testDeleteSnapshotPoliciesPolicyNotFound() {
        Long policyId = 1L;

        DeleteSnapshotPoliciesCmd cmd = Mockito.mock(DeleteSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getId()).thenReturn(policyId);
        Mockito.when(cmd.getIds()).thenReturn(null);

        Mockito.when(snapshotPolicyDao.findById(policyId)).thenReturn(null);

        snapshotManager.deleteSnapshotPolicies(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testDeleteSnapshotPoliciesVolumeNotFound() {
        Long policyId = 1L;
        Long volumeId = 10L;

        DeleteSnapshotPoliciesCmd cmd = Mockito.mock(DeleteSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getId()).thenReturn(policyId);
        Mockito.when(cmd.getIds()).thenReturn(null);

        SnapshotPolicyVO policyVO = Mockito.mock(SnapshotPolicyVO.class);
        Mockito.when(policyVO.getVolumeId()).thenReturn(volumeId);
        Mockito.when(snapshotPolicyDao.findById(policyId)).thenReturn(policyVO);

        // Volume doesn't exist at all (even when including removed)
        Mockito.when(volumeDao.findByIdIncludingRemoved(volumeId)).thenReturn(null);

        snapshotManager.deleteSnapshotPolicies(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testDeleteSnapshotPoliciesManualPolicyId() {
        DeleteSnapshotPoliciesCmd cmd = Mockito.mock(DeleteSnapshotPoliciesCmd.class);
        Mockito.when(cmd.getId()).thenReturn(Snapshot.MANUAL_POLICY_ID);
        Mockito.when(cmd.getIds()).thenReturn(null);

        snapshotManager.deleteSnapshotPolicies(cmd);
    }

    @Test
    public void testRemoveClvmPrimarySnapshotStoreRefIfNeeded_ClvmPool() {
        SnapshotInfo snapshot = Mockito.mock(SnapshotInfo.class);
        DataStore dataStore = Mockito.mock(DataStore.class);
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);

        Mockito.when(snapshot.getDataStore()).thenReturn(dataStore);
        Mockito.when(snapshot.getId()).thenReturn(1L);
        Mockito.when(dataStore.getId()).thenReturn(2L);
        Mockito.when(dataStore.getRole()).thenReturn(DataStoreRole.Primary);
        Mockito.when(primaryDataStoreDao.findById(2L)).thenReturn(pool);
        Mockito.when(pool.getPoolType()).thenReturn(StoragePoolType.CLVM);

        snapshotManager.removeClvmPrimarySnapshotStoreRefIfNeeded(snapshot);

        Mockito.verify(snapshotStoreDao).removeBySnapshotStore(1L, 2L, DataStoreRole.Primary);
    }

    @Test
    public void testRemoveClvmPrimarySnapshotStoreRefIfNeeded_ClvmNgPool() {
        SnapshotInfo snapshot = Mockito.mock(SnapshotInfo.class);
        DataStore dataStore = Mockito.mock(DataStore.class);
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);

        Mockito.when(snapshot.getDataStore()).thenReturn(dataStore);
        Mockito.when(snapshot.getId()).thenReturn(3L);
        Mockito.when(dataStore.getId()).thenReturn(4L);
        Mockito.when(dataStore.getRole()).thenReturn(DataStoreRole.Primary);
        Mockito.when(primaryDataStoreDao.findById(4L)).thenReturn(pool);
        Mockito.when(pool.getPoolType()).thenReturn(StoragePoolType.CLVM_NG);

        snapshotManager.removeClvmPrimarySnapshotStoreRefIfNeeded(snapshot);

        Mockito.verify(snapshotStoreDao).removeBySnapshotStore(3L, 4L, DataStoreRole.Primary);
    }

    @Test
    public void testRemoveClvmPrimarySnapshotStoreRefIfNeeded_NonClvmPool() {
        SnapshotInfo snapshot = Mockito.mock(SnapshotInfo.class);
        DataStore dataStore = Mockito.mock(DataStore.class);
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);

        Mockito.when(snapshot.getDataStore()).thenReturn(dataStore);
        Mockito.when(dataStore.getId()).thenReturn(5L);
        Mockito.when(primaryDataStoreDao.findById(5L)).thenReturn(pool);
        Mockito.when(pool.getPoolType()).thenReturn(StoragePoolType.NetworkFilesystem);

        snapshotManager.removeClvmPrimarySnapshotStoreRefIfNeeded(snapshot);

        Mockito.verify(snapshotStoreDao, Mockito.never()).removeBySnapshotStore(
                Mockito.anyLong(), Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testIsIncrementalChainRefNonKvmHypervisor() {
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Assert.assertFalse(snapshotManager.isIncrementalChainRef(ref, Hypervisor.HypervisorType.XenServer));
    }

    @Test
    public void testIsIncrementalChainRefKvmWithCheckpointPath() {
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getKvmCheckpointPath()).thenReturn("checkpoints/2/5/uuid");
        Assert.assertTrue(snapshotManager.isIncrementalChainRef(ref, Hypervisor.HypervisorType.KVM));
    }

    @Test
    public void testIsIncrementalChainRefKvmWithParentLinkOnly() {
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getKvmCheckpointPath()).thenReturn(null);
        Mockito.when(ref.getParentSnapshotId()).thenReturn(2L);
        Assert.assertTrue(snapshotManager.isIncrementalChainRef(ref, Hypervisor.HypervisorType.KVM));
    }

    @Test
    public void testIsIncrementalChainRefKvmStandalone() {
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getKvmCheckpointPath()).thenReturn(null);
        Mockito.when(ref.getParentSnapshotId()).thenReturn(0L);
        Assert.assertFalse(snapshotManager.isIncrementalChainRef(ref, Hypervisor.HypervisorType.KVM));
    }

    private void mockParentLinkedChain(long chainLength, long zoneId) {
        // snapshot i is a delta on snapshot i - 1, snapshot 1 is the full chain start (parent 0)
        for (long i = 1; i <= chainLength; i++) {
            SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
            Mockito.when(ref.getParentSnapshotId()).thenReturn(i - 1);
            Mockito.when(snapshotStoreDao.findOneBySnapshotId(i, zoneId)).thenReturn(ref);
        }
    }

    @Test
    public void testEndCurrentChainIfNeededMarksEndOfChainAtDeltaMax() {
        final long zoneId = 1L;
        final long deltaMax = SnapshotManager.snapshotDeltaMax.value();
        mockParentLinkedChain(deltaMax, zoneId);
        SnapshotDataStoreVO leafPrimaryRef = Mockito.mock(SnapshotDataStoreVO.class);
        SnapshotDataStoreVO leafImageRef = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(snapshotStoreDao.listBySnapshotId(deltaMax)).thenReturn(List.of(leafPrimaryRef, leafImageRef));

        snapshotManager.endCurrentChainIfNeeded(deltaMax, zoneId);

        Mockito.verify(leafPrimaryRef).setEndOfChain(true);
        Mockito.verify(leafImageRef).setEndOfChain(true);
        Mockito.verify(snapshotStoreDao, Mockito.times(2)).update(Mockito.anyLong(), Mockito.any(SnapshotDataStoreVO.class));
    }

    @Test
    public void testEndCurrentChainIfNeededKeepsChainBelowDeltaMax() {
        final long zoneId = 1L;
        final long chainLength = SnapshotManager.snapshotDeltaMax.value() - 1;
        mockParentLinkedChain(chainLength, zoneId);

        snapshotManager.endCurrentChainIfNeeded(chainLength, zoneId);

        Mockito.verify(snapshotStoreDao, Mockito.never()).listBySnapshotId(Mockito.anyLong());
        Mockito.verify(snapshotStoreDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any(SnapshotDataStoreVO.class));
    }

    @Test
    public void testEndCurrentChainIfNeededStopsOnMissingParentRef() {
        final long zoneId = 1L;
        SnapshotDataStoreVO leafRef = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(leafRef.getParentSnapshotId()).thenReturn(5L);
        Mockito.when(snapshotStoreDao.findOneBySnapshotId(6L, zoneId)).thenReturn(leafRef);
        Mockito.when(snapshotStoreDao.findOneBySnapshotId(5L, zoneId)).thenReturn(null);

        snapshotManager.endCurrentChainIfNeeded(6L, zoneId);

        Mockito.verify(snapshotStoreDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any(SnapshotDataStoreVO.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateClvmSnapshotBackupToSecondaryRejectsClvmNgWithoutBackup() {
        snapshotManager.validateClvmSnapshotBackupToSecondary(StoragePoolType.CLVM_NG, false);
    }

    @Test
    public void validateClvmSnapshotBackupToSecondaryAllowsClvmNgWithBackup() {
        snapshotManager.validateClvmSnapshotBackupToSecondary(StoragePoolType.CLVM_NG, true);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateClvmSnapshotBackupToSecondaryRejectsClvmWithoutBackup() {
        snapshotManager.validateClvmSnapshotBackupToSecondary(StoragePoolType.CLVM, false);
    }

    @Test
    public void validateClvmSnapshotBackupToSecondaryAllowsOtherPoolsWithoutBackup() {
        snapshotManager.validateClvmSnapshotBackupToSecondary(StoragePoolType.NetworkFilesystem, false);
        snapshotManager.validateClvmSnapshotBackupToSecondary(StoragePoolType.RBD, false);
    }

    private SnapshotManagerImpl spyWithPolicyVolume(VolumeVO volume, StoragePoolType poolType, boolean backupToSecondary) {
        StoragePoolVO pool = Mockito.mock(StoragePoolVO.class);
        Mockito.when(pool.getPoolType()).thenReturn(poolType);
        Mockito.when(volume.getPoolId()).thenReturn(2L);
        Mockito.when(volume.getDataCenterId()).thenReturn(1L);
        Mockito.when(primaryDataStoreDao.findById(2L)).thenReturn(pool);
        SnapshotManagerImpl spy = Mockito.spy(snapshotManager);
        Mockito.doReturn(backupToSecondary).when(spy).isBackupSnapshotToSecondaryForZone(1L);
        return spy;
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateClvmSnapshotPolicyBackupToSecondaryRejectsClvmNgWithoutBackup() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        spyWithPolicyVolume(volume, StoragePoolType.CLVM_NG, false).validateClvmSnapshotPolicyBackupToSecondary(volume);
    }

    @Test
    public void validateClvmSnapshotPolicyBackupToSecondaryAllowsClvmNgWithBackup() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        spyWithPolicyVolume(volume, StoragePoolType.CLVM_NG, true).validateClvmSnapshotPolicyBackupToSecondary(volume);
    }

    @Test
    public void validateClvmSnapshotPolicyBackupToSecondaryAllowsNfsWithoutBackup() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        spyWithPolicyVolume(volume, StoragePoolType.NetworkFilesystem, false).validateClvmSnapshotPolicyBackupToSecondary(volume);
    }

    @Test
    public void validateClvmSnapshotPolicyBackupToSecondarySkipsVolumeWithoutPool() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.when(volume.getPoolId()).thenReturn(null);
        snapshotManager.validateClvmSnapshotPolicyBackupToSecondary(volume);
        Mockito.verifyNoInteractions(primaryDataStoreDao);
    }

    private SnapshotVO mockNoCopySnapshot(long id, Snapshot.State state, boolean noCopy) {
        SnapshotVO snapshot = Mockito.mock(SnapshotVO.class);
        Mockito.lenient().when(snapshot.getId()).thenReturn(id);
        Mockito.lenient().when(snapshot.getState()).thenReturn(state);
        Mockito.lenient().when(snapshotDetailsDao.findDetail(id, SnapshotManager.KVM_FILE_BASED_NO_COPY_SNAPSHOT))
                .thenReturn(noCopy ? new SnapshotDetailsVO(id, SnapshotManager.KVM_FILE_BASED_NO_COPY_SNAPSHOT, "true", false) : null);
        return snapshot;
    }

    @Test
    public void isKvmFileBasedNoCopySnapshotChecksTheSnapshotDetail() {
        mockNoCopySnapshot(1L, Snapshot.State.BackedUp, true);
        mockNoCopySnapshot(2L, Snapshot.State.BackedUp, false);
        Assert.assertTrue(snapshotManager.isKvmFileBasedNoCopySnapshot(1L));
        Assert.assertFalse(snapshotManager.isKvmFileBasedNoCopySnapshot(2L));
    }

    @Test
    public void volumeHasKvmFileBasedNoCopySnapshotsIgnoresDestroyedAndFailedSnapshots() {
        SnapshotVO destroyed = mockNoCopySnapshot(1L, Snapshot.State.Destroyed, true);
        SnapshotVO failed = mockNoCopySnapshot(2L, Snapshot.State.Error, true);
        SnapshotVO regular = mockNoCopySnapshot(3L, Snapshot.State.BackedUp, false);
        List<SnapshotVO> snapshots = List.of(destroyed, failed, regular);
        Mockito.when(snapshotDao.listByVolumeId(10L)).thenReturn(snapshots);
        Assert.assertFalse(snapshotManager.volumeHasKvmFileBasedNoCopySnapshots(10L));

        SnapshotVO noCopy = mockNoCopySnapshot(4L, Snapshot.State.BackedUp, true);
        Mockito.when(snapshotDao.listByVolumeId(10L)).thenReturn(List.of(noCopy));
        Assert.assertTrue(snapshotManager.volumeHasKvmFileBasedNoCopySnapshots(10L));
    }

    @Test
    public void validateSnapshotIsNotKvmFileBasedNoCopyRefusesNoCopySnapshots() {
        SnapshotVO regular = mockNoCopySnapshot(1L, Snapshot.State.BackedUp, false);
        snapshotManager.validateSnapshotIsNotKvmFileBasedNoCopy(regular, "create a volume");
        snapshotManager.validateSnapshotIsNotKvmFileBasedNoCopy(null, "create a volume");

        SnapshotVO noCopy = mockNoCopySnapshot(2L, Snapshot.State.BackedUp, true);
        Assert.assertThrows(InvalidParameterValueException.class, () -> snapshotManager.validateSnapshotIsNotKvmFileBasedNoCopy(noCopy, "create a volume"));
    }

    @Test
    public void validateVolumeHasNoKvmFileBasedNoCopySnapshotsRefusesVolumesWithThem() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.when(volume.getId()).thenReturn(10L);
        SnapshotVO regular = mockNoCopySnapshot(1L, Snapshot.State.BackedUp, false);
        Mockito.when(snapshotDao.listByVolumeId(10L)).thenReturn(List.of(regular));
        snapshotManager.validateVolumeHasNoKvmFileBasedNoCopySnapshots(volume, "migrate it");

        SnapshotVO noCopy = mockNoCopySnapshot(2L, Snapshot.State.BackedUp, true);
        Mockito.when(snapshotDao.listByVolumeId(10L)).thenReturn(List.of(noCopy));
        Assert.assertThrows(InvalidParameterValueException.class, () -> snapshotManager.validateVolumeHasNoKvmFileBasedNoCopySnapshots(volume, "migrate it"));
    }

    @Test
    public void revertRegularSnapshotIsRefusedWhileTheVolumeHasNoCopySnapshots() {
        SnapshotVO regular = mockNoCopySnapshot(1L, Snapshot.State.BackedUp, false);
        Mockito.when(regular.getVolumeId()).thenReturn(10L);
        Mockito.when(regular.getTypeDescription()).thenReturn(Snapshot.Type.MANUAL.name());
        Mockito.when(snapshotDao.findById(1L)).thenReturn(regular);
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.when(volume.getId()).thenReturn(10L);
        Mockito.when(volume.getState()).thenReturn(com.cloud.storage.Volume.State.Ready);
        Mockito.when(volumeDao.findById(10L)).thenReturn(volume);
        SnapshotVO noCopy = mockNoCopySnapshot(2L, Snapshot.State.BackedUp, true);
        Mockito.when(snapshotDao.listByVolumeId(10L)).thenReturn(List.of(noCopy));

        Assert.assertThrows(InvalidParameterValueException.class, () -> snapshotManager.revertSnapshot(1L));
        Mockito.verify(volume, Mockito.never()).getInstanceId();
    }
}
