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
package com.cloud.vm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDao;

/**
 * Tests the seeding of the external DHCP VM IP map done by {@link UserVmManagerImpl#start()}.
 */
@RunWith(MockitoJUnitRunner.Silent.class)
public class UserVmManagerImplExternalDhcpIpTest {

    @InjectMocks
    private UserVmManagerImpl userVmManager;

    @Mock
    private NetworkDao networkDao;
    @Mock
    private NetworkModel networkModel;
    @Mock
    private NicDao nicDao;
    @Mock
    private VMInstanceDao vmInstanceDao;

    @Before
    public void setUp() {
        ReflectionTestUtils.setField(userVmManager, "_executor", Mockito.mock(ScheduledExecutorService.class));
        ReflectionTestUtils.setField(userVmManager, "_vmIpFetchExecutor", Mockito.mock(ScheduledExecutorService.class));
        Mockito.when(networkDao.listByGuestType(Network.GuestType.L2)).thenReturn(new ArrayList<>());
    }

    private NetworkVO mockSharedNetwork(long id, long offeringId) {
        NetworkVO network = Mockito.mock(NetworkVO.class);
        Mockito.when(network.getId()).thenReturn(id);
        Mockito.when(network.getGuestType()).thenReturn(Network.GuestType.Shared);
        Mockito.when(network.getNetworkOfferingId()).thenReturn(offeringId);
        return network;
    }

    private void mockOfferingWithoutServices(long offeringId, long... networkIds) {
        Mockito.when(networkModel.listNetworkOfferingServices(offeringId)).thenReturn(new ArrayList<>());
        for (long networkId : networkIds) {
            Mockito.when(networkModel.isSharedNetworkWithoutServices(networkId)).thenReturn(true);
        }
    }

    private void mockRunningVmWithNullIpNic(long networkId, long nicId, long vmId) {
        NicVO nic = Mockito.mock(NicVO.class);
        Mockito.when(nic.getId()).thenReturn(nicId);
        Mockito.when(nic.getInstanceId()).thenReturn(vmId);
        Mockito.when(nic.getIPv4Address()).thenReturn(null);
        Mockito.when(nicDao.listByNetworkId(networkId)).thenReturn(Collections.singletonList(nic));

        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.listByIds(Mockito.anyList())).thenReturn(Collections.singletonList(vm));
        Mockito.when(vmInstanceDao.findById(vmId)).thenReturn(vm);
    }

    private Map<?, ?> vmIdCountMap() {
        return (Map<?, ?>) ReflectionTestUtils.getField(userVmManager, "vmIdCountMap");
    }

    @Test
    public void startSeedsHealthyNetworkAfterFailingNetwork() {
        NetworkVO failingNetwork = mockSharedNetwork(1L, 10L);
        NetworkVO healthyNetwork = mockSharedNetwork(2L, 10L);
        Mockito.when(networkDao.listByGuestType(Network.GuestType.Shared))
                .thenReturn(new ArrayList<>(Arrays.asList(failingNetwork, healthyNetwork)));
        mockOfferingWithoutServices(10L, 1L, 2L);
        Mockito.when(nicDao.listByNetworkId(1L)).thenThrow(new CloudRuntimeException("nic lookup failed"));
        mockRunningVmWithNullIpNic(2L, 200L, 2000L);

        Assert.assertTrue(userVmManager.start());

        Assert.assertTrue("NIC of the healthy network must be queued after another network failed",
                vmIdCountMap().containsKey(200L));
    }

    @Test
    public void startLooksUpOfferingServicesOncePerOffering() {
        List<NetworkVO> networks = new ArrayList<>(Arrays.asList(
                mockSharedNetwork(1L, 10L), mockSharedNetwork(2L, 10L), mockSharedNetwork(3L, 10L)));
        Mockito.when(networkDao.listByGuestType(Network.GuestType.Shared)).thenReturn(networks);
        List<Network.Service> services = new ArrayList<>(Collections.singletonList(Network.Service.Dhcp));
        Mockito.when(networkModel.listNetworkOfferingServices(10L)).thenReturn(services);
        Mockito.when(networkModel.isSharedNetworkWithoutServices(Mockito.anyLong())).thenReturn(false);

        userVmManager.start();

        // isSharedNetworkWithoutServices() looks the offering services up on every call
        int lookups = Mockito.mockingDetails(networkModel).getInvocations().stream()
                .mapToInt(invocation -> {
                    String method = invocation.getMethod().getName();
                    return "listNetworkOfferingServices".equals(method) || "isSharedNetworkWithoutServices".equals(method) ? 1 : 0;
                }).sum();
        Assert.assertEquals("offering services must be looked up once per offering", 1, lookups);
        Mockito.verify(nicDao, Mockito.never()).listByNetworkId(Mockito.anyLong());
    }

    @Test(expected = CloudRuntimeException.class)
    public void startFailsWhenNetworksCannotBeListed() {
        Mockito.when(networkDao.listByGuestType(Network.GuestType.Shared)).thenThrow(new CloudRuntimeException("db down"));

        userVmManager.start();
    }
}
