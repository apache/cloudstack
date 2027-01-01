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

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.MockitoAnnotations.initMocks;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.engine.subsystem.api.storage.DataObject;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreDriver;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.StrategyPriority;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeService;
import org.apache.cloudstack.engine.subsystem.api.storage.ZoneScope;
import org.apache.cloudstack.framework.async.AsyncCompletionCallback;
import org.apache.cloudstack.storage.datastore.PrimaryDataStoreImpl;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.image.store.ImageStoreImpl;
import org.apache.cloudstack.storage.volume.VolumeObject;
import org.apache.cloudstack.storage.volume.VolumeOnStorageTO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.GetVolumesOnStorageAnswer;
import com.cloud.agent.api.GetVolumesOnStorageCommand;
import com.cloud.agent.api.MigrateAnswer;
import com.cloud.agent.api.MigrateCommand;
import com.cloud.agent.api.PrepareForMigrationAnswer;
import com.cloud.agent.api.PrepareForMigrationCommand;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.host.HostVO;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.GuestOSCategoryVO;
import com.cloud.storage.GuestOSVO;
import com.cloud.storage.ImageStore;
import com.cloud.storage.MigrationOptions;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.VMTemplateStoragePoolVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.GuestOSCategoryDao;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VMTemplatePoolDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.dao.VMInstanceDao;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class StorageSystemDataMotionStrategyTest {

    @Spy
    @InjectMocks
    private StorageSystemDataMotionStrategy strategy;

    @Mock
    private VolumeObject volumeObjectSource;
    @Mock
    private DataObject dataObjectDestination;
    @Mock
    private PrimaryDataStore sourceStore;
    @Mock
    private ImageStore destinationStore;
    @Mock
    private PrimaryDataStoreDao primaryDataStoreDao;
    @Mock
    private VolumeDao volumeDaoMock;
    @Mock
    private AgentManager agentManager;
    @Mock
    private VMInstanceDao vmInstanceDao;
    @Mock
    private VMTemplateDao vmTemplateDao;
    @Mock
    private VMTemplatePoolDao vmTemplatePoolDao;
    @Mock
    private GuestOSDao guestOsDao;
    @Mock
    private GuestOSCategoryDao guestOsCategoryDao;
    @Mock
    private SnapshotDao snapshotDao;
    @Mock
    private VolumeService volumeService;
    @Mock
    private VolumeDataFactory _volumeDataFactory; // the strategy has two fields of this type, so the name has to match

    @Mock
    StoragePoolVO sourceStoragePoolVoMock, destinationStoragePoolVoMock;

    @Mock
    Map<String, Storage.StoragePoolType> mapStringStoragePoolTypeMock;

    List<ScopeType> scopeTypes = Arrays.asList(ScopeType.CLUSTER, ScopeType.ZONE);

    @Before
    public void setUp() throws Exception {
        sourceStore = mock(PrimaryDataStoreImpl.class);
        destinationStore = mock(ImageStoreImpl.class);
        volumeObjectSource = mock(VolumeObject.class);
        dataObjectDestination = mock(VolumeObject.class);

        initMocks(strategy);
    }

    @Test
    public void cantHandleSecondary() {
        lenient().doReturn(sourceStore).when(volumeObjectSource).getDataStore();
        doReturn(DataStoreRole.Primary).when(sourceStore).getRole();
        lenient().doReturn(destinationStore).when(dataObjectDestination).getDataStore();
        doReturn(DataStoreRole.Image).when((DataStore)destinationStore).getRole();
        doReturn(sourceStore).when(volumeObjectSource).getDataStore();
        doReturn(destinationStore).when(dataObjectDestination).getDataStore();
        StoragePoolVO storeVO = new StoragePoolVO();
        doReturn(storeVO).when(primaryDataStoreDao).findById(0l);

        assertTrue(strategy.canHandle(volumeObjectSource, dataObjectDestination) == StrategyPriority.CANT_HANDLE);
    }

    @Test
    public void internalCanHandleTestAllStoragePoolsAreManaged() {
        configureAndTestInternalCanHandle(true, true, StrategyPriority.HIGHEST);
    }

    @Test
    public void internalCanHandleTestFirstStoragePoolsIsManaged() {
        configureAndTestInternalCanHandle(false, true, StrategyPriority.HIGHEST);
    }

    @Test
    public void internalCanHandleTestSecondStoragePoolsIsManaged() {
        configureAndTestInternalCanHandle(true, false, StrategyPriority.HIGHEST);
    }

    @Test
    public void internalCanHandleTestNoStoragePoolsIsManaged() {
        configureAndTestInternalCanHandle(false, false, StrategyPriority.CANT_HANDLE);
    }

    private void configureAndTestInternalCanHandle(boolean sPool0IsManaged, boolean sPool1IsManaged, StrategyPriority expectedStrategyPriority) {
        VolumeObject volumeInfo = Mockito.spy(new VolumeObject());
        Mockito.doReturn(0l).when(volumeInfo).getPoolId();

        DataStore ds = Mockito.spy(new PrimaryDataStoreImpl());
        Mockito.doReturn(1l).when(ds).getId();

        Map<VolumeInfo, DataStore> volumeMap = new HashMap<>();
        volumeMap.put(volumeInfo, ds);

        StoragePoolVO storagePool0 = Mockito.spy(new StoragePoolVO());
        Mockito.doReturn(sPool0IsManaged).when(storagePool0).isManaged();
        StoragePoolVO storagePool1 = Mockito.spy(new StoragePoolVO());
        Mockito.doReturn(sPool1IsManaged).when(storagePool1).isManaged();

        Mockito.doReturn(storagePool0).when(primaryDataStoreDao).findById(0l);
        Mockito.doReturn(storagePool1).when(primaryDataStoreDao).findById(1l);

        StrategyPriority strategyPriority = strategy.internalCanHandle(volumeMap, new HostVO("srcHostUuid"), new HostVO("destHostUuid"));

        Assert.assertEquals(expectedStrategyPriority, strategyPriority);
    }

    @Test
    public void isStoragePoolTypeOfFileTest() {
        StoragePoolVO sourceStoragePool = Mockito.spy(new StoragePoolVO());
        StoragePoolType[] storagePoolTypeArray = StoragePoolType.values();
        for (int i = 0; i < storagePoolTypeArray.length; i++) {
            Mockito.doReturn(storagePoolTypeArray[i]).when(sourceStoragePool).getPoolType();
            boolean result = strategy.isStoragePoolTypeOfFile(sourceStoragePool);
            if (sourceStoragePool.getPoolType() == StoragePoolType.Filesystem) {
                Assert.assertTrue(result);
            } else {
                Assert.assertFalse(result);
            }
        }
    }

    @Test
    public void generateDestPathTest() {
        VolumeObject destVolumeInfo = Mockito.spy(new VolumeObject());
        HostVO destHost = new HostVO("guid");
        Mockito.doReturn("iScsiName").when(destVolumeInfo).get_iScsiName();
        Mockito.doReturn(0l).when(destVolumeInfo).getPoolId();
        Mockito.doReturn("expected").when(strategy).connectHostToVolume(destHost, 0l, "iScsiName");

        String expected = strategy.generateDestPath(destHost, Mockito.mock(StoragePoolVO.class), destVolumeInfo);

        Assert.assertEquals(expected, "expected");
        Mockito.verify(strategy).connectHostToVolume(destHost, 0l, "iScsiName");
    }

    @Test
    public void configureMigrateDiskInfoTest() {
        VolumeObject srcVolumeInfo = Mockito.spy(new VolumeObject());
        Mockito.doReturn("volume path").when(srcVolumeInfo).getPath();
        MigrateCommand.MigrateDiskInfo migrateDiskInfo = strategy.configureMigrateDiskInfo(srcVolumeInfo, "destPath", null);
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.DiskType.BLOCK, migrateDiskInfo.getDiskType());
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.DriverType.RAW, migrateDiskInfo.getDriverType());
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.Source.DEV, migrateDiskInfo.getSource());
        Assert.assertEquals("destPath", migrateDiskInfo.getSourceText());
        Assert.assertEquals("volume path", migrateDiskInfo.getSerialNumber());
    }

    @Test
    public void configureMigrateDiskInfoWithBackingTest() {
        VolumeObject srcVolumeInfo = Mockito.spy(new VolumeObject());
        Mockito.doReturn("volume path").when(srcVolumeInfo).getPath();
        MigrateCommand.MigrateDiskInfo migrateDiskInfo = strategy.configureMigrateDiskInfo(srcVolumeInfo, "destPath", "backingPath");
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.DiskType.BLOCK, migrateDiskInfo.getDiskType());
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.DriverType.RAW, migrateDiskInfo.getDriverType());
        Assert.assertEquals(MigrateCommand.MigrateDiskInfo.Source.DEV, migrateDiskInfo.getSource());
        Assert.assertEquals("destPath", migrateDiskInfo.getSourceText());
        Assert.assertEquals("volume path", migrateDiskInfo.getSerialNumber());
        Assert.assertEquals("backingPath", migrateDiskInfo.getBackingStoreText());
    }

    @Test
    public void setVolumePathTest() {
        VolumeVO volume = new VolumeVO("name", 0l, 0l, 0l, 0l, 0l, "folder", "path", Storage.ProvisioningType.THIN, 0l, Volume.Type.ROOT);
        String volumePath = "iScsiName";
        volume.set_iScsiName(volumePath);

        strategy.setVolumePath(volume);

        Assert.assertEquals(volumePath, volume.getPath());
    }

    @Test
    public void shouldMigrateVolumeTest() {
        StoragePoolVO sourceStoragePool = Mockito.spy(new StoragePoolVO());
        HostVO destHost = new HostVO("guid");
        StoragePoolVO destStoragePool = new StoragePoolVO();
        StoragePoolType[] storagePoolTypes = StoragePoolType.values();
        for (int i = 0; i < storagePoolTypes.length; i++) {
            Mockito.lenient().doReturn(storagePoolTypes[i]).when(sourceStoragePool).getPoolType();
            boolean result = strategy.shouldMigrateVolume(sourceStoragePool, destHost, destStoragePool);
            Assert.assertTrue(result);
        }
    }

    @Test
    public void isSourceAndDestinationPoolTypeOfNfsTestNfsNfs() {
        configureAndVerifyIsSourceAndDestinationPoolTypeOfNfs(StoragePoolType.NetworkFilesystem, StoragePoolType.NetworkFilesystem, true);
    }

    @Test
    public void isSourceAndDestinationPoolTypeOfNfsTestNfsAny() {
        StoragePoolType[] storagePoolTypeArray = StoragePoolType.values();
        for (int i = 0; i < storagePoolTypeArray.length - 1; i++) {
            if (storagePoolTypeArray[i] != StoragePoolType.NetworkFilesystem) {
                configureAndVerifyIsSourceAndDestinationPoolTypeOfNfs(StoragePoolType.NetworkFilesystem, storagePoolTypeArray[i], false);
            }
        }
    }

    @Test
    public void isSourceAndDestinationPoolTypeOfNfsTestAnyNfs() {
        StoragePoolType[] storagePoolTypeArray = StoragePoolType.values();
        for (int i = 0; i < storagePoolTypeArray.length - 1; i++) {
            if (storagePoolTypeArray[i] != StoragePoolType.NetworkFilesystem) {
                configureAndVerifyIsSourceAndDestinationPoolTypeOfNfs(storagePoolTypeArray[i], StoragePoolType.NetworkFilesystem, false);
            }
        }
    }

    @Test
    public void isSourceAndDestinationPoolTypeOfNfsTestAnyAny() {
        StoragePoolType[] storagePoolTypeArray = StoragePoolType.values();
        for (int i = 0; i < storagePoolTypeArray.length - 1; i++) {
            for (int j = 0; j < storagePoolTypeArray.length - 1; j++) {
                if (storagePoolTypeArray[i] != StoragePoolType.NetworkFilesystem || storagePoolTypeArray[j] != StoragePoolType.NetworkFilesystem) {
                    configureAndVerifyIsSourceAndDestinationPoolTypeOfNfs(storagePoolTypeArray[i], storagePoolTypeArray[j], false);
                }
            }
        }
    }

    private void configureAndVerifyIsSourceAndDestinationPoolTypeOfNfs(StoragePoolType destStoragePoolType, StoragePoolType sourceStoragePoolType, boolean expected) {
        VolumeInfo srcVolumeInfo = Mockito.mock(VolumeObject.class);
        Mockito.lenient().when(srcVolumeInfo.getId()).thenReturn(0l);

        DataStore destDataStore = Mockito.mock(PrimaryDataStoreImpl.class);
        Mockito.when(destDataStore.getId()).thenReturn(1l);

        StoragePoolVO destStoragePool = Mockito.mock(StoragePoolVO.class);
        Mockito.when(destStoragePool.getPoolType()).thenReturn(destStoragePoolType);

        StoragePoolVO sourceStoragePool = Mockito.mock(StoragePoolVO.class);
        Mockito.when(sourceStoragePool.getPoolType()).thenReturn(sourceStoragePoolType);

        Map<VolumeInfo, DataStore> volumeDataStoreMap = new HashMap<>();
        volumeDataStoreMap.put(srcVolumeInfo, destDataStore);

        Mockito.doReturn(sourceStoragePool).when(primaryDataStoreDao).findById(0l);
        Mockito.doReturn(destStoragePool).when(primaryDataStoreDao).findById(1l);

        boolean result = strategy.isSourceAndDestinationPoolTypeOfNfs(volumeDataStoreMap);
        Assert.assertEquals(expected, result);
    }

    @Test
    public void formatMigrationElementsAsJsonToDisplayOnLogValidateFormat(){
        String objectName = "test";
        Long object = 1L, from = 2L, to = 3L;

        Assert.assertEquals(String.format("{%s: \"%s\", from: \"%s\", to:\"%s\"}", objectName, object, from, to), strategy.formatMigrationElementsAsJsonToDisplayOnLog(objectName,
                object, from, to));
    }

    @Test
    public void formatEntryOfVolumesAndStoragesAsJsonToDisplayOnLogValidateFormat(){
        Long volume = 1L, from = 2L, to = 3L;
        VolumeInfo volumeInfo = Mockito.mock(VolumeInfo.class);
        DataStore dataStore = Mockito.mock(DataStore.class);

        Mockito.when(volumeInfo.getId()).thenReturn(volume);
        Mockito.when(volumeInfo.getPoolId()).thenReturn(from);
        Mockito.when(dataStore.getId()).thenReturn(to);

        Assert.assertEquals(String.format("{volume: \"%s\", from: \"%s\", to:\"%s\"}", volume, from, to), strategy.formatEntryOfVolumesAndStoragesAsJsonToDisplayOnLog(new AbstractMap.SimpleEntry<>(volumeInfo, dataStore)));
    }

    @Test
    public void validateSupportStoragePoolTypeDefaultValues() {
        Set<StoragePoolType> supportedTypes = new HashSet<>();
        supportedTypes.add(StoragePoolType.NetworkFilesystem);
        supportedTypes.add(StoragePoolType.SharedMountPoint);

        for (StoragePoolType poolType : StoragePoolType.values()) {
            boolean isSupported = strategy.supportStoragePoolType(poolType);
            if (supportedTypes.contains(poolType)) {
                assertTrue(isSupported);
            } else {
                assertFalse(isSupported);
            }
        }
    }

    @Test
    public void validateSupportStoragePoolTypeExtraValues() {
        Set<StoragePoolType> supportedTypes = new HashSet<>();
        supportedTypes.add(StoragePoolType.NetworkFilesystem);
        supportedTypes.add(StoragePoolType.SharedMountPoint);
        supportedTypes.add(StoragePoolType.Iscsi);
        supportedTypes.add(StoragePoolType.CLVM);

        for (StoragePoolType poolType : StoragePoolType.values()) {
            boolean isSupported = strategy.supportStoragePoolType(poolType, StoragePoolType.Iscsi, StoragePoolType.CLVM);
            if (supportedTypes.contains(poolType)) {
                assertTrue(isSupported);
            } else {
                assertFalse(isSupported);
            }
        }
    }

    @Test
    public void validateIsStoragePoolTypeInListReturnsTrue() {
        StoragePoolType[] listTypes = new StoragePoolType[3];
        listTypes[0] = StoragePoolType.LVM;
        listTypes[1] = StoragePoolType.NetworkFilesystem;
        listTypes[2] = StoragePoolType.SharedMountPoint;

        assertTrue(strategy.isStoragePoolTypeInList(StoragePoolType.SharedMountPoint, listTypes));
    }

    @Test
    public void validateIsStoragePoolTypeInListReturnsFalse() {
        StoragePoolType[] listTypes = new StoragePoolType[3];
        listTypes[0] = StoragePoolType.LVM;
        listTypes[1] = StoragePoolType.NetworkFilesystem;
        listTypes[2] = StoragePoolType.RBD;

        assertFalse(strategy.isStoragePoolTypeInList(StoragePoolType.SharedMountPoint, listTypes));
    }

    private VolumeInfo temporaryVolume(PrimaryDataStoreDriver driver) {
        PrimaryDataStore store = mock(PrimaryDataStore.class);
        Mockito.when(store.getDriver()).thenReturn(driver);
        VolumeInfo tempVolume = mock(VolumeInfo.class);
        Mockito.when(tempVolume.getDataStore()).thenReturn(store);
        Mockito.when(tempVolume.getId()).thenReturn(45L);
        return tempVolume;
    }

    @Test
    public void deleteTemporaryVolumeCopyOfSnapshotRemovesArrayVolumeAndRecord() {
        PrimaryDataStoreDriver driver = mock(PrimaryDataStoreDriver.class);
        VolumeInfo tempVolume = temporaryVolume(driver);

        strategy.deleteTemporaryVolumeCopyOfSnapshot(tempVolume);

        Mockito.verify(driver).deleteAsync(tempVolume.getDataStore(), tempVolume, null);
        Mockito.verify(volumeDaoMock).remove(45L);
    }

    @Test
    public void deleteTemporaryVolumeCopyOfSnapshotRemovesRecordWhenArrayDeleteFails() {
        PrimaryDataStoreDriver driver = mock(PrimaryDataStoreDriver.class);
        VolumeInfo tempVolume = temporaryVolume(driver);
        Mockito.doThrow(new RuntimeException("array unreachable")).when(driver).deleteAsync(Mockito.any(), Mockito.any(), Mockito.any());

        strategy.deleteTemporaryVolumeCopyOfSnapshot(tempVolume);

        Mockito.verify(volumeDaoMock).remove(45L);
    }

    private GetVolumesOnStorageAnswer mockAnswerWithVolume(String backingFile) {
        VolumeOnStorageTO volumeOnStorage = new VolumeOnStorageTO();
        if (backingFile != null) {
            volumeOnStorage.addDetail(VolumeOnStorageTO.Detail.BACKING_FILE, backingFile);
        }
        GetVolumesOnStorageAnswer answer = mock(GetVolumesOnStorageAnswer.class);
        doReturn(true).when(answer).getResult();
        doReturn(Collections.singletonList(volumeOnStorage)).when(answer).getVolumes();
        return answer;
    }

    private boolean hasBackingFileOnSourceHost(StoragePoolType sourcePoolType, Answer answer) {
        doReturn(sourcePoolType).when(sourceStoragePoolVoMock).getPoolType();
        lenient().doReturn(answer).when(agentManager).easySend(Mockito.anyLong(), Mockito.any(GetVolumesOnStorageCommand.class));
        return strategy.hasBackingFileOnSourceHost(mock(HostVO.class), mock(VolumeObject.class), sourceStoragePoolVoMock);
    }

    @Test
    public void hasBackingFileOnSourceHostTestVolumeWithBackingFile() {
        assertTrue(hasBackingFileOnSourceHost(StoragePoolType.NetworkFilesystem, mockAnswerWithVolume("/mnt/pool/template")));
    }

    @Test
    public void hasBackingFileOnSourceHostTestVolumeWithoutBackingFile() {
        assertFalse(hasBackingFileOnSourceHost(StoragePoolType.NetworkFilesystem, mockAnswerWithVolume(null)));
    }

    @Test
    public void hasBackingFileOnSourceHostTestLocalAndSharedMountPointPoolsAreChecked() {
        assertFalse(hasBackingFileOnSourceHost(StoragePoolType.Filesystem, mockAnswerWithVolume(null)));
        assertFalse(hasBackingFileOnSourceHost(StoragePoolType.SharedMountPoint, mockAnswerWithVolume(null)));
    }

    @Test
    public void hasBackingFileOnSourceHostTestPoolWithoutVolumeFilesIsNotChecked() {
        assertTrue(hasBackingFileOnSourceHost(StoragePoolType.RBD, null));
        Mockito.verify(agentManager, Mockito.never()).easySend(Mockito.anyLong(), Mockito.any());
    }

    @Test(expected = CloudRuntimeException.class)
    public void hasBackingFileOnSourceHostTestNoAnswerFromHost() {
        hasBackingFileOnSourceHost(StoragePoolType.NetworkFilesystem, null);
    }

    @Test(expected = CloudRuntimeException.class)
    public void hasBackingFileOnSourceHostTestFailedAnswer() {
        GetVolumesOnStorageAnswer answer = mock(GetVolumesOnStorageAnswer.class);
        doReturn(false).when(answer).getResult();
        hasBackingFileOnSourceHost(StoragePoolType.NetworkFilesystem, answer);
    }

    @Test(expected = CloudRuntimeException.class)
    public void hasBackingFileOnSourceHostTestVolumeNotFoundOnHost() {
        GetVolumesOnStorageAnswer answer = mock(GetVolumesOnStorageAnswer.class);
        doReturn(true).when(answer).getResult();
        doReturn(Collections.emptyList()).when(answer).getVolumes();
        hasBackingFileOnSourceHost(StoragePoolType.NetworkFilesystem, answer);
    }

    /**
     * Runs {@link StorageSystemDataMotionStrategy#copyAsync} for a volume whose template is cached on both NFS pools, with the given backing file reported by the source
     * host. Returns the migration options set on the destination volume and the command sent to the source host.
     */
    private Map.Entry<MigrationOptions, MigrateCommand> migrateVolumeWithCachedTemplate(String backingFileOnSourceHost) throws Exception {
        final long vmId = 1L, templateId = 2L, srcPoolId = 3L, destPoolId = 4L, srcVolumeId = 5L, destVolumeId = 6L, srcHostId = 7L, destHostId = 8L;

        for (Map.Entry<Long, StoragePoolVO> pool : Map.of(srcPoolId, sourceStoragePoolVoMock, destPoolId, destinationStoragePoolVoMock).entrySet()) {
            lenient().doReturn(pool.getKey()).when(pool.getValue()).getId();
            doReturn(StoragePoolType.NetworkFilesystem).when(pool.getValue()).getPoolType();
            doReturn(pool.getValue()).when(primaryDataStoreDao).findById(pool.getKey());
            VMTemplateStoragePoolVO cachedTemplate = new VMTemplateStoragePoolVO(pool.getKey(), templateId, null);
            cachedTemplate.setInstallPath("template-on-pool-" + pool.getKey());
            lenient().doReturn(cachedTemplate).when(vmTemplatePoolDao).findByPoolTemplate(pool.getKey(), templateId, null);
        }

        VMTemplateVO template = mock(VMTemplateVO.class);
        doReturn(Storage.ImageFormat.QCOW2).when(template).getFormat();
        doReturn("template").when(template).getName();
        doReturn(template).when(vmTemplateDao).findById(templateId);

        VMInstanceVO vm = mock(VMInstanceVO.class);
        doReturn(templateId).when(vm).getTemplateId();
        doReturn(vm).when(vmInstanceDao).findById(vmId);
        doReturn(mock(GuestOSVO.class)).when(guestOsDao).findById(Mockito.anyLong());
        GuestOSCategoryVO guestOsCategory = mock(GuestOSCategoryVO.class);
        doReturn("Linux").when(guestOsCategory).getName();
        doReturn(guestOsCategory).when(guestOsCategoryDao).findById(Mockito.anyLong());
        VirtualMachineTO vmTO = mock(VirtualMachineTO.class);
        doReturn(vmId).when(vmTO).getId();

        PrimaryDataStore srcDataStore = mock(PrimaryDataStore.class);
        doReturn(new ZoneScope(1L)).when(srcDataStore).getScope();
        PrimaryDataStore destDataStore = mock(PrimaryDataStore.class);
        doReturn(destPoolId).when(destDataStore).getId();
        doReturn(mock(PrimaryDataStoreDriver.class)).when(destDataStore).getDriver();

        VolumeInfo srcVolume = mock(VolumeInfo.class);
        doReturn(srcVolumeId).when(srcVolume).getId();
        doReturn(srcPoolId).when(srcVolume).getPoolId();
        doReturn(templateId).when(srcVolume).getTemplateId();
        doReturn("volume").when(srcVolume).getPath();
        doReturn(HypervisorType.KVM).when(srcVolume).getHypervisorType();
        doReturn(srcDataStore).when(srcVolume).getDataStore();
        VolumeInfo destVolume = mock(VolumeInfo.class);
        doReturn(destVolumeId).when(destVolume).getId();
        doReturn(destPoolId).when(destVolume).getPoolId();
        doReturn(destDataStore).when(destVolume).getDataStore();
        VolumeVO srcVolumeVO = new VolumeVO("volume", 1L, 1L, 1L, 1L, 1L, "folder", "volume", Storage.ProvisioningType.THIN, 1L, Volume.Type.ROOT);
        VolumeVO destVolumeVO = mock(VolumeVO.class);
        doReturn(destVolumeId).when(destVolumeVO).getId();
        doReturn(srcVolumeVO).when(volumeDaoMock).findById(srcVolumeId);
        doReturn(destVolumeVO).when(volumeDaoMock).findById(destVolumeId);
        doReturn(destVolumeVO).when(volumeDaoMock).persist(Mockito.any(VolumeVO.class));
        doReturn(destVolume).when(_volumeDataFactory).getVolume(destVolumeId, destDataStore);

        HostVO srcHost = mock(HostVO.class);
        doReturn(srcHostId).when(srcHost).getId();
        doReturn(HypervisorType.KVM).when(srcHost).getHypervisorType();
        HostVO destHost = mock(HostVO.class);
        doReturn(destHostId).when(destHost).getId();
        doReturn("/mnt/destination/volume").when(strategy).connectHostToVolume(Mockito.eq(destHost), Mockito.eq(destPoolId), Mockito.any());

        lenient().doReturn(mockAnswerWithVolume(backingFileOnSourceHost)).when(agentManager).easySend(Mockito.eq(srcHostId), Mockito.any(GetVolumesOnStorageCommand.class));
        doReturn(new PrepareForMigrationAnswer(null)).when(agentManager).send(Mockito.eq(destHostId), Mockito.any(PrepareForMigrationCommand.class));
        ArgumentCaptor<MigrateCommand> migrateCommand = ArgumentCaptor.forClass(MigrateCommand.class);
        doReturn(new MigrateAnswer(null, true, null, null)).when(agentManager).send(Mockito.eq(srcHostId), migrateCommand.capture());

        strategy.copyAsync(Map.of(srcVolume, destDataStore), vmTO, srcHost, destHost, mock(AsyncCompletionCallback.class));

        ArgumentCaptor<MigrationOptions> migrationOptions = ArgumentCaptor.forClass(MigrationOptions.class);
        Mockito.verify(destVolume).setMigrationOptions(migrationOptions.capture());
        return new AbstractMap.SimpleEntry<>(migrationOptions.getValue(), migrateCommand.getValue());
    }

    private void verifyTemplateCopiedToDestinationPool(int times) {
        Mockito.verify(strategy, Mockito.times(times)).copyTemplateToTargetFilesystemStorageIfNeeded(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void copyAsyncTestVolumeWithoutBackingFileIsMigratedAsFullClone() throws Exception {
        Map.Entry<MigrationOptions, MigrateCommand> migration = migrateVolumeWithCachedTemplate(null);

        Assert.assertEquals(MigrationOptions.Type.FullClone, migration.getKey().getType());
        Assert.assertNull(migration.getKey().getSrcBackingFilePath());
        assertFalse(migration.getValue().isMigrateNonSharedInc());
        verifyTemplateCopiedToDestinationPool(0);
    }

    @Test
    public void copyAsyncTestVolumeWithBackingFileIsMigratedAsLinkedClone() throws Exception {
        Map.Entry<MigrationOptions, MigrateCommand> migration = migrateVolumeWithCachedTemplate("/mnt/source/template");

        Assert.assertEquals(MigrationOptions.Type.LinkedClone, migration.getKey().getType());
        Assert.assertEquals("template-on-pool-4", migration.getKey().getSrcBackingFilePath());
        assertTrue(migration.getValue().isMigrateNonSharedInc());
        verifyTemplateCopiedToDestinationPool(1);
    }
}
