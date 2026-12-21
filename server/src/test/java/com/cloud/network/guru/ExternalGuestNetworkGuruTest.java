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
package com.cloud.network.guru;

import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.NetworkProfile;
import com.cloud.network.Networks;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.network.vpc.VpcVO;
import com.cloud.network.vpc.dao.VpcDao;
import com.cloud.offering.NetworkOffering;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.user.Account;
import com.cloud.utils.Pair;
import com.cloud.vm.Nic;
import com.cloud.vm.Nic.ReservationStrategy;
import com.cloud.vm.NicProfile;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

@RunWith(MockitoJUnitRunner.class)
public class ExternalGuestNetworkGuruTest {
    @Mock
    NetworkModel networkModel;
    @Mock
    DataCenterDao dataCenterDao;
    @Mock
    PhysicalNetworkDao physicalNetworkDao;
    @Mock
    NetworkOrchestrationService networkOrchestrationService;
    @Mock
    NetworkOfferingDao networkOfferingDao;
    @Mock
    VpcDao vpcDao;

    private static final String ROUTER_IPV4 = "10.0.0.10";
    private static final String MAC = "02:00:00:00:00:01";

    @InjectMocks
    protected ExternalGuestNetworkGuru guru = new ExternalGuestNetworkGuru();

    final String[] ip4Dns = {"5.5.5.5", "6.6.6.6"};
    final String[] ip6Dns = {"2001:4860:4860::5555", "2001:4860:4860::6666"};

    @Test
    public void testDesignDns() {
        Mockito.when(networkModel.areServicesSupportedByNetworkOffering(Mockito.anyLong(), Mockito.any())).thenReturn(false);
        Mockito.when(networkModel.networkIsConfiguredForExternalNetworking(Mockito.anyLong(), Mockito.anyLong())).thenReturn(true);
        NetworkOffering networkOffering = Mockito.mock(NetworkOffering.class);
        Mockito.when(networkOffering.getTrafficType()).thenReturn(Networks.TrafficType.Guest);
        Mockito.when(networkOffering.getGuestType()).thenReturn(Network.GuestType.Isolated);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zone.getNetworkType()).thenReturn(DataCenter.NetworkType.Advanced);
        Mockito.when(dataCenterDao.findById(Mockito.anyLong())).thenReturn(zone);
        PhysicalNetworkVO physicalNetwork = Mockito.mock(PhysicalNetworkVO.class);
        Mockito.when(physicalNetworkDao.findById(Mockito.anyLong())).thenReturn(physicalNetwork);
        DeploymentPlan plan = Mockito.mock(DeploymentPlan.class);
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getDns1()).thenReturn(ip4Dns[0]);
        Mockito.when(network.getDns2()).thenReturn(ip4Dns[1]);
        Mockito.when(network.getIp6Dns1()).thenReturn(ip6Dns[0]);
        Mockito.when(network.getIp6Dns2()).thenReturn(ip6Dns[1]);
        Account owner = Mockito.mock(Account.class);
        Network config = guru.design(networkOffering, plan, network, "", 1L, owner);
        assertNotNull(config);
        assertEquals(ip4Dns[0], config.getDns1());
        assertEquals(ip4Dns[1], config.getDns2());
        assertEquals(ip6Dns[0], config.getIp6Dns1());
        assertEquals(ip6Dns[1], config.getIp6Dns2());
    }

    @Test
    public void testUpdateNicProfile() {
        NicProfile nicProfile = new NicProfile();
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Network network = Mockito.mock(Network.class);
        Mockito.when(dataCenterDao.findById(Mockito.anyLong())).thenReturn(zone);
        Mockito.when(networkModel.getNetworkIp4Dns(network, zone)).thenReturn(new Pair<>(ip4Dns[0], ip4Dns[1]));
        Mockito.when(networkModel.getNetworkIp6Dns(network, zone)).thenReturn(new Pair<>(ip6Dns[0], ip6Dns[1]));
        guru.updateNicProfile(nicProfile, network);
        assertNotNull(nicProfile);
        assertEquals(ip4Dns[0], nicProfile.getIPv4Dns1());
        assertEquals(ip4Dns[1], nicProfile.getIPv4Dns2());
        assertEquals(ip6Dns[0], nicProfile.getIPv6Dns1());
        assertEquals(ip6Dns[1], nicProfile.getIPv6Dns2());
    }

    @Test
    public void testUpdateNetworkProfile() {
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Network network = Mockito.mock(Network.class);
        NetworkProfile profile = new NetworkProfile(network);
        Mockito.when(dataCenterDao.findById(Mockito.anyLong())).thenReturn(zone);
        Mockito.when(networkModel.getNetwork(Mockito.anyLong())).thenReturn(network);
        Mockito.when(networkModel.getNetworkIp4Dns(network, zone)).thenReturn(new Pair<>(ip4Dns[0], null));
        Mockito.when(networkModel.getNetworkIp6Dns(network, zone)).thenReturn(new Pair<>(ip6Dns[0], null));
        guru.updateNetworkProfile(profile);
        assertNotNull(profile);
        assertEquals(ip4Dns[0], profile.getDns1());
        assertNull(profile.getDns2());
        assertEquals(ip6Dns[0], profile.getIp6Dns1());
        assertNull(profile.getIp6Dns2());
    }

    // The guru asks for (SourceNat, Gateway) on the router's provider; the answer says whether either is supported
    private void mockPublicNetwork(Network.Provider provider) {
        Mockito.lenient().when(networkModel.isAnyServiceSupportedInNetwork(anyLong(), eq(provider),
                eq(Network.Service.SourceNat), eq(Network.Service.Gateway))).thenReturn(true);
    }

    private Network mockGuestNetwork(boolean vpcTier) {
        Network network = Mockito.mock(Network.class);
        Mockito.lenient().when(network.getId()).thenReturn(1L);
        Mockito.lenient().when(network.getDataCenterId()).thenReturn(1L);
        Mockito.lenient().when(network.getNetworkOfferingId()).thenReturn(3L);
        Mockito.lenient().when(network.getTrafficType()).thenReturn(Networks.TrafficType.Guest);
        Mockito.lenient().when(network.getGuestType()).thenReturn(Network.GuestType.Isolated);
        Mockito.lenient().when(network.getVpcId()).thenReturn(vpcTier ? 2L : null);
        if (vpcTier) {
            VpcVO vpc = Mockito.mock(VpcVO.class);
            Mockito.lenient().when(vpc.isRedundant()).thenReturn(false);
            Mockito.lenient().when(vpcDao.findById(2L)).thenReturn(vpc);
        }
        return network;
    }

    private VirtualMachineProfile mockVm(VirtualMachine.Type type) {
        VirtualMachine virtualMachine = Mockito.mock(VirtualMachine.class);
        Mockito.lenient().when(virtualMachine.getType()).thenReturn(type);
        VirtualMachineProfile vm = Mockito.mock(VirtualMachineProfile.class);
        Mockito.lenient().when(vm.getType()).thenReturn(type);
        Mockito.lenient().when(vm.getVirtualMachine()).thenReturn(virtualMachine);
        return vm;
    }

    private NicProfile routerNic() {
        NicProfile nic = new NicProfile(ReservationStrategy.Start, null, null, null, null);
        nic.setIPv4Address(ROUTER_IPV4);
        nic.setMacAddress(MAC);
        return nic;
    }

    @Test
    public void testAllocateRouterWithSourceNatIsPublicNoPlaceholder() throws Exception {
        mockPublicNetwork(Network.Provider.VirtualRouter);
        Network network = mockGuestNetwork(false);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testAllocateRouterWithGatewayOnlyIsPublicNoPlaceholder() throws Exception {
        // Gateway without SourceNat must be treated as a public network (the bug this PR fixes)
        mockPublicNetwork(Network.Provider.VirtualRouter);
        Network network = mockGuestNetwork(false);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkModel, Mockito.atLeastOnce()).isAnyServiceSupportedInNetwork(1L, Network.Provider.VirtualRouter,
                Network.Service.SourceNat, Network.Service.Gateway);
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testAllocateVpcRouterWithGatewayOnlyIsPublicNoPlaceholder() throws Exception {
        mockPublicNetwork(Network.Provider.VPCVirtualRouter);
        Network network = mockGuestNetwork(true);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkModel, Mockito.atLeastOnce()).isAnyServiceSupportedInNetwork(1L, Network.Provider.VPCVirtualRouter,
                Network.Service.SourceNat, Network.Service.Gateway);
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testAllocateVpcRouterWithSourceNatIsPublicNoPlaceholder() throws Exception {
        mockPublicNetwork(Network.Provider.VPCVirtualRouter);
        Network network = mockGuestNetwork(true);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testAllocateRouterWithoutSourceNatOrGatewaySavesPlaceholder() throws Exception {
        Network network = mockGuestNetwork(false);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkOrchestrationService).savePlaceholderNic(network, ROUTER_IPV4, null,
                VirtualMachine.Type.DomainRouter);
    }

    @Test
    public void testAllocateRouterDoesNotOverwriteExistingPlaceholder() throws Exception {
        Mockito.lenient().when(networkModel.getPlaceholderNicForRouter(Mockito.any(), Mockito.any()))
                .thenReturn(Mockito.mock(Nic.class));
        Network network = mockGuestNetwork(false);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testAllocateVpcTierWithoutGatewayOrSourceNatSavesPlaceholder() throws Exception {
        // Documents the behavior after dropping the getVpcId() == null guard
        Network network = mockGuestNetwork(true);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.DomainRouter));
        Mockito.verify(networkOrchestrationService).savePlaceholderNic(network, ROUTER_IPV4, null,
                VirtualMachine.Type.DomainRouter);
    }

    @Test
    public void testAllocateUserVmNeverSavesPlaceholder() throws Exception {
        Network network = mockGuestNetwork(false);
        guru.allocate(network, routerNic(), mockVm(VirtualMachine.Type.User));
        Mockito.verify(networkOrchestrationService, Mockito.never())
                .savePlaceholderNic(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }
}
