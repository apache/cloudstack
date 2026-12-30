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
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.AutoSelectFilter;
import com.linbit.linstor.api.model.ControllerVersion;
import com.linbit.linstor.api.model.LayerType;
import com.linbit.linstor.api.model.ResourceDefinitionCloneRequest;
import com.linbit.linstor.api.model.ResourceGroup;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.cloud.agent.api.to.DataObjectType;
import com.cloud.storage.DataStoreRole;

import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreCapabilities;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.datastore.util.LinstorUtil;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class LinstorPrimaryDataStoreDriverImplTest {

    private DevelopersApi api;

    @Mock
    private PrimaryDataStoreDao _storagePoolDao;

    @Mock
    private SnapshotDataStoreDao snapshotStoreDao;

    @InjectMocks
    private LinstorPrimaryDataStoreDriverImpl linstorPrimaryDataStoreDriver;

    @Before
    public void setUp() {
        api = mock(DevelopersApi.class);
    }

    private SnapshotDataStoreVO mockDestRef(long parentSnapshotId, long size) {
        SnapshotDataStoreVO destRef = mock(SnapshotDataStoreVO.class);
        when(destRef.getParentSnapshotId()).thenReturn(parentSnapshotId);
        if (parentSnapshotId > 0) {
            Mockito.lenient().when(destRef.getRole()).thenReturn(DataStoreRole.Image);
            Mockito.lenient().when(destRef.getDataStoreId()).thenReturn(10L);
            Mockito.lenient().when(destRef.getSize()).thenReturn(size);
        }
        return destRef;
    }

    private SnapshotDataStoreVO mockParentRef(String installPath, ObjectInDataStoreStateMachine.State state, long size) {
        SnapshotDataStoreVO parentRef = mock(SnapshotDataStoreVO.class);
        Mockito.lenient().when(parentRef.getInstallPath()).thenReturn(installPath);
        Mockito.lenient().when(parentRef.getState()).thenReturn(state);
        Mockito.lenient().when(parentRef.getSize()).thenReturn(size);
        when(snapshotStoreDao.findByStoreSnapshot(DataStoreRole.Image, 10L, 2L)).thenReturn(parentRef);
        return parentRef;
    }

    @Test
    public void testGetIncrementalParentPathNoDestRef() {
        Assert.assertNull(linstorPrimaryDataStoreDriver.getIncrementalParentPath(null));
    }

    @Test
    public void testGetIncrementalParentPathNoParentLink() {
        Assert.assertNull(linstorPrimaryDataStoreDriver.getIncrementalParentPath(mockDestRef(0, 100L)));
    }

    @Test
    public void testGetIncrementalParentPathParentRefMissing() {
        when(snapshotStoreDao.findByStoreSnapshot(DataStoreRole.Image, 10L, 2L)).thenReturn(null);
        Assert.assertNull(linstorPrimaryDataStoreDriver.getIncrementalParentPath(mockDestRef(2L, 100L)));
    }

    @Test
    public void testGetIncrementalParentPathParentNotReady() {
        mockParentRef("snapshots/2/5/parent", ObjectInDataStoreStateMachine.State.Destroyed, 100L);
        Assert.assertNull(linstorPrimaryDataStoreDriver.getIncrementalParentPath(mockDestRef(2L, 100L)));
    }

    @Test
    public void testGetIncrementalParentPathVolumeResized() {
        mockParentRef("snapshots/2/5/parent", ObjectInDataStoreStateMachine.State.Ready, 50L);
        Assert.assertNull(linstorPrimaryDataStoreDriver.getIncrementalParentPath(mockDestRef(2L, 100L)));
    }

    @Test
    public void testGetIncrementalParentPathReadyParent() {
        mockParentRef("snapshots/2/5/parent", ObjectInDataStoreStateMachine.State.Ready, 100L);
        Assert.assertEquals("snapshots/2/5/parent",
            linstorPrimaryDataStoreDriver.getIncrementalParentPath(mockDestRef(2L, 100L)));
    }

    @Test
    public void testClearChainParentIfFullCopyClearsOnFullBackup() {
        SnapshotDataStoreVO destRef = mock(SnapshotDataStoreVO.class);
        when(destRef.getParentSnapshotId()).thenReturn(2L);

        SnapshotObjectTO to = new SnapshotObjectTO();
        to.setKvmIncrementalSnapshot(false);
        linstorPrimaryDataStoreDriver.clearChainParentIfFullCopy(destRef, new CopyCmdAnswer(to));

        Mockito.verify(destRef).setParentSnapshotId(0);
        Mockito.verify(snapshotStoreDao).update(Mockito.anyLong(), Mockito.eq(destRef));
    }

    @Test
    public void testClearChainParentIfFullCopyKeepsLinkOnIncremental() {
        SnapshotDataStoreVO destRef = mock(SnapshotDataStoreVO.class);
        when(destRef.getParentSnapshotId()).thenReturn(2L);

        SnapshotObjectTO to = new SnapshotObjectTO();
        to.setKvmIncrementalSnapshot(true);
        linstorPrimaryDataStoreDriver.clearChainParentIfFullCopy(destRef, new CopyCmdAnswer(to));

        Mockito.verify(destRef, Mockito.never()).setParentSnapshotId(Mockito.anyLong());
        Mockito.verify(snapshotStoreDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testGetEncryptedLayerList() throws ApiException  {
        ResourceGroup dfltRscGrp = new ResourceGroup();
        dfltRscGrp.setName("DfltRscGrp");

        ResourceGroup bCacheRscGrp = new ResourceGroup();
        bCacheRscGrp.setName("BcacheGrp");
        AutoSelectFilter asf = new AutoSelectFilter();
        asf.setLayerStack(Arrays.asList(LayerType.DRBD.name(), LayerType.BCACHE.name(), LayerType.STORAGE.name()));
        asf.setStoragePool("nvmePool");
        bCacheRscGrp.setSelectFilter(asf);

        ResourceGroup encryptedGrp = new ResourceGroup();
        encryptedGrp.setName("EncryptedGrp");
        AutoSelectFilter asf2 = new AutoSelectFilter();
        asf2.setLayerStack(Arrays.asList(LayerType.DRBD.name(), LayerType.LUKS.name(), LayerType.STORAGE.name()));
        asf2.setStoragePool("ssdPool");
        encryptedGrp.setSelectFilter(asf2);

        when(api.resourceGroupList(Collections.singletonList("DfltRscGrp"), Collections.emptyList(), null, null))
                .thenReturn(Collections.singletonList(dfltRscGrp));
        when(api.resourceGroupList(Collections.singletonList("BcacheGrp"), Collections.emptyList(), null, null))
                .thenReturn(Collections.singletonList(bCacheRscGrp));
        when(api.resourceGroupList(Collections.singletonList("EncryptedGrp"), Collections.emptyList(), null, null))
                .thenReturn(Collections.singletonList(encryptedGrp));

        List<LayerType> layers = LinstorUtil.getEncryptedLayerList(api, "DfltRscGrp");
        Assert.assertEquals(Arrays.asList(LayerType.DRBD, LayerType.LUKS, LayerType.STORAGE), layers);

        layers = LinstorUtil.getEncryptedLayerList(api, "BcacheGrp");
        Assert.assertEquals(Arrays.asList(LayerType.DRBD, LayerType.BCACHE, LayerType.LUKS, LayerType.STORAGE), layers);

        layers = LinstorUtil.getEncryptedLayerList(api, "EncryptedGrp");
        Assert.assertEquals(Arrays.asList(LayerType.DRBD, LayerType.LUKS, LayerType.STORAGE), layers);
    }

    @Test
    public void testGetCapabilitiesIncludesCreateTemplateFromSnapshotMatchesSystemSnapshot() {
        Map<String, String> caps = linstorPrimaryDataStoreDriver.getCapabilities();

        Assert.assertEquals(
                "CAN_CREATE_TEMPLATE_FROM_SNAPSHOT should match STORAGE_SYSTEM_SNAPSHOT",
                caps.get(DataStoreCapabilities.STORAGE_SYSTEM_SNAPSHOT.toString()),
                caps.get(DataStoreCapabilities.CAN_CREATE_TEMPLATE_FROM_SNAPSHOT.toString()));
    }

    @Test
    public void testCanCopySnapshotToVolumeOnSamePrimary() {
        DataStore primaryStore = mock(DataStore.class);
        when(primaryStore.getRole()).thenReturn(DataStoreRole.Primary);
        when(primaryStore.getId()).thenReturn(1L);

        SnapshotInfo snapshot = mock(SnapshotInfo.class);
        when(snapshot.getType()).thenReturn(DataObjectType.SNAPSHOT);
        when(snapshot.getDataStore()).thenReturn(primaryStore);

        VolumeInfo volume = mock(VolumeInfo.class);
        when(volume.getType()).thenReturn(DataObjectType.VOLUME);
        when(volume.getDataStore()).thenReturn(primaryStore);

        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getStorageProviderName()).thenReturn(LinstorUtil.PROVIDER_NAME);
        when(_storagePoolDao.findById(1L)).thenReturn(pool);

        Assert.assertTrue("canCopy should return true for SNAPSHOT -> VOLUME on same Linstor primary",
                linstorPrimaryDataStoreDriver.canCopy(snapshot, volume));
    }

    @Test
    public void testCanCopySnapshotToVolumeRejectsNonLinstor() {
        DataStore primaryStore = mock(DataStore.class);
        when(primaryStore.getRole()).thenReturn(DataStoreRole.Primary);
        when(primaryStore.getId()).thenReturn(1L);

        SnapshotInfo snapshot = mock(SnapshotInfo.class);
        when(snapshot.getType()).thenReturn(DataObjectType.SNAPSHOT);
        when(snapshot.getDataStore()).thenReturn(primaryStore);

        VolumeInfo volume = mock(VolumeInfo.class);
        when(volume.getType()).thenReturn(DataObjectType.VOLUME);
        when(volume.getDataStore()).thenReturn(primaryStore);

        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getStorageProviderName()).thenReturn("SomeOtherProvider");
        when(_storagePoolDao.findById(1L)).thenReturn(pool);

        Assert.assertFalse("canCopy should return false for non-Linstor storage",
                linstorPrimaryDataStoreDriver.canCopy(snapshot, volume));
    }

    @Test
    public void testCanCopySnapshotToVolumeRejectsCrossPrimary() {
        DataStore srcStore = mock(DataStore.class);
        when(srcStore.getRole()).thenReturn(DataStoreRole.Primary);
        when(srcStore.getId()).thenReturn(1L);

        DataStore destStore = mock(DataStore.class);
        when(destStore.getRole()).thenReturn(DataStoreRole.Primary);
        when(destStore.getId()).thenReturn(2L);

        SnapshotInfo snapshot = mock(SnapshotInfo.class);
        when(snapshot.getType()).thenReturn(DataObjectType.SNAPSHOT);
        when(snapshot.getDataStore()).thenReturn(srcStore);

        VolumeInfo volume = mock(VolumeInfo.class);
        when(volume.getType()).thenReturn(DataObjectType.VOLUME);
        when(volume.getDataStore()).thenReturn(destStore);

        Assert.assertFalse("canCopy should return false for SNAPSHOT -> VOLUME across different primary stores",
                linstorPrimaryDataStoreDriver.canCopy(snapshot, volume));
    }

    @Test
    public void testCanCopySnapshotToVolumeRejectsImageDest() {
        DataStore primaryStore = mock(DataStore.class);
        when(primaryStore.getRole()).thenReturn(DataStoreRole.Primary);

        DataStore imageStore = mock(DataStore.class);
        when(imageStore.getRole()).thenReturn(DataStoreRole.Image);

        SnapshotInfo snapshot = mock(SnapshotInfo.class);
        when(snapshot.getType()).thenReturn(DataObjectType.SNAPSHOT);
        when(snapshot.getDataStore()).thenReturn(primaryStore);

        VolumeInfo volume = mock(VolumeInfo.class);
        when(volume.getType()).thenReturn(DataObjectType.VOLUME);
        when(volume.getDataStore()).thenReturn(imageStore);

        Assert.assertFalse("canCopy should return false when destination is Image store",
                linstorPrimaryDataStoreDriver.canCopy(snapshot, volume));
    }

    private DevelopersApi mockApiWithRestVersion(String restApiVersion) throws ApiException {
        DevelopersApi apiMock = mock(DevelopersApi.class);
        ControllerVersion version = new ControllerVersion();
        version.setRestApiVersion(restApiVersion);
        when(apiMock.controllerVersion()).thenReturn(version);
        return apiMock;
    }

    @Test
    public void testApplyCloneSizeNewController() throws ApiException {
        DevelopersApi newCtrl = mockApiWithRestVersion("1.29.1");
        ResourceDefinitionCloneRequest req = new ResourceDefinitionCloneRequest();

        boolean resizeAfter = LinstorPrimaryDataStoreDriverImpl.applyCloneSize(newCtrl, req, 40L * 1024 * 1024 * 1024);

        Assert.assertFalse(resizeAfter);
        Assert.assertEquals(Collections.singletonList(40L * 1024 * 1024), req.getVolumeSizes());
    }

    @Test
    public void testApplyCloneSizeOldController() throws ApiException {
        DevelopersApi oldCtrl = mockApiWithRestVersion("1.28.0");
        ResourceDefinitionCloneRequest req = new ResourceDefinitionCloneRequest();

        boolean resizeAfter = LinstorPrimaryDataStoreDriverImpl.applyCloneSize(oldCtrl, req, 40L * 1024 * 1024 * 1024);

        Assert.assertTrue(resizeAfter);
        Assert.assertNull(req.getVolumeSizes());
    }

    @Test
    public void testApplyCloneSizeWithoutSize() throws ApiException {
        DevelopersApi newCtrl = mockApiWithRestVersion("1.29.1");
        ResourceDefinitionCloneRequest req = new ResourceDefinitionCloneRequest();

        Assert.assertFalse(LinstorPrimaryDataStoreDriverImpl.applyCloneSize(newCtrl, req, null));
        Assert.assertFalse(LinstorPrimaryDataStoreDriverImpl.applyCloneSize(newCtrl, req, 0L));
        Assert.assertNull(req.getVolumeSizes());
        verify(newCtrl, never()).controllerVersion();
    }
}
