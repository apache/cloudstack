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

package org.apache.cloudstack.storage.volume;

import com.cloud.agent.api.storage.CheckAndRepairVolumeAnswer;
import com.cloud.agent.api.storage.CheckAndRepairVolumeCommand;
import com.cloud.agent.api.to.StorageFilerTO;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.StorageUnavailableException;
import com.cloud.host.HostVO;
import com.cloud.host.Host;
import com.cloud.host.dao.HostDao;
import com.cloud.storage.CheckAndRepairVolumePayload;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.Storage;
import com.cloud.storage.StorageManager;
import com.cloud.storage.StoragePool;
import com.cloud.storage.StoragePoolHostVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.snapshot.SnapshotManager;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.utils.Pair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeService;
import org.apache.cloudstack.framework.async.AsyncCallFuture;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import junit.framework.TestCase;

@RunWith(MockitoJUnitRunner.class)
public class VolumeServiceTest extends TestCase{

    @Spy
    VolumeServiceImpl volumeServiceImplSpy;

    @Mock
    VolumeDataFactory volumeDataFactoryMock;

    @Mock
    VolumeInfo volumeInfoMock;

    @Mock
    AsyncCallFuture<VolumeService.VolumeApiResult> asyncCallFutureVolumeApiResultMock;

    @Mock
    VolumeService.VolumeApiResult volumeApiResultMock;

    @Mock
    VolumeDao volumeDaoMock;

    @Mock
    SnapshotManager snapshotManagerMock;

    @Mock
    StorageManager storageManagerMock;

    @Mock
    PrimaryDataStoreDao primaryDataStoreDao;

    @Mock
    VolumeVO volumeVoMock;

    @Mock
    HostVO hostMock;

    @Mock
    HostDao hostDaoMock;

    @Mock
    DiskOfferingDao diskOfferingDaoMock;

    @Mock
    VMInstanceDao vmInstanceDaoMock;

    @Before
    public void setup(){
        volumeServiceImplSpy = Mockito.spy(new VolumeServiceImpl());
        volumeServiceImplSpy.volFactory = volumeDataFactoryMock;
        volumeServiceImplSpy.volDao = volumeDaoMock;
        volumeServiceImplSpy.snapshotMgr = snapshotManagerMock;
        volumeServiceImplSpy._storageMgr = storageManagerMock;
        volumeServiceImplSpy._hostDao = hostDaoMock;
        volumeServiceImplSpy.storagePoolDao = primaryDataStoreDao;
        volumeServiceImplSpy.diskOfferingDao = diskOfferingDaoMock;
        volumeServiceImplSpy.vmDao = vmInstanceDaoMock;
    }

    @Test(expected = InterruptedException.class)
    public void validateExpungeSourceVolumeAfterMigrationThrowInterruptedExceptionOnFirstFutureGetCall() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doThrow(new InterruptedException()).when(asyncCallFutureVolumeApiResultMock).get();

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, false);
    }

    @Test(expected = ExecutionException.class)
    public void validateExpungeSourceVolumeAfterMigrationThrowExecutionExceptionOnFirstFutureGetCall() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doThrow(new ExecutionException() {}).when(asyncCallFutureVolumeApiResultMock).get();

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, false);
    }

    @Test
    public void validateExpungeSourceVolumeAfterMigrationVolumeApiResultSucceedDoNoMoreInteractions() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doReturn(volumeApiResultMock).when(asyncCallFutureVolumeApiResultMock).get();
        Mockito.doReturn(true).when(volumeApiResultMock).isSuccess();

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, false);
        Mockito.verify(volumeApiResultMock, Mockito.never()).getResult();
    }

    @Test
    public void validateExpungeSourceVolumeAfterMigrationVolumeApiResultFailedDoNotRetryExpungeVolume() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doReturn(volumeApiResultMock).when(asyncCallFutureVolumeApiResultMock).get();
        Mockito.doReturn(false).when(volumeApiResultMock).isSuccess();
        boolean retryExpungeVolume = false;

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, retryExpungeVolume);
        Mockito.verify(volumeServiceImplSpy, Mockito.times(1)).expungeVolumeAsync(volumeInfoMock);
    }

    @Test (expected = InterruptedException.class)
    public void validateExpungeSourceVolumeAfterMigrationVolumeApiResultFailedRetryExpungeVolumeThrowInterruptedException() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doReturn(volumeApiResultMock).doThrow(new InterruptedException()).when(asyncCallFutureVolumeApiResultMock).get();
        Mockito.doReturn(false).when(volumeApiResultMock).isSuccess();
        boolean retryExpungeVolume = true;

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, retryExpungeVolume);
    }

    @Test (expected = ExecutionException.class)
    public void validateExpungeSourceVolumeAfterMigrationVolumeApiResultFailedRetryExpungeVolumeThrowExecutionException() throws InterruptedException, ExecutionException{
        Mockito.doReturn(volumeInfoMock).when(volumeDataFactoryMock).getVolume(Mockito.anyLong());
        Mockito.doReturn(asyncCallFutureVolumeApiResultMock).when(volumeServiceImplSpy).expungeVolumeAsync(Mockito.any());
        Mockito.doReturn(volumeApiResultMock).doThrow(new ExecutionException(){}).when(asyncCallFutureVolumeApiResultMock).get();
        Mockito.doReturn(false).when(volumeApiResultMock).isSuccess();
        boolean retryExpungeVolume = true;

        volumeServiceImplSpy.expungeSourceVolumeAfterMigration(new VolumeVO() {}, retryExpungeVolume);
    }

    @Test
    public void validateCopyPoliciesBetweenVolumesAndDestroySourceVolumeAfterMigrationReturnTrueOrFalse() throws ExecutionException, InterruptedException{
        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(new VolumeVO() {}).when(volumeObject).getVolume();
        volumeObject.configure(null, new VolumeVO() {});

        Mockito.doNothing().when(snapshotManagerMock).copySnapshotPoliciesBetweenVolumes(Mockito.any(), Mockito.any());
        Mockito.doReturn(true, false).when(volumeServiceImplSpy).destroySourceVolumeAfterMigration(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());

        boolean result = volumeServiceImplSpy.copyPoliciesBetweenVolumesAndDestroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null,
          volumeObject, volumeObject, true);
        boolean result2 = volumeServiceImplSpy.copyPoliciesBetweenVolumesAndDestroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null,
          volumeObject, volumeObject, true);

        Assert.assertTrue(result);
        Assert.assertFalse(result2);
    }

    @Test (expected = Exception.class)
    public void validateCopyPoliciesBetweenVolumesAndDestroySourceVolumeAfterMigrationThrowAnyOtherException() throws
      ExecutionException, InterruptedException{
        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(new VolumeVO() {}).when(volumeObject).getVolume();

        volumeServiceImplSpy.copyPoliciesBetweenVolumesAndDestroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null, volumeObject,
          volumeObject, true);
    }

    @Test
    public void validateDestroySourceVolumeAfterMigrationReturnTrue() throws ExecutionException, InterruptedException{
        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(new VolumeVO() {}).when(volumeObject).getVolume();

        Mockito.doReturn(true).when(volumeDaoMock).updateUuid(Mockito.anyLong(), Mockito.anyLong());
        Mockito.doNothing().when(volumeServiceImplSpy).destroyVolume(Mockito.anyLong());
        Mockito.doNothing().when(volumeServiceImplSpy).expungeSourceVolumeAfterMigration(Mockito.any(), Mockito.anyBoolean());

        boolean result = volumeServiceImplSpy.destroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null, volumeObject,
          volumeObject, true);

        Assert.assertTrue(result);
    }

    @Test
    public void validateDestroySourceVolumeAfterMigrationExpungeSourceVolumeAfterMigrationThrowExceptionReturnFalse() throws
      ExecutionException, InterruptedException{
        VolumeVO vo = new VolumeVO() {};
        vo.setPoolType(Storage.StoragePoolType.Filesystem);

        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(vo).when(volumeObject).getVolume();
        vo.setPoolId(1L);

        List<Exception> exceptions = new ArrayList<>(Arrays.asList(new InterruptedException(), new ExecutionException() {}));

        for (Exception exception : exceptions) {
            Mockito.doReturn(true).when(volumeDaoMock).updateUuid(Mockito.anyLong(), Mockito.anyLong());
            Mockito.doNothing().when(volumeServiceImplSpy).destroyVolume(Mockito.anyLong());
            Mockito.doThrow(exception).when(volumeServiceImplSpy).expungeSourceVolumeAfterMigration(Mockito.any(), Mockito.anyBoolean());

            boolean result = volumeServiceImplSpy.destroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null,
              volumeObject, volumeObject, true);

            Assert.assertFalse(result);
        }
    }

    @Test (expected = Exception.class)
    public void validateDestroySourceVolumeAfterMigrationThrowAnyOtherException() throws
      ExecutionException, InterruptedException{
        VolumeObject volumeObject = new VolumeObject();
        volumeObject.configure(null, new VolumeVO() {});

        volumeServiceImplSpy.destroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null, volumeObject,
          volumeObject, true);
    }

    @Test
    public void validateIsHostConnectedToStoragePoolReturnTrueWhenThePoolIsLinkedToTheHost() {
        StoragePoolHostVO poolHost = Mockito.mock(StoragePoolHostVO.class);
        Mockito.doReturn(2L).when(poolHost).getPoolId();
        Mockito.doReturn(List.of(poolHost)).when(storageManagerMock).findStoragePoolsConnectedToHost(1L);

        Assert.assertTrue(volumeServiceImplSpy.isHostConnectedToStoragePool(1L, 2L));
    }

    @Test
    public void validateIsHostConnectedToStoragePoolReturnFalseWhenThePoolIsNotLinkedToTheHost() {
        StoragePoolHostVO poolHost = Mockito.mock(StoragePoolHostVO.class);
        Mockito.doReturn(2L).when(poolHost).getPoolId();
        Mockito.doReturn(List.of(poolHost)).when(storageManagerMock).findStoragePoolsConnectedToHost(1L);

        Assert.assertFalse(volumeServiceImplSpy.isHostConnectedToStoragePool(1L, 3L));
    }

    @Test
    public void validateHasVolumeOfStoragePoolOnHostReturnTrueWhenAVolumeBelongsToAVmOnTheHost() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.doReturn(5L).when(volume).getInstanceId();
        Mockito.doReturn(List.of(volume)).when(volumeDaoMock).findByPoolIdAndState(2L, Volume.State.Ready);

        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.doReturn(1L).when(vm).getHostId();
        Mockito.doReturn(vm).when(vmInstanceDaoMock).findById(5L);

        Assert.assertTrue(volumeServiceImplSpy.hasVolumeOfStoragePoolOnHost(2L, 1L));
    }

    @Test
    public void validateHasVolumeOfStoragePoolOnHostReturnFalseWhenTheVmIsOnAnotherHost() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.doReturn(5L).when(volume).getInstanceId();
        Mockito.doReturn(List.of(volume)).when(volumeDaoMock).findByPoolIdAndState(2L, Volume.State.Ready);

        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.doReturn(9L).when(vm).getHostId();
        Mockito.doReturn(vm).when(vmInstanceDaoMock).findById(5L);

        Assert.assertFalse(volumeServiceImplSpy.hasVolumeOfStoragePoolOnHost(2L, 1L));
    }

    @Test
    public void validateHasVolumeOfStoragePoolOnHostReturnFalseForADetachedVolume() {
        VolumeVO volume = Mockito.mock(VolumeVO.class);
        Mockito.doReturn(null).when(volume).getInstanceId();
        Mockito.doReturn(List.of(volume)).when(volumeDaoMock).findByPoolIdAndState(2L, Volume.State.Ready);

        Assert.assertFalse(volumeServiceImplSpy.hasVolumeOfStoragePoolOnHost(2L, 1L));
    }

    @Test
    public void validateDisconnectHostFromStoragePoolsLinkedForCopyDisconnectOnlyThePoolsLinkedForTheCopy() throws Exception {
        Host host = Mockito.mock(Host.class);
        Mockito.doReturn(1L).when(host).getId();

        VolumeInfo srcVolume = Mockito.mock(VolumeInfo.class);

        PrimaryDataStore destStore = Mockito.mock(PrimaryDataStore.class);
        Mockito.doReturn(3L).when(destStore).getId();
        VolumeInfo destVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(destStore).when(destVolume).getDataStore();

        Mockito.doReturn(true).when(volumeServiceImplSpy).isHostConnectedToStoragePool(1L, 3L);
        Mockito.doReturn(false).when(volumeServiceImplSpy).hasVolumeOfStoragePoolOnHost(3L, 1L);

        volumeServiceImplSpy.disconnectHostFromStoragePoolsLinkedForCopy(host, srcVolume, destVolume, false, true);

        Mockito.verify(storageManagerMock).disconnectHostFromSharedPool(host, destStore);
        Mockito.verify(storageManagerMock, Mockito.times(1)).disconnectHostFromSharedPool(Mockito.any(), Mockito.any());
    }

    @Test
    public void validateDisconnectHostFromStoragePoolsLinkedForCopyKeepThePoolWithVolumesLeftOnTheHost() throws Exception {
        Host host = Mockito.mock(Host.class);
        Mockito.doReturn(1L).when(host).getId();

        PrimaryDataStore destStore = Mockito.mock(PrimaryDataStore.class);
        Mockito.doReturn(3L).when(destStore).getId();
        VolumeInfo destVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(destStore).when(destVolume).getDataStore();

        Mockito.doReturn(true).when(volumeServiceImplSpy).isHostConnectedToStoragePool(1L, 3L);
        Mockito.doReturn(true).when(volumeServiceImplSpy).hasVolumeOfStoragePoolOnHost(3L, 1L);

        volumeServiceImplSpy.disconnectHostFromStoragePoolsLinkedForCopy(host, null, destVolume, false, true);

        Mockito.verify(storageManagerMock, Mockito.never()).disconnectHostFromSharedPool(Mockito.any(), Mockito.any());
    }

    @Test
    public void validateDisconnectHostFromStoragePoolsLinkedForCopyKeepThePoolTheHostIsNotLinkedTo() throws Exception {
        Host host = Mockito.mock(Host.class);
        Mockito.doReturn(1L).when(host).getId();

        PrimaryDataStore destStore = Mockito.mock(PrimaryDataStore.class);
        Mockito.doReturn(3L).when(destStore).getId();
        VolumeInfo destVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(destStore).when(destVolume).getDataStore();

        Mockito.doReturn(false).when(volumeServiceImplSpy).isHostConnectedToStoragePool(1L, 3L);

        volumeServiceImplSpy.disconnectHostFromStoragePoolsLinkedForCopy(host, null, destVolume, false, true);

        Mockito.verify(storageManagerMock, Mockito.never()).disconnectHostFromSharedPool(Mockito.any(), Mockito.any());
        Mockito.verify(volumeServiceImplSpy, Mockito.never()).hasVolumeOfStoragePoolOnHost(Mockito.anyLong(), Mockito.anyLong());
    }

    private boolean runIsSameVolumeOnStorage(String sourcePath, String destinationPath) {
        VolumeInfo sourceVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(Storage.StoragePoolType.PowerFlex).when(sourceVolume).getStoragePoolType();
        Mockito.doReturn(1L).when(sourceVolume).getId();

        VolumeInfo destinationVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(Storage.StoragePoolType.PowerFlex).when(destinationVolume).getStoragePoolType();
        Mockito.doReturn(2L).when(destinationVolume).getId();

        VolumeVO sourceVolumeVo = Mockito.mock(VolumeVO.class);
        Mockito.doReturn(sourcePath).when(sourceVolumeVo).getPath();
        Mockito.doReturn(sourceVolumeVo).when(volumeDaoMock).findById(1L);

        VolumeVO destinationVolumeVo = Mockito.mock(VolumeVO.class);
        Mockito.doReturn(destinationPath).when(destinationVolumeVo).getPath();
        Mockito.doReturn(destinationVolumeVo).when(volumeDaoMock).findById(2L);

        return volumeServiceImplSpy.isSameVolumeOnStorage(sourceVolume, destinationVolume);
    }

    @Test
    public void validateIsSameVolumeOnStorageSourceIsNotOnPowerFlexReturnFalse() {
        VolumeInfo sourceVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(Storage.StoragePoolType.NetworkFilesystem).when(sourceVolume).getStoragePoolType();

        Assert.assertFalse(volumeServiceImplSpy.isSameVolumeOnStorage(sourceVolume, Mockito.mock(VolumeInfo.class)));
    }

    @Test
    public void validateIsSameVolumeOnStorageDestinationIsNotOnPowerFlexReturnFalse() {
        VolumeInfo sourceVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(Storage.StoragePoolType.PowerFlex).when(sourceVolume).getStoragePoolType();

        VolumeInfo destinationVolume = Mockito.mock(VolumeInfo.class);
        Mockito.doReturn(Storage.StoragePoolType.NetworkFilesystem).when(destinationVolume).getStoragePoolType();

        Assert.assertFalse(volumeServiceImplSpy.isSameVolumeOnStorage(sourceVolume, destinationVolume));
    }

    @Test
    public void validateIsSameVolumeOnStorageSameStorageVolumeIdReturnTrue() {
        Assert.assertTrue(runIsSameVolumeOnStorage("809e33d900000041:vol-63-9f6b-2657", "809e33d900000041:vol-79-101d-2657"));
    }

    @Test
    public void validateIsSameVolumeOnStorageSameStorageVolumeIdWithoutVolumeNameReturnTrue() {
        Assert.assertTrue(runIsSameVolumeOnStorage("809e33d900000041", "809e33d900000041"));
    }

    @Test
    public void validateIsSameVolumeOnStorageDifferentStorageVolumeIdsReturnFalse() {
        Assert.assertFalse(runIsSameVolumeOnStorage("809e33d900000041:vol-63-9f6b-2657", "809e81f600000042:vol-79-101d-2657"));
    }

    @Test
    public void validateIsSameVolumeOnStorageSourcePathIsEmptyReturnTrue() {
        Assert.assertTrue(runIsSameVolumeOnStorage(null, "809e33d900000041:vol-79-101d-2657"));
    }

    @Test
    public void validateIsSameVolumeOnStorageDestinationPathIsEmptyReturnTrue() {
        Assert.assertTrue(runIsSameVolumeOnStorage("809e33d900000041:vol-63-9f6b-2657", null));
    }

    @Test
    public void validateDestroySourceVolumeAfterMigrationExpungeSourceVolumeOnStorageWhenItIsASeparateVolume() throws
      ExecutionException, InterruptedException{
        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(new VolumeVO() {}).when(volumeObject).getVolume();

        Mockito.doReturn(true).when(volumeDaoMock).updateUuid(Mockito.anyLong(), Mockito.anyLong());
        Mockito.doNothing().when(volumeServiceImplSpy).destroyVolume(Mockito.anyLong());
        Mockito.doNothing().when(volumeServiceImplSpy).expungeSourceVolumeAfterMigration(Mockito.any(), Mockito.anyBoolean());
        Mockito.doReturn(false).when(volumeServiceImplSpy).isSameVolumeOnStorage(Mockito.any(), Mockito.any());

        boolean result = volumeServiceImplSpy.destroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null, volumeObject,
          volumeObject, true);

        Assert.assertTrue(result);
        Mockito.verify(volumeServiceImplSpy).expungeSourceVolumeAfterMigration(Mockito.any(), Mockito.anyBoolean());
        Mockito.verify(volumeDaoMock, Mockito.never()).remove(Mockito.anyLong());
    }

    @Test
    public void validateDestroySourceVolumeAfterMigrationOnlyRemoveSourceVolumeWhenTheStorageMigratedIt() throws
      ExecutionException, InterruptedException{
        VolumeObject volumeObject = Mockito.mock(VolumeObject.class);
        Mockito.doReturn(new VolumeVO() {}).when(volumeObject).getVolume();

        Mockito.doReturn(true).when(volumeDaoMock).updateUuid(Mockito.anyLong(), Mockito.anyLong());
        Mockito.doNothing().when(volumeServiceImplSpy).destroyVolume(Mockito.anyLong());
        Mockito.doReturn(true).when(volumeServiceImplSpy).isSameVolumeOnStorage(Mockito.any(), Mockito.any());

        boolean result = volumeServiceImplSpy.destroySourceVolumeAfterMigration(ObjectInDataStoreStateMachine.Event.DestroyRequested, null, volumeObject,
          volumeObject, true);

        Assert.assertTrue(result);
        Mockito.verify(volumeServiceImplSpy, Mockito.never()).expungeSourceVolumeAfterMigration(Mockito.any(), Mockito.anyBoolean());
        Mockito.verify(volumeDaoMock).remove(Mockito.anyLong());
    }

    @Test
    public void testCheckAndRepairVolume() throws StorageUnavailableException {
        VolumeInfo volume = Mockito.mock(VolumeInfo.class);
        Mockito.when(volume.getPoolId()).thenReturn(1L);
        StoragePool pool = Mockito.mock(StoragePool.class);
        Mockito.when(storageManagerMock.getStoragePool(1L)).thenReturn(pool);
        List<Long> hostIds = new ArrayList<>();
        hostIds.add(1L);
        Mockito.when(storageManagerMock.getUpHostsInPool(1L)).thenReturn(hostIds);
        Mockito.when(hostMock.getId()).thenReturn(1L);
        Mockito.when(hostDaoMock.findById(1L)).thenReturn(hostMock);

        CheckAndRepairVolumePayload payload = new CheckAndRepairVolumePayload(null);
        Mockito.when(volume.getpayload()).thenReturn(payload);
        Mockito.when(volume.getPath()).thenReturn("cbac516a-0f1f-4559-921c-1a7c6c408ccf");
        Mockito.when(volume.getPassphrase()).thenReturn(new byte[] {3, 1, 2, 3});
        Mockito.when(volume.getEncryptFormat()).thenReturn("LUKS");

        String checkResult = "{\n" +
                "    \"image-end-offset\": 6442582016,\n" +
                "    \"total-clusters\": 163840,\n" +
                "    \"check-errors\": 0,\n" +
                "    \"leaks\": 124,\n" +
                "    \"allocated-clusters\": 98154,\n" +
                "    \"filename\": \"/var/lib/libvirt/images/26be20c7-b9d0-43f6-a76e-16c70737a0e0\",\n" +
                "    \"format\": \"qcow2\",\n" +
                "    \"fragmented-clusters\": 96135\n" +
                "}";

        CheckAndRepairVolumeCommand command = new CheckAndRepairVolumeCommand(volume.getPath(), new StorageFilerTO(pool), payload.getRepair(),
                volume.getPassphrase(), volume.getEncryptFormat());

        CheckAndRepairVolumeAnswer answer = new CheckAndRepairVolumeAnswer(command, true, checkResult);
        answer.setVolumeCheckExecutionResult(checkResult);
        Mockito.when(storageManagerMock.sendToPool(pool, new long[]{1L}, command)).thenReturn(answer);

        Pair<String, String> result = volumeServiceImplSpy.checkAndRepairVolume(volume);

        Assert.assertEquals(result.first(), checkResult);
        Assert.assertEquals(result.second(), null);
    }

    @Test
    public void testCheckAndRepairVolumeWhenFailure() throws StorageUnavailableException {
        VolumeInfo volume = Mockito.mock(VolumeInfo.class);
        Mockito.when(volume.getPoolId()).thenReturn(1L);
        StoragePool pool = Mockito.mock(StoragePool.class);
        Mockito.when(storageManagerMock.getStoragePool(1L)).thenReturn(pool);
        List<Long> hostIds = new ArrayList<>();
        hostIds.add(1L);
        Mockito.when(storageManagerMock.getUpHostsInPool(1L)).thenReturn(hostIds);
        Mockito.when(hostMock.getId()).thenReturn(1L);
        Mockito.when(hostDaoMock.findById(1L)).thenReturn(hostMock);

        CheckAndRepairVolumePayload payload = new CheckAndRepairVolumePayload(null);
        Mockito.when(volume.getpayload()).thenReturn(payload);
        Mockito.when(volume.getPath()).thenReturn("cbac516a-0f1f-4559-921c-1a7c6c408ccf");
        Mockito.when(volume.getPassphrase()).thenReturn(new byte[] {3, 1, 2, 3});
        Mockito.when(volume.getEncryptFormat()).thenReturn("LUKS");

        CheckAndRepairVolumeCommand command = new CheckAndRepairVolumeCommand(volume.getPath(), new StorageFilerTO(pool), payload.getRepair(),
                volume.getPassphrase(), volume.getEncryptFormat());

        CheckAndRepairVolumeAnswer answer = new CheckAndRepairVolumeAnswer(command, false, "Unable to execute qemu command");
        Mockito.when(storageManagerMock.sendToPool(pool, new long[]{1L}, command)).thenReturn(answer);

        Pair<String, String> result = volumeServiceImplSpy.checkAndRepairVolume(volume);

        Assert.assertEquals(null, result);
    }

    @Test
    public void validateDiskOfferingCheckForEncryption1Test() {
        prepareOfferingsForEncryptionValidation(1L, true);
        prepareOfferingsForEncryptionValidation(2L, true);
        volumeServiceImplSpy.validateChangeDiskOfferingEncryptionType(1L, 2L);
    }

    @Test
    public void validateDiskOfferingCheckForEncryption2Test() {
        prepareOfferingsForEncryptionValidation(1L, false);
        prepareOfferingsForEncryptionValidation(2L, false);
        volumeServiceImplSpy.validateChangeDiskOfferingEncryptionType(1L, 2L);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateDiskOfferingCheckForEncryptionFail1Test() {
        prepareOfferingsForEncryptionValidation(1L, false);
        prepareOfferingsForEncryptionValidation(2L, true);
        volumeServiceImplSpy.validateChangeDiskOfferingEncryptionType(1L, 2L);
    }

    @Test (expected = InvalidParameterValueException.class)
    public void validateDiskOfferingCheckForEncryptionFail2Test() {
        prepareOfferingsForEncryptionValidation(1L, true);
        prepareOfferingsForEncryptionValidation(2L, false);
        volumeServiceImplSpy.validateChangeDiskOfferingEncryptionType(1L, 2L);
    }

    private void prepareOfferingsForEncryptionValidation(long diskOfferingId, boolean encryption) {
        DiskOfferingVO diskOffering = Mockito.mock(DiskOfferingVO.class);

        Mockito.when(diskOffering.getEncrypt()).thenReturn(encryption);
        Mockito.when(diskOfferingDaoMock.findByIdIncludingRemoved(diskOfferingId)).thenReturn(diskOffering);
        Mockito.when(diskOfferingDaoMock.findById(diskOfferingId)).thenReturn(diskOffering);
    }
}
