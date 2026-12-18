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

package org.apache.cloudstack.storage.snapshot;

import java.util.ArrayList;
import java.util.List;

import com.cloud.hypervisor.Hypervisor;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreManager;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotService;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.storage.datastore.PrimaryDataStoreImpl;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.event.EventTypes;
import com.cloud.event.UsageEventUtils;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.Snapshot;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.Storage;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.SnapshotZoneDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;

@RunWith(MockitoJUnitRunner.class)
public class DefaultSnapshotStrategyTest {

    @InjectMocks
    DefaultSnapshotStrategy defaultSnapshotStrategySpy = Mockito.spy(DefaultSnapshotStrategy.class);

    @Mock
    SnapshotDataFactory snapshotDataFactoryMock;

    @Mock
    SnapshotInfo snapshotInfo1Mock, snapshotInfo2Mock;

    @Mock
    SnapshotObject snapshotObjectMock;

    @Mock
    SnapshotDao snapshotDaoMock;

    @Mock
    SnapshotVO snapshotVoMock;

    @Mock
    DataStore dataStoreMock;

    @Mock
    VolumeDetailsDao volumeDetailsDaoMock;

    @Mock
    private SnapshotDataStoreVO snapshotDataStoreVOMock;

    @Mock
    SnapshotZoneDao snapshotZoneDaoMock;

    @Mock
    SnapshotDataStoreDao snapshotDataStoreDao;

    @Mock
    DataStoreManager dataStoreManager;

    @Mock
    SnapshotService snapshotService;

    List<SnapshotInfo> mockSnapshotInfos = new ArrayList<>();

    @Before
    public void setup() {
        mockSnapshotInfos.add(snapshotInfo1Mock);
        mockSnapshotInfos.add(snapshotInfo2Mock);
    }

    @Test
    public void validateRetrieveSnapshotEntries() {
        Long snapshotId = 1l;
        Mockito.doReturn(mockSnapshotInfos).when(snapshotDataFactoryMock).getSnapshots(Mockito.anyLong(), Mockito.any());
        List<SnapshotInfo> result = defaultSnapshotStrategySpy.retrieveSnapshotEntries(snapshotId, null);

        Assert.assertTrue(result.contains(snapshotInfo1Mock));
        Assert.assertTrue(result.contains(snapshotInfo2Mock));
    }

    @Test
    public void updateEndOfChainIfNeededTestNotKvm() {
        Mockito.doReturn(Hypervisor.HypervisorType.VMware).when(snapshotVoMock).getHypervisorType();

        defaultSnapshotStrategySpy.updateEndOfChainIfNeeded(snapshotVoMock);

        Mockito.verify(snapshotDataStoreDao, Mockito.never()).findBySnapshotIdAndDataStoreRoleAndState(Mockito.anyLong(), Mockito.any(), Mockito.any());
    }

    @Test
    public void updateEndOfChainIfNeededTestKvmAndIsNotEndOfChain() {
        Mockito.doReturn(Hypervisor.HypervisorType.KVM).when(snapshotVoMock).getHypervisorType();
        Mockito.doReturn(2L).when(snapshotVoMock).getSnapshotId();

        SnapshotDataStoreVO snapshotDataStoreVO = new SnapshotDataStoreVO();
        snapshotDataStoreVO.setEndOfChain(false);
        Mockito.doReturn(snapshotDataStoreVO).when(snapshotDataStoreDao).findBySnapshotIdAndDataStoreRoleAndState(2, DataStoreRole.Image, ObjectInDataStoreStateMachine.State.Destroyed);

        defaultSnapshotStrategySpy.updateEndOfChainIfNeeded(snapshotVoMock);

        Mockito.verify(snapshotDataStoreDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void updateEndOfChainIfNeededTestKvmAndIsEndOfChain() {
        Mockito.doReturn(Hypervisor.HypervisorType.KVM).when(snapshotVoMock).getHypervisorType();
        Mockito.doReturn(2L).when(snapshotVoMock).getSnapshotId();

        SnapshotDataStoreVO snapshotDataStoreVO = new SnapshotDataStoreVO();
        snapshotDataStoreVO.setEndOfChain(true);
        snapshotDataStoreVO.setParentSnapshotId(8);
        Mockito.doReturn(snapshotDataStoreVO).when(snapshotDataStoreDao).findBySnapshotIdAndDataStoreRoleAndState(2, DataStoreRole.Image, ObjectInDataStoreStateMachine.State.Destroyed);

        Mockito.doReturn(ObjectInDataStoreStateMachine.State.Ready).when(snapshotDataStoreVOMock).getState();
        Mockito.doReturn(List.of(snapshotDataStoreVOMock)).when(snapshotDataStoreDao).listBySnapshotId(8);

        defaultSnapshotStrategySpy.updateEndOfChainIfNeeded(snapshotVoMock);

        Mockito.verify(snapshotDataStoreDao, Mockito.times(1)).listBySnapshotId(Mockito.anyLong());
        Mockito.verify(snapshotDataStoreVOMock).setEndOfChain(true);
        Mockito.verify(snapshotDataStoreDao, Mockito.times(1)).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void validateUpdateSnapshotToDestroyed() {
        Mockito.doReturn(true).when(snapshotDaoMock).update(Mockito.anyLong(), Mockito.any());
        defaultSnapshotStrategySpy.updateSnapshotToDestroyed(snapshotVoMock);

        Mockito.verify(snapshotVoMock).setState(Snapshot.State.Destroyed);
    }

    @Test
    public void validateDestroySnapshotEntriesAndFilesFailToDeleteReturnsFalse() {
        Mockito.doReturn(false).when(defaultSnapshotStrategySpy).deleteSnapshotInfos(Mockito.any(), Mockito.any());
        Assert.assertFalse(defaultSnapshotStrategySpy.destroySnapshotEntriesAndFiles(snapshotVoMock, null));
    }

    @Test
    public void validateDestroySnapshotEntriesAndFilesDeletesSuccessfullyReturnsTrue() {
        Mockito.doReturn(true).when(defaultSnapshotStrategySpy).deleteSnapshotInfos(Mockito.any(), Mockito.any());
        Mockito.doNothing().when(snapshotZoneDaoMock).removeSnapshotFromZones(Mockito.anyLong());
        Assert.assertTrue(defaultSnapshotStrategySpy.destroySnapshotEntriesAndFiles(snapshotVoMock, null));
    }

    @Test
    public void validateDeleteSnapshotInfosFailToDeleteReturnsFalse() {
        Mockito.doReturn(mockSnapshotInfos).when(defaultSnapshotStrategySpy).retrieveSnapshotEntries(Mockito.anyLong(), Mockito.any());
        Mockito.doReturn(false).when(defaultSnapshotStrategySpy).deleteSnapshotInfo(Mockito.any(), Mockito.any());
        Assert.assertFalse(defaultSnapshotStrategySpy.deleteSnapshotInfos(snapshotVoMock, null));
    }

    @Test
    public void validateDeleteSnapshotInfosDeletesSuccessfullyReturnsTrue() {
        Mockito.doReturn(mockSnapshotInfos).when(defaultSnapshotStrategySpy).retrieveSnapshotEntries(Mockito.anyLong(), Mockito.any());
        Mockito.doReturn(true).when(defaultSnapshotStrategySpy).deleteSnapshotInfo(Mockito.any(), Mockito.any());
        Assert.assertTrue(defaultSnapshotStrategySpy.deleteSnapshotInfos(snapshotVoMock, null));
    }

    @Test
    public void deleteSnapshotInfoTestReturnTrueIfCanDeleteTheSnapshotOnPrimaryStorage() throws NoTransitionException {
        Mockito.doReturn(dataStoreMock).when(snapshotInfo1Mock).getDataStore();
        Mockito.doReturn(snapshotObjectMock).when(defaultSnapshotStrategySpy).castSnapshotInfoToSnapshotObject(snapshotInfo1Mock);
        Mockito.doNothing().when(snapshotObjectMock).processEvent(Mockito.any(Snapshot.Event.class));
        Mockito.when(dataStoreMock.getRole()).thenReturn(DataStoreRole.Primary);

        boolean result = defaultSnapshotStrategySpy.deleteSnapshotInfo(snapshotInfo1Mock, snapshotVoMock);
        Assert.assertTrue(result);
    }

    @Test
    public void deleteSnapshotInfoTestReturnTrueIfCanDeleteTheSnapshotChainForSecondaryStorage() throws NoTransitionException {
        Mockito.doReturn(dataStoreMock).when(snapshotInfo1Mock).getDataStore();
        Mockito.doReturn(snapshotObjectMock).when(defaultSnapshotStrategySpy).castSnapshotInfoToSnapshotObject(snapshotInfo1Mock);
        Mockito.doNothing().when(defaultSnapshotStrategySpy).verifyIfTheSnapshotIsBeingUsedByAnyVolume(snapshotObjectMock);
        Mockito.doNothing().when(snapshotObjectMock).processEvent(Mockito.any(Snapshot.Event.class));
        Mockito.doReturn(true).when(defaultSnapshotStrategySpy).deleteSnapshotChain(Mockito.any(), Mockito.anyString());
        Mockito.when(dataStoreMock.getRole()).thenReturn(DataStoreRole.Image);

        boolean result = defaultSnapshotStrategySpy.deleteSnapshotInfo(snapshotInfo1Mock, snapshotVoMock);
        Assert.assertTrue(result);
    }

    @Test
    public void deleteSnapshotInfoTestReturnTrueIfCannotDeleteTheSnapshotChainForSecondaryStorage() throws NoTransitionException {
        Mockito.doReturn(dataStoreMock).when(snapshotInfo1Mock).getDataStore();
        Mockito.doReturn(snapshotObjectMock).when(defaultSnapshotStrategySpy).castSnapshotInfoToSnapshotObject(snapshotInfo1Mock);
        Mockito.doNothing().when(defaultSnapshotStrategySpy).verifyIfTheSnapshotIsBeingUsedByAnyVolume(snapshotObjectMock);
        Mockito.doNothing().when(snapshotObjectMock).processEvent(Mockito.any(Snapshot.Event.class));
        Mockito.doReturn(false).when(defaultSnapshotStrategySpy).deleteSnapshotChain(Mockito.any(), Mockito.anyString());
        Mockito.when(dataStoreMock.getRole()).thenReturn(DataStoreRole.Image);

        boolean result = defaultSnapshotStrategySpy.deleteSnapshotInfo(snapshotInfo1Mock, snapshotVoMock);
        Assert.assertTrue(result);
    }

    @Test
    public void validateDeleteSnapshotInfoSnapshotProcessSnapshotEventThrowsNoTransitionExceptionReturnsFalse() throws NoTransitionException {
        Mockito.doReturn(dataStoreMock).when(snapshotInfo1Mock).getDataStore();
        Mockito.doReturn(snapshotObjectMock).when(defaultSnapshotStrategySpy).castSnapshotInfoToSnapshotObject(snapshotInfo1Mock);
        Mockito.doThrow(NoTransitionException.class).when(snapshotObjectMock).processEvent(Mockito.any(Snapshot.Event.class));
        Mockito.when(dataStoreMock.getRole()).thenReturn(DataStoreRole.Image);

        Assert.assertFalse(defaultSnapshotStrategySpy.deleteSnapshotInfo(snapshotInfo1Mock, snapshotVoMock));
    }

    @Test
    public void verifyIfTheSnapshotIsBeingUsedByAnyVolumeTestDetailsIsEmptyDoNothing() throws NoTransitionException {
        Mockito.doReturn(new ArrayList<>()).when(volumeDetailsDaoMock).findDetails(Mockito.any(), Mockito.any(), Mockito.any());
        defaultSnapshotStrategySpy.verifyIfTheSnapshotIsBeingUsedByAnyVolume(snapshotObjectMock);
        Mockito.verify(snapshotObjectMock, Mockito.never()).processEvent(Mockito.any(Snapshot.Event.class));
    }

    @Test
    public void verifyIfTheSnapshotIsBeingUsedByAnyVolumeTestDetailsIsNullDoNothing() throws NoTransitionException {
        Mockito.doReturn(null).when(volumeDetailsDaoMock).findDetails(Mockito.any(), Mockito.any(), Mockito.any());
        defaultSnapshotStrategySpy.verifyIfTheSnapshotIsBeingUsedByAnyVolume(snapshotObjectMock);
        Mockito.verify(snapshotObjectMock, Mockito.never()).processEvent(Mockito.any(Snapshot.Event.class));
    }

    @Test(expected = CloudRuntimeException.class)
    public void verifyIfTheSnapshotIsBeingUsedByAnyVolumeTestDetailsIsNotEmptyThrowCloudRuntimeException() throws NoTransitionException {
        Mockito.doReturn(List.of(new VolumeDetailVO())).when(volumeDetailsDaoMock).findDetails(Mockito.any(), Mockito.any(), Mockito.any());
        defaultSnapshotStrategySpy.verifyIfTheSnapshotIsBeingUsedByAnyVolume(snapshotObjectMock);
    }

    @Test
    public void testGetSnapshotImageStoreRefNull() {
        Assert.assertNull(defaultSnapshotStrategySpy.getSnapshotImageStoreRef(1L, 1L));
    }

    @Test
    public void testGetSnapshotImageStoreRefNotNull() {
        SnapshotDataStoreVO ref1 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref1.getDataStoreId()).thenReturn(1L);
        Mockito.when(ref1.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.when(snapshotDataStoreDao.listBySnapshotIdAndDataStoreRoleAndStateIn(Mockito.anyLong(), Mockito.any(DataStoreRole.class), Mockito.any(), Mockito.any())).thenReturn(List.of(ref1));
        Mockito.when(dataStoreManager.getStoreZoneId(1L, DataStoreRole.Image)).thenReturn(1L);
        Assert.assertNotNull(defaultSnapshotStrategySpy.getSnapshotImageStoreRef(1L, 1L));
    }

    @Test
    public void testIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeNull() {
        Assert.assertFalse(defaultSnapshotStrategySpy.isSnapshotStoredOnSameZoneStoreForQCOW2Volume(Mockito.mock(Snapshot.class), null));
    }

    @Test
    public void testIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeVHD() {
        VolumeVO volumeVO = Mockito.mock((VolumeVO.class));
        Mockito.when(volumeVO.getFormat()).thenReturn(Storage.ImageFormat.VHD);
        Assert.assertFalse(defaultSnapshotStrategySpy.isSnapshotStoredOnSameZoneStoreForQCOW2Volume(Mockito.mock(Snapshot.class), volumeVO));
    }

    private void prepareMocksForIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeTest(Long matchingZoneId) {
        SnapshotDataStoreVO ref1 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref1.getDataStoreId()).thenReturn(201L);
        Mockito.when(ref1.getRole()).thenReturn(DataStoreRole.Image);
        SnapshotDataStoreVO ref2 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref2.getDataStoreId()).thenReturn(202L);
        Mockito.when(ref2.getRole()).thenReturn(DataStoreRole.Image);
        SnapshotDataStoreVO ref3 = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref3.getDataStoreId()).thenReturn(203L);
        Mockito.when(ref3.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.when(snapshotDataStoreDao.listBySnapshotIdAndState(1L, ObjectInDataStoreStateMachine.State.Ready)).thenReturn(List.of(ref1, ref2, ref3));
        Mockito.when(dataStoreManager.getStoreZoneId(201L, DataStoreRole.Image)).thenReturn(111L);
        Mockito.when(dataStoreManager.getStoreZoneId(202L, DataStoreRole.Image)).thenReturn(matchingZoneId != null ? matchingZoneId : 112L);
        Mockito.when(dataStoreManager.getStoreZoneId(203L, DataStoreRole.Image)).thenReturn(113L);

    }

    @Test
    public void testIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeNoRef() {
        Snapshot snapshot = Mockito.mock((Snapshot.class));
        Mockito.when(snapshot.getId()).thenReturn(1L);
        VolumeVO volumeVO = Mockito.mock((VolumeVO.class));
        Mockito.when(volumeVO.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(snapshotDataStoreDao.listBySnapshotIdAndState(1L, ObjectInDataStoreStateMachine.State.Ready)).thenReturn(new ArrayList<>());
        Assert.assertFalse(defaultSnapshotStrategySpy.isSnapshotStoredOnSameZoneStoreForQCOW2Volume(snapshot, volumeVO));

        prepareMocksForIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeTest(null);
        Assert.assertFalse(defaultSnapshotStrategySpy.isSnapshotStoredOnSameZoneStoreForQCOW2Volume(snapshot, volumeVO));
    }

    @Test
    public void testIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeHasRef() {
        Snapshot snapshot = Mockito.mock((Snapshot.class));
        Mockito.when(snapshot.getId()).thenReturn(1L);
        VolumeVO volumeVO = Mockito.mock((VolumeVO.class));
        Mockito.when(volumeVO.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(volumeVO.getDataCenterId()).thenReturn(100L);
        prepareMocksForIsSnapshotStoredOnSameZoneStoreForQCOW2VolumeTest(100L);
        Assert.assertTrue(defaultSnapshotStrategySpy.isSnapshotStoredOnSameZoneStoreForQCOW2Volume(snapshot, volumeVO));
    }

    private PrimaryDataStoreImpl mockPrimaryPool(Storage.StoragePoolType poolType, boolean managed) {
        PrimaryDataStoreImpl pool = Mockito.mock(PrimaryDataStoreImpl.class);
        Mockito.when(pool.getPoolType()).thenReturn(poolType);
        Mockito.when(pool.isManaged()).thenReturn(managed);
        return pool;
    }

    private void prepareSnapshotOnPrimary(PrimaryDataStoreImpl pool, Hypervisor.HypervisorType hypervisorType, String typeDescription) {
        Mockito.when(snapshotInfo1Mock.getDataStore()).thenReturn(pool);
        Mockito.when(snapshotInfo1Mock.getId()).thenReturn(1L);
        VolumeInfo volumeInfo = Mockito.mock(VolumeInfo.class);
        Mockito.when(volumeInfo.getHypervisorType()).thenReturn(hypervisorType);
        Mockito.when(snapshotInfo1Mock.getBaseVolume()).thenReturn(volumeInfo);
        Mockito.when(snapshotVoMock.getTypeDescription()).thenReturn(typeDescription);
        Mockito.when(snapshotDaoMock.findById(1L)).thenReturn(snapshotVoMock);
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupKvmNfs() {
        prepareSnapshotOnPrimary(mockPrimaryPool(Storage.StoragePoolType.NetworkFilesystem, false), Hypervisor.HypervisorType.KVM, null);
        Assert.assertTrue(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupRbd() {
        PrimaryDataStoreImpl pool = mockPrimaryPool(Storage.StoragePoolType.RBD, false);
        Mockito.when(snapshotInfo1Mock.getDataStore()).thenReturn(pool);
        Assert.assertFalse(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupManagedPool() {
        PrimaryDataStoreImpl pool = mockPrimaryPool(Storage.StoragePoolType.NetworkFilesystem, true);
        Mockito.when(snapshotInfo1Mock.getDataStore()).thenReturn(pool);
        Assert.assertFalse(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupNotKvm() {
        prepareSnapshotOnPrimary(mockPrimaryPool(Storage.StoragePoolType.NetworkFilesystem, false), Hypervisor.HypervisorType.XenServer, null);
        Assert.assertFalse(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupSnapshotFromInstanceSnapshot() {
        prepareSnapshotOnPrimary(mockPrimaryPool(Storage.StoragePoolType.NetworkFilesystem, false), Hypervisor.HypervisorType.KVM, Snapshot.Type.FROM_GROUP.name());
        Assert.assertFalse(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    @Test
    public void testIsCopyOnPrimaryDeletedAfterBackupNotPrimaryDataStoreImpl() {
        Mockito.when(snapshotInfo1Mock.getDataStore()).thenReturn(dataStoreMock);
        Assert.assertFalse(defaultSnapshotStrategySpy.isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock));
    }

    private void prepareRemoveReference(boolean deleted, SnapshotDataStoreVO primaryRef, SnapshotDataStoreVO imageRef) {
        Mockito.doReturn(deleted).when(defaultSnapshotStrategySpy).isCopyOnPrimaryDeletedAfterBackup(snapshotInfo1Mock);
        if (!deleted) {
            return;
        }
        Mockito.when(snapshotInfo1Mock.getDataStore()).thenReturn(dataStoreMock);
        Mockito.when(snapshotInfo1Mock.getId()).thenReturn(1L);
        Mockito.when(dataStoreMock.getRole()).thenReturn(DataStoreRole.Primary);
        Mockito.when(dataStoreMock.getId()).thenReturn(2L);
        Mockito.when(snapshotDataStoreDao.findByStoreSnapshot(DataStoreRole.Primary, 2L, 1L)).thenReturn(primaryRef);
        if (primaryRef != null) {
            Mockito.when(snapshotDataStoreDao.findBySnapshotIdAndDataStoreRoleAndState(1L, DataStoreRole.Image, ObjectInDataStoreStateMachine.State.Ready)).thenReturn(imageRef);
        }
    }

    @Test
    public void testRemoveReferenceOnPrimaryIfCopyDeletedRemovesRef() {
        SnapshotDataStoreVO primaryRef = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(primaryRef.getId()).thenReturn(10L);
        prepareRemoveReference(true, primaryRef, Mockito.mock(SnapshotDataStoreVO.class));
        try (MockedStatic<UsageEventUtils> usageEvents = Mockito.mockStatic(UsageEventUtils.class)) {
            defaultSnapshotStrategySpy.removeReferenceOnPrimaryIfCopyDeleted(snapshotInfo1Mock);
            Mockito.verify(snapshotDataStoreDao).remove(10L);
            usageEvents.verify(() -> UsageEventUtils.publishUsageEvent(Mockito.eq(EventTypes.EVENT_SNAPSHOT_OFF_PRIMARY), Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong(),
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.any()));
        }
    }

    @Test
    public void testRemoveReferenceOnPrimaryIfCopyDeletedKeepsRefWithoutReadyImageRef() {
        prepareRemoveReference(true, Mockito.mock(SnapshotDataStoreVO.class), null);
        defaultSnapshotStrategySpy.removeReferenceOnPrimaryIfCopyDeleted(snapshotInfo1Mock);
        Mockito.verify(snapshotDataStoreDao, Mockito.never()).remove(Mockito.anyLong());
    }

    @Test
    public void testRemoveReferenceOnPrimaryIfCopyDeletedKeepsRefWhenCopyNotDeleted() {
        prepareRemoveReference(false, null, null);
        defaultSnapshotStrategySpy.removeReferenceOnPrimaryIfCopyDeleted(snapshotInfo1Mock);
        Mockito.verify(snapshotDataStoreDao, Mockito.never()).remove(Mockito.anyLong());
    }

    @Test
    public void testRemoveReferenceOnPrimaryIfCopyDeletedNoPrimaryRef() {
        prepareRemoveReference(true, null, null);
        defaultSnapshotStrategySpy.removeReferenceOnPrimaryIfCopyDeleted(snapshotInfo1Mock);
        Mockito.verify(snapshotDataStoreDao, Mockito.never()).remove(Mockito.anyLong());
    }
}
