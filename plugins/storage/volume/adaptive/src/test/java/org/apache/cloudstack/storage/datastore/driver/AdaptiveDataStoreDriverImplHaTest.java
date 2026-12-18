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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.storage.datastore.adapter.ProviderAdapter;
import org.apache.cloudstack.storage.datastore.adapter.ProviderAdapterContext;
import org.apache.cloudstack.storage.datastore.adapter.ProviderAdapterDataObject;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.datastore.provider.AdaptivePrimaryDatastoreAdapterFactoryMap;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.host.Host;
import com.cloud.storage.Volume;

@RunWith(MockitoJUnitRunner.Silent.class)
public class AdaptiveDataStoreDriverImplHaTest {

    private static final long POOL_ID = 4L;

    private AdaptiveDataStoreDriverImpl driver;
    private PrimaryDataStoreDao storagePoolDao;
    private StoragePoolVO pool;
    private ProviderAdapter api;

    @Before
    public void setUp() {
        driver = spy(new AdaptiveDataStoreDriverImpl(mock(AdaptivePrimaryDatastoreAdapterFactoryMap.class)));
        storagePoolDao = mock(PrimaryDataStoreDao.class);
        driver._storagePoolDao = storagePoolDao;

        pool = mock(StoragePoolVO.class);
        when(pool.getId()).thenReturn(POOL_ID);
        when(storagePoolDao.findById(POOL_ID)).thenReturn(pool);
        Map<String, String> details = new HashMap<>();
        when(storagePoolDao.getDetails(POOL_ID)).thenReturn(details);

        api = mock(ProviderAdapter.class);
        doReturn(api).when(driver).getAPI(eq(pool), any());
    }

    @Test
    public void requiresDetachVolumeFromAllStorageNodesForHAIsTrue() {
        Assert.assertTrue(driver.requiresDetachVolumeFromAllStorageNodesForHA());
    }

    @Test
    public void detachVolumeFromAllStorageNodesDisconnectsAllWhenArrayObjectExists() {
        Volume volume = mock(Volume.class);
        when(volume.getPoolId()).thenReturn(POOL_ID);

        ProviderAdapterDataObject dataIn = new ProviderAdapterDataObject();
        dataIn.setExternalName("pod-b::vol-4-1-2-16");
        ProviderAdapterContext context = new ProviderAdapterContext();
        doReturn(dataIn).when(driver).newManagedDataObjectForVolume(volume, pool);
        doReturn(context).when(driver).newManagedVolumeContextForVolume(volume);

        driver.detachVolumeFromAllStorageNodes(volume);

        verify(api).disconnectAll(context, dataIn);
    }

    @Test
    public void detachVolumeFromAllStorageNodesSkipsWhenNoArrayObject() {
        Volume volume = mock(Volume.class);
        when(volume.getPoolId()).thenReturn(POOL_ID);

        ProviderAdapterDataObject dataIn = new ProviderAdapterDataObject();
        doReturn(dataIn).when(driver).newManagedDataObjectForVolume(volume, pool);

        driver.detachVolumeFromAllStorageNodes(volume);

        verify(api, never()).disconnectAll(any(), any());
    }

    @Test
    public void isHostActiveOnStorageReturnsArrayVerdict() {
        Host host = mock(Host.class);
        when(host.getName()).thenReturn("hostX");
        when(api.isHostWritingToStorage(any(), eq("hostX"), anyLong())).thenReturn(Boolean.FALSE);

        Assert.assertEquals(Boolean.FALSE, driver.isHostActiveOnStorage(host, pool, 60L));
    }

    @Test
    public void isHostActiveOnStorageReturnsNullWhenArrayQueryFails() {
        Host host = mock(Host.class);
        when(host.getName()).thenReturn("hostX");
        when(api.isHostWritingToStorage(any(), eq("hostX"), anyLong())).thenThrow(new RuntimeException("array unreachable"));

        Assert.assertNull(driver.isHostActiveOnStorage(host, pool, 60L));
    }
}
