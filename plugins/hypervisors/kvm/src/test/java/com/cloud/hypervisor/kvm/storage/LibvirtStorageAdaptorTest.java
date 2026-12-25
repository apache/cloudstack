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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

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
import org.libvirt.StoragePool;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.ceph.rbd.Rbd;
import com.ceph.rbd.RbdException;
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

    private String copyPhysicalDiskWithFailedConvertAndGetErrorLog(KVMPhysicalDisk disk, KVMStoragePool destPool) throws Exception {
        Mockito.lenient().doReturn(false).when(libvirtStorageAdaptor).rbdImageExists(Mockito.any(), Mockito.anyString());
        Mockito.lenient().doNothing().when(libvirtStorageAdaptor).removeRbdImageQuietly(Mockito.any(), Mockito.anyString());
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

        String error = copyPhysicalDiskWithFailedConvertAndGetErrorLog(disk, mockRbdPool());

        Assert.assertTrue(error.contains("rbd:cloudstack/vol-2:"));
        Assert.assertTrue(error.contains(":key=******:"));
        Assert.assertFalse(error.contains(CEPH_KEY));
    }

    @Test
    public void testCopyPhysicalDiskBetweenRbdPoolsMasksCephKeyWhenConvertFails() throws Exception {
        KVMStoragePool rbdPool = mockRbdPool();
        KVMPhysicalDisk disk = new KVMPhysicalDisk("cloudstack/vol-1", "vol-1", rbdPool);
        disk.setFormat(QemuImg.PhysicalDiskFormat.RAW);

        String error = copyPhysicalDiskWithFailedConvertAndGetErrorLog(disk, rbdPool);

        Assert.assertTrue(error.contains("rbd:cloudstack/vol-1:"));
        Assert.assertTrue(error.contains("rbd:cloudstack/vol-2:"));
        Assert.assertFalse(error.contains(CEPH_KEY));
    }

    private KVMPhysicalDisk nfsQcow2Disk() {
        KVMStoragePool nfsPool = Mockito.mock(KVMStoragePool.class);
        Mockito.when(nfsPool.getType()).thenReturn(Storage.StoragePoolType.NetworkFilesystem);
        KVMPhysicalDisk disk = new KVMPhysicalDisk("/mnt/primary/vol-1", "vol-1", nfsPool);
        disk.setFormat(QemuImg.PhysicalDiskFormat.QCOW2);
        return disk;
    }

    @Test
    public void testCopyPhysicalDiskToRbdRemovesTheIncompleteImageWhenConvertFails() throws Exception {
        KVMStoragePool rbdPool = mockRbdPool();
        Mockito.doReturn(false).when(libvirtStorageAdaptor).rbdImageExists(rbdPool, "vol-2");
        Mockito.doNothing().when(libvirtStorageAdaptor).removeRbdImageQuietly(rbdPool, "vol-2");
        KVMPhysicalDisk disk = nfsQcow2Disk();

        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class)))) {
            Assert.assertThrows(CloudRuntimeException.class, () -> libvirtStorageAdaptor.copyPhysicalDisk(disk, "vol-2", rbdPool, 0));
        }

        Mockito.verify(libvirtStorageAdaptor).removeRbdImageQuietly(rbdPool, "vol-2");
    }

    @Test
    public void testCopyPhysicalDiskToRbdDoesNotTouchAnExistingImage() throws Exception {
        KVMStoragePool rbdPool = mockRbdPool();
        Mockito.doReturn(true).when(libvirtStorageAdaptor).rbdImageExists(rbdPool, "vol-2");
        KVMPhysicalDisk disk = nfsQcow2Disk();

        try (MockedConstruction<QemuImg> qemuImgs = Mockito.mockConstruction(QemuImg.class)) {
            Assert.assertThrows(CloudRuntimeException.class, () -> libvirtStorageAdaptor.copyPhysicalDisk(disk, "vol-2", rbdPool, 0));
            Mockito.verify(qemuImgs.constructed().get(0), never()).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class));
        } catch (QemuImgException | org.libvirt.LibvirtException e) {
            Assert.fail(e.getMessage());
        }

        Mockito.verify(libvirtStorageAdaptor, never()).removeRbdImageQuietly(Mockito.any(), Mockito.anyString());
    }

    @Test
    public void removeRbdImageWhileBusyRetriesUntilTheWatchIsGone() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("image has watchers", -16)).doThrow(new RbdException("image has watchers", -16)).doNothing().when(rbd).remove("image");

        libvirtStorageAdaptor.removeRbdImageWhileBusy(rbd, "image", 5, 1);

        Mockito.verify(rbd, Mockito.times(3)).remove("image");
    }

    @Test
    public void removeRbdImageWhileBusyGivesUpAfterTheLastAttempt() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("image has watchers", -16)).when(rbd).remove("image");

        Assert.assertThrows(RbdException.class, () -> libvirtStorageAdaptor.removeRbdImageWhileBusy(rbd, "image", 3, 1));

        Mockito.verify(rbd, Mockito.times(3)).remove("image");
    }

    @Test
    public void removeRbdImageWhileBusyDoesNotRetryOtherErrors() throws Exception {
        Rbd rbd = Mockito.mock(Rbd.class);
        Mockito.doThrow(new RbdException("no such image", -2)).when(rbd).remove("image");

        Assert.assertThrows(RbdException.class, () -> libvirtStorageAdaptor.removeRbdImageWhileBusy(rbd, "image", 5, 1));

        Mockito.verify(rbd, Mockito.times(1)).remove("image");
    }
}
