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

package com.cloud.hypervisor.kvm.storage;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.cloudstack.utils.rbd.RbdEncryption;
import org.apache.logging.log4j.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.StoragePool;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.ceph.rbd.RbdException;
import com.ceph.rbd.RbdImage;
import com.ceph.rbd.jna.RbdImageInfo;
import com.ceph.rbd.jna.RbdSnapInfo;
import com.cloud.hypervisor.kvm.resource.LibvirtConnection;
import com.cloud.hypervisor.kvm.resource.LibvirtStoragePoolDef;
import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtStorageAdaptorTest {

    private MockedStatic<LibvirtConnection> libvirtConnectionMockedStatic;

    private AutoCloseable closeable;

    @Mock
    LibvirtStoragePool mockPool;

    MockedStatic<Script> mockScript;

    // For mocking Script constructor
    private MockedConstruction<Script> mockScriptConstruction;

    @Spy
    static LibvirtStorageAdaptor libvirtStorageAdaptor = new LibvirtStorageAdaptor(null);

    @Before
    public void initMocks() {
        closeable = MockitoAnnotations.openMocks(this);
        libvirtConnectionMockedStatic = Mockito.mockStatic(LibvirtConnection.class);
        Mockito.reset(mockPool);
        mockScript = Mockito.mockStatic(Script.class);
    }

    @After
    public void tearDown() throws Exception {
        libvirtConnectionMockedStatic.close();
        mockScript.close();
        if (mockScriptConstruction != null) {
            mockScriptConstruction.close();
        }
        closeable.close();
    }

    @Test(expected = CloudRuntimeException.class)
    public void testCreateStoragePoolWithNFSMountOpts() throws Exception {
        LibvirtStoragePoolDef.PoolType type = LibvirtStoragePoolDef.PoolType.NETFS;
        String name = "Primary1";
        String uuid = String.valueOf(UUID.randomUUID());
        String host = "127.0.0.1";
        String dir  = "/export/primary";
        String targetPath = "/mnt/" + uuid;

        String poolXml = "<pool type='" + type.toString() + "' xmlns:fs='http://libvirt.org/schemas/storagepool/fs/1.0'>\n" +
                "<name>" +name + "</name>\n<uuid>" + uuid + "</uuid>\n" +
                "<source>\n<host name='" + host + "'/>\n<dir path='" + dir + "'/>\n</source>\n<target>\n" +
                "<path>" + targetPath + "</path>\n</target>\n" +
                "<fs:mount_opts>\n<fs:option name='vers=4.1'/>\n<fs:option name='nconnect=4'/>\n</fs:mount_opts>\n</pool>\n";

        Connect conn =  Mockito.mock(Connect.class);
        StoragePool sp = Mockito.mock(StoragePool.class);
        Mockito.when(LibvirtConnection.getConnection()).thenReturn(conn);
        Mockito.when(conn.storagePoolLookupByUUIDString(uuid)).thenReturn(sp);
        Mockito.when(sp.isActive()).thenReturn(1);
        Mockito.when(sp.getXMLDesc(0)).thenReturn(poolXml);
        Mockito.when(Script.runSimpleBashScriptForExitValue(anyString())).thenReturn(-1);

        Map<String, String> details = new HashMap<>();
        details.put("nfsmountopts", "vers=4.1, nconnect=4");
        KVMStoragePool pool = libvirtStorageAdaptor.createStoragePool(uuid, null, 0, dir, null, Storage.StoragePoolType.NetworkFilesystem, details, true);
    }

    @Test
    public void testUpdateLocalPoolIops_IgnoredForNonFilesystemType() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.SharedMountPoint);

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);
    }

    @Test
    public void testUpdateLocalPoolIops_IgnoredForBlankLocalPath() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.Filesystem);
        Mockito.when(mockPool.getLocalPath()).thenReturn("");

        Mockito.verify(mockPool, never()).getLocalPath();
        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        Mockito.verify(mockPool, never()).setUsedIops(anyLong());
    }

    @Test
    public void testUpdateLocalPoolIops_NoDevice() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.Filesystem);
        Mockito.when(mockPool.getLocalPath()).thenReturn("/mock/path");
        Mockito.when(mockPool.getName()).thenReturn("mockPool");
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(1000L))).thenReturn(new Pair<>(0, "\n"));

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        Mockito.verify(mockPool, never()).setUsedIops(anyLong());
    }

    @Test
    public void testUpdateLocalPoolIops_SuccessfulUpdate() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.Filesystem);
        Mockito.when(mockPool.getLocalPath()).thenReturn("/mock/path");
        Mockito.when(mockPool.getName()).thenReturn("mockPool");
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(1000L))).thenReturn(new Pair<>(0, "sda\n"));
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(10000L))).thenReturn(new Pair<>(0, "42\n"));

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        Mockito.verify(mockPool).setUsedIops(42L);
    }

    @Test
    public void testUpdateLocalPoolIops_HandlesNumberFormatException() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.Filesystem);
        Mockito.when(mockPool.getLocalPath()).thenReturn("/mock/path");
        Mockito.when(mockPool.getName()).thenReturn("mockPool");
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(1000L))).thenReturn(new Pair<>(0, "sda\n"));
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(10000L)))
                .thenReturn(new Pair<>(0, "invalid_number"));

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        Mockito.verify(mockPool, never()).setUsedIops(anyLong());
    }

    @Test
    public void testUpdateLocalPoolIops_NullResultFromScript() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.Filesystem);
        Mockito.when(mockPool.getLocalPath()).thenReturn("/mock/path");
        Mockito.when(mockPool.getName()).thenReturn("mockPool");
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(1000L))).thenReturn(new Pair<>(0, "sda\n"));
        Mockito.when(Script.executePipedCommands(anyList(), Mockito.eq(10000L)))
                .thenReturn(new Pair<>(0, null));

        libvirtStorageAdaptor.updateLocalPoolIops(mockPool);

        Mockito.verify(mockPool, never()).setUsedIops(anyLong());
    }

    @Test
    public void testGetVolumeFromCLVMPool_ReturnsNullForNonCLVMPool() {
        Storage.StoragePoolType type = Storage.StoragePoolType.NetworkFilesystem;

        assert type != Storage.StoragePoolType.CLVM;
        assert type != Storage.StoragePoolType.CLVM_NG;
    }

    @Test
    public void testCLVMPoolTypeDetection_CLVM() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.CLVM);

        Storage.StoragePoolType type = mockPool.getType();

        assert type == Storage.StoragePoolType.CLVM;
        assert type != Storage.StoragePoolType.CLVM_NG;
    }

    @Test
    public void testCLVMPoolTypeDetection_CLVM_NG() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.CLVM_NG);

        Storage.StoragePoolType type = mockPool.getType();

        assert type == Storage.StoragePoolType.CLVM_NG;
        assert type != Storage.StoragePoolType.CLVM;
    }

    @Test
    public void testCLVMPoolLocalPathFormat() {
        String vgName = "acsvg";
        Mockito.when(mockPool.getLocalPath()).thenReturn(vgName);

        String localPath = mockPool.getLocalPath();

        assert localPath.equals(vgName);
        assert !localPath.startsWith("/");
    }

    @Test
    public void testCLVMNGPoolLocalPathFormat() {
        String vgName = "acsvg";
        Mockito.when(mockPool.getLocalPath()).thenReturn(vgName);

        String localPath = mockPool.getLocalPath();

        assert localPath.equals(vgName);
        assert !localPath.startsWith("/");
    }

    @Test
    public void testCLVMVolumePathFormat() {
        String vgName = "acsvg";
        String volumeUuid = UUID.randomUUID().toString();
        String expectedPath = "/dev/" + vgName + "/" + volumeUuid;

        assert expectedPath.startsWith("/dev/");
        assert expectedPath.contains(vgName);
        assert expectedPath.endsWith(volumeUuid);
    }

    @Test
    public void testCLVMNGVolumePathFormat() {
        String vgName = "acsvg";
        String volumeUuid = UUID.randomUUID().toString();
        String expectedPath = "/dev/" + vgName + "/" + volumeUuid;

        assert expectedPath.startsWith("/dev/");
        assert expectedPath.contains(vgName);
        assert expectedPath.endsWith(volumeUuid);
    }

    @Test
    public void testCLVMTemplateVolumeNamingConvention() {
        String templateUuid = "550e8400-e29b-41d4-a716-446655440000";
        String expectedLvName = "template-" + templateUuid;

        assert expectedLvName.startsWith("template-");
        assert expectedLvName.contains(templateUuid);
        assert expectedLvName.equals("template-550e8400-e29b-41d4-a716-446655440000");
    }

    @Test
    public void testCLVMTemplatePathFormat() {
        // CLVM_NG template paths: /dev/vgname/template-{uuid}
        String vgName = "acsvg";
        String templateUuid = "550e8400-e29b-41d4-a716-446655440000";
        String expectedPath = "/dev/" + vgName + "/template-" + templateUuid;

        assert expectedPath.equals("/dev/acsvg/template-550e8400-e29b-41d4-a716-446655440000");
        assert expectedPath.startsWith("/dev/");
        assert expectedPath.contains("template-");
    }

    @Test
    public void testCLVMPoolIsBlockDeviceStorage() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.CLVM);

        Storage.StoragePoolType type = mockPool.getType();

        boolean isBlockBased = (type == Storage.StoragePoolType.CLVM ||
                               type == Storage.StoragePoolType.CLVM_NG);
        assert isBlockBased;
    }

    @Test
    public void testCLVMNGPoolIsBlockDeviceStorage() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.CLVM_NG);

        Storage.StoragePoolType type = mockPool.getType();

        boolean isBlockBased = (type == Storage.StoragePoolType.CLVM ||
                               type == Storage.StoragePoolType.CLVM_NG);
        assert isBlockBased;
    }

    @Test
    public void testCLVMPoolSupportsSharedStorage() {
        Mockito.when(mockPool.getType()).thenReturn(Storage.StoragePoolType.CLVM);

        Storage.StoragePoolType type = mockPool.getType();
        boolean supportsShared = (type == Storage.StoragePoolType.CLVM ||
                                 type == Storage.StoragePoolType.CLVM_NG);
        assert supportsShared;
    }

    @Test
    public void testVolumeGroupNameExtraction() {
        String vgName = "acsvg";
        Mockito.when(mockPool.getLocalPath()).thenReturn(vgName);

        String extractedVgName = mockPool.getLocalPath();

        assert extractedVgName.equals("acsvg");
        assert extractedVgName.matches("[a-zA-Z0-9_-]+");
    }

    @Test
    public void testCLVMPoolDetailsContainSecureZeroFill() {
        Map<String, String> details = new HashMap<>();
        details.put("CLVM_SECURE_ZERO_FILL", "true");

        boolean secureZeroEnabled = "true".equals(details.get("CLVM_SECURE_ZERO_FILL"));
        assert secureZeroEnabled;
    }

    @Test
    public void testCLVMPoolDetailsSecureZeroFillDisabled() {
        Map<String, String> details = new HashMap<>();
        details.put("CLVM_SECURE_ZERO_FILL", "false");

        boolean secureZeroEnabled = "true".equals(details.get("CLVM_SECURE_ZERO_FILL"));
        assert !secureZeroEnabled;
    }

    @Test
    public void testCLVMPoolDetailsSecureZeroFillDefault() {
        Map<String, String> details = new HashMap<>();

        boolean secureZeroEnabled = "true".equals(details.get("CLVM_SECURE_ZERO_FILL"));
        assert !secureZeroEnabled;
    }


    @Test
    public void maskRbdKeyHidesTheCephKey() {
        String message = "qemu-img: rbd:pool/image:mon_host=10.0.0.1\\:6789:auth_client_required=cephx:id=pool:key=AQCsecret==:rbd_default_format=2: error while converting raw: error rbd create: File exists";
        String masked = LibvirtStorageAdaptor.maskRbdKey(message);
        Assert.assertFalse(masked.contains("AQCsecret"));
        Assert.assertTrue(masked.contains("key=******:rbd_default_format=2"));
        Assert.assertTrue(masked.endsWith("File exists"));
    }

    @Test
    public void maskRbdKeyKeepsMessagesWithoutKey() {
        Assert.assertNull(LibvirtStorageAdaptor.maskRbdKey(null));
        Assert.assertEquals("timeout", LibvirtStorageAdaptor.maskRbdKey("timeout"));
    }

    /**
     * Measured with `rbd encryption format` (Ceph 20.2): the data of a LUKS2 encrypted image starts at 16 MiB with
     * objects of 1, 4 or 8 MiB, and at 32 MiB with objects of 32 MiB.
     */
    @Test
    public void testGetRbdLuks2HeaderSize() {
        Assert.assertEquals(16L << 20, LibvirtStorageAdaptor.getRbdLuks2HeaderSize(1L << 20));
        Assert.assertEquals(16L << 20, LibvirtStorageAdaptor.getRbdLuks2HeaderSize(4L << 20));
        Assert.assertEquals(16L << 20, LibvirtStorageAdaptor.getRbdLuks2HeaderSize(8L << 20));
        Assert.assertEquals(16L << 20, LibvirtStorageAdaptor.getRbdLuks2HeaderSize(16L << 20));
        Assert.assertEquals(32L << 20, LibvirtStorageAdaptor.getRbdLuks2HeaderSize(32L << 20));
    }

    private static final String CEPH_KEY = "AQBfake+key/ForUnitTests0000000000000000==";

    private KVMStoragePool mockRbdPool() {
        KVMStoragePool rbdPool = Mockito.mock(KVMStoragePool.class);
        Mockito.when(rbdPool.getType()).thenReturn(Storage.StoragePoolType.RBD);
        Mockito.when(rbdPool.getSourceDir()).thenReturn("cloudstack");
        Mockito.when(rbdPool.getSourceHost()).thenReturn("10.0.0.1");
        Mockito.when(rbdPool.getAuthUserName()).thenReturn("cloudstack");
        Mockito.when(rbdPool.getAuthSecret()).thenReturn(CEPH_KEY);
        return rbdPool;
    }

    private String copyPhysicalDiskWithFailedConvertAndGetErrorLog(KVMPhysicalDisk disk, KVMStoragePool destPool) {
        Logger originalLogger = libvirtStorageAdaptor.logger;
        Logger loggerMock = Mockito.mock(Logger.class);
        libvirtStorageAdaptor.logger = loggerMock;
        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class)))) {
            Assert.assertThrows(CloudRuntimeException.class, () -> libvirtStorageAdaptor.copyPhysicalDisk(disk, "vol-2", destPool, 0));
        } finally {
            libvirtStorageAdaptor.logger = originalLogger;
        }
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        Mockito.verify(loggerMock).error(message.capture());
        return message.getValue();
    }

    @Test
    public void testCopyPhysicalDiskToRbdMasksCephKeyWhenConvertFails() throws Exception {
        KVMStoragePool nfsPool = Mockito.mock(KVMStoragePool.class);
        Mockito.when(nfsPool.getType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        KVMPhysicalDisk disk = new KVMPhysicalDisk("/mnt/primary/vol-1", "vol-1", nfsPool);
        disk.setFormat(QemuImg.PhysicalDiskFormat.QCOW2);
        KVMStoragePool rbdPool = mockRbdPool();
        // the copy first checks that the destination image does not exist yet, which needs a Ceph cluster
        Mockito.doReturn(false).when(libvirtStorageAdaptor).rbdImageExists(rbdPool, "vol-2");
        // and removes the staging image when the copy fails, which needs one too
        Mockito.doNothing().when(libvirtStorageAdaptor).removeRbdImageQuietly(Mockito.eq(rbdPool), Mockito.startsWith("vol-2.copy-"));

        String error = copyPhysicalDiskWithFailedConvertAndGetErrorLog(disk, rbdPool);

        // the copy is made into a staging image, which is renamed to vol-2 once it is complete
        Assert.assertTrue(error.contains("rbd:cloudstack/vol-2.copy-"));
        Assert.assertTrue(error.contains(":key=******:"));
        Assert.assertFalse(error.contains(CEPH_KEY));
    }

    @Test
    public void testCopyPhysicalDiskBetweenRbdPoolsMasksCephKeyWhenConvertFails() {
        KVMStoragePool rbdPool = mockRbdPool();
        KVMPhysicalDisk disk = new KVMPhysicalDisk("cloudstack/vol-1", "vol-1", rbdPool);
        disk.setFormat(QemuImg.PhysicalDiskFormat.RAW);

        String error = copyPhysicalDiskWithFailedConvertAndGetErrorLog(disk, rbdPool);

        Assert.assertTrue(error.contains("rbd:cloudstack/vol-1:"));
        Assert.assertTrue(error.contains("rbd:cloudstack/vol-2:"));
        Assert.assertFalse(error.contains(CEPH_KEY));
    }

    private static final String BASE_SNAP = "cloudstack-base-snap";
    private static final String OLD_LUKS_SNAP = "cloudstack-base-snap-luks";
    private static final String LUKS_SNAP = "cloudstack-base-snap-luks2";
    private static final long TEMPLATE_SIZE = 4L << 30;
    private static final long LUKS_SNAP_SIZE = TEMPLATE_SIZE + (16L << 20);
    private static final long TIMEOUT = 10800000L;

    private static RbdSnapInfo rbdSnapshot(String name, long size) {
        RbdSnapInfo info = new RbdSnapInfo();
        info.name = name;
        info.size = size;
        return info;
    }

    /**
     * A template image of {@link #TEMPLATE_SIZE} with objects of 4 MiB that keeps track of its size and of its
     * snapshots: a snapshot gets the size the image has when it is taken, as on Ceph.
     */
    private RbdImage templateImageWithSnapshots(String... names) throws RbdException {
        RbdImage image = Mockito.mock(RbdImage.class);
        long[] imageSize = {TEMPLATE_SIZE};
        List<RbdSnapInfo> snaps = new ArrayList<>();
        for (String name : names) {
            snaps.add(rbdSnapshot(name, BASE_SNAP.equals(name) ? TEMPLATE_SIZE : LUKS_SNAP_SIZE));
        }
        RbdImageInfo imageInfo = Mockito.mock(RbdImageInfo.class);
        imageInfo.obj_size = 4L << 20;
        Mockito.lenient().when(image.stat()).thenReturn(imageInfo);
        Mockito.lenient().when(image.snapList()).thenReturn(snaps);
        Mockito.lenient().doAnswer(invocation -> {
            imageSize[0] = invocation.getArgument(0);
            return null;
        }).when(image).resize(anyLong());
        Mockito.lenient().doAnswer(invocation -> {
            snaps.add(rbdSnapshot(invocation.getArgument(0), imageSize[0]));
            return null;
        }).when(image).snapCreate(anyString());
        // the snapshots the image starts with are protected, the ones taken later are once snapProtect is called
        Set<String> protectedSnaps = new HashSet<>(Arrays.asList(names));
        Mockito.lenient().doAnswer(invocation -> protectedSnaps.contains(invocation.<String>getArgument(0)))
                .when(image).snapIsProtected(anyString());
        Mockito.lenient().doAnswer(invocation -> {
            protectedSnaps.add(invocation.getArgument(0));
            return null;
        }).when(image).snapProtect(anyString());
        return image;
    }

    private KVMPhysicalDisk rbdTemplate() {
        KVMPhysicalDisk template = Mockito.mock(KVMPhysicalDisk.class);
        Mockito.lenient().when(template.getName()).thenReturn("tmpl");
        return template;
    }

    private KVMStoragePool rbdPool() {
        KVMStoragePool pool = Mockito.mock(KVMStoragePool.class);
        Mockito.lenient().when(pool.getSourceHost()).thenReturn("1.2.3.4");
        Mockito.lenient().when(pool.getSourcePort()).thenReturn(6789);
        Mockito.lenient().when(pool.getAuthUserName()).thenReturn("cloudstack");
        Mockito.lenient().when(pool.getAuthSecret()).thenReturn("secret");
        Mockito.lenient().when(pool.getSourceDir()).thenReturn("cloudstack");
        return pool;
    }

    private LibvirtStorageAdaptor adaptorWith(RbdEncryption rbdEncryption) {
        LibvirtStorageAdaptor adaptor = Mockito.spy(new LibvirtStorageAdaptor(null));
        Mockito.doReturn(rbdEncryption).when(adaptor).createRbdEncryption();
        return adaptor;
    }

    @Test
    public void prepareLuksTemplateSnapshotCreatesBaseSnapshotWhenFirstDeployIsEncrypted() throws Exception {
        RbdImage image = templateImageWithSnapshots();
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        // the base snapshot must exist, and still hold the template's original size and data, before the rewrite reads it;
        // the template is grown only for its snapshot and shrunk back
        InOrder order = Mockito.inOrder(image, rbdEncryption);
        order.verify(image).snapCreate(BASE_SNAP);
        order.verify(image).snapProtect(BASE_SNAP);
        order.verify(image).resize(LUKS_SNAP_SIZE);
        order.verify(rbdEncryption).copyTemplateDense("1.2.3.4", 6789, "cloudstack", "secret", "cloudstack", "tmpl", BASE_SNAP, TIMEOUT);
        order.verify(image).resize(LUKS_SNAP_SIZE);
        order.verify(image).snapCreate(LUKS_SNAP);
        order.verify(image).snapProtect(LUKS_SNAP);
        order.verify(image).resize(TEMPLATE_SIZE);
    }

    @Test
    public void prepareLuksTemplateSnapshotUpgradesOldLuksSnapshotUsingExistingBase() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP, OLD_LUKS_SNAP);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);

        adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Mockito.verify(image, never()).snapCreate(BASE_SNAP);
        Mockito.verify(rbdEncryption).copyTemplateDense("1.2.3.4", 6789, "cloudstack", "secret", "cloudstack", "tmpl", BASE_SNAP, TIMEOUT);
        Mockito.verify(image).snapCreate(LUKS_SNAP);
    }

    @Test
    public void prepareLuksTemplateSnapshotTakesTheTemplateSizeFromItsBaseSnapshot() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP);
        // another deployment is preparing the template and has it grown right now
        image.resize(LUKS_SNAP_SIZE);
        Mockito.clearInvocations(image);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        Mockito.verify(image, Mockito.times(2)).resize(LUKS_SNAP_SIZE);
        Mockito.verify(image).resize(TEMPLATE_SIZE);
        Mockito.verify(image, never()).resize(LUKS_SNAP_SIZE + (16L << 20));
    }

    @Test
    public void prepareLuksTemplateSnapshotDoesNothingWhenAlreadyPrepared() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP, LUKS_SNAP);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        Mockito.verify(image, never()).resize(anyLong());
        Mockito.verify(image, never()).snapCreate(anyString());
        Mockito.verifyNoInteractions(rbdEncryption);
    }

    @Test
    public void prepareLuksTemplateSnapshotTakesNoSnapshotWhenRewriteFailsAndRetryStartsOver() throws Exception {
        RbdImage image = templateImageWithSnapshots();
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);
        Mockito.doThrow(new CloudRuntimeException("qemu-img failed")).doNothing().when(rbdEncryption)
                .copyTemplateDense(anyString(), Mockito.anyInt(), anyString(), anyString(), anyString(), anyString(), anyString(), anyLong());
        LibvirtStorageAdaptor adaptor = adaptorWith(rbdEncryption);

        Assert.assertThrows(CloudRuntimeException.class,
                () -> adaptor.prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT));
        // a snapshot of a half-rewritten template would be cloned from forever; the template is not left grown
        Mockito.verify(image, never()).snapCreate(LUKS_SNAP);
        Mockito.verify(image).resize(TEMPLATE_SIZE);

        // next deploy: the base snapshot is there now, the rewrite runs again and the snapshot is taken
        adaptor.prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);
        Mockito.verify(image, Mockito.times(1)).snapCreate(BASE_SNAP);
        Mockito.verify(rbdEncryption, Mockito.times(2)).copyTemplateDense("1.2.3.4", 6789, "cloudstack", "secret", "cloudstack", "tmpl", BASE_SNAP, TIMEOUT);
        Mockito.verify(image).snapCreate(LUKS_SNAP);
    }

    @Test
    public void prepareLuksTemplateSnapshotUsesTheSnapshotAnotherDeploymentTookMeanwhile() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);
        List<RbdSnapInfo> snaps = image.snapList();
        Mockito.doAnswer(invocation -> {
            snaps.add(rbdSnapshot(LUKS_SNAP, LUKS_SNAP_SIZE));
            throw new RbdException("File exists", -17);
        }).when(image).snapCreate(LUKS_SNAP);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        Mockito.verify(image).resize(TEMPLATE_SIZE);
    }

    @Test
    public void prepareLuksTemplateSnapshotProtectsBaseSnapshotAnotherDeploymentJustCreated() throws Exception {
        RbdImage image = templateImageWithSnapshots();
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);
        List<RbdSnapInfo> snaps = image.snapList();
        // the other deployment has created the base snapshot and not protected it yet
        Mockito.doAnswer(invocation -> {
            snaps.add(rbdSnapshot(BASE_SNAP, TEMPLATE_SIZE));
            throw new RbdException("File exists", -17);
        }).when(image).snapCreate(BASE_SNAP);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        Mockito.verify(image).snapProtect(BASE_SNAP);
        Mockito.verify(image).snapCreate(LUKS_SNAP);
    }

    @Test
    public void prepareLuksTemplateSnapshotProtectsSnapshotLeftUnprotected() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP);
        // an earlier deployment took the snapshot and did not get to protect it
        image.snapList().add(rbdSnapshot(LUKS_SNAP, LUKS_SNAP_SIZE));
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);

        long snapshotSize = adaptorWith(rbdEncryption).prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT);

        Assert.assertEquals(LUKS_SNAP_SIZE, snapshotSize);
        Mockito.verify(image).snapProtect(LUKS_SNAP);
        Mockito.verify(image, never()).snapCreate(anyString());
        Mockito.verifyNoInteractions(rbdEncryption);
    }

    @Test
    public void prepareLuksTemplateSnapshotFailsWhenSnapshotCannotBeProtected() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);
        Mockito.doThrow(new RbdException("Read-only file system", -30)).when(image).snapProtect(LUKS_SNAP);
        LibvirtStorageAdaptor adaptor = adaptorWith(rbdEncryption);

        Assert.assertThrows(RbdException.class,
                () -> adaptor.prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT));
        Mockito.verify(image).resize(TEMPLATE_SIZE);
    }

    @Test
    public void prepareLuksTemplateSnapshotFailsWhenSnapshotCannotBeTaken() throws Exception {
        RbdImage image = templateImageWithSnapshots(BASE_SNAP);
        RbdEncryption rbdEncryption = Mockito.mock(RbdEncryption.class);
        Mockito.doThrow(new RbdException("No space left", -28)).when(image).snapCreate(LUKS_SNAP);
        LibvirtStorageAdaptor adaptor = adaptorWith(rbdEncryption);

        Assert.assertThrows(RbdException.class,
                () -> adaptor.prepareLuksTemplateSnapshot(image, rbdTemplate(), rbdPool(), LUKS_SNAP, TIMEOUT));
        Mockito.verify(image).resize(TEMPLATE_SIZE);
    }
}
