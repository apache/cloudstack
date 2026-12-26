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
package com.cloud.network.router;

import com.cloud.exception.ResourceUnavailableException;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.vpc.PrivateGateway;
import com.cloud.vm.DomainRouterVO;
import com.cloud.vm.NicProfile;
import com.cloud.vm.NicVO;
import com.cloud.vm.dao.NicDao;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class VpcVirtualNetworkApplianceManagerImplTest {

    @Mock
    private NetworkModel _networkModel;

    @Mock
    private NicDao _nicDao;

    @Spy
    @InjectMocks
    private VpcVirtualNetworkApplianceManagerImpl vpcVirtualNetworkApplianceManager;

    @Test
    public void destroyPrivateGatewayTestCollectsStatisticsBeforeReleasingTheNic() throws ResourceUnavailableException {
        PrivateGateway gateway = Mockito.mock(PrivateGateway.class);
        Mockito.when(gateway.getNetworkId()).thenReturn(5L);
        DomainRouterVO router = Mockito.mock(DomainRouterVO.class);
        Mockito.when(router.getId()).thenReturn(3L);
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getId()).thenReturn(5L);
        Mockito.when(_networkModel.isVmPartOfNetwork(3L, 5L)).thenReturn(true);
        Mockito.when(_networkModel.getNetwork(5L)).thenReturn(network);
        NicProfile nicProfile = Mockito.mock(NicProfile.class);
        Mockito.when(_networkModel.getNicProfile(router, 5L, null)).thenReturn(nicProfile);
        NicVO nic = Mockito.mock(NicVO.class);
        Mockito.when(_nicDao.findByNtwkIdAndInstanceId(5L, 3L)).thenReturn(nic);
        Mockito.doNothing().when(vpcVirtualNetworkApplianceManager).collectNetworkStatistics(router, nic);
        Mockito.doReturn(false).when(vpcVirtualNetworkApplianceManager).setupVpcPrivateNetwork(router, false, nicProfile);

        Assert.assertFalse(vpcVirtualNetworkApplianceManager.destroyPrivateGateway(gateway, router));

        InOrder inOrder = Mockito.inOrder(vpcVirtualNetworkApplianceManager);
        inOrder.verify(vpcVirtualNetworkApplianceManager).collectNetworkStatistics(router, nic);
        inOrder.verify(vpcVirtualNetworkApplianceManager).setupVpcPrivateNetwork(router, false, nicProfile);
    }
}
