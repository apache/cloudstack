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
package com.cloud.ha;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;

import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProvider;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProviderManager;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreDriver;
import org.apache.cloudstack.ha.HAManager;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.host.Host;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.vm.VirtualMachine;

@RunWith(MockitoJUnitRunner.Silent.class)
public class KVMInvestigatorTest {

    @Mock
    private PrimaryDataStoreDao storagePoolDao;
    @Mock
    private DataStoreProviderManager dataStoreProviderMgr;
    @Mock
    private HAManager haManager;

    @Spy
    @InjectMocks
    private KVMInvestigator investigator = new KVMInvestigator();

    private PrimaryDataStoreDriver setupManagedPool(Host host, Boolean activeVerdict) {
        when(host.getClusterId()).thenReturn(1L);
        when(haManager.isHAEligible(host)).thenReturn(false);
        doReturn(360L).when(investigator).getActivityCheckWindowInSeconds(host);
        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.isManaged()).thenReturn(true);
        when(pool.getStorageProviderName()).thenReturn("Flash Array");
        when(storagePoolDao.findPoolsInClusters(any(), any())).thenReturn(Collections.singletonList(pool));
        DataStoreProvider provider = mock(DataStoreProvider.class);
        PrimaryDataStoreDriver driver = mock(PrimaryDataStoreDriver.class);
        when(dataStoreProviderMgr.getDataStoreProvider("Flash Array")).thenReturn(provider);
        when(provider.getDataStoreDriver()).thenReturn(driver);
        when(driver.supportsHostStorageActivityCheck()).thenReturn(true);
        when(driver.isHostActiveOnStorage(eq(host), eq(pool), anyLong())).thenReturn(activeVerdict);
        return driver;
    }

    @Test
    public void isVmAliveReturnsFalseWhenArrayShowsNoWriteActivity() throws Exception {
        Host host = mock(Host.class);
        setupManagedPool(host, Boolean.FALSE);
        Assert.assertFalse(investigator.isVmAlive(mock(VirtualMachine.class), host));
    }

    @Test
    public void isVmAliveReturnsTrueWhenArrayShowsWriteActivity() throws Exception {
        Host host = mock(Host.class);
        setupManagedPool(host, Boolean.TRUE);
        Assert.assertTrue(investigator.isVmAlive(mock(VirtualMachine.class), host));
    }

    @Test
    public void getHostAgentStatusReportsDownWhenArrayShowsNoWriteActivity() {
        Host host = mock(Host.class);
        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);
        setupManagedPool(host, Boolean.FALSE);
        Assert.assertEquals(com.cloud.host.Status.Down, investigator.getHostAgentStatus(host));
    }
}
