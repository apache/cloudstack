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
package com.cloud.hypervisor.kvm.storage;

import com.ceph.rados.IoCTX;
import com.ceph.rados.Rados;
import com.ceph.rados.exceptions.RadosException;
import com.ceph.rbd.Rbd;
import com.ceph.rbd.RbdException;
import com.ceph.rbd.RbdImage;
import com.cloud.exception.InternalErrorException;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtDomainXMLParser;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef;
import com.cloud.storage.MigrationOptions;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Storage;
import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;
import org.mockito.ArgumentCaptor;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.command.CopyCommand;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.to.NfsTO;
import com.cloud.storage.StorageLayer;
import com.cloud.storage.Volume;
import com.cloud.storage.template.TemplateConstants;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import org.apache.cloudstack.storage.command.DeleteCommand;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;
import org.apache.cloudstack.storage.to.TemplateObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.utils.qemu.QemuImageOptions;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.logging.log4j.Logger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import javax.naming.ConfigurationException;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class KVMStorageProcessorTest {

    @Mock
    KVMStoragePoolManager storagePoolManager;

    LibvirtComputingResource resource = Mockito.mock(LibvirtComputingResource.class);

    @InjectMocks
    private KVMStorageProcessor storageProcessor;

    @Spy
    KVMStorageProcessor storageProcessorSpy = new KVMStorageProcessor(storagePoolManager, resource);

    @Mock
    Pair<String, Set<String>> diskToSnapshotAndDisksToAvoidMock;

    @Mock
    Domain domainMock;

    @Mock
    KVMStoragePool kvmStoragePoolMock;

    @Mock
    VolumeObjectTO volumeObjectToMock;

    @Mock
    SnapshotObjectTO snapshotObjectToMock;

    @Mock
    Connect connectMock;

    @Mock
    QemuImg qemuImgMock;

    @Mock
    LibvirtDomainXMLParser libvirtDomainXMLParserMock;
    @Mock
    LibvirtVMDef.DiskDef diskDefMock;

    @Mock
    Logger loggerMock;


    private static final String directDownloadTemporaryPath = "/var/lib/libvirt/images/dd";
    private static final long templateSize = 80000L;

    private static final String RBD_POOL_NAME = "cloudstack";
    private static final String RBD_IMAGE_NAME = "b7a1f0a9-0f0e-4a1a-9a35-1c1a2e0f1b5e";
    private static final String SNAPSHOT_NAME = "8f1c1f0b-9d3e-4c2a-8a3d-6f0b2c9e1d47";
    private static final long SNAPSHOT_SIZE = 196624L;

    private AutoCloseable closeable;

    @Before
    public void setUp() throws ConfigurationException {
        closeable = MockitoAnnotations.openMocks(this);
        storageProcessor = new KVMStorageProcessor(storagePoolManager, resource);
    }

    @After
    public void tearDown() throws Exception {
        closeable.close();
    }

    @Test
    public void testIsEnoughSpaceForDownloadTemplateOnTemporaryLocationAssumeEnoughSpaceWhenNotProvided() {
        boolean result = storageProcessor.isEnoughSpaceForDownloadTemplateOnTemporaryLocation(null);
        Assert.assertTrue(result);
    }

    @Test
    public void testIsEnoughSpaceForDownloadTemplateOnTemporaryLocationNotEnoughSpace() {
        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class)) {
            Mockito.when(resource.getDirectDownloadTemporaryDownloadPath()).thenReturn(directDownloadTemporaryPath);
            String output = String.valueOf(templateSize - 30000L);
            Mockito.when(Script.runSimpleBashScript(Mockito.anyString())).thenReturn(output);
            boolean result = storageProcessor.isEnoughSpaceForDownloadTemplateOnTemporaryLocation(templateSize);
            Assert.assertFalse(result);
        }
    }

    @Test
    public void testIsEnoughSpaceForDownloadTemplateOnTemporaryLocationEnoughSpace() {
        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class)) {
            Mockito.when(resource.getDirectDownloadTemporaryDownloadPath()).thenReturn(directDownloadTemporaryPath);
            String output = String.valueOf(templateSize + 30000L);
            Mockito.when(Script.runSimpleBashScript(Mockito.anyString())).thenReturn(output);
            boolean result = storageProcessor.isEnoughSpaceForDownloadTemplateOnTemporaryLocation(templateSize);
            Assert.assertTrue(result);
        }
    }

    @Test
    public void copyManagedVolumeWithoutTargetReturnsCopiedDiskPath() {
        CopyCommand command = Mockito.mock(CopyCommand.class);
        VolumeObjectTO sourceVolume = Mockito.mock(VolumeObjectTO.class);
        VolumeObjectTO destinationVolume = Mockito.mock(VolumeObjectTO.class);
        PrimaryDataStoreTO sourceStore = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO destinationStore = Mockito.mock(PrimaryDataStoreTO.class);
        KVMStoragePool destinationPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk sourceDisk = Mockito.mock(KVMPhysicalDisk.class);
        KVMPhysicalDisk copiedDisk = Mockito.mock(KVMPhysicalDisk.class);
        Map<String, String> destinationDetails = Map.of();

        Mockito.when(command.getSrcTO()).thenReturn(sourceVolume);
        Mockito.when(command.getDestTO()).thenReturn(destinationVolume);
        Mockito.when(command.getWaitInMillSeconds()).thenReturn(60);
        Mockito.when(sourceVolume.getDataStore()).thenReturn(sourceStore);
        Mockito.when(destinationVolume.getDataStore()).thenReturn(destinationStore);
        Mockito.when(sourceVolume.getPath()).thenReturn("source-path");
        Mockito.when(destinationVolume.getPath()).thenReturn("destination-path");
        Mockito.when(sourceVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(destinationVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(sourceVolume.getVolumeType()).thenReturn(Volume.Type.DATADISK);
        Mockito.when(sourceStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(destinationStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(sourceStore.getUuid()).thenReturn("source-pool");
        Mockito.when(destinationStore.getUuid()).thenReturn("destination-pool");
        Mockito.when(destinationStore.getHost()).thenReturn("destination-host");
        Mockito.when(destinationStore.getPort()).thenReturn(2049);
        Mockito.when(destinationStore.getPath()).thenReturn("/destination-export");
        Mockito.when(sourceStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.getDetails()).thenReturn(destinationDetails);
        Mockito.when(storagePoolManager.getStoragePool(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool")).thenThrow(new CloudRuntimeException("not found"));
        Mockito.when(storagePoolManager.createStoragePool(
                "destination-pool", "destination-host", 2049, "/destination-export", null,
                Storage.StoragePoolType.NetworkFilesystem, destinationDetails)).thenReturn(destinationPool);
        Mockito.when(storagePoolManager.getPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path")).thenReturn(sourceDisk);
        Mockito.when(storagePoolManager.copyPhysicalDisk(
                Mockito.eq(sourceDisk), Mockito.eq("destination-path"),
                Mockito.eq(destinationPool), Mockito.eq(60))).thenReturn(copiedDisk);
        Mockito.when(copiedDisk.getFormat()).thenReturn(QemuImg.PhysicalDiskFormat.QCOW2);

        CopyCmdAnswer answer = (CopyCmdAnswer)storageProcessor.copyVolumeFromPrimaryToPrimary(command);

        InOrder destinationPoolSetup = Mockito.inOrder(storagePoolManager);
        destinationPoolSetup.verify(storagePoolManager).getStoragePool(
                Storage.StoragePoolType.NetworkFilesystem, "destination-pool");
        destinationPoolSetup.verify(storagePoolManager).createStoragePool(
                "destination-pool", "destination-host", 2049, "/destination-export", null,
                Storage.StoragePoolType.NetworkFilesystem, destinationDetails);
        destinationPoolSetup.verify(storagePoolManager).connectPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool", "destination-path", destinationStore.getDetails());
        Assert.assertTrue(answer.getResult());
        Assert.assertEquals("destination-path", answer.getNewData().getPath());
    }

    @Test
    public void copyVolumeFromPrimaryToPrimaryUsesCommandOptionsWhenStoreDetailsAreNull() {
        CopyCommand command = Mockito.mock(CopyCommand.class);
        VolumeObjectTO sourceVolume = Mockito.mock(VolumeObjectTO.class);
        VolumeObjectTO destinationVolume = Mockito.mock(VolumeObjectTO.class);
        PrimaryDataStoreTO sourceStore = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO destinationStore = Mockito.mock(PrimaryDataStoreTO.class);
        KVMStoragePool destinationPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk sourceDisk = Mockito.mock(KVMPhysicalDisk.class);
        KVMPhysicalDisk copiedDisk = Mockito.mock(KVMPhysicalDisk.class);
        Map<String, String> sourceDetails = Map.of("iqn", "/iqn.source/7");
        Map<String, String> destinationDetails = Map.of();

        Mockito.when(command.getSrcTO()).thenReturn(sourceVolume);
        Mockito.when(command.getDestTO()).thenReturn(destinationVolume);
        Mockito.when(command.getWaitInMillSeconds()).thenReturn(60);
        Mockito.when(command.getOptions()).thenReturn(sourceDetails);
        Mockito.when(sourceVolume.getDataStore()).thenReturn(sourceStore);
        Mockito.when(destinationVolume.getDataStore()).thenReturn(destinationStore);
        Mockito.when(sourceVolume.getPath()).thenReturn("source-path");
        Mockito.when(destinationVolume.getPath()).thenReturn("destination-path");
        Mockito.when(sourceVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(destinationVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(sourceVolume.getVolumeType()).thenReturn(Volume.Type.DATADISK);
        Mockito.when(sourceStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(destinationStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(sourceStore.getUuid()).thenReturn("source-pool");
        Mockito.when(destinationStore.getUuid()).thenReturn("destination-pool");
        Mockito.when(sourceStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.isManaged()).thenReturn(true);
        Mockito.when(sourceStore.getDetails()).thenReturn(null);
        Mockito.when(destinationStore.getDetails()).thenReturn(destinationDetails);
        Mockito.when(storagePoolManager.getStoragePool(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool")).thenReturn(destinationPool);
        Mockito.when(storagePoolManager.getPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path")).thenReturn(sourceDisk);
        Mockito.when(storagePoolManager.copyPhysicalDisk(
                Mockito.eq(sourceDisk), Mockito.eq("destination-path"),
                Mockito.eq(destinationPool), Mockito.eq(60))).thenReturn(copiedDisk);
        Mockito.when(copiedDisk.getFormat()).thenReturn(QemuImg.PhysicalDiskFormat.QCOW2);

        CopyCmdAnswer answer = (CopyCmdAnswer)storageProcessor.copyVolumeFromPrimaryToPrimary(command);

        Mockito.verify(storagePoolManager).connectPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path", sourceDetails);
        Assert.assertTrue(answer.getResult());
        Assert.assertEquals("destination-path", answer.getNewData().getPath());
    }

    @Test
    public void copyVolumeFromPrimaryToPrimaryUsesCommandOptions2WhenStoreDetailsAreNull() {
        CopyCommand command = Mockito.mock(CopyCommand.class);
        VolumeObjectTO sourceVolume = Mockito.mock(VolumeObjectTO.class);
        VolumeObjectTO destinationVolume = Mockito.mock(VolumeObjectTO.class);
        PrimaryDataStoreTO sourceStore = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO destinationStore = Mockito.mock(PrimaryDataStoreTO.class);
        KVMStoragePool destinationPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk sourceDisk = Mockito.mock(KVMPhysicalDisk.class);
        KVMPhysicalDisk copiedDisk = Mockito.mock(KVMPhysicalDisk.class);
        Map<String, String> destinationDetails = Map.of("managedStoreTarget", "destination-iqn-path");

        Mockito.when(command.getSrcTO()).thenReturn(sourceVolume);
        Mockito.when(command.getDestTO()).thenReturn(destinationVolume);
        Mockito.when(command.getWaitInMillSeconds()).thenReturn(60);
        Mockito.when(command.getOptions2()).thenReturn(destinationDetails);
        Mockito.when(sourceVolume.getDataStore()).thenReturn(sourceStore);
        Mockito.when(destinationVolume.getDataStore()).thenReturn(destinationStore);
        Mockito.when(sourceVolume.getPath()).thenReturn("source-path");
        Mockito.when(destinationVolume.getPath()).thenReturn("destination-path");
        Mockito.when(sourceVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(destinationVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(sourceVolume.getVolumeType()).thenReturn(Volume.Type.DATADISK);
        Mockito.when(sourceStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(destinationStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(sourceStore.getUuid()).thenReturn("source-pool");
        Mockito.when(destinationStore.getUuid()).thenReturn("destination-pool");
        Mockito.when(destinationStore.getHost()).thenReturn("destination-host");
        Mockito.when(destinationStore.getPort()).thenReturn(2049);
        Mockito.when(destinationStore.getPath()).thenReturn("/destination-export");
        Mockito.when(sourceStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.getDetails()).thenReturn(null);
        Mockito.when(storagePoolManager.getStoragePool(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool")).thenThrow(new CloudRuntimeException("not found"));
        Mockito.when(storagePoolManager.createStoragePool(
                "destination-pool", "destination-host", 2049, "/destination-export", null,
                Storage.StoragePoolType.NetworkFilesystem, destinationDetails)).thenReturn(destinationPool);
        Mockito.when(storagePoolManager.getPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path")).thenReturn(sourceDisk);
        Mockito.when(storagePoolManager.copyPhysicalDisk(
                Mockito.eq(sourceDisk), Mockito.eq("destination-iqn-path"),
                Mockito.eq(destinationPool), Mockito.eq(60))).thenReturn(copiedDisk);
        Mockito.when(copiedDisk.getFormat()).thenReturn(QemuImg.PhysicalDiskFormat.QCOW2);

        CopyCmdAnswer answer = (CopyCmdAnswer)storageProcessor.copyVolumeFromPrimaryToPrimary(command);

        Mockito.verify(storagePoolManager).createStoragePool(
                "destination-pool", "destination-host", 2049, "/destination-export", null,
                Storage.StoragePoolType.NetworkFilesystem, destinationDetails);
        Mockito.verify(storagePoolManager).connectPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool", "destination-path", destinationDetails);
        Assert.assertTrue(answer.getResult());
        Assert.assertEquals("destination-iqn-path", answer.getNewData().getPath());
    }

    @Test
    public void copyVolumeFromPrimaryToPrimaryPrefersStoreDetailsOverCommandOptions() {
        CopyCommand command = Mockito.mock(CopyCommand.class);
        VolumeObjectTO sourceVolume = Mockito.mock(VolumeObjectTO.class);
        VolumeObjectTO destinationVolume = Mockito.mock(VolumeObjectTO.class);
        PrimaryDataStoreTO sourceStore = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO destinationStore = Mockito.mock(PrimaryDataStoreTO.class);
        KVMStoragePool destinationPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk sourceDisk = Mockito.mock(KVMPhysicalDisk.class);
        KVMPhysicalDisk copiedDisk = Mockito.mock(KVMPhysicalDisk.class);
        Map<String, String> sourceStoreDetails = Map.of("iqn", "/iqn.store/1");
        Map<String, String> destinationStoreDetails = Map.of("nfsMountOpts", "vers=3");

        Mockito.when(command.getSrcTO()).thenReturn(sourceVolume);
        Mockito.when(command.getDestTO()).thenReturn(destinationVolume);
        Mockito.when(command.getWaitInMillSeconds()).thenReturn(60);
        Mockito.when(command.getOptions()).thenReturn(Map.of("iqn", "/iqn.command/9"));
        Mockito.when(command.getOptions2()).thenReturn(Map.of("managedStoreTarget", "command-target"));
        Mockito.when(sourceVolume.getDataStore()).thenReturn(sourceStore);
        Mockito.when(destinationVolume.getDataStore()).thenReturn(destinationStore);
        Mockito.when(sourceVolume.getPath()).thenReturn("source-path");
        Mockito.when(destinationVolume.getPath()).thenReturn("destination-path");
        Mockito.when(sourceVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(destinationVolume.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(sourceVolume.getVolumeType()).thenReturn(Volume.Type.DATADISK);
        Mockito.when(sourceStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(destinationStore.getPoolType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        Mockito.when(sourceStore.getUuid()).thenReturn("source-pool");
        Mockito.when(destinationStore.getUuid()).thenReturn("destination-pool");
        Mockito.when(sourceStore.isManaged()).thenReturn(true);
        Mockito.when(destinationStore.isManaged()).thenReturn(true);
        Mockito.when(sourceStore.getDetails()).thenReturn(sourceStoreDetails);
        Mockito.when(destinationStore.getDetails()).thenReturn(destinationStoreDetails);
        Mockito.when(storagePoolManager.getStoragePool(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool")).thenReturn(destinationPool);
        Mockito.when(storagePoolManager.getPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path")).thenReturn(sourceDisk);
        Mockito.when(storagePoolManager.copyPhysicalDisk(
                Mockito.eq(sourceDisk), Mockito.eq("destination-path"),
                Mockito.eq(destinationPool), Mockito.eq(60))).thenReturn(copiedDisk);
        Mockito.when(copiedDisk.getFormat()).thenReturn(QemuImg.PhysicalDiskFormat.QCOW2);

        CopyCmdAnswer answer = (CopyCmdAnswer)storageProcessor.copyVolumeFromPrimaryToPrimary(command);

        Mockito.verify(storagePoolManager).connectPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "source-pool", "source-path", sourceStoreDetails);
        Mockito.verify(storagePoolManager).connectPhysicalDisk(
                Storage.StoragePoolType.NetworkFilesystem,
                "destination-pool", "destination-path", destinationStoreDetails);
        Mockito.verify(storagePoolManager, Mockito.never()).createStoragePool(
                Mockito.anyString(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(),
                Mockito.nullable(String.class), Mockito.any(Storage.StoragePoolType.class), Mockito.any());
        Assert.assertTrue(answer.getResult());
        Assert.assertEquals("destination-path", answer.getNewData().getPath());
    }

    @Test
    public void testIsEnoughSpaceForDownloadTemplateOnTemporaryLocationNotExistingLocation() {
        try (MockedStatic<Script> ignored = Mockito.mockStatic(Script.class)) {
            Mockito.when(resource.getDirectDownloadTemporaryDownloadPath()).thenReturn(directDownloadTemporaryPath);
            String output = String.format("df: ‘%s’: No such file or directory", directDownloadTemporaryPath);
            Mockito.when(Script.runSimpleBashScript(Mockito.anyString())).thenReturn(output);
            boolean result = storageProcessor.isEnoughSpaceForDownloadTemplateOnTemporaryLocation(templateSize);
            Assert.assertFalse(result);
        }
    }

    @Test
    public void validateGetSnapshotPathInPrimaryStorage(){
        String path = "/path/to/disk";
        String snapshotName = "snapshot";
        String expectedResult = String.format("%s%s%s%s%s", path, File.separator, TemplateConstants.DEFAULT_SNAPSHOT_ROOT_DIR, File.separator, snapshotName);

        String result = storageProcessor.getSnapshotOrCheckpointPathInPrimaryStorage(path, snapshotName, false);
        Assert.assertEquals(expectedResult, result);
    }

    @Test (expected = CloudRuntimeException.class)
    public void validateValidateAvailableSizeOnPoolToTakeVolumeSnapshotAvailabeSizeLessThanMinRateThrowCloudRuntimeException(){
        KVMPhysicalDisk kvmPhysicalDiskMock = Mockito.mock(KVMPhysicalDisk.class);

        Mockito.doReturn(104l).when(kvmStoragePoolMock).getAvailable();
        Mockito.doReturn(100l).when(kvmPhysicalDiskMock).getSize();

        storageProcessor.validateAvailableSizeOnPoolToTakeVolumeSnapshot(kvmStoragePoolMock, kvmPhysicalDiskMock);
    }

    @Test
    public void validateValidateAvailableSizeOnPoolToTakeVolumeSnapshotAvailabeSizeEqualOrHigherThanMinRateDoNothing(){
        KVMPhysicalDisk kvmPhysicalDiskMock = Mockito.mock(KVMPhysicalDisk.class);

        Mockito.doReturn(105l, 106l).when(kvmStoragePoolMock).getAvailable();
        Mockito.doReturn(100l).when(kvmPhysicalDiskMock).getSize();

        storageProcessor.validateAvailableSizeOnPoolToTakeVolumeSnapshot(kvmStoragePoolMock, kvmPhysicalDiskMock);
        storageProcessor.validateAvailableSizeOnPoolToTakeVolumeSnapshot(kvmStoragePoolMock, kvmPhysicalDiskMock);
    }

    /**
     * The destination of a full clone migration gets the declared size of the volume, whatever the pools are: the
     * storage adaptor makes the room the encryption header of an encrypted volume needs, on RBD as on a file based
     * pool. The source pool is not looked up, as the host creating the destination may not reach it.
     */
    private void verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType srcPoolType, ScopeType srcPoolScope, PhysicalDiskFormat format, byte[] passphrase) {
        long declaredSize = 1073741824L;
        Mockito.doReturn(declaredSize).when(volumeObjectToMock).getSize();
        Mockito.doReturn("volumeUuid").when(volumeObjectToMock).getUuid();
        Mockito.doReturn(Storage.ProvisioningType.THIN).when(volumeObjectToMock).getProvisioningType();
        Mockito.doReturn(passphrase).when(volumeObjectToMock).getPassphrase();
        MigrationOptions migrationOptions = new MigrationOptions("srcPoolUuid", srcPoolType, "srcVolumeUuid", srcPoolScope, 1L);

        storageProcessor.createFullCloneVolume(migrationOptions, volumeObjectToMock, kvmStoragePoolMock, format);

        Mockito.verify(kvmStoragePoolMock).createPhysicalDisk("volumeUuid", format, Storage.ProvisioningType.THIN, declaredSize, passphrase);
        Mockito.verify(storagePoolManager, Mockito.never()).getStoragePool(Mockito.any(), Mockito.any());
    }

    @Test
    public void createFullCloneVolumeNotEncryptedUsesTheDeclaredSize() {
        verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType.NetworkFilesystem, ScopeType.CLUSTER, PhysicalDiskFormat.RAW, null);
    }

    @Test
    public void createFullCloneVolumeEncryptedRbdToFileBasedPoolUsesTheDeclaredSize() {
        verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType.RBD, ScopeType.CLUSTER, PhysicalDiskFormat.QCOW2, new byte[] {1, 2, 3});
    }

    @Test
    public void createFullCloneVolumeEncryptedNfsToRbdUsesTheDeclaredSize() {
        verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType.NetworkFilesystem, ScopeType.ZONE, PhysicalDiskFormat.RAW, new byte[] {1, 2, 3});
    }

    @Test
    public void createFullCloneVolumeEncryptedLocalToRbdUsesTheDeclaredSize() {
        verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType.Filesystem, ScopeType.HOST, PhysicalDiskFormat.RAW, new byte[] {1, 2, 3});
    }

    @Test
    public void createFullCloneVolumeEncryptedSharedMountPointToRbdUsesTheDeclaredSize() {
        verifyCreateFullCloneVolumeUsesTheDeclaredSize(StoragePoolType.SharedMountPoint, ScopeType.CLUSTER, PhysicalDiskFormat.RAW, new byte[] {1, 2, 3});
    }

    private List<LibvirtVMDef.DiskDef> createDiskDefs(int iterations, boolean duplicatePath) {
        List<LibvirtVMDef.DiskDef> disks = new ArrayList<>();

        for (int i = 1; i <= iterations; i++) {
            LibvirtVMDef.DiskDef disk = new LibvirtVMDef.DiskDef();
            disk.defFileBasedDisk(String.format("path%s", duplicatePath ? "" : i), String.format("label%s", i), LibvirtVMDef.DiskDef.DiskBus.USB, LibvirtVMDef.DiskDef.DiskFmtType.RAW);
            disks.add(disk);
        }

        return disks;
    }

    @Test (expected = CloudRuntimeException.class)
    public void validateGetDiskToSnapshotAndDisksToAvoidDuplicatePathThrowsCloudRuntimeException() throws LibvirtException{
        List<LibvirtVMDef.DiskDef> disks = createDiskDefs(2, true);

        storageProcessor.getDiskToSnapshotAndDisksToAvoid(disks, "path", domainMock);
    }

    @Test (expected = CloudRuntimeException.class)
    public void validateGetDiskToSnapshotAndDisksToAvoidPathNotFoundThrowsCloudRuntimeException() throws LibvirtException{
        List<LibvirtVMDef.DiskDef> disks = createDiskDefs(5, false);

        storageProcessor.getDiskToSnapshotAndDisksToAvoid(disks, "path6", domainMock);
    }

    @Test
    public void validateGetDiskToSnapshotAndDisksToAvoidPathFoundReturnLabels() throws LibvirtException{
        List<LibvirtVMDef.DiskDef> disks = createDiskDefs(5, false);

        String expectedLabelResult = "label2";
        long expectedDisksSizeResult = disks.size() - 1;

        Pair<String, Set<String>> result = storageProcessor.getDiskToSnapshotAndDisksToAvoid(disks, "path2", domainMock);

        Assert.assertEquals(expectedLabelResult, result.first());
        Assert.assertEquals(expectedDisksSizeResult, result.second().size());
    }

    @Test (expected = LibvirtException.class)
    public void validateTakeVolumeSnapshotFailToCreateSnapshotThrowLibvirtException() throws LibvirtException{
        Mockito.doReturn(diskToSnapshotAndDisksToAvoidMock).when(storageProcessorSpy).getDiskToSnapshotAndDisksToAvoid(Mockito.any(), Mockito.anyString(), Mockito.any());
        Mockito.doReturn(new HashSet<>()).when(diskToSnapshotAndDisksToAvoidMock).second();
        Mockito.doReturn("").when(resource).getSnapshotTemporaryPath(Mockito.anyString(), Mockito.anyString());
        Mockito.doThrow(LibvirtException.class).when(domainMock).snapshotCreateXML(Mockito.anyString(), Mockito.anyInt());

        storageProcessorSpy.takeVolumeSnapshot(new ArrayList<>(), "", "", domainMock);
    }

    @Test
    public void validateTakeVolumeSnapshotSuccessReturnDiskLabel() throws LibvirtException{
        String expectedResult = "label";

        Mockito.doReturn(diskToSnapshotAndDisksToAvoidMock).when(storageProcessorSpy).getDiskToSnapshotAndDisksToAvoid(Mockito.any(), Mockito.anyString(), Mockito.any());
        Mockito.doReturn(expectedResult).when(diskToSnapshotAndDisksToAvoidMock).first();
        Mockito.doReturn(new HashSet<>()).when(diskToSnapshotAndDisksToAvoidMock).second();
        Mockito.doReturn("").when(resource).getSnapshotTemporaryPath(Mockito.anyString(), Mockito.anyString());
        Mockito.doReturn(null).when(domainMock).snapshotCreateXML(Mockito.anyString(), Mockito.anyInt());

        String result = storageProcessorSpy.takeVolumeSnapshot(new ArrayList<>(), "", "", domainMock);

        Assert.assertEquals(expectedResult, result);
    }

    @Test
    public void convertBaseFileToSnapshotFileInPrimaryStorageDirTestFailToConvertWithQemuImgExceptionReturnErrorMessage() {
        String errorMessage = "error";
        KVMStoragePool primaryPoolMock = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk baseFileMock = Mockito.mock(KVMPhysicalDisk.class);
        VolumeObjectTO volumeMock = Mockito.mock(VolumeObjectTO.class);

        Mockito.when(baseFileMock.getPath()).thenReturn("/path/to/baseFile");
        Mockito.when(primaryPoolMock.createFolder(Mockito.anyString())).thenReturn(true);
        try (MockedConstruction<Script> scr = Mockito.mockConstruction(Script.class, ((mock, context) -> {
            Mockito.doReturn("").when(mock).execute();
        }));
             MockedConstruction<QemuImg> qemu = Mockito.mockConstruction(QemuImg.class, ((mock, context) -> {
                     Mockito.lenient().doThrow(new QemuImgException(errorMessage)).when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class), Mockito.any(Map.class),
                             Mockito.any(List.class), Mockito.any(QemuImageOptions.class),Mockito.nullable(String.class), Mockito.any(Boolean.class));
             }))) {
            String test = storageProcessor.convertBaseFileToSnapshotFileInStorageDir(primaryPoolMock, baseFileMock, "/path/to/snapshot", TemplateConstants.DEFAULT_SNAPSHOT_ROOT_DIR, volumeMock, 0);
            Assert.assertNotNull(test);
        }
    }

    @Test
    public void convertBaseFileToSnapshotFileInPrimaryStorageDirTestFailToConvertWithLibvirtExceptionReturnErrorMessage() {
        KVMPhysicalDisk baseFile = Mockito.mock(KVMPhysicalDisk.class);
        String snapshotPath = "snapshotPath";

        Mockito.doReturn(true).when(kvmStoragePoolMock).createFolder(Mockito.anyString());
        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstructionWithAnswer(QemuImg.class, invocation -> {
            throw Mockito.mock(LibvirtException.class);
        })) {
            String result = storageProcessorSpy.convertBaseFileToSnapshotFileInStorageDir(kvmStoragePoolMock, baseFile, snapshotPath, TemplateConstants.DEFAULT_SNAPSHOT_ROOT_DIR, volumeObjectToMock, 1);
            Assert.assertNotNull(result);
        }
    }

    @Test
    public void convertBaseFileToSnapshotFileInPrimaryStorageDirTestConvertSuccessReturnNull() throws Exception {
        KVMPhysicalDisk baseFile = Mockito.mock(KVMPhysicalDisk.class);
        String snapshotPath = "snapshotPath";

        Mockito.doReturn(true).when(kvmStoragePoolMock).createFolder(Mockito.anyString());
        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstruction(QemuImg.class, (mock, context) -> {
            Mockito.doNothing().when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class));
        })) {
            String result = storageProcessorSpy.convertBaseFileToSnapshotFileInStorageDir(kvmStoragePoolMock, baseFile, snapshotPath, TemplateConstants.DEFAULT_SNAPSHOT_ROOT_DIR, volumeObjectToMock, 1);
            Assert.assertNull(result);
        }
    }

    @Test
    public void validateIsAvailablePoolSizeDividedByDiskSizeLesserThanMinRate(){
        Assert.assertTrue(storageProcessorSpy.isAvailablePoolSizeDividedByDiskSizeLesserThanMinRate(10499l, 10000l));
        Assert.assertFalse(storageProcessorSpy.isAvailablePoolSizeDividedByDiskSizeLesserThanMinRate(10500l, 10000l));
        Assert.assertFalse(storageProcessorSpy.isAvailablePoolSizeDividedByDiskSizeLesserThanMinRate(10501l, 10000l));
    }

    @Test
    public void validateValidateCopyResultResultIsNullReturn() throws CloudRuntimeException, IOException{
        storageProcessorSpy.validateConvertResult(null, "");
    }

    @Test (expected = IOException.class)
    public void validateValidateCopyResultFailToDeleteThrowIOException() throws CloudRuntimeException, IOException{
        try (MockedStatic<Files> ignored = Mockito.mockStatic(Files.class)) {
            Mockito.when(Files.deleteIfExists(Mockito.any())).thenThrow(new IOException(""));
            storageProcessorSpy.validateConvertResult("", "");
        }
    }

    @Test (expected = CloudRuntimeException.class)
    public void validateValidateCopyResulResultNotNullThrowCloudRuntimeException() throws CloudRuntimeException, IOException{
        try (MockedStatic<Files> ignored = Mockito.mockStatic(Files.class)) {
            Mockito.when(Files.deleteIfExists(Mockito.any())).thenReturn(true);
            storageProcessorSpy.validateConvertResult("", "");
        }
    }

    @Test (expected = CloudRuntimeException.class)
    public void validateDeleteSnapshotFileErrorOnDeleteThrowsCloudRuntimeException() throws Exception {
        Mockito.doReturn("").when(snapshotObjectToMock).getPath();
        try (MockedStatic<Files> ignored = Mockito.mockStatic(Files.class)) {
            Mockito.when(Files.deleteIfExists(Mockito.any(Path.class))).thenThrow(IOException.class);

            storageProcessorSpy.deleteSnapshotFile(snapshotObjectToMock);
        }
    }

    @Test
    public void validateDeleteSnapshotFileSuccess () throws IOException {
        Mockito.doReturn("").when(snapshotObjectToMock).getPath();
        try (MockedStatic<Files> filesMockedStatic = Mockito.mockStatic(Files.class)) {
            Mockito.when(Files.deleteIfExists(Mockito.any(Path.class))).thenReturn(true);

            storageProcessorSpy.deleteSnapshotFile(snapshotObjectToMock);

            filesMockedStatic.verify(() -> Files.deleteIfExists(Mockito.any(Path.class)), Mockito.times(1));
        }
    }

    @Test
    public void checkDetachSucessTestDetachReturnTrue() throws Exception {

        List<LibvirtVMDef.DiskDef> disks = createDiskDefs(2, false);
        Mockito.when(domainMock.getXMLDesc(Mockito.anyInt())).thenReturn("test");
        try (MockedConstruction<LibvirtDomainXMLParser> ignored = Mockito.mockConstruction(
                LibvirtDomainXMLParser.class, (mock, context) -> {
                    Mockito.when(mock.parseDomainXML(Mockito.anyString())).thenReturn(true);
                    Mockito.when(mock.getDisks()).thenReturn(disks);
                })) {
            Assert.assertTrue(storageProcessorSpy.checkDetachSuccess("path", domainMock));
        }
    }

    @Test
    public void checkDetachSucessTestDetachReturnFalse() throws Exception {
        List<LibvirtVMDef.DiskDef> disks = createDiskDefs(2, true);
        Mockito.when(domainMock.getXMLDesc(Mockito.anyInt())).thenReturn("test");
        try (MockedConstruction<LibvirtDomainXMLParser> ignored = Mockito.mockConstruction(
                LibvirtDomainXMLParser.class, (mock, context) -> {
                    Mockito.when(mock.parseDomainXML(Mockito.anyString())).thenReturn(true);
                    Mockito.when(mock.getDisks()).thenReturn(disks);
                })) {

            Assert.assertFalse(storageProcessorSpy.checkDetachSuccess("path", domainMock));
        }
    }

    private void attachOrDetachDeviceTest (boolean attach, String vmName, LibvirtVMDef.DiskDef xml) throws LibvirtException, InternalErrorException {
        storageProcessorSpy.attachOrDetachDevice(connectMock, attach, vmName, xml);
    }
    private void attachOrDetachDeviceTest (boolean attach, String vmName, LibvirtVMDef.DiskDef xml, long waitDetachDevice) throws LibvirtException, InternalErrorException {
        storageProcessorSpy.attachOrDetachDevice(connectMock, attach, vmName, xml, waitDetachDevice);
    }

    @Test (expected = LibvirtException.class)
    public void attachOrDetachDeviceTestThrowLibvirtException() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName(Mockito.anyString())).thenThrow(LibvirtException.class);
        attachOrDetachDeviceTest(true, "vmName", diskDefMock);
    }

    @Test
    public void attachOrDetachDeviceTestAttachSuccess() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName("vmName")).thenReturn(domainMock);
        attachOrDetachDeviceTest(true, "vmName", diskDefMock);
        Mockito.verify(domainMock, Mockito.times(1)).attachDevice(Mockito.anyString());
    }

    @Test (expected = LibvirtException.class)
    public void attachOrDetachDeviceTestAttachThrowLibvirtException() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName("vmName")).thenReturn(domainMock);
        Mockito.when(diskDefMock.toString()).thenReturn("diskDef");
        Mockito.when(diskDefMock.getDiskPath()).thenReturn("diskDef");
        Mockito.doThrow(LibvirtException.class).when(domainMock).attachDevice(Mockito.anyString());
        attachOrDetachDeviceTest(true, "vmName", diskDefMock);
    }

    @Test (expected = LibvirtException.class)
    public void attachOrDetachDeviceTestDetachThrowLibvirtException() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName("vmName")).thenReturn(domainMock);
        Mockito.doThrow(LibvirtException.class).when(domainMock).detachDevice(Mockito.anyString());
        attachOrDetachDeviceTest(false, "vmName", diskDefMock);
    }

    @Test
    public void attachOrDetachDeviceTestDetachSuccess() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName("vmName")).thenReturn(domainMock);
        Mockito.doReturn(true).when(storageProcessorSpy).checkDetachSuccess(Mockito.anyString(), Mockito.any(Domain.class));
        Mockito.when(diskDefMock.toString()).thenReturn("diskDef");
        Mockito.when(diskDefMock.getDiskPath()).thenReturn("diskDef");
        attachOrDetachDeviceTest( false, "vmName", diskDefMock, 10000);
        Mockito.verify(domainMock, Mockito.times(1)).detachDevice(Mockito.anyString());
    }

    @Test (expected = InternalErrorException.class)
    public void attachOrDetachDeviceTestDetachThrowInternalErrorException() throws LibvirtException, InternalErrorException {
        Mockito.when(connectMock.domainLookupByName("vmName")).thenReturn(domainMock);
        Mockito.doReturn(false).when(storageProcessorSpy).checkDetachSuccess(Mockito.anyString(), Mockito.any(Domain.class));
        Mockito.when(diskDefMock.toString()).thenReturn("diskDef");
        Mockito.when(diskDefMock.getDiskPath()).thenReturn("diskDef");
        attachOrDetachDeviceTest( false, "vmName", diskDefMock);
        Mockito.verify(domainMock, Mockito.times(1)).detachDevice(Mockito.anyString());
    }

    @Test
    public void generateBackupXmlTestNoParents() {
        String result = storageProcessorSpy.generateBackupXml(null, null, "vda", "path");

        Assert.assertFalse(result.contains("<incremental>"));
    }

    @Test
    public void generateBackupXmlTestWithParents() {
        String result = storageProcessorSpy.generateBackupXml(null, new String[]{"checkpointname"}, "vda", "path");

        Assert.assertTrue(result.contains("<incremental>checkpointname</incremental>"));
    }

    @Test
    public void createFolderOnCorrectStorageTestSecondaryIsNull() {
        storageProcessorSpy.createFolderOnCorrectStorage(kvmStoragePoolMock, null, new Pair<>("t", "u"));

        Mockito.verify(kvmStoragePoolMock).createFolder("u");
    }

    @Test
    public void createFolderOnCorrectStorageTestSecondaryIsNotNull() {
        KVMStoragePool secondaryStoragePoolMock = Mockito.mock(KVMStoragePool.class);

        storageProcessorSpy.createFolderOnCorrectStorage(kvmStoragePoolMock, secondaryStoragePoolMock, new Pair<>("t", "u"));

        Mockito.verify(secondaryStoragePoolMock).createFolder("u");
    }

    @Test (expected = CloudRuntimeException.class)
    public void getDiskLabelToSnapshotTestNoDisks() throws LibvirtException {
        storageProcessorSpy.getDiskLabelToSnapshot(new ArrayList<>(), null, Mockito.mock(Domain.class));
    }

    @Test (expected = CloudRuntimeException.class)
    public void getDiskLabelToSnapshotTestDiskHasNoPath() throws LibvirtException {
        LibvirtVMDef.DiskDef diskDefMock1 = Mockito.mock(LibvirtVMDef.DiskDef.class);
        Mockito.doReturn(null).when(diskDefMock1).getDiskPath();

        storageProcessorSpy.getDiskLabelToSnapshot(List.of(diskDefMock1), "Path", Mockito.mock(Domain.class));
    }

    @Test (expected = CloudRuntimeException.class)
    public void getDiskLabelToSnapshotTestDiskPathDoesNotMatch() throws LibvirtException {
        LibvirtVMDef.DiskDef diskDefMock1 = Mockito.mock(LibvirtVMDef.DiskDef.class);
        Mockito.doReturn("test").when(diskDefMock1).getDiskPath();

        storageProcessorSpy.getDiskLabelToSnapshot(List.of(diskDefMock1), "Path", Mockito.mock(Domain.class));
    }

    @Test
    public void getDiskLabelToSnapshotTestDiskMatches() throws LibvirtException {
        LibvirtVMDef.DiskDef diskDefMock1 = Mockito.mock(LibvirtVMDef.DiskDef.class);
        Mockito.doReturn("Path").when(diskDefMock1).getDiskPath();
        Mockito.doReturn("vda").when(diskDefMock1).getDiskLabel();

        String result = storageProcessorSpy.getDiskLabelToSnapshot(List.of(diskDefMock1), "Path", Mockito.mock(Domain.class));

        Assert.assertEquals("vda", result);
    }

    @Test
    public void isRbdImageGoneTestImageExists() {
        Mockito.doReturn(Mockito.mock(KVMPhysicalDisk.class)).when(kvmStoragePoolMock).getPhysicalDisk(RBD_IMAGE_NAME);

        Assert.assertFalse(storageProcessorSpy.isRbdImageGone(kvmStoragePoolMock, RBD_IMAGE_NAME));
    }

    @Test
    public void isRbdImageGoneTestImageNotFound() {
        Mockito.doThrow(new CloudRuntimeException("not found", new RbdException("Failed to open image", -2)))
                .when(kvmStoragePoolMock).getPhysicalDisk(RBD_IMAGE_NAME);

        Assert.assertTrue(storageProcessorSpy.isRbdImageGone(kvmStoragePoolMock, RBD_IMAGE_NAME));
    }

    @Test
    public void isRbdImageGoneTestOtherRbdError() {
        Mockito.doThrow(new CloudRuntimeException("denied", new RbdException("Failed to open image", -13)))
                .when(kvmStoragePoolMock).getPhysicalDisk(RBD_IMAGE_NAME);

        Assert.assertFalse(storageProcessorSpy.isRbdImageGone(kvmStoragePoolMock, RBD_IMAGE_NAME));
    }

    /**
     * librados reports a missing pool as -ENOENT too. That says nothing about the image, so it must not be read as
     * the snapshot being gone.
     */
    @Test
    public void isRbdImageGoneTestPoolNotFound() {
        Mockito.doThrow(new CloudRuntimeException("no pool", new RadosException("Failed to create the IoCTX", -2)))
                .when(kvmStoragePoolMock).getPhysicalDisk(RBD_IMAGE_NAME);

        Assert.assertFalse(storageProcessorSpy.isRbdImageGone(kvmStoragePoolMock, RBD_IMAGE_NAME));
    }

    /**
     * Deleting a volume removes its RBD snapshots with the image. Deleting one of those snapshots afterwards must
     * succeed at once, not wait for the image to appear and then fail.
     */
    @Test
    public void deleteSnapshotTestRbdImageGoneSucceedsWithoutWaitingForTheImage() {
        KVMStorageProcessor processorSpy = prepareRbdSnapshotDelete(true);

        Answer answer = processorSpy.deleteSnapshot(new DeleteCommand(snapshotObjectToMock));

        Assert.assertTrue(answer.getResult());
        Mockito.verify(storagePoolManager, Mockito.never()).getPhysicalDisk(Mockito.any(), Mockito.anyString(), Mockito.anyString());
    }

    @Test
    public void deleteSnapshotTestRbdImagePresentTakesTheNormalPath() {
        KVMStorageProcessor processorSpy = prepareRbdSnapshotDelete(false);
        Mockito.doThrow(new CloudRuntimeException("lookup failed")).when(storagePoolManager)
                .getPhysicalDisk(StoragePoolType.RBD, "pool-uuid", "volume-current-image");

        Answer answer = processorSpy.deleteSnapshot(new DeleteCommand(snapshotObjectToMock));

        Assert.assertFalse(answer.getResult());
        Mockito.verify(storagePoolManager).getPhysicalDisk(StoragePoolType.RBD, "pool-uuid", "volume-current-image");
    }

    /**
     * The volume's current image differs from the one the snapshot was taken of: the check looks at the snapshot's
     * own image, and the removal path that follows keeps looking the image up by the volume's path as before.
     */
    private KVMStorageProcessor prepareRbdSnapshotDelete(boolean imageGone) {
        KVMStorageProcessor processorSpy = Mockito.spy(new KVMStorageProcessor(storagePoolManager, resource));
        PrimaryDataStoreTO primaryStoreMock = Mockito.mock(PrimaryDataStoreTO.class);
        Mockito.doReturn(StoragePoolType.RBD).when(primaryStoreMock).getPoolType();
        Mockito.doReturn("pool-uuid").when(primaryStoreMock).getUuid();
        Mockito.doReturn(primaryStoreMock).when(snapshotObjectToMock).getDataStore();
        Mockito.doReturn(RBD_POOL_NAME + "/" + RBD_IMAGE_NAME + "/" + SNAPSHOT_NAME).when(snapshotObjectToMock).getPath();
        Mockito.doReturn(volumeObjectToMock).when(snapshotObjectToMock).getVolume();
        Mockito.lenient().doReturn("volume-current-image").when(volumeObjectToMock).getPath();
        Mockito.doReturn(kvmStoragePoolMock).when(storagePoolManager).getStoragePool(StoragePoolType.RBD, "pool-uuid");
        Mockito.doReturn(StoragePoolType.RBD).when(kvmStoragePoolMock).getType();
        Mockito.doReturn(imageGone).when(processorSpy).isRbdImageGone(kvmStoragePoolMock, RBD_POOL_NAME + "/" + RBD_IMAGE_NAME);
        return processorSpy;
    }

    /**
     * Wires a mocked Ceph stack for {@link KVMStorageProcessor#takeRbdVolumeSnapshotOfStoppedVm} and returns the
     * mocked disk. The Rbd instance is created inside the method under test, so it is mocked by construction.
     */
    private KVMPhysicalDisk prepareRbdSnapshotMocks(Rados radosMock, IoCTX ioCtxMock) throws Exception {
        KVMPhysicalDisk diskMock = Mockito.mock(KVMPhysicalDisk.class);
        Mockito.lenient().doReturn(RBD_IMAGE_NAME).when(diskMock).getName();

        Mockito.lenient().doReturn(RBD_POOL_NAME).when(kvmStoragePoolMock).getSourceDir();
        Mockito.lenient().doReturn("10.0.0.1").when(kvmStoragePoolMock).getSourceHost();
        Mockito.lenient().doReturn("cloudstack").when(kvmStoragePoolMock).getAuthUserName();
        Mockito.lenient().doReturn("secret").when(kvmStoragePoolMock).getAuthSecret();

        Mockito.doReturn(ioCtxMock).when(radosMock).ioCtxCreate(RBD_POOL_NAME);
        Mockito.lenient().doReturn(SNAPSHOT_SIZE).when(storageProcessorSpy).getRbdSnapshotSize(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString());

        return diskMock;
    }

    /**
     * A duplicated snapCreate call used to throw "snapshot already exists" on every single RBD snapshot, which then
     * skipped the cleanup below and leaked the image's exclusive-lock.
     */
    @Test
    public void takeRbdVolumeSnapshotOfStoppedVmTestCreatesSnapshotExactlyOnce() throws Exception {
        Rados radosMock = Mockito.mock(Rados.class);
        IoCTX ioCtxMock = Mockito.mock(IoCTX.class);
        RbdImage rbdImageMock = Mockito.mock(RbdImage.class);
        KVMPhysicalDisk diskMock = prepareRbdSnapshotMocks(radosMock, ioCtxMock);

        try (MockedStatic<LibvirtStorageAdaptor> adaptor = Mockito.mockStatic(LibvirtStorageAdaptor.class);
                MockedConstruction<Rbd> rbd = Mockito.mockConstruction(Rbd.class, ((mock, context) ->
                Mockito.doReturn(rbdImageMock).when(mock).open(RBD_IMAGE_NAME)))) {
            adaptor.when(() -> LibvirtStorageAdaptor.connectToCeph(kvmStoragePoolMock)).thenReturn(radosMock);

            Long result = storageProcessorSpy.takeRbdVolumeSnapshotOfStoppedVm(kvmStoragePoolMock, diskMock, SNAPSHOT_NAME);

            Assert.assertEquals(Long.valueOf(SNAPSHOT_SIZE), result);
            Mockito.verify(rbdImageMock, Mockito.times(1)).snapCreate(SNAPSHOT_NAME);

            /*
             * Order matters: Rados.shutDown() releases the native cluster handle, so destroying the IO
             * context after it would be a use after free.
             */
            InOrder unwind = Mockito.inOrder(rbd.constructed().get(0), radosMock);
            unwind.verify(rbd.constructed().get(0)).close(rbdImageMock);
            unwind.verify(radosMock).ioCtxDestroy(ioCtxMock);
            unwind.verify(radosMock).shutDown();
        }
    }

    /**
     * While the image stays open this client holds the RBD exclusive-lock, and a later 'rbd snap rollback'
     * (revertSnapshot) from another host fails with EROFS. The handles must be released even when the snapshot fails.
     */
    @Test
    public void takeRbdVolumeSnapshotOfStoppedVmTestReleasesHandlesWhenSnapshotFails() throws Exception {
        Rados radosMock = Mockito.mock(Rados.class);
        IoCTX ioCtxMock = Mockito.mock(IoCTX.class);
        RbdImage rbdImageMock = Mockito.mock(RbdImage.class);
        KVMPhysicalDisk diskMock = prepareRbdSnapshotMocks(radosMock, ioCtxMock);
        Mockito.doThrow(new RbdException("Failed to create snapshot")).when(rbdImageMock).snapCreate(SNAPSHOT_NAME);

        try (MockedStatic<LibvirtStorageAdaptor> adaptor = Mockito.mockStatic(LibvirtStorageAdaptor.class);
                MockedConstruction<Rbd> rbd = Mockito.mockConstruction(Rbd.class, ((mock, context) ->
                Mockito.doReturn(rbdImageMock).when(mock).open(RBD_IMAGE_NAME)))) {
            adaptor.when(() -> LibvirtStorageAdaptor.connectToCeph(kvmStoragePoolMock)).thenReturn(radosMock);

            Long result = storageProcessorSpy.takeRbdVolumeSnapshotOfStoppedVm(kvmStoragePoolMock, diskMock, SNAPSHOT_NAME);

            Assert.assertNull(result);
            Mockito.verify(rbd.constructed().get(0)).close(rbdImageMock);
            Mockito.verify(radosMock).ioCtxDestroy(ioCtxMock);
            Mockito.verify(radosMock).shutDown();
        }
    }

    /**
     * The cluster handle is only released from Rados.finalize() otherwise, so a path that opens one and
     * fails has to shut it down itself rather than leave it for the garbage collector.
     */
    @Test
    public void takeRbdVolumeSnapshotOfStoppedVmTestReleasesClusterHandleWhenOpenFails() throws Exception {
        Rados radosMock = Mockito.mock(Rados.class);
        IoCTX ioCtxMock = Mockito.mock(IoCTX.class);
        KVMPhysicalDisk diskMock = prepareRbdSnapshotMocks(radosMock, ioCtxMock);
        Mockito.doReturn(radosMock).when(storageProcessorSpy).radosConnect(kvmStoragePoolMock);

        try (MockedConstruction<Rbd> rbd = Mockito.mockConstruction(Rbd.class, ((mock, context) ->
                Mockito.doThrow(new RbdException("Failed to open image")).when(mock).open(RBD_IMAGE_NAME)))) {

            Long result = storageProcessorSpy.takeRbdVolumeSnapshotOfStoppedVm(kvmStoragePoolMock, diskMock, SNAPSHOT_NAME);

            Assert.assertNull(result);
            Mockito.verify(radosMock).ioCtxDestroy(ioCtxMock);
            Mockito.verify(radosMock).shutDown();
        }
    }

    @Test
    public void createTemplateFromVolumeOnRbdMasksCephKeyInAnswer() throws Exception {
        String cephKey = "AQBfake+key/ForUnitTests0000000000000000==";
        CopyCommand cmd = Mockito.mock(CopyCommand.class);
        VolumeObjectTO volume = Mockito.mock(VolumeObjectTO.class);
        PrimaryDataStoreTO primaryStore = Mockito.mock(PrimaryDataStoreTO.class);
        TemplateObjectTO template = Mockito.mock(TemplateObjectTO.class);
        NfsTO nfsStore = Mockito.mock(NfsTO.class);
        KVMStoragePool secondaryPool = Mockito.mock(KVMStoragePool.class);
        KVMStoragePool rbdPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk disk = Mockito.mock(KVMPhysicalDisk.class);

        Mockito.when(cmd.getSrcTO()).thenReturn(volume);
        Mockito.when(cmd.getDestTO()).thenReturn(template);
        Mockito.when(template.getDataStore()).thenReturn(nfsStore);
        Mockito.when(template.getPath()).thenReturn("template/tmpl/2/201");
        Mockito.when(volume.getDataStore()).thenReturn(primaryStore);
        Mockito.when(volume.getPath()).thenReturn("vol-1");
        Mockito.when(primaryStore.getPoolType()).thenReturn(StoragePoolType.RBD);
        Mockito.when(primaryStore.getUuid()).thenReturn("pool-uuid");
        Mockito.when(nfsStore.getUrl()).thenReturn("nfs://secondary/export");
        Mockito.when(storagePoolManager.getStoragePoolByURI("nfs://secondary/export")).thenReturn(secondaryPool);
        Mockito.when(storagePoolManager.getStoragePool(StoragePoolType.RBD, "pool-uuid")).thenReturn(rbdPool);
        Mockito.when(storagePoolManager.getPhysicalDisk(StoragePoolType.RBD, "pool-uuid", "vol-1")).thenReturn(disk);
        Mockito.when(secondaryPool.getLocalPath()).thenReturn("/mnt/secondary");
        Mockito.when(disk.getPath()).thenReturn("cloudstack/vol-1");
        Mockito.when(rbdPool.getType()).thenReturn(StoragePoolType.RBD);
        Mockito.when(rbdPool.getSourceHost()).thenReturn("10.0.0.1");
        Mockito.when(rbdPool.getAuthUserName()).thenReturn("cloudstack");
        Mockito.when(rbdPool.getAuthSecret()).thenReturn(cephKey);
        Field storageLayerField = KVMStorageProcessor.class.getDeclaredField("storageLayer");
        storageLayerField.setAccessible(true);
        storageLayerField.set(storageProcessor, Mockito.mock(StorageLayer.class));

        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class)))) {
            Answer answer = storageProcessor.createTemplateFromVolume(cmd);

            Assert.assertFalse(answer.getResult());
            Assert.assertTrue(answer.getDetails().contains("rbd:cloudstack/vol-1:"));
            Assert.assertTrue(answer.getDetails().contains(":key=******:"));
            Assert.assertFalse(answer.getDetails().contains(cephKey));
        }
    }

    @Test
    public void testParseClvmSnapshotPath_ValidPath() {
        String snapshotPath = "/dev/vg-storage/volume-uuid-123/snapshot-uuid-456";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM_NG;

        try {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "parseClvmSnapshotPath", String.class, Storage.StoragePoolType.class);
            method.setAccessible(true);
            String[] result = (String[]) method.invoke(storageProcessorSpy, snapshotPath, poolType);

            Assert.assertNotNull("Should return parsed array for valid path", result);
            Assert.assertEquals("Should return 4 elements", 4, result.length);
            Assert.assertEquals("VG name should be vg-storage", "vg-storage", result[0]);
            Assert.assertEquals("Volume UUID should be volume-uuid-123", "volume-uuid-123", result[1]);
            Assert.assertEquals("Snapshot UUID should be snapshot-uuid-456", "snapshot-uuid-456", result[2]);
            Assert.assertNotNull("MD5 hash should be computed", result[3]);
        } catch (Exception e) {
            Assert.fail("Failed to test parseClvmSnapshotPath: " + e.getMessage());
        }
    }

    @Test
    public void testParseClvmSnapshotPath_InvalidPathFormat() {
        String snapshotPath = "/dev/vg-storage/invalid";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM;

        try {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "parseClvmSnapshotPath", String.class, Storage.StoragePoolType.class);
            method.setAccessible(true);
            String[] result = (String[]) method.invoke(storageProcessorSpy, snapshotPath, poolType);

            Assert.assertNull("Should return null for invalid path format", result);
        } catch (Exception e) {
            Assert.fail("Failed to test parseClvmSnapshotPath: " + e.getMessage());
        }
    }

    @Test
    public void testDeleteClvmSnapshot_SuccessfulDeletion() {
        String snapshotPath = "/dev/vg-storage/volume-uuid/snapshot-uuid";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM_NG;

        try (MockedConstruction<Script> scriptConstruction = Mockito.mockConstruction(Script.class, (mock, context) -> {
            Mockito.when(mock.execute()).thenReturn(null);
        })) {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "deleteClvmSnapshot", String.class, Storage.StoragePoolType.class, boolean.class);
            method.setAccessible(true);
            boolean result = (boolean) method.invoke(storageProcessorSpy, snapshotPath, poolType, true);

            Assert.assertTrue("Should return true for successful deletion", result);
        } catch (Exception e) {
            Assert.fail("Failed to test deleteClvmSnapshot: " + e.getMessage());
        }
    }

    @Test
    public void testDeleteClvmSnapshot_SnapshotAlreadyDeleted() {
        String snapshotPath = "/dev/vg-storage/volume-uuid/snapshot-uuid";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM;

        try (MockedConstruction<Script> scriptConstruction = Mockito.mockConstruction(Script.class, (mock, context) -> {
            Mockito.when(mock.execute()).thenReturn("Error: snapshot does not exist");
        })) {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "deleteClvmSnapshot", String.class, Storage.StoragePoolType.class, boolean.class);
            method.setAccessible(true);
            boolean result = (boolean) method.invoke(storageProcessorSpy, snapshotPath, poolType, true);

            Assert.assertTrue("Should return true when snapshot already deleted", result);
        } catch (Exception e) {
            Assert.fail("Failed to test deleteClvmSnapshot: " + e.getMessage());
        }
    }

    @Test
    public void testDeleteClvmSnapshot_DeletionFailedWithoutCheck() {
        String snapshotPath = "/dev/vg-storage/volume-uuid/snapshot-uuid";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM_NG;

        try (MockedConstruction<Script> scriptConstruction = Mockito.mockConstruction(Script.class, (mock, context) -> {
            Mockito.when(mock.execute()).thenReturn("Error: some other error");
        })) {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "deleteClvmSnapshot", String.class, Storage.StoragePoolType.class, boolean.class);
            method.setAccessible(true);
            boolean result = (boolean) method.invoke(storageProcessorSpy, snapshotPath, poolType, false);

            Assert.assertFalse("Should return false when deletion fails", result);
        } catch (Exception e) {
            Assert.fail("Failed to test deleteClvmSnapshot: " + e.getMessage());
        }
    }

    @Test
    public void testDeleteClvmSnapshot_InvalidPath() {
        String snapshotPath = "/invalid/path";
        Storage.StoragePoolType poolType = Storage.StoragePoolType.CLVM;

        try {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "deleteClvmSnapshot", String.class, Storage.StoragePoolType.class, boolean.class);
            method.setAccessible(true);
            boolean result = (boolean) method.invoke(storageProcessorSpy, snapshotPath, poolType, true);

            Assert.assertFalse("Should return false for invalid path", result);
        } catch (Exception e) {
            Assert.fail("Failed to test deleteClvmSnapshot: " + e.getMessage());
        }
    }

    @Test
    public void testComputeMd5Hash_ValidInput() {
        String input = "snapshot-uuid-123";

        try {
            Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "computeMd5Hash", String.class);
            method.setAccessible(true);
            String result = (String) method.invoke(storageProcessorSpy, input);

            Assert.assertNotNull("Should return non-null hash", result);
            Assert.assertEquals("Hash should be 32 characters long (MD5)", 32, result.length());
            Assert.assertTrue("Hash should contain only hex characters", result.matches("[0-9a-f]+"));
        } catch (Exception e) {
            Assert.fail("Failed to test computeMd5Hash: " + e.getMessage());
        }
    }

    @Test
    public void testComputeMd5Hash_EmptyInput() {
        String input = "";

        try {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "computeMd5Hash", String.class);
            method.setAccessible(true);
            String result = (String) method.invoke(storageProcessorSpy, input);

            Assert.assertNotNull("Should return non-null hash even for empty input", result);
            Assert.assertEquals("Hash should be 32 characters long (MD5)", 32, result.length());
        } catch (Exception e) {
            Assert.fail("Failed to test computeMd5Hash: " + e.getMessage());
        }
    }

    @Test
    public void testComputeMd5Hash_ConsistentResults() {
        String input = "snapshot-uuid-456";

        try {
            java.lang.reflect.Method method = KVMStorageProcessor.class.getDeclaredMethod(
                    "computeMd5Hash", String.class);
            method.setAccessible(true);
            String result1 = (String) method.invoke(storageProcessorSpy, input);
            String result2 = (String) method.invoke(storageProcessorSpy, input);

            Assert.assertEquals("Same input should produce same hash", result1, result2);
        } catch (Exception e) {
            Assert.fail("Failed to test computeMd5Hash: " + e.getMessage());
        }
    }

    @Test
    public void ensureLibvirtSupportsEncryptedRbdHotplugRejectsOldLibvirt() {
        Mockito.when(resource.getHypervisorLibvirtVersion()).thenReturn(10000000L); // libvirt 10.0.0
        CloudRuntimeException ex = Assert.assertThrows(CloudRuntimeException.class,
                () -> storageProcessor.ensureLibvirtSupportsEncryptedRbdHotplug(StoragePoolType.RBD));
        Assert.assertTrue(ex.getMessage(), ex.getMessage().contains("Libvirt version 10.1.0 required"));
        Assert.assertTrue(ex.getMessage(), ex.getMessage().contains("but version 10.0.0 detected"));
    }

    @Test
    public void ensureLibvirtSupportsEncryptedRbdHotplugAllowsNewLibvirt() {
        Mockito.when(resource.getHypervisorLibvirtVersion()).thenReturn(10001000L); // libvirt 10.1.0
        storageProcessor.ensureLibvirtSupportsEncryptedRbdHotplug(StoragePoolType.RBD); // must not throw
    }

    @Test
    public void ensureLibvirtSupportsEncryptedRbdHotplugIgnoresNonRbd() {
        // The libvirt hot-plug apply-order bug is RBD-specific; other pool types are not gated, and the libvirt
        // version is not even consulted for them.
        storageProcessor.ensureLibvirtSupportsEncryptedRbdHotplug(StoragePoolType.NetworkFilesystem);
    }

    private String copyVolumeFromPrimaryToPrimaryTo(StoragePoolType destType, PhysicalDiskFormat destFormat, ArgumentCaptor<String> destNameCaptor) {
        CopyCommand command = Mockito.mock(CopyCommand.class);
        VolumeObjectTO srcVolume = Mockito.mock(VolumeObjectTO.class);
        VolumeObjectTO destVolume = Mockito.mock(VolumeObjectTO.class);
        Mockito.doReturn(srcVolume).when(command).getSrcTO();
        Mockito.doReturn(destVolume).when(command).getDestTO();
        Mockito.doReturn(Storage.ImageFormat.RAW).when(srcVolume).getFormat();
        Mockito.doReturn("src-volume").when(srcVolume).getPath();
        Mockito.doReturn(Storage.ImageFormat.QCOW2).when(destVolume).getFormat();
        Mockito.doReturn(null).when(destVolume).getPath();

        PrimaryDataStoreTO srcStore = Mockito.mock(PrimaryDataStoreTO.class);
        PrimaryDataStoreTO destStore = Mockito.mock(PrimaryDataStoreTO.class);
        Mockito.doReturn(srcStore).when(srcVolume).getDataStore();
        Mockito.doReturn(destStore).when(destVolume).getDataStore();
        Mockito.doReturn(StoragePoolType.NetworkFilesystem).when(srcStore).getPoolType();
        Mockito.doReturn("src-pool").when(srcStore).getUuid();
        Mockito.doReturn(destType).when(destStore).getPoolType();
        Mockito.doReturn("dest-pool").when(destStore).getUuid();

        KVMPhysicalDisk srcDisk = Mockito.mock(KVMPhysicalDisk.class);
        KVMStoragePool destPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk newDisk = Mockito.mock(KVMPhysicalDisk.class);
        Mockito.doReturn(destFormat).when(newDisk).getFormat();
        Mockito.doReturn(destFormat).when(destPool).getDefaultFormat();
        Mockito.doReturn(srcDisk).when(storagePoolManager).getPhysicalDisk(StoragePoolType.NetworkFilesystem, "src-pool", "src-volume");
        Mockito.doReturn(destPool).when(storagePoolManager).getStoragePool(destType, "dest-pool");
        Mockito.doReturn(newDisk).when(storagePoolManager).copyPhysicalDisk(Mockito.eq(srcDisk), destNameCaptor.capture(), Mockito.eq(destPool), Mockito.anyInt());

        CopyCmdAnswer answer = (CopyCmdAnswer) storageProcessor.copyVolumeFromPrimaryToPrimary(command);

        Assert.assertTrue(answer.getResult());
        return ((VolumeObjectTO) answer.getNewData()).getPath();
    }

    @Test
    public void testCopyVolumeFromPrimaryToPrimaryNamesAnRbdVolumeAfterItsUuidOnly() {
        ArgumentCaptor<String> destName = ArgumentCaptor.forClass(String.class);

        String path = copyVolumeFromPrimaryToPrimaryTo(StoragePoolType.RBD, PhysicalDiskFormat.RAW, destName);

        Assert.assertEquals(path, destName.getValue());
        Assert.assertTrue("a plain UUID, without the extension of a format: " + path, path.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"));
    }

    @Test
    public void testCopyVolumeFromPrimaryToPrimaryNamesAVolumeOfAFileBasedPoolAfterItsFormat() {
        for (StoragePoolType fileBased : new StoragePoolType[] {StoragePoolType.NetworkFilesystem, StoragePoolType.SharedMountPoint, StoragePoolType.Filesystem}) {
            ArgumentCaptor<String> destName = ArgumentCaptor.forClass(String.class);

            String path = copyVolumeFromPrimaryToPrimaryTo(fileBased, PhysicalDiskFormat.QCOW2, destName);

            Assert.assertEquals(path, destName.getValue());
            Assert.assertTrue(fileBased + ": a UUID with the extension of the qcow2 format: " + path, path.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.qcow2"));
        }
    }
}
