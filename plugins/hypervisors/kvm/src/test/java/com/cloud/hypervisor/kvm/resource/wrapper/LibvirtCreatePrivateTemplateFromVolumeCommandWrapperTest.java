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

package com.cloud.hypervisor.kvm.resource.wrapper;

import java.lang.reflect.Field;

import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.logging.log4j.Logger;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.CreatePrivateTemplateFromVolumeCommand;
import com.cloud.agent.api.to.StorageFilerTO;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.storage.KVMPhysicalDisk;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.resource.CommandWrapper;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.StorageLayer;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtCreatePrivateTemplateFromVolumeCommandWrapperTest {

    @Test
    public void testConvertFailureOnRbdMasksCephKeyInLog() throws Exception {
        String cephKey = "AQBfake+key/ForUnitTests0000000000000000==";
        LibvirtCreatePrivateTemplateFromVolumeCommandWrapper wrapper = new LibvirtCreatePrivateTemplateFromVolumeCommandWrapper();
        Logger loggerMock = Mockito.mock(Logger.class);
        Field loggerField = CommandWrapper.class.getDeclaredField("logger");
        loggerField.setAccessible(true);
        loggerField.set(wrapper, loggerMock);
        // stop the command at the logged error; the template steps after it are not under test
        Mockito.doThrow(new IllegalStateException("stop")).when(loggerMock).error(Mockito.anyString());

        CreatePrivateTemplateFromVolumeCommand command = Mockito.mock(CreatePrivateTemplateFromVolumeCommand.class);
        StorageFilerTO pool = Mockito.mock(StorageFilerTO.class);
        LibvirtComputingResource resource = Mockito.mock(LibvirtComputingResource.class);
        KVMStoragePoolManager storagePoolMgr = Mockito.mock(KVMStoragePoolManager.class);
        KVMStoragePool secondaryPool = Mockito.mock(KVMStoragePool.class);
        KVMStoragePool rbdPool = Mockito.mock(KVMStoragePool.class);
        KVMPhysicalDisk disk = Mockito.mock(KVMPhysicalDisk.class);

        Mockito.when(resource.getStoragePoolMgr()).thenReturn(storagePoolMgr);
        Mockito.when(resource.getStorage()).thenReturn(Mockito.mock(StorageLayer.class));
        Mockito.when(command.getSecondaryStorageUrl()).thenReturn("nfs://secondary/export");
        Mockito.when(command.getPool()).thenReturn(pool);
        Mockito.when(command.getPrimaryStoragePoolNameLabel()).thenReturn("pool-uuid");
        Mockito.when(command.getVolumePath()).thenReturn("vol-1");
        Mockito.when(command.getUniqueName()).thenReturn("template-1");
        Mockito.when(pool.getType()).thenReturn(StoragePoolType.RBD);
        Mockito.when(storagePoolMgr.getStoragePoolByURI("nfs://secondary/export")).thenReturn(secondaryPool);
        Mockito.when(storagePoolMgr.getStoragePool(StoragePoolType.RBD, "pool-uuid")).thenReturn(rbdPool);
        Mockito.when(secondaryPool.getLocalPath()).thenReturn("/mnt/secondary");
        Mockito.when(rbdPool.getPhysicalDisk("vol-1")).thenReturn(disk);
        Mockito.when(rbdPool.getType()).thenReturn(StoragePoolType.RBD);
        Mockito.when(rbdPool.getSourceHost()).thenReturn("10.0.0.1");
        Mockito.when(rbdPool.getAuthUserName()).thenReturn("cloudstack");
        Mockito.when(rbdPool.getAuthSecret()).thenReturn(cephKey);
        Mockito.when(disk.getPath()).thenReturn("cloudstack/vol-1");

        try (MockedConstruction<QemuImg> ignored = Mockito.mockConstruction(QemuImg.class, (mock, context) ->
                Mockito.doThrow(new QemuImgException("convert failed")).when(mock).convert(Mockito.any(QemuImgFile.class), Mockito.any(QemuImgFile.class)))) {
            Assert.assertThrows(IllegalStateException.class, () -> wrapper.execute(command, resource));
        }

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        Mockito.verify(loggerMock).error(message.capture());
        Assert.assertTrue(message.getValue().contains("rbd:cloudstack/vol-1:"));
        Assert.assertTrue(message.getValue().contains(":key=******:"));
        Assert.assertFalse(message.getValue().contains(cephKey));
    }
}
