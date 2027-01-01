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
package org.apache.cloudstack.engine.orchestration;

import static org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService.NetworkLockTimeout;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.cloud.configuration.ConfigurationManager;
import com.cloud.dc.DataCenter;
import com.cloud.deploy.DataCenterDeployment;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.network.VpcVirtualNetworkApplianceService;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.user.User;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.exception.InsufficientVirtualNetworkCapacityException;
import com.cloud.network.IpAddressManager;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.offerings.dao.NetworkOfferingServiceMapDao;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Pair;
import org.apache.cloudstack.acl.ControlledEntity.ACLType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.extension.Extension;
import org.apache.cloudstack.extension.ExtensionHelper;
import org.apache.cloudstack.framework.extensions.network.NetworkExtensionElement;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.api.query.dao.DomainRouterJoinDao;
import com.cloud.dc.Vlan;
import com.cloud.event.EventTypes;
import com.cloud.event.UsageEventUtils;
import com.cloud.dc.VlanVO;
import com.cloud.dc.dao.VlanDao;
import com.cloud.deploy.DeployDestination;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.network.IpAddress.State;
import com.cloud.network.Network;
import com.cloud.network.Network.GuestType;
import com.cloud.network.Network.Service;
import com.cloud.network.NetworkModel;
import com.cloud.network.Networks.TrafficType;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkServiceMapDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.network.dao.RouterNetworkDao;
import com.cloud.network.element.DhcpServiceProvider;
import com.cloud.network.router.CommandSetupHelper;
import com.cloud.network.router.NetworkHelper;
import com.cloud.network.element.NetworkElement;
import com.cloud.network.guru.GuestNetworkGuru;
import com.cloud.network.guru.NetworkGuru;
import com.cloud.network.vpc.VpcManager;
import com.cloud.network.vpc.VpcVO;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionCallbackNoReturn;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;
import com.cloud.vm.DomainRouterVO;
import com.cloud.vm.Nic;
import com.cloud.vm.NicProfile;
import com.cloud.vm.NicDetailVO;
import com.cloud.vm.NicVO;
import com.cloud.vm.ReservationContext;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.Type;
import com.cloud.vm.VirtualMachineProfile;
import com.cloud.vm.dao.DomainRouterDao;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.NicDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.vm.dao.NicExtraDhcpOptionDao;
import com.cloud.vm.dao.NicIpAliasDao;
import com.cloud.vm.dao.NicNetworkMapDao;
import com.cloud.vm.dao.NicNetworkMapVO;
import com.cloud.vm.dao.NicSecondaryIpDao;
import com.cloud.vm.dao.UserVmDao;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.framework.config.ConfigKey;

import junit.framework.TestCase;

/**
 * NetworkManagerImpl implements NetworkManager.
 */
@RunWith(JUnit4.class)
public class NetworkOrchestratorTest extends TestCase {

    NetworkOrchestrator testOrchestrator = Mockito.spy(new NetworkOrchestrator());

    private String guruName = "GuestNetworkGuru";
    private String dhcpProvider = "VirtualRouter";
    private NetworkGuru guru = mock(NetworkGuru.class);
    private NetworkExtensionElement networkExtensionElement;

    NetworkOfferingVO networkOffering = mock(NetworkOfferingVO.class);

    private static final long networkOfferingId = 1l;

    final String[] ip4Dns = {"5.5.5.5", "6.6.6.6"};
    final String[] ip6Dns = {"2001:4860:4860::5555", "2001:4860:4860::6666"};
    final String[] ip4AltDns = {"7.7.7.7", "8.8.8.8"};
    final String[] ip6AltDns = {"2001:4860:4860::7777", "2001:4860:4860::8888"};

    @Override
    @Before
    public void setUp() {
        // make class-scope mocks
        testOrchestrator._nicDao = mock(NicDao.class);
        testOrchestrator.nicDetailsDao = mock(NicDetailsDao.class);
        testOrchestrator._networksDao = mock(NetworkDao.class);
        testOrchestrator._networkModel = mock(NetworkModel.class);
        testOrchestrator._nicSecondaryIpDao = mock(NicSecondaryIpDao.class);
        testOrchestrator._ntwkSrvcDao = mock(NetworkServiceMapDao.class);
        testOrchestrator._nicIpAliasDao = mock(NicIpAliasDao.class);
        testOrchestrator._ipAddressDao = mock(IPAddressDao.class);
        testOrchestrator._vlanDao = mock(VlanDao.class);
        testOrchestrator._networkModel = mock(NetworkModel.class);
        testOrchestrator._nicExtraDhcpOptionDao = mock(NicExtraDhcpOptionDao.class);
        testOrchestrator.routerDao = mock(DomainRouterDao.class);
        testOrchestrator.routerNetworkDao = mock(RouterNetworkDao.class);
        testOrchestrator._vpcMgr = mock(VpcManager.class);
        testOrchestrator.routerJoinDao = mock(DomainRouterJoinDao.class);
        testOrchestrator._ipAddrMgr = mock(IpAddressManager.class);
        testOrchestrator._entityMgr = mock(EntityManager.class);
        testOrchestrator.extensionHelper = mock(ExtensionHelper.class);
        testOrchestrator._userVmDao = mock(UserVmDao.class);
        testOrchestrator._nicNetworkMapDao = mock(NicNetworkMapDao.class);
        networkExtensionElement = mock(NetworkExtensionElement.class);
        ReflectionTestUtils.setField(testOrchestrator, "networkExtensionElement", networkExtensionElement);
        testOrchestrator._vmDao = mock(VMInstanceDao.class);
        DhcpServiceProvider provider = mock(DhcpServiceProvider.class);

        Map<Network.Capability, String> capabilities = new HashMap<Network.Capability, String>();
        Map<Network.Service, Map<Network.Capability, String>> services = new HashMap<Network.Service, Map<Network.Capability, String>>();
        services.put(Network.Service.Dhcp, capabilities);
        when(provider.getCapabilities()).thenReturn(services);
        capabilities.put(Network.Capability.DhcpAccrossMultipleSubnets, "true");

        when(testOrchestrator._ntwkSrvcDao.getProviderForServiceInNetwork(ArgumentMatchers.anyLong(), ArgumentMatchers.eq(Service.Dhcp))).thenReturn(dhcpProvider);
        when(testOrchestrator._networkModel.getElementImplementingProvider(dhcpProvider)).thenReturn(provider);

        when(guru.getName()).thenReturn(guruName);
        List<NetworkGuru> networkGurus = new ArrayList<NetworkGuru>();
        networkGurus.add(guru);
        testOrchestrator.networkGurus = networkGurus;

        when(networkOffering.getGuestType()).thenReturn(GuestType.L2);
        when(networkOffering.getId()).thenReturn(networkOfferingId);
    }

    @Test
    public void testRemoveDhcpServiceWithNic() {
        // make local mocks
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);
        NetworkVO network = mock(NetworkVO.class);

        // make sure that release dhcp will be called
        when(vm.getType()).thenReturn(Type.User);
        when(testOrchestrator._networkModel.areServicesSupportedInNetwork(network.getId(), Service.Dhcp)).thenReturn(true);
        when(network.getTrafficType()).thenReturn(TrafficType.Guest);
        when(network.getGuestType()).thenReturn(GuestType.Shared);
        when(testOrchestrator._nicDao.listByNetworkIdTypeAndGatewayAndBroadcastUri(nic.getNetworkId(), VirtualMachine.Type.User, nic.getIPv4Gateway(), nic.getBroadcastUri()))
                .thenReturn(new ArrayList<NicVO>());

        when(network.getGuruName()).thenReturn(guruName);
        when(testOrchestrator._networksDao.findById(nic.getNetworkId())).thenReturn(network);

        testOrchestrator.removeNic(vm, nic);

        verify(nic, times(1)).setState(Nic.State.Deallocating);
        verify(testOrchestrator._networkModel, times(2)).getElementImplementingProvider(dhcpProvider);
        verify(testOrchestrator._ntwkSrvcDao, times(2)).getProviderForServiceInNetwork(network.getId(), Service.Dhcp);
        verify(testOrchestrator._networksDao, times(2)).findById(nic.getNetworkId());
    }
    @Test
    public void testDontRemoveDhcpServiceFromDomainRouter() {
        // make local mocks
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);
        NetworkVO network = mock(NetworkVO.class);

        // make sure that release dhcp won't be called
        when(vm.getType()).thenReturn(Type.DomainRouter);

        when(network.getGuruName()).thenReturn(guruName);
        when(testOrchestrator._networksDao.findById(nic.getNetworkId())).thenReturn(network);

        testOrchestrator.removeNic(vm, nic);

        verify(nic, times(1)).setState(Nic.State.Deallocating);
        verify(testOrchestrator._networkModel, never()).getElementImplementingProvider(dhcpProvider);
        verify(testOrchestrator._ntwkSrvcDao, never()).getProviderForServiceInNetwork(network.getId(), Service.Dhcp);
        verify(testOrchestrator._networksDao, times(1)).findById(nic.getNetworkId());
    }

    @Test
    public void removeNicCleansUpOrphanedNicNetworkMapAssociations() {
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);
        NetworkVO network = mock(NetworkVO.class);

        when(vm.getType()).thenReturn(Type.DomainRouter);
        when(nic.getId()).thenReturn(25L);
        when(network.getGuruName()).thenReturn(guruName);
        when(testOrchestrator._networksDao.findById(nic.getNetworkId())).thenReturn(network);
        NicNetworkMapVO association = new NicNetworkMapVO(25L, 210L, "10.1.1.50", null);
        when(testOrchestrator._nicNetworkMapDao.listByNicId(25L)).thenReturn(Collections.singletonList(association));

        testOrchestrator.removeNic(vm, nic);

        verify(testOrchestrator._nicNetworkMapDao).remove(association.getId());
    }

    @Test
    public void removeNicsCleansUpOrphanedNicNetworkMapAssociations() {
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);

        when(vm.getId()).thenReturn(13L);
        when(nic.getId()).thenReturn(25L);
        when(testOrchestrator._nicDao.listByVmId(13L)).thenReturn(Collections.singletonList(nic));
        NicNetworkMapVO association = new NicNetworkMapVO(25L, 210L, "10.1.1.50", null);
        when(testOrchestrator._nicNetworkMapDao.listByNicId(25L)).thenReturn(Collections.singletonList(association));

        testOrchestrator.removeNics(vm);

        verify(testOrchestrator._nicNetworkMapDao).remove(association.getId());
        verify(testOrchestrator._nicDao).remove(25L);
    }

    @Test
    public void removeNicsReleasesSharedIpAndRemovesDhcpEntryForAssociation() throws Exception {
        testOrchestrator.commandSetupHelper = mock(CommandSetupHelper.class);
        testOrchestrator.networkHelper = mock(NetworkHelper.class);

        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        when(vm.getId()).thenReturn(13L);
        when(vm.getType()).thenReturn(Type.User);

        NicVO nic = mock(NicVO.class);
        when(nic.getId()).thenReturn(25L);
        when(nic.getMacAddress()).thenReturn("02:01:01:82:00:01");
        when(testOrchestrator._nicDao.listByVmId(13L)).thenReturn(Collections.singletonList(nic));

        NicNetworkMapVO association = new NicNetworkMapVO(25L, 210L, "10.1.1.50", null);
        when(testOrchestrator._nicNetworkMapDao.listByNicId(25L)).thenReturn(Collections.singletonList(association));

        NetworkVO associatedNetwork = mock(NetworkVO.class);
        when(associatedNetwork.getId()).thenReturn(210L);
        when(associatedNetwork.getGuestType()).thenReturn(GuestType.Shared);
        when(testOrchestrator._networksDao.findById(210L)).thenReturn(associatedNetwork);

        IPAddressVO sharedIp = mock(IPAddressVO.class);
        when(sharedIp.getId()).thenReturn(99L);
        when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(210L, "10.1.1.50")).thenReturn(sharedIp);

        UserVmVO userVm = mock(UserVmVO.class);
        when(testOrchestrator._userVmDao.findById(13L)).thenReturn(userVm);

        DomainRouterVO router = mock(DomainRouterVO.class);
        when(router.getState()).thenReturn(VirtualMachine.State.Running);
        when(testOrchestrator.routerDao.findByNetwork(210L)).thenReturn(Collections.singletonList(router));

        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class);
                MockedStatic<UsageEventUtils> usageEventMocked = Mockito.mockStatic(UsageEventUtils.class)) {
            transactionMocked.when(() -> Transaction.execute(any(TransactionCallback.class))).thenAnswer(invocation -> {
                TransactionCallback<?> callback = invocation.getArgument(0);
                return callback.doInTransaction(null);
            });

            testOrchestrator.removeNics(vm);

            usageEventMocked.verify(() -> UsageEventUtils.publishNicNetworkOfferingUsageEvent(eq(EventTypes.EVENT_NETWORK_OFFERING_REMOVE),
                    anyLong(), anyLong(), anyLong(), any(), any(), eq(25L), eq(associatedNetwork), anyLong(), anyBoolean()));
        }

        verify(testOrchestrator._ipAddrMgr).markIpAsUnavailable(99L);
        verify(testOrchestrator._ipAddressDao).unassignIpAddress(99L);
        verify(testOrchestrator.commandSetupHelper).createDhcpEntryCommand(eq(router), eq(userVm), eq("02:01:01:82:00:01"),
                eq("10.1.1.50"), any(), any(), any(), eq(210L), eq(false), eq(true), any());
        verify(testOrchestrator.networkHelper).sendCommandsToRouter(eq(router), any());
        verify(testOrchestrator._nicNetworkMapDao).remove(association.getId());
    }

    @Test
    public void testDontRemoveDhcpServiceWhenNotProvided() {
        // make local mocks
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);
        NetworkVO network = mock(NetworkVO.class);

        // make sure that release dhcp will *not* be called
        when(vm.getType()).thenReturn(Type.User);
        when(testOrchestrator._networkModel.areServicesSupportedInNetwork(network.getId(), Service.Dhcp)).thenReturn(false);

        when(network.getGuruName()).thenReturn(guruName);
        when(testOrchestrator._networksDao.findById(nic.getNetworkId())).thenReturn(network);

        testOrchestrator.removeNic(vm, nic);

        verify(nic, times(1)).setState(Nic.State.Deallocating);
        verify(testOrchestrator._networkModel, never()).getElementImplementingProvider(dhcpProvider);
        verify(testOrchestrator._ntwkSrvcDao, never()).getProviderForServiceInNetwork(network.getId(), Service.Dhcp);
        verify(testOrchestrator._networksDao, times(1)).findById(nic.getNetworkId());
    }

    @Test
    public void testCheckL2OfferingServicesEmptyServices() {
        when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(new ArrayList<>());
        when(testOrchestrator._networkModel.areServicesSupportedByNetworkOffering(networkOfferingId, Service.UserData)).thenReturn(false);
        testOrchestrator.checkL2OfferingServices(networkOffering);
    }

    @Test
    public void testCheckL2OfferingServicesUserDataOnly() {
        when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(Arrays.asList(Service.UserData));
        when(testOrchestrator._networkModel.areServicesSupportedByNetworkOffering(networkOfferingId, Service.UserData)).thenReturn(true);
        testOrchestrator.checkL2OfferingServices(networkOffering);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testCheckL2OfferingServicesMultipleServicesIncludingUserData() {
        when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(Arrays.asList(Service.UserData, Service.Dhcp));
        when(testOrchestrator._networkModel.areServicesSupportedByNetworkOffering(networkOfferingId, Service.UserData)).thenReturn(true);
        testOrchestrator.checkL2OfferingServices(networkOffering);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testCheckL2OfferingServicesMultipleServicesNotIncludingUserData() {
        when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(Arrays.asList(Service.Dns, Service.Dhcp));
        when(testOrchestrator._networkModel.areServicesSupportedByNetworkOffering(networkOfferingId, Service.UserData)).thenReturn(false);
        testOrchestrator.checkL2OfferingServices(networkOffering);
    }

    @Test
    public void testConfigureNicProfileBasedOnRequestedIpTestMacNull() {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, "192.168.100.1", "255.255.255.0", "00-88-14-4D-4C-FB",
                requestedNicProfile, null, "192.168.100.150");

        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);

        verifyAndAssert("192.168.100.150", "192.168.100.1", "255.255.255.0", nicProfile, 1, 1);
    }

    @Test
    public void testConfigureNicProfileBasedOnRequestedIpTestNicProfileMacNotNull() {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, "192.168.100.1", "255.255.255.0", "00-88-14-4D-4C-FB",
                requestedNicProfile, "00-88-14-4D-4C-FB", "192.168.100.150");

        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);

        verifyAndAssert("192.168.100.150", "192.168.100.1", "255.255.255.0", nicProfile, 1, 0);
    }

    @Test
    public void testConfigureNicProfileBasedOnRequestedIpTestRequestedIpNull() {
        testConfigureNicProfileBasedOnRequestedIpTestRequestedIp(null);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestRequestedIpIsBlank() {
        testConfigureNicProfileBasedOnRequestedIpTestRequestedIp("");
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestRequestedIpIsNotValid() {
        testConfigureNicProfileBasedOnRequestedIpTestRequestedIp("123");
    }

    private void testConfigureNicProfileBasedOnRequestedIpTestRequestedIp(String requestedIpv4Address) {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, "192.168.100.1", "255.255.255.0", "00-88-14-4D-4C-FB",
                requestedNicProfile, null, requestedIpv4Address);
        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);

        verifyAndAssert(null, null, null, nicProfile, 0, 0);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestGatewayIsBlank() {
        testConfigureNicProfileBasedOnRequestedIpTestGateway("");
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestGatewayIsNotValid() {
        testConfigureNicProfileBasedOnRequestedIpTestGateway("123");
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestGatewayIsNull() {
        testConfigureNicProfileBasedOnRequestedIpTestGateway(null);
    }

    private void testConfigureNicProfileBasedOnRequestedIpTestGateway(String ipv4Gateway) {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, ipv4Gateway, "255.255.255.0", "00-88-14-4D-4C-FB",
                requestedNicProfile, "00-88-14-4D-4C-FB", "192.168.100.150");
        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);
        verifyAndAssert(null, null, null, nicProfile, 1, 0);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestNetmaskIsNull() {
        testConfigureNicProfileBasedOnRequestedIpTestNetmask(null);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestNetmaskIsBlank() {
        testConfigureNicProfileBasedOnRequestedIpTestNetmask("");
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestNetmaskIsNotValid() {
        testConfigureNicProfileBasedOnRequestedIpTestNetmask("123");
    }

    private void testConfigureNicProfileBasedOnRequestedIpTestNetmask(String ipv4Netmask) {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, "192.168.100.1", ipv4Netmask, "00-88-14-4D-4C-FB",
                requestedNicProfile, "00-88-14-4D-4C-FB", "192.168.100.150");
        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);
        verifyAndAssert(null, null, null, nicProfile, 1, 0);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testConfigureNicProfileBasedOnRequestedIpTestIPAddressVONull() {
        Network network = mock(Network.class);
        NicProfile requestedNicProfile = new NicProfile();
        NicProfile nicProfile = Mockito.spy(new NicProfile());

        configureTestConfigureNicProfileBasedOnRequestedIpTests(nicProfile, 0l, false, IPAddressVO.State.Free, "192.168.100.1", "255.255.255.0", "00-88-14-4D-4C-FB",
                requestedNicProfile, "00-88-14-4D-4C-FB", "192.168.100.150");
        when(testOrchestrator._vlanDao.findByNetworkIdAndIpv4(Mockito.anyLong(), Mockito.anyString())).thenReturn(null);

        testOrchestrator.configureNicProfileBasedOnRequestedIp(requestedNicProfile, nicProfile, network);
        verifyAndAssert(null, null, null, nicProfile, 0, 0);
    }

    private void configureTestConfigureNicProfileBasedOnRequestedIpTests(NicProfile nicProfile, long ipvoId, boolean ipVoIsNull, IPAddressVO.State state, String vlanGateway,
            String vlanNetmask, String macAddress, NicProfile requestedNicProfile, String nicProfileMacAddress, String requestedIpv4Address) {
        IPAddressVO ipVoSpy = Mockito.spy(new IPAddressVO(new Ip("192.168.100.100"), 0l, 0l, 0l, true));
        ipVoSpy.setState(state);

        requestedNicProfile.setRequestedIPv4(requestedIpv4Address);
        nicProfile.setMacAddress(nicProfileMacAddress);

        when(ipVoSpy.getId()).thenReturn(ipvoId);
        when(ipVoSpy.getState()).thenReturn(state);

        if (ipVoIsNull) {
            when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(Mockito.anyLong(), Mockito.anyString())).thenReturn(ipVoSpy);
        } else {
            when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(Mockito.anyLong(), Mockito.anyString())).thenReturn(ipVoSpy);
        }

        VlanVO vlanSpy = Mockito.spy(new VlanVO(Vlan.VlanType.DirectAttached, "vlanTag", vlanGateway, vlanNetmask, 0l, "192.168.100.100 - 192.168.100.200", 0l, 0l,
                "ip6Gateway", "ip6Cidr", "ip6Range"));

        Mockito.doReturn(0l).when(vlanSpy).getId();
        when(testOrchestrator._vlanDao.findByNetworkIdAndIpv4(Mockito.anyLong(), Mockito.anyString())).thenReturn(vlanSpy);
        when(testOrchestrator._ipAddressDao.acquireInLockTable(Mockito.anyLong())).thenReturn(ipVoSpy);
        when(testOrchestrator._ipAddressDao.update(Mockito.anyLong(), Mockito.any(IPAddressVO.class))).thenReturn(true);
        when(testOrchestrator._ipAddressDao.releaseFromLockTable(Mockito.anyLong())).thenReturn(true);
        when(testOrchestrator._networkModel.isMACUnique(Mockito.anyString(), Mockito.anyLong())).thenReturn(true);
        try {
            when(testOrchestrator._networkModel.getNextAvailableMacAddressInNetwork(Mockito.anyLong())).thenReturn(macAddress);
        } catch (InsufficientAddressCapacityException e) {
            e.printStackTrace();
        }
    }

    private void verifyAndAssert(String requestedIpv4Address, String ipv4Gateway, String ipv4Netmask, NicProfile nicProfile, int acquireLockAndCheckIfIpv4IsFreeTimes,
            int nextMacAddressTimes) {
        verify(testOrchestrator, times(acquireLockAndCheckIfIpv4IsFreeTimes)).acquireLockAndCheckIfIpv4IsFree(Mockito.any(Network.class), Mockito.anyString());
        try {
            verify(testOrchestrator._networkModel, times(nextMacAddressTimes)).getNextAvailableMacAddressInNetwork(Mockito.anyLong());
        } catch (InsufficientAddressCapacityException e) {
            e.printStackTrace();
        }

        assertEquals(requestedIpv4Address, nicProfile.getIPv4Address());
        assertEquals(ipv4Gateway, nicProfile.getIPv4Gateway());
        assertEquals(ipv4Netmask, nicProfile.getIPv4Netmask());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testAcquireLockAndCheckIfIpv4IsFreeTestIpvoNull() {
        executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State.Free, true, 1, 0, 0, 0, 0);
    }

    @Test
    public void testAcquireLockAndCheckIfIpv4IsFreeTestExpectedFlow() {
        executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State.Free, false, 1, 1, 1, 1, 1);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testAcquireLockAndCheckIfIpv4IsFreeTestAllocatedIp() {
        executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State.Allocated, false, 1, 1, 1, 0, 1);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testAcquireLockAndCheckIfIpv4IsFreeTestAllocatingIp() {
        executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State.Allocating, false, 1, 1, 1, 0, 1);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testAcquireLockAndCheckIfIpv4IsFreeTestReleasingIp() {
        executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State.Releasing, false, 1, 1, 1, 0, 1);
    }

    private void executeTestAcquireLockAndCheckIfIpv4IsFree(IPAddressVO.State state, boolean isIPAddressVONull, int findByIpTimes, int acquireLockTimes, int releaseFromLockTimes,
            int updateTimes, int validateTimes) {
        Network network = Mockito.spy(new NetworkVO());
        IPAddressVO ipVoSpy = Mockito.spy(new IPAddressVO(new Ip("192.168.100.100"), 0l, 0l, 0l, true));
        ipVoSpy.setState(state);
        ipVoSpy.setState(state);
        if (isIPAddressVONull) {
            when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(Mockito.anyLong(), Mockito.anyString())).thenReturn(null);
        } else {
            when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(Mockito.anyLong(), Mockito.anyString())).thenReturn(ipVoSpy);
        }
        when(testOrchestrator._ipAddressDao.acquireInLockTable(Mockito.anyLong())).thenReturn(ipVoSpy);
        when(testOrchestrator._ipAddressDao.releaseFromLockTable(Mockito.anyLong())).thenReturn(true);
        when(testOrchestrator._ipAddressDao.update(Mockito.anyLong(), Mockito.any(IPAddressVO.class))).thenReturn(true);

        testOrchestrator.acquireLockAndCheckIfIpv4IsFree(network, "192.168.100.150");

        verify(testOrchestrator._ipAddressDao, Mockito.times(findByIpTimes)).findByIpAndSourceNetworkId(Mockito.anyLong(), Mockito.anyString());
        verify(testOrchestrator._ipAddressDao, Mockito.times(acquireLockTimes)).acquireInLockTable(Mockito.anyLong());
        verify(testOrchestrator._ipAddressDao, Mockito.times(releaseFromLockTimes)).releaseFromLockTable(Mockito.anyLong());
        verify(testOrchestrator._ipAddressDao, Mockito.times(updateTimes)).update(Mockito.anyLong(), Mockito.any(IPAddressVO.class));
        verify(testOrchestrator, Mockito.times(validateTimes)).validateLockedRequestedIp(Mockito.any(IPAddressVO.class), Mockito.any(IPAddressVO.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateLockedRequestedIpTestNullLockedIp() {
        IPAddressVO ipVoSpy = Mockito.spy(new IPAddressVO(new Ip("192.168.100.100"), 0l, 0l, 0l, true));
        testOrchestrator.validateLockedRequestedIp(ipVoSpy, null);
    }

    @Test
    public void validateLockedRequestedIpTestNotFreeLockedIp() {
        IPAddressVO ipVoSpy = Mockito.spy(new IPAddressVO(new Ip("192.168.100.100"), 0l, 0l, 0l, true));
        State[] states = State.values();
        for(int i=0; i < states.length;i++) {
            boolean expectedException = false;
            if (states[i] == State.Free) {
                continue;
            }
            IPAddressVO lockedIp = ipVoSpy;
            lockedIp.setState(states[i]);
            try {
                testOrchestrator.validateLockedRequestedIp(ipVoSpy, lockedIp);
            } catch (InvalidParameterValueException e) {
                expectedException = true;
            }
            Assert.assertTrue(expectedException);
        }
    }

    @Test
    public void validateLockedRequestedIpTestFreeAndNotNullIp() {
        IPAddressVO ipVoSpy = Mockito.spy(new IPAddressVO(new Ip("192.168.100.100"), 0l, 0l, 0l, true));
        IPAddressVO lockedIp = ipVoSpy;
        lockedIp.setState(State.Free);
        testOrchestrator.validateLockedRequestedIp(ipVoSpy, lockedIp);
    }

    @Test
    public void testDontReleaseNicWhenPreserveNicsSettingEnabled() {
        VirtualMachineProfile vm = mock(VirtualMachineProfile.class);
        NicVO nic = mock(NicVO.class);
        NetworkVO network = mock(NetworkVO.class);

        when(vm.getType()).thenReturn(Type.User);
        when(network.getGuruName()).thenReturn(guruName);
        when(testOrchestrator._networksDao.findById(nic.getNetworkId())).thenReturn(network);

        Long nicId = 1L;
        when(nic.getId()).thenReturn(nicId);
        when(vm.getParameter(VirtualMachineProfile.Param.PreserveNics)).thenReturn(true);

        testOrchestrator.removeNic(vm, nic);

        verify(nic, never()).setState(Nic.State.Deallocating);
        verify(testOrchestrator._nicDao, never()).remove(nicId);
    }

    public void encodeVlanIdIntoBroadcastUriTestVxlan() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("123", "VXLAN", "vxlan", "vxlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestVlan() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("123", "VLAN", "vlan", "vlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestEmpty() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("123", "", "vlan", "vlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestNull() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("123", null, "vlan", "vlan://123");
    }

    @Test(expected = CloudRuntimeException.class)
    public void encodeVlanIdIntoBroadcastUriTestEmptyVlanId() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("", "vxlan", "vlan", "vlan://123");
    }

    @Test(expected = CloudRuntimeException.class)
    public void encodeVlanIdIntoBroadcastUriTestNullVlanId() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest(null, "vlan", "vlan", "vlan://123");
    }

    @Test(expected = CloudRuntimeException.class)
    public void encodeVlanIdIntoBroadcastUriTestBlankVlanId() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest(" ", "vlan", "vlan", "vlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestNullVlanIdWithSchema() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("vlan://123", "vlan", "vlan", "vlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestNullVlanIdWithSchemaIsolationVxlan() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("vlan://123", "vxlan", "vlan", "vlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestNullVxlanIdWithSchema() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("vxlan://123", "vxlan", "vxlan", "vxlan://123");
    }

    @Test
    public void encodeVlanIdIntoBroadcastUriTestNullVxlanIdWithSchemaIsolationVlan() {
        encodeVlanIdIntoBroadcastUriPrepareAndTest("vxlan://123", "vlan", "vxlan", "vxlan://123");
    }

    @Test(expected = InvalidParameterValueException.class)
    public void encodeVlanIdIntoBroadcastUriTestNullNetwork() {
        URI resultUri = testOrchestrator.encodeVlanIdIntoBroadcastUri("vxlan://123", null);
    }

    private void encodeVlanIdIntoBroadcastUriPrepareAndTest(String vlanId, String isolationMethod, String expectedIsolation, String expectedUri) {
        PhysicalNetworkVO physicalNetwork = new PhysicalNetworkVO();
        List<String> isolationMethods = new ArrayList<>();
        isolationMethods.add(isolationMethod);
        physicalNetwork.setIsolationMethods(isolationMethods);

        URI resultUri = testOrchestrator.encodeVlanIdIntoBroadcastUri(vlanId, physicalNetwork);

        Assert.assertEquals(expectedIsolation, resultUri.getScheme());
        Assert.assertEquals(expectedUri, resultUri.toString());
    }

    private NicVO preparedNicVO;

    private NicProfile prepareMocksAndRunPrepareNic(VirtualMachine.Type vmType, boolean isDefaultNic, boolean isVpcRouter, boolean routerResourceHasCustomDns) {
        Hypervisor.HypervisorType hypervisorType = Hypervisor.HypervisorType.KVM;
        Long nicId = 1L;
        Long vmId = 1L;
        Long networkId = 1L;
        Integer networkRate = 200;
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getId()).thenReturn(networkId);
        Mockito.when(network.getGuruName()).thenReturn(GuestNetworkGuru.class.getSimpleName());
        Mockito.when(network.getDns1()).thenReturn(ip4Dns[0]);
        Mockito.when(network.getDns2()).thenReturn(ip4Dns[1]);
        Mockito.when(network.getIp6Dns1()).thenReturn(ip6Dns[0]);
        Mockito.when(network.getIp6Dns2()).thenReturn(ip6Dns[1]);
        Mockito.when(testOrchestrator._networkModel.getNetworkRate(networkId, vmId)).thenReturn(networkRate);
        NicVO nicVO = Mockito.mock(NicVO.class);
        preparedNicVO = nicVO;
        Mockito.when(nicVO.isDefaultNic()).thenReturn(isDefaultNic);
        Mockito.when(testOrchestrator._nicDao.findById(nicId)).thenReturn(nicVO);
        Mockito.when(testOrchestrator._nicDao.update(nicId, nicVO)).thenReturn(true);
        Mockito.when(testOrchestrator._networkModel.isSecurityGroupSupportedInNetwork(network)).thenReturn(false);
        Mockito.when(testOrchestrator._networkModel.getNetworkTag(hypervisorType, network)).thenReturn(null);
        Mockito.when(testOrchestrator._ntwkSrvcDao.getDistinctProviders(networkId)).thenReturn(new ArrayList<>());
        testOrchestrator.networkElements = new ArrayList<>();
        Mockito.when(testOrchestrator._nicExtraDhcpOptionDao.listByNicId(nicId)).thenReturn(new ArrayList<>());
        Mockito.when(testOrchestrator._ntwkSrvcDao.areServicesSupportedInNetwork(networkId, Service.Dhcp)).thenReturn(false);
        VirtualMachineProfile virtualMachineProfile = Mockito.mock(VirtualMachineProfile.class);
        Mockito.when(virtualMachineProfile.getType()).thenReturn(vmType);
        Mockito.when(virtualMachineProfile.getId()).thenReturn(vmId);
        DeployDestination deployDestination = Mockito.mock(DeployDestination.class);
        ReservationContext reservationContext = Mockito.mock(ReservationContext.class);
        Mockito.doAnswer((org.mockito.stubbing.Answer<Void>) invocation -> {
            NicProfile nicProfile = (NicProfile) invocation.getArguments()[0];
            Network ntwk = (Network) invocation.getArguments()[1];
            nicProfile.setIPv4Dns1(ntwk.getDns1());
            nicProfile.setIPv4Dns2(ntwk.getDns2());
            nicProfile.setIPv6Dns1(ntwk.getIp6Dns1());
            nicProfile.setIPv6Dns2(ntwk.getIp6Dns2());
            return null;
        }).when(guru).updateNicProfile(Mockito.any(NicProfile.class), Mockito.any(Network.class));
        DomainRouterVO routerVO = Mockito.mock(DomainRouterVO.class);
        if (isVpcRouter) {
            Long vpcId = 1L;
            Mockito.when(routerVO.getVpcId()).thenReturn(vpcId);
            VpcVO vpcVO = Mockito.mock(VpcVO.class);
            if (routerResourceHasCustomDns) {
                Mockito.when(vpcVO.getIp4Dns1()).thenReturn(ip4AltDns[0]);
                Mockito.when(vpcVO.getIp4Dns2()).thenReturn(ip4AltDns[1]);
                Mockito.when(vpcVO.getIp6Dns1()).thenReturn(ip6AltDns[0]);
                Mockito.when(vpcVO.getIp6Dns2()).thenReturn(ip6AltDns[1]);
            } else {
                Mockito.when(vpcVO.getIp4Dns1()).thenReturn(null);
                Mockito.when(vpcVO.getIp6Dns1()).thenReturn(null);
            }
            Mockito.when(testOrchestrator._vpcMgr.getActiveVpc(vpcId)).thenReturn(vpcVO);
        } else {
            Mockito.when(routerVO.getVpcId()).thenReturn(null);
            Long routerNetworkId = 2L;
            NetworkVO routerNetworkVO = Mockito.mock(NetworkVO.class);
            if (routerResourceHasCustomDns) {
                Mockito.when(routerNetworkVO.getDns1()).thenReturn(ip4AltDns[0]);
                Mockito.when(routerNetworkVO.getDns2()).thenReturn(ip4AltDns[1]);
                Mockito.when(routerNetworkVO.getIp6Dns1()).thenReturn(ip6AltDns[0]);
                Mockito.when(routerNetworkVO.getIp6Dns2()).thenReturn(ip6AltDns[1]);
            } else {
                Mockito.when(routerNetworkVO.getDns1()).thenReturn(null);
                Mockito.when(routerNetworkVO.getIp6Dns1()).thenReturn(null);
            }
            Mockito.when(testOrchestrator.routerNetworkDao.getRouterNetworks(vmId)).thenReturn(List.of(routerNetworkId));
            Mockito.when(testOrchestrator._networksDao.findById(routerNetworkId)).thenReturn(routerNetworkVO);
        }
        Mockito.when(testOrchestrator.routerDao.findById(vmId)).thenReturn(routerVO);
        NicProfile profile = null;
        try {
            profile = testOrchestrator.prepareNic(virtualMachineProfile, deployDestination, reservationContext, nicId, network);
        } catch (InsufficientCapacityException | ResourceUnavailableException e) {
            Assert.fail(String.format("Failure with exception %s", e.getMessage()));
        }
        return profile;
    }

    @Test
    public void testPrepareNicStoresNetworkRateOnUserVmNic() {
        prepareMocksAndRunPrepareNic(Type.User, true, false, false);

        Mockito.verify(preparedNicVO).setNetworkRate(200);
    }

    @Test
    public void testPrepareNicStoresNetworkRateOnVpcRouterNic() {
        prepareMocksAndRunPrepareNic(Type.DomainRouter, true, true, true);

        Mockito.verify(preparedNicVO).setNetworkRate(200);
    }

    @Test
    public void testSaveNetworkRateInDetailsStoresOfferingRate() {
        final NetworkDetailsDao networkDetailsDao = mock(NetworkDetailsDao.class);
        final ConfigurationManager configMgr = mock(ConfigurationManager.class);
        testOrchestrator.networkDetailsDao = networkDetailsDao;
        testOrchestrator._configMgr = configMgr;
        Mockito.when(configMgr.getNetworkOfferingNetworkRate(networkOfferingId, 7L)).thenReturn(300);

        ReflectionTestUtils.invokeMethod(testOrchestrator, "saveNetworkRateInDetails", 11L, networkOffering, 7L);

        Mockito.verify(networkDetailsDao).addDetail(11L, ApiConstants.NETWORKRATE, "300", true);
    }

    @Test
    public void testSaveNetworkRateInDetailsStoresUnlimitedRate() {
        final NetworkDetailsDao networkDetailsDao = mock(NetworkDetailsDao.class);
        final ConfigurationManager configMgr = mock(ConfigurationManager.class);
        testOrchestrator.networkDetailsDao = networkDetailsDao;
        testOrchestrator._configMgr = configMgr;
        Mockito.when(configMgr.getNetworkOfferingNetworkRate(networkOfferingId, 7L)).thenReturn(-1);

        ReflectionTestUtils.invokeMethod(testOrchestrator, "saveNetworkRateInDetails", 11L, networkOffering, 7L);

        Mockito.verify(networkDetailsDao).addDetail(11L, ApiConstants.NETWORKRATE, "-1", true);
    }

    @Test
    public void testPrepareNicUserVm() {
        NicProfile profile = prepareMocksAndRunPrepareNic(Type.User, false, false, false);
        Assert.assertNotNull(profile);
        Assert.assertEquals(ip4Dns[0], profile.getIPv4Dns1());
        Assert.assertEquals(ip4Dns[1], profile.getIPv4Dns2());
        Assert.assertEquals(ip6Dns[0], profile.getIPv6Dns1());
        Assert.assertEquals(ip6Dns[1], profile.getIPv6Dns2());
        verify(testOrchestrator.nicDetailsDao).removeDetail(ArgumentMatchers.anyLong(), ArgumentMatchers.eq(NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI));
    }

    @Test
    public void removeNicsClearsTheSavedBroadcastUriOfEveryRemovedNic() {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        NicVO first = mockNic(61L, 601L, Nic.State.Allocated);
        NicVO second = mockNic(62L, 602L, Nic.State.Allocated);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(first, second));

        testOrchestrator.removeNics(vmProfile);

        verify(testOrchestrator.nicDetailsDao).removeDetail(61L, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI);
        verify(testOrchestrator.nicDetailsDao).removeDetail(62L, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI);
        verify(testOrchestrator._nicDao).remove(61L);
        verify(testOrchestrator._nicDao).remove(62L);
    }

    @Test
    public void saveReleasedBroadcastUriStoresTheUriOfTheReleasedNic() {
        NicVO nic = mock(NicVO.class);
        when(nic.getId()).thenReturn(51L);
        when(nic.getBroadcastUri()).thenReturn(URI.create("vlan://100"));

        testOrchestrator.saveReleasedBroadcastUri(nic);

        verify(testOrchestrator.nicDetailsDao).addDetail(51L, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI, "vlan://100", false);
        verify(testOrchestrator.nicDetailsDao, never()).removeDetail(ArgumentMatchers.anyLong(), ArgumentMatchers.anyString());
    }

    @Test
    public void saveReleasedBroadcastUriClearsAStaleUriWhenTheReleasedNicHasNone() {
        NicVO nic = mock(NicVO.class);
        when(nic.getId()).thenReturn(52L);
        when(nic.getBroadcastUri()).thenReturn(null);

        testOrchestrator.saveReleasedBroadcastUri(nic);

        verify(testOrchestrator.nicDetailsDao).removeDetail(52L, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI);
        verify(testOrchestrator.nicDetailsDao, never()).addDetail(ArgumentMatchers.anyLong(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), ArgumentMatchers.anyBoolean());
    }

    @Test
    public void testPrepareNicVpcRouterVm() {
        NicProfile profile = prepareMocksAndRunPrepareNic(Type.DomainRouter, true, true, true);
        Assert.assertNotNull(profile);
        Assert.assertEquals(ip4AltDns[0], profile.getIPv4Dns1());
        Assert.assertEquals(ip4AltDns[1], profile.getIPv4Dns2());
        Assert.assertEquals(ip6AltDns[0], profile.getIPv6Dns1());
        Assert.assertEquals(ip6AltDns[1], profile.getIPv6Dns2());
    }

    @Test
    public void testPrepareNicVpcRouterNoDnsVm() {
        NicProfile profile = prepareMocksAndRunPrepareNic(Type.DomainRouter, true, true, false);
        Assert.assertNotNull(profile);
        Assert.assertEquals(ip4Dns[0], profile.getIPv4Dns1());
        Assert.assertEquals(ip4Dns[1], profile.getIPv4Dns2());
        Assert.assertEquals(ip6Dns[0], profile.getIPv6Dns1());
        Assert.assertEquals(ip6Dns[1], profile.getIPv6Dns2());
    }

    @Test
    public void testPrepareNicNetworkRouterVm() {
        NicProfile profile = prepareMocksAndRunPrepareNic(Type.DomainRouter, true, false, true);
        Assert.assertNotNull(profile);
        Assert.assertEquals(ip4AltDns[0], profile.getIPv4Dns1());
        Assert.assertEquals(ip4AltDns[1], profile.getIPv4Dns2());
        Assert.assertEquals(ip6AltDns[0], profile.getIPv6Dns1());
        Assert.assertEquals(ip6AltDns[1], profile.getIPv6Dns2());
    }

    @Test
    public void testPrepareNicNetworkRouterNoDnsVm() {
        NicProfile profile = prepareMocksAndRunPrepareNic(Type.DomainRouter, true, false, false);
        Assert.assertNotNull(profile);
        Assert.assertEquals(ip4Dns[0], profile.getIPv4Dns1());
        Assert.assertEquals(ip4Dns[1], profile.getIPv4Dns2());
        Assert.assertEquals(ip6Dns[0], profile.getIPv6Dns1());
        Assert.assertEquals(ip6Dns[1], profile.getIPv6Dns2());
    }

    @Test
    public void testGetNetworkGatewayAndNetmaskForNicImportAdvancedZone() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        String ipAddress = "10.1.1.10";

        String networkGateway = "10.1.1.1";
        String networkNetmask = "255.255.255.0";
        String networkCidr = "10.1.1.0/24";
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Advanced);
        Mockito.when(network.getGateway()).thenReturn(networkGateway);
        Mockito.when(network.getCidr()).thenReturn(networkCidr);
        Pair<String, String> pair = testOrchestrator.getNetworkGatewayAndNetmaskForNicImport(network, dataCenter, ipAddress);
        Assert.assertNotNull(pair);
        Assert.assertEquals(networkGateway, pair.first());
        Assert.assertEquals(networkNetmask, pair.second());
    }

    @Test
    public void testGetNetworkGatewayAndNetmaskForNicImportBasicZone() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        IPAddressVO ipAddressVO = Mockito.mock(IPAddressVO.class);
        String ipAddress = "172.1.1.10";

        String defaultNetworkGateway = "172.1.1.1";
        String defaultNetworkNetmask = "255.255.255.0";
        VlanVO vlan = Mockito.mock(VlanVO.class);
        Mockito.when(vlan.getVlanGateway()).thenReturn(defaultNetworkGateway);
        Mockito.when(vlan.getVlanNetmask()).thenReturn(defaultNetworkNetmask);
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Basic);
        Mockito.when(ipAddressVO.getVlanId()).thenReturn(1L);
        Mockito.when(testOrchestrator._vlanDao.findById(1L)).thenReturn(vlan);
        Mockito.when(testOrchestrator._ipAddressDao.findByIp(ipAddress)).thenReturn(ipAddressVO);
        Pair<String, String> pair = testOrchestrator.getNetworkGatewayAndNetmaskForNicImport(network, dataCenter, ipAddress);
        Assert.assertNotNull(pair);
        Assert.assertEquals(defaultNetworkGateway, pair.first());
        Assert.assertEquals(defaultNetworkNetmask, pair.second());
    }

    @Test
    public void testGetGuestIpForNicImportL2Network() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.L2);
        Assert.assertNull(testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses));
    }

    @Test
    public void testGetGuestIpForNicImportAdvancedZone() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Isolated);
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Advanced);
        String ipAddress = "10.1.10.10";
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(ipAddress);
        Mockito.when(testOrchestrator._ipAddrMgr.acquireGuestIpAddress(network, ipAddress)).thenReturn(ipAddress);
        String guestIp = testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses);
        Assert.assertEquals(ipAddress, guestIp);
    }

    @Test
    public void testGetGuestIpForNicImportBasicZoneAutomaticIP() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Shared);
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Basic);
        long networkId = 1L;
        long dataCenterId = 1L;
        String freeIp = "172.10.10.10";
        IPAddressVO ipAddressVO = Mockito.mock(IPAddressVO.class);
        Ip ip = mock(Ip.class);
        Mockito.when(ip.addr()).thenReturn(freeIp);
        Mockito.when(ipAddressVO.getAddress()).thenReturn(ip);
        Mockito.when(ipAddressVO.getState()).thenReturn(State.Free);
        Mockito.when(network.getId()).thenReturn(networkId);
        Mockito.when(dataCenter.getId()).thenReturn(dataCenterId);
        Mockito.when(testOrchestrator._ipAddressDao.findBySourceNetworkIdAndDatacenterIdAndState(networkId, dataCenterId, State.Free)).thenReturn(ipAddressVO);
        String ipAddress = testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses);
        Assert.assertEquals(freeIp, ipAddress);
    }

    @Test
    public void testGetGuestIpForNicImportBasicZoneManualIP() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Shared);
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Basic);
        long networkId = 1L;
        long dataCenterId = 1L;
        String requestedIp = "172.10.10.10";
        IPAddressVO ipAddressVO = Mockito.mock(IPAddressVO.class);
        Ip ip = mock(Ip.class);
        Mockito.when(ip.addr()).thenReturn(requestedIp);
        Mockito.when(ipAddressVO.getAddress()).thenReturn(ip);
        Mockito.when(ipAddressVO.getState()).thenReturn(State.Free);
        Mockito.when(network.getId()).thenReturn(networkId);
        Mockito.when(dataCenter.getId()).thenReturn(dataCenterId);
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(requestedIp);
        Mockito.when(testOrchestrator._ipAddressDao.findByIpAndSourceNetworkId(networkId, requestedIp)).thenReturn(ipAddressVO);
        String ipAddress = testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses);
        Assert.assertEquals(requestedIp, ipAddress);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testGetGuestIpForNicImportBasicUsedIP() {
        Network network = Mockito.mock(Network.class);
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Shared);
        Mockito.when(dataCenter.getNetworkType()).thenReturn(DataCenter.NetworkType.Basic);
        long networkId = 1L;
        long dataCenterId = 1L;
        String requestedIp = "172.10.10.10";
        IPAddressVO ipAddressVO = Mockito.mock(IPAddressVO.class);
        Ip ip = mock(Ip.class);
        Mockito.when(ip.addr()).thenReturn(requestedIp);
        Mockito.when(ipAddressVO.getAddress()).thenReturn(ip);
        Mockito.when(ipAddressVO.getState()).thenReturn(State.Allocated);
        Mockito.when(network.getId()).thenReturn(networkId);
        Mockito.when(dataCenter.getId()).thenReturn(dataCenterId);
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(requestedIp);
        Mockito.when(testOrchestrator._ipAddressDao.findByIp(requestedIp)).thenReturn(ipAddressVO);
        testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses);
    }

    @Test
    public void testShutdownNetworkAcquireLockFailed() {
        ReservationContext reservationContext = Mockito.mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        long networkId = 1;
        when(testOrchestrator._networksDao.acquireInLockTable(Mockito.anyLong(), Mockito.anyInt())).thenReturn(null);

        boolean shutdownNetworkStatus = testOrchestrator.shutdownNetwork(networkId, reservationContext, false);
        Assert.assertFalse(shutdownNetworkStatus);

        verify(testOrchestrator._networksDao, times(1)).acquireInLockTable(networkId, NetworkLockTimeout.value());
    }

    @Test
    public void testShutdownNetworkInAllocatedState() {
        ReservationContext reservationContext = Mockito.mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        long networkId = 1;
        when(testOrchestrator._networksDao.acquireInLockTable(Mockito.anyLong(), Mockito.anyInt())).thenReturn(network);
        when(network.getId()).thenReturn(networkId);
        when(network.getState()).thenReturn(Network.State.Allocated);

        boolean shutdownNetworkStatus = testOrchestrator.shutdownNetwork(networkId, reservationContext, false);
        Assert.assertTrue(shutdownNetworkStatus);

        verify(network, times(1)).getState();
        verify(testOrchestrator._networksDao, times(1)).acquireInLockTable(networkId, NetworkLockTimeout.value());
        verify(testOrchestrator._networksDao, times(1)).releaseFromLockTable(networkId);
    }

    @Test
    public void testShutdownNetworkInImplementingState() {
        ReservationContext reservationContext = Mockito.mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        long networkId = 1;
        when(testOrchestrator._networksDao.acquireInLockTable(Mockito.anyLong(), Mockito.anyInt())).thenReturn(network);
        when(network.getId()).thenReturn(networkId);
        when(network.getState()).thenReturn(Network.State.Implementing);

        boolean shutdownNetworkStatus = testOrchestrator.shutdownNetwork(networkId, reservationContext, false);
        Assert.assertFalse(shutdownNetworkStatus);

        verify(network).getState();
        verify(testOrchestrator._networksDao, times(1)).acquireInLockTable(networkId, NetworkLockTimeout.value());
        verify(testOrchestrator._networksDao, times(1)).releaseFromLockTable(networkId);
    }

    @Test(expected = InsufficientVirtualNetworkCapacityException.class)
    public void testImportNicAcquireGuestIPFailed() throws Exception {
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        VirtualMachine vm = mock(VirtualMachine.class);
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Isolated);
        Mockito.when(network.getNetworkOfferingId()).thenReturn(networkOfferingId);
        long dataCenterId = 1L;
        Mockito.when(network.getDataCenterId()).thenReturn(dataCenterId);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        String ipAddress = "10.1.10.10";
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(ipAddress);
        Mockito.when(testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses)).thenReturn(null);
        Mockito.when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(Arrays.asList(Service.Dns, Service.Dhcp));
        String macAddress = "02:01:01:82:00:01";
        int deviceId = 0;
        testOrchestrator.importNic(macAddress, deviceId, network, true, vm, ipAddresses, dataCenter, false);
    }

    @Test(expected = InsufficientVirtualNetworkCapacityException.class)
    public void testImportNicAutoAcquireGuestIPFailed() throws Exception {
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        VirtualMachine vm = mock(VirtualMachine.class);
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getGuestType()).thenReturn(GuestType.Isolated);
        Mockito.when(network.getNetworkOfferingId()).thenReturn(networkOfferingId);
        long dataCenterId = 1L;
        Mockito.when(network.getDataCenterId()).thenReturn(dataCenterId);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        String ipAddress = "auto";
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(ipAddress);
        Mockito.when(testOrchestrator.getSelectedIpForNicImport(network, dataCenter, ipAddresses)).thenReturn(null);
        Mockito.when(testOrchestrator._networkModel.listNetworkOfferingServices(networkOfferingId)).thenReturn(Arrays.asList(Service.Dns, Service.Dhcp));
        String macAddress = "02:01:01:82:00:01";
        int deviceId = 0;
        testOrchestrator.importNic(macAddress, deviceId, network, true, vm, ipAddresses, dataCenter, false);
    }

    @Test
    public void testImportNicNoIP4Address() throws Exception {
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Long vmId = 1L;
        Hypervisor.HypervisorType hypervisorType = Hypervisor.HypervisorType.KVM;
        VirtualMachine vm = mock(VirtualMachine.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getHypervisorType()).thenReturn(hypervisorType);
        Long networkId = 1L;
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getId()).thenReturn(networkId);
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(null);
        URI broadcastUri = URI.create("vlan://123");
        NicVO nic = mock(NicVO.class);
        Mockito.when(nic.getBroadcastUri()).thenReturn(broadcastUri);
        String macAddress = "02:01:01:82:00:01";
        int deviceId = 1;
        Integer networkRate = 200;
        Mockito.when(testOrchestrator._networkModel.getNetworkRate(networkId, vmId)).thenReturn(networkRate);
        Mockito.when(testOrchestrator._networkModel.isSecurityGroupSupportedInNetwork(network)).thenReturn(false);
        Mockito.when(testOrchestrator._networkModel.getNetworkTag(hypervisorType, network)).thenReturn("testtag");
        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class)) {
            transactionMocked.when(() -> Transaction.execute(any(TransactionCallback.class))).thenReturn(nic);
            Pair<NicProfile, Integer> nicProfileIntegerPair = testOrchestrator.importNic(macAddress, deviceId, network, true, vm, ipAddresses, dataCenter, false);
            verify(testOrchestrator._networkModel, times(1)).getNetworkRate(networkId, vmId);
            verify(testOrchestrator._networkModel, times(1)).isSecurityGroupSupportedInNetwork(network);
            verify(testOrchestrator._networkModel, times(1)).getNetworkTag(Hypervisor.HypervisorType.KVM, network);
            assertEquals(deviceId, nicProfileIntegerPair.second().intValue());
            NicProfile nicProfile = nicProfileIntegerPair.first();
            assertEquals(broadcastUri, nicProfile.getBroadCastUri());
            assertEquals(networkRate, nicProfile.getNetworkRate());
            assertFalse(nicProfile.isSecurityGroupEnabled());
            assertEquals("testtag", nicProfile.getName());
        }
    }

    @Test
    public void testImportNicWithIP4Address() throws Exception {
        DataCenter dataCenter = Mockito.mock(DataCenter.class);
        Long vmId = 1L;
        Hypervisor.HypervisorType hypervisorType = Hypervisor.HypervisorType.KVM;
        VirtualMachine vm = mock(VirtualMachine.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getHypervisorType()).thenReturn(hypervisorType);
        Long networkId = 1L;
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getId()).thenReturn(networkId);
        String ipAddress = "10.1.10.10";
        Network.IpAddresses ipAddresses = Mockito.mock(Network.IpAddresses.class);
        Mockito.when(ipAddresses.getIp4Address()).thenReturn(ipAddress);
        URI broadcastUri = URI.create("vlan://123");
        NicVO nic = mock(NicVO.class);
        Mockito.when(nic.getBroadcastUri()).thenReturn(broadcastUri);
        String macAddress = "02:01:01:82:00:01";
        int deviceId = 1;
        Integer networkRate = 200;
        Mockito.when(testOrchestrator._networkModel.getNetworkRate(networkId, vmId)).thenReturn(networkRate);
        Mockito.when(testOrchestrator._networkModel.isSecurityGroupSupportedInNetwork(network)).thenReturn(false);
        Mockito.when(testOrchestrator._networkModel.getNetworkTag(hypervisorType, network)).thenReturn("testtag");
        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class)) {
            transactionMocked.when(() -> Transaction.execute(any(TransactionCallback.class))).thenReturn(nic);
            Pair<NicProfile, Integer> nicProfileIntegerPair = testOrchestrator.importNic(macAddress, deviceId, network, true, vm, ipAddresses, dataCenter, false);
            verify(testOrchestrator, times(1)).getSelectedIpForNicImport(network, dataCenter, ipAddresses);
            verify(testOrchestrator._networkModel, times(1)).getNetworkRate(networkId, vmId);
            verify(testOrchestrator._networkModel, times(1)).isSecurityGroupSupportedInNetwork(network);
            verify(testOrchestrator._networkModel, times(1)).getNetworkTag(Hypervisor.HypervisorType.KVM, network);
            assertEquals(deviceId, nicProfileIntegerPair.second().intValue());
            NicProfile nicProfile = nicProfileIntegerPair.first();
            assertEquals(broadcastUri, nicProfile.getBroadCastUri());
            assertEquals(networkRate, nicProfile.getNetworkRate());
            assertFalse(nicProfile.isSecurityGroupEnabled());
            assertEquals("testtag", nicProfile.getName());
        }
    }

    // -----------------------------------------------------------------------
    // Tests for getNetworkElementsIncludingExtensions
    // -----------------------------------------------------------------------

    @Test
    public void getNetworkElementsIncludingExtensionsReturnsBaseListWhenNoExtensions() {
        when(testOrchestrator.extensionHelper.listExtensionsByType(Extension.Type.NetworkOrchestrator))
                .thenReturn(Collections.emptyList());

        DhcpServiceProvider dhcpProvider = mock(DhcpServiceProvider.class);
        List<NetworkElement> elements = new ArrayList<>(List.of(dhcpProvider));
        testOrchestrator.networkElements = elements;

        List<NetworkElement> result = testOrchestrator.getNetworkElementsIncludingExtensions();

        assertNotNull(result);
        assertEquals(elements.size(), result.size());
    }

    @Test
    public void getNetworkElementsIncludingExtensionsAddsExtensionElements() {
        Extension ext = mock(Extension.class);
        when(ext.getName()).thenReturn("my-net-ext");
        when(testOrchestrator.extensionHelper.listExtensionsByType(Extension.Type.NetworkOrchestrator))
                .thenReturn(List.of(ext));

        NetworkExtensionElement extElement = mock(NetworkExtensionElement.class);
        when(networkExtensionElement.withProviderName("my-net-ext")).thenReturn(extElement);

        DhcpServiceProvider dhcpProvider = mock(DhcpServiceProvider.class);
        testOrchestrator.networkElements = new ArrayList<>(List.of(dhcpProvider));

        List<NetworkElement> result = testOrchestrator.getNetworkElementsIncludingExtensions();

        assertNotNull(result);
        assertEquals(2, result.size());
        assertTrue(result.contains(extElement));
    }

    @Test
    public void getNetworkElementsIncludingExtensionsReturnsBaseListWhenExtensionHelperReturnsNull() {
        when(testOrchestrator.extensionHelper.listExtensionsByType(Extension.Type.NetworkOrchestrator))
                .thenReturn(null);

        DhcpServiceProvider dhcpProvider = mock(DhcpServiceProvider.class);
        testOrchestrator.networkElements = new ArrayList<>(List.of(dhcpProvider));

        List<NetworkElement> result = testOrchestrator.getNetworkElementsIncludingExtensions();

        assertNotNull(result);
        assertEquals(1, result.size());
    }

    @Test
    public void testSetupNetworkSetsNextSortKeyForNewGuestNetworkAfterReordering() throws Exception {
        Account owner = mock(Account.class);
        when(owner.getId()).thenReturn(2L);
        when(owner.getDomainId()).thenReturn(1L);

        AccountDao accountDao = mock(AccountDao.class);
        AccountVO lockedOwner = mock(AccountVO.class);
        when(lockedOwner.getId()).thenReturn(2L);
        when(accountDao.acquireInLockTable(2L)).thenReturn(lockedOwner);
        testOrchestrator._accountDao = accountDao;
        testOrchestrator._configMgr = mock(ConfigurationManager.class);
        testOrchestrator.networkOfferingServiceMapDao = mock(NetworkOfferingServiceMapDao.class);
        testOrchestrator._ntwkOfferingSrvcDao = mock(NetworkOfferingServiceMapDao.class);
        testOrchestrator.networkDetailsDao = mock(NetworkDetailsDao.class);

        NetworkOfferingVO guestOffering = mock(NetworkOfferingVO.class);
        when(guestOffering.getId()).thenReturn(10L);
        when(guestOffering.getTrafficType()).thenReturn(TrafficType.Guest);
        when(guestOffering.getGuestType()).thenReturn(GuestType.Shared);
        when(guestOffering.isSpecifyIpRanges()).thenReturn(false);
        when(guestOffering.isRedundantRouter()).thenReturn(false);
        when(guestOffering.isSupportingStrechedL2()).thenReturn(false);

        NetworkVO designed = new NetworkVO(TrafficType.Guest, com.cloud.network.Networks.Mode.Dhcp,
                com.cloud.network.Networks.BroadcastDomainType.Vlan, 10L, Network.State.Allocated, 1L, 1L, false);
        Network predefined = mock(Network.class);
        when(predefined.getKeepMacAddressOnPublicNic()).thenReturn(true);
        DataCenterDeployment plan = new DataCenterDeployment(1L, null, null, null, null, 1L);

        when(guru.design(guestOffering, plan, predefined, "new-net", null, owner)).thenReturn(designed);
        when(testOrchestrator._networksDao.getNextInSequence(Long.class, "id")).thenReturn(50L);
        when(testOrchestrator._networksDao.getNextGuestNetworkSortKey(true)).thenReturn(11);
        when(testOrchestrator._networksDao.persist(any(NetworkVO.class), Mockito.eq(false), Mockito.anyMap()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class)) {
            transactionMocked.when(() -> Transaction.execute(any(TransactionCallbackNoReturn.class)))
                    .thenAnswer(invocation -> {
                        invocation.getArgument(0, TransactionCallbackNoReturn.class).doInTransactionWithoutResult(null);
                        return null;
                    });

            List<? extends Network> created = testOrchestrator.setupNetwork(
                    owner, guestOffering, predefined, plan, "new-net", "New Net",
                    true, 1L, ACLType.Domain, true, null, true);

            assertEquals(1, created.size());
            assertEquals(11, created.get(0).getSortKey());
            verify(testOrchestrator._networksDao).getNextGuestNetworkSortKey(true);
        }
    }

    private void overrideDefaultConfigValue(final ConfigKey configKey, final String name, final Object o) throws IllegalAccessException, NoSuchFieldException {
        Field f = ConfigKey.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(configKey, o);
    }

    @Test
    public void destroyNetworkFailsWhenActivelyAssociatedAsSecondaryNetwork() throws Exception {
        NetworkVO network = mock(NetworkVO.class);
        when(network.getId()).thenReturn(1L);
        when(network.getDataCenterId()).thenReturn(1L);
        when(testOrchestrator._networksDao.findById(1L)).thenReturn(network);
        when(testOrchestrator._networksDao.acquireInLockTable(Mockito.eq(1L), Mockito.anyInt())).thenReturn(network);
        when(testOrchestrator._userVmDao.listByNetworkIdAndStates(1L)).thenReturn(new ArrayList<UserVmVO>());
        when(testOrchestrator._nicNetworkMapDao.listByNetworkId(1L)).thenReturn(Collections.singletonList(mock(NicNetworkMapVO.class)));

        boolean result = testOrchestrator.destroyNetwork(1L, mock(ReservationContext.class), false);

        assertFalse(result);
        verify(testOrchestrator._networksDao, never()).getActiveNicsIn(ArgumentMatchers.anyLong());
    }

    @Test
    public void destroyNetworkChecksAssociationRegardlessOfFeatureFlag() throws Exception {
        overrideDefaultConfigValue(NetworkOrchestrationService.MultiNetworkNicEnabled, "_defaultValue", "false");
        try {
            NetworkVO network = mock(NetworkVO.class);
            when(network.getId()).thenReturn(1L);
            when(network.getDataCenterId()).thenReturn(1L);
            when(testOrchestrator._networksDao.findById(1L)).thenReturn(network);
            when(testOrchestrator._networksDao.acquireInLockTable(Mockito.eq(1L), Mockito.anyInt())).thenReturn(network);
            when(testOrchestrator._userVmDao.listByNetworkIdAndStates(1L)).thenReturn(new ArrayList<UserVmVO>());
            when(testOrchestrator._nicNetworkMapDao.listByNetworkId(1L)).thenReturn(Collections.singletonList(mock(NicNetworkMapVO.class)));

            boolean result = testOrchestrator.destroyNetwork(1L, mock(ReservationContext.class), false);

            assertFalse(result);
            verify(testOrchestrator._nicNetworkMapDao).listByNetworkId(1L);
            verify(testOrchestrator._networksDao, never()).getActiveNicsIn(ArgumentMatchers.anyLong());
        } finally {
            overrideDefaultConfigValue(NetworkOrchestrationService.MultiNetworkNicEnabled, "_defaultValue", "false");
        }
    }

    private NetworkElement setUpRouterElementForAssociation(Network network, NetworkOfferingVO offering) throws Exception {
        NetworkElement element = mock(NetworkElement.class);
        when(element.getProvider()).thenReturn(Network.Provider.VirtualRouter);
        when(element.implement(any(), any(), any(), any())).thenReturn(true);
        testOrchestrator.setNetworkElements(Collections.singletonList(element));
        testOrchestrator._networkOfferingDao = mock(NetworkOfferingDao.class);
        testOrchestrator._dcDao = mock(DataCenterDao.class);
        DataCenterVO zone = mock(DataCenterVO.class);
        when(zone.getNetworkType()).thenReturn(DataCenter.NetworkType.Advanced);
        when(testOrchestrator._dcDao.findById(anyLong())).thenReturn(zone);
        when(testOrchestrator._networkOfferingDao.findById(anyLong())).thenReturn(offering);
        when(offering.isPersistent()).thenReturn(false);
        Mockito.doReturn(false).when(testOrchestrator).isSharedNetworkOfferingWithServices(anyLong());
        when(testOrchestrator._ntwkSrvcDao.getDistinctProviders(anyLong())).thenReturn(Collections.singletonList("VirtualRouter"));
        when(testOrchestrator._networkModel.resolveProvider("VirtualRouter")).thenReturn(Network.Provider.VirtualRouter);
        when(testOrchestrator._networkModel.isProviderEnabledInPhysicalNetwork(anyLong(), ArgumentMatchers.anyString())).thenReturn(true);
        when(testOrchestrator._networkModel.getPhysicalNetworkId(any())).thenReturn(1L);
        return element;
    }

    @Test
    public void ensureRouterForAssociationOnlyImplementsElementsForImplementedNetwork() throws Exception {
        Network network = mock(Network.class);
        when(network.getState()).thenReturn(Network.State.Implemented);
        NetworkElement element = setUpRouterElementForAssociation(network, mock(NetworkOfferingVO.class));

        testOrchestrator.ensureRouterForLazilyImplementedAssociation(network, mock(DeployDestination.class), mock(ReservationContext.class));

        verify(element).implement(eq(network), any(), any(), any());
        verify(testOrchestrator, never()).implementNetworkElementsAndResources(any(), any(), any(), any());
    }

    @Test
    public void ensureRouterForAssociationImplementsElementsAndResourcesForSetupNetwork() throws Exception {
        Network network = mock(Network.class);
        when(network.getState()).thenReturn(Network.State.Setup);
        setUpRouterElementForAssociation(network, mock(NetworkOfferingVO.class));
        Mockito.doNothing().when(testOrchestrator).implementNetworkElementsAndResources(any(), any(), any(), any());

        testOrchestrator.ensureRouterForLazilyImplementedAssociation(network, mock(DeployDestination.class), mock(ReservationContext.class));

        verify(testOrchestrator).implementNetworkElementsAndResources(any(), any(), any(), any());
    }

    @Test
    public void ensureRouterForAssociationDoesNothingForNetworkNotSetupOrImplemented() throws Exception {
        Network network = mock(Network.class);
        when(network.getState()).thenReturn(Network.State.Allocated);

        testOrchestrator.ensureRouterForLazilyImplementedAssociation(network, mock(DeployDestination.class), mock(ReservationContext.class));

        verify(testOrchestrator, never()).implementNetworkElementsAndResources(any(), any(), any(), any());
    }

    private NicVO mockNic(long id, long networkId, Nic.State state) {
        NicVO nic = mock(NicVO.class);
        Mockito.lenient().when(nic.getId()).thenReturn(id);
        Mockito.lenient().when(nic.getNetworkId()).thenReturn(networkId);
        when(nic.getState()).thenReturn(state);
        mockReleasedBroadcastUri(id, "vlan://100");
        return nic;
    }

    private void mockReleasedBroadcastUri(long nicId, String uri) {
        NicDetailVO detail = uri == null ? null : new NicDetailVO(nicId, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI, uri, false);
        when(testOrchestrator.nicDetailsDao.findDetail(nicId, NetworkOrchestrator.NIC_DETAIL_RELEASED_BROADCAST_URI)).thenReturn(detail);
    }

    private void mockNetworkState(long networkId, Network.State state) {
        NetworkVO network = mock(NetworkVO.class);
        when(network.getState()).thenReturn(state);
        Mockito.lenient().when(network.getBroadcastUri()).thenReturn(URI.create("vlan://100"));
        when(testOrchestrator._networksDao.findById(networkId)).thenReturn(network);
    }

    @Test
    public void reconcileNicsForRunningVmSkipsNicsOfNetworksThatAreNotImplemented() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        DeployDestination dest = mock(DeployDestination.class);
        ReservationContext context = mock(ReservationContext.class);
        NicVO garbageCollectedNic = mockNic(21L, 201L, Nic.State.Allocated);
        NicVO missingNetworkNic = mockNic(22L, 202L, Nic.State.Allocated);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(garbageCollectedNic, missingNetworkNic));
        mockNetworkState(201L, Network.State.Allocated);
        when(testOrchestrator._networksDao.findById(202L)).thenReturn(null);

        testOrchestrator.reconcileNicsForRunningVm(vmProfile, dest, context);

        verify(testOrchestrator, never()).implementNetwork(ArgumentMatchers.anyLong(), any(), any());
        verify(testOrchestrator, never()).prepareNic(any(), any(), any(), ArgumentMatchers.anyLong(), any());
    }

    @Test
    public void reconcileNicsForRunningVmSkipsNicsReleasedFromAnotherVlanOrWithoutSavedUri() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        DeployDestination dest = mock(DeployDestination.class);
        ReservationContext context = mock(ReservationContext.class);
        NicVO reImplementedNic = mockNic(41L, 401L, Nic.State.Allocated);
        NicVO noSavedUriNic = mockNic(42L, 402L, Nic.State.Allocated);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(reImplementedNic, noSavedUriNic));
        mockNetworkState(401L, Network.State.Implemented);
        mockNetworkState(402L, Network.State.Implemented);
        mockReleasedBroadcastUri(41L, "vlan://99");
        mockReleasedBroadcastUri(42L, null);

        testOrchestrator.reconcileNicsForRunningVm(vmProfile, dest, context);

        verify(testOrchestrator, never()).implementNetwork(ArgumentMatchers.anyLong(), any(), any());
        verify(testOrchestrator, never()).prepareNic(any(), any(), any(), ArgumentMatchers.anyLong(), any());
    }

    @Test
    public void reconcileNicsForRunningVmReconcilesNicsThatKeptTheirBroadcastUriOnRelease() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        DeployDestination dest = mock(DeployDestination.class);
        ReservationContext context = mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        NicVO keptUriNic = mockNic(71L, 701L, Nic.State.Allocated);
        when(keptUriNic.getBroadcastUri()).thenReturn(URI.create("vlan://2500"));
        mockReleasedBroadcastUri(71L, null);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(keptUriNic));
        mockNetworkState(701L, Network.State.Setup);
        Mockito.doReturn(new Pair<>(guru, network)).when(testOrchestrator).implementNetwork(701L, dest, context);
        Mockito.doReturn(null).when(testOrchestrator).prepareNic(vmProfile, dest, context, 71L, network);

        testOrchestrator.reconcileNicsForRunningVm(vmProfile, dest, context);

        verify(testOrchestrator).prepareNic(vmProfile, dest, context, 71L, network);
    }

    @Test
    public void reconcileNicsForRunningVmReconcilesNicsOfSetupNetworks() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        DeployDestination dest = mock(DeployDestination.class);
        ReservationContext context = mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        NicVO setupNetworkNic = mockNic(31L, 301L, Nic.State.Allocated);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(setupNetworkNic));
        mockNetworkState(301L, Network.State.Setup);
        Mockito.doReturn(new Pair<>(guru, network)).when(testOrchestrator).implementNetwork(301L, dest, context);
        Mockito.doReturn(null).when(testOrchestrator).prepareNic(vmProfile, dest, context, 31L, network);

        testOrchestrator.reconcileNicsForRunningVm(vmProfile, dest, context);

        verify(testOrchestrator).prepareNic(vmProfile, dest, context, 31L, network);
    }

    @Test
    public void reconcileNicsForRunningVmPreparesOnlyAllocatedNicsAndContinuesOnFailure() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        when(vmProfile.getId()).thenReturn(1L);
        DeployDestination dest = mock(DeployDestination.class);
        ReservationContext context = mock(ReservationContext.class);
        NetworkVO network = mock(NetworkVO.class);
        NicVO failingNic = mockNic(11L, 101L, Nic.State.Allocated);
        NicVO unimplementedNic = mockNic(12L, 102L, Nic.State.Allocated);
        NicVO releasedNic = mockNic(13L, 103L, Nic.State.Allocated);
        NicVO reservedNic = mockNic(14L, 104L, Nic.State.Reserved);
        when(testOrchestrator._nicDao.listByVmId(1L)).thenReturn(List.of(failingNic, unimplementedNic, releasedNic, reservedNic));
        mockNetworkState(101L, Network.State.Implemented);
        mockNetworkState(102L, Network.State.Implemented);
        mockNetworkState(103L, Network.State.Implemented);
        Mockito.doThrow(new CloudRuntimeException("implement failed")).when(testOrchestrator).implementNetwork(101L, dest, context);
        Mockito.doReturn(new Pair<>(null, null)).when(testOrchestrator).implementNetwork(102L, dest, context);
        Mockito.doReturn(new Pair<>(guru, network)).when(testOrchestrator).implementNetwork(103L, dest, context);
        Mockito.doReturn(null).when(testOrchestrator).prepareNic(vmProfile, dest, context, 13L, network);

        testOrchestrator.reconcileNicsForRunningVm(vmProfile, dest, context);

        verify(testOrchestrator).prepareNic(vmProfile, dest, context, 13L, network);
        verify(testOrchestrator, times(1)).prepareNic(any(), any(), any(), ArgumentMatchers.anyLong(), any());
        verify(testOrchestrator, never()).implementNetwork(104L, dest, context);
    }

    @Test
    public void testAllocateNicWithFreeDeviceIdLeavesDeviceIdToThePersist() throws Exception {
        VirtualMachineProfile vmProfile = mock(VirtualMachineProfile.class);
        Network network = mock(Network.class);
        NicProfile requested = mock(NicProfile.class);
        NicProfile allocated = mock(NicProfile.class);
        Mockito.doReturn(new Pair<>(allocated, NetworkOrchestrator.FREE_DEVICE_ID)).when(testOrchestrator)
                .allocateNic(requested, network, false, NetworkOrchestrator.FREE_DEVICE_ID, vmProfile);

        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class)) {
            assertEquals(allocated, testOrchestrator.allocateNicWithFreeDeviceId(requested, network, false, vmProfile));

            // No transaction may be held across the allocation: the nic has to be committed as soon as
            // it is written, or its ip stays invisible to the race check of other vms in the network.
            transactionMocked.verifyNoInteractions();
            verify(testOrchestrator._nicDao, never()).getFreeDeviceId(anyLong());
        }
    }

    private NicVO persistNicInTransaction(NicVO nic, NicProfile profile, int deviceId, long vmId) {
        // a mocked Integer getter returns 0, which would read as a device id the profile asks for
        when(profile.getDeviceId()).thenReturn(null);
        try (MockedStatic<Transaction> transactionMocked = Mockito.mockStatic(Transaction.class)) {
            transactionMocked.when(() -> Transaction.execute(any(TransactionCallback.class)))
                    .thenAnswer(invocation -> {
                        TransactionCallback<NicVO> callback = invocation.getArgument(0);
                        return callback.doInTransaction(mock(TransactionStatus.class));
                    });
            NicVO persisted = testOrchestrator.persistNic(nic, 10L, profile, deviceId, vmId);
            transactionMocked.verify(() -> Transaction.execute(any(TransactionCallback.class)), times(1));
            return persisted;
        }
    }

    @Test
    public void testPersistNicChoosesFreeDeviceIdUnderVmRowLock() {
        final long vmId = 100L;
        final int freeDeviceId = 5;
        NicVO nic = mock(NicVO.class);
        NicProfile profile = mock(NicProfile.class);
        when(testOrchestrator._nicDao.getFreeDeviceId(vmId)).thenReturn(freeDeviceId);
        when(testOrchestrator._nicDao.persist(nic)).thenReturn(nic);

        assertEquals(nic, persistNicInTransaction(nic, profile, NetworkOrchestrator.FREE_DEVICE_ID, vmId));

        // the vm_instance row must be locked before the free device id is read, and the nic written in
        // the same transaction, otherwise two concurrent adds pick the same id (issue #11710)
        InOrder inOrder = Mockito.inOrder(testOrchestrator._vmDao, testOrchestrator._nicDao, nic);
        inOrder.verify(testOrchestrator._vmDao).lockRow(vmId, true);
        inOrder.verify(testOrchestrator._nicDao).getFreeDeviceId(vmId);
        inOrder.verify(nic).setDeviceId(freeDeviceId);
        inOrder.verify(testOrchestrator._nicDao).persist(nic);
    }

    @Test
    public void testPersistNicKeepsGivenDeviceIdWithoutLocking() {
        NicVO nic = mock(NicVO.class);
        NicProfile profile = mock(NicProfile.class);
        when(testOrchestrator._nicDao.persist(nic)).thenReturn(nic);

        assertEquals(nic, persistNicInTransaction(nic, profile, 2, 100L));

        verify(nic).setDeviceId(2);
        verify(testOrchestrator._vmDao, never()).lockRow(anyLong(), anyBoolean());
        verify(testOrchestrator._nicDao, never()).getFreeDeviceId(anyLong());
    }

    @Test
    public void testPersistNicReturnsNullWhenRaceCheckFindsIpTaken() {
        NicVO nic = mock(NicVO.class);
        NicProfile profile = mock(NicProfile.class);
        when(profile.getIpv4AllocationRaceCheck()).thenReturn(true);
        when(profile.getIPv4Address()).thenReturn("10.1.1.5");
        when(testOrchestrator._nicDao.findNonPlaceHolderByIp4AddressAndNetworkId("10.1.1.5", 10L)).thenReturn(mock(NicVO.class));

        assertNull(persistNicInTransaction(nic, profile, NetworkOrchestrator.FREE_DEVICE_ID, 100L));

        verify(testOrchestrator._nicDao, never()).persist(any(NicVO.class));
        verify(testOrchestrator._vmDao, never()).lockRow(anyLong(), anyBoolean());
    }

    private DomainRouterVO routerOnHost(final VirtualMachine.State state, final Status hostStatus) {
        final long hostId = 7L;
        final DomainRouterVO router = mock(DomainRouterVO.class);
        when(router.getId()).thenReturn(5L);
        when(router.getUuid()).thenReturn("router-uuid");
        when(router.getInstanceName()).thenReturn("r-5-VM");
        when(router.getState()).thenReturn(state);
        when(router.getHostId()).thenReturn(hostId);
        final HostVO host = mock(HostVO.class);
        when(host.getId()).thenReturn(hostId);
        when(host.getStatus()).thenReturn(hostStatus);
        when(testOrchestrator._hostDao.findById(hostId)).thenReturn(host);
        return router;
    }

    @Test
    public void checkRoutersCanBeReplacedRefusesARouterOnAHostThatMayStillRunIt() throws Exception {
        testOrchestrator._hostDao = mock(HostDao.class);
        for (final Status status : Status.values()) {
            final DomainRouterVO router = routerOnHost(VirtualMachine.State.Running, status);
            final boolean safe = status == Status.Up || status == Status.Down || status == Status.Removed;
            try {
                testOrchestrator.checkRoutersCanBeReplaced(List.of(router));
                assertTrue("refused on a " + status + " host", safe);
            } catch (final ResourceUnavailableException e) {
                assertFalse("accepted on a " + status + " host", safe);
                assertTrue(e.getMessage().contains("r-5-VM"));
            }
        }
    }

    @Test
    public void checkRoutersCanBeReplacedIgnoresRoutersThatAreNotOnAHost() throws Exception {
        testOrchestrator._hostDao = mock(HostDao.class);
        final DomainRouterVO stopped = routerOnHost(VirtualMachine.State.Stopped, Status.Disconnected);
        final DomainRouterVO noHost = routerOnHost(VirtualMachine.State.Starting, Status.Disconnected);
        when(noHost.getHostId()).thenReturn(null);
        final DomainRouterVO hostRecordGone = routerOnHost(VirtualMachine.State.Running, Status.Disconnected);
        when(testOrchestrator._hostDao.findById(7L)).thenReturn(null);

        testOrchestrator.checkRoutersCanBeReplaced(List.of(stopped, noHost, hostRecordGone));
    }

    @Test
    public void checkRoutersCanBeReplacedRefusesAMigratingRouter() {
        testOrchestrator._hostDao = mock(HostDao.class);
        final DomainRouterVO router = routerOnHost(VirtualMachine.State.Migrating, Status.Up);

        Assert.assertThrows(ResourceUnavailableException.class, () -> testOrchestrator.checkRoutersCanBeReplaced(List.of(router)));
    }

    @Test
    public void destroyReplacedRoutersStopsWithoutReleasingWhileTheHostMayRunTheRouter() throws Exception {
        testOrchestrator._itMgr = mock(VirtualMachineManager.class);
        testOrchestrator._routerService = mock(VpcVirtualNetworkApplianceService.class);
        final DomainRouterVO router = mock(DomainRouterVO.class);
        when(router.getId()).thenReturn(5L);
        when(router.getUuid()).thenReturn("router-uuid");
        final ReservationContext context = mock(ReservationContext.class);
        final Account account = mock(Account.class);
        final User caller = mock(User.class);
        when(caller.getId()).thenReturn(2L);
        when(context.getAccount()).thenReturn(account);
        when(context.getCaller()).thenReturn(caller);

        testOrchestrator.destroyReplacedRouters(List.of(router), context);

        final InOrder inOrder = Mockito.inOrder(testOrchestrator._itMgr, testOrchestrator._routerService);
        inOrder.verify(testOrchestrator._itMgr).advanceStop("router-uuid", true, true);
        inOrder.verify(testOrchestrator._routerService).destroyRouter(5L, account, 2L);
        verify(testOrchestrator._routerService, never()).stopRouter(ArgumentMatchers.anyLong(), ArgumentMatchers.anyBoolean());
    }

    @Test
    public void destroyReplacedRoutersDoesNotDestroyARouterThatDidNotStop() throws Exception {
        testOrchestrator._itMgr = mock(VirtualMachineManager.class);
        testOrchestrator._routerService = mock(VpcVirtualNetworkApplianceService.class);
        final DomainRouterVO router = mock(DomainRouterVO.class);
        when(router.getUuid()).thenReturn("router-uuid");
        Mockito.doThrow(new CloudRuntimeException("host did not confirm")).when(testOrchestrator._itMgr).advanceStop("router-uuid", true, true);

        Assert.assertThrows(CloudRuntimeException.class, () -> testOrchestrator.destroyReplacedRouters(List.of(router), mock(ReservationContext.class)));

        Mockito.verifyNoInteractions(testOrchestrator._routerService);
    }

    @Test
    public void rollingRestartIsRefusedBeforeTheNewRouterIsDeployed() throws Exception {
        testOrchestrator._hostDao = mock(HostDao.class);
        testOrchestrator._itMgr = mock(VirtualMachineManager.class);
        testOrchestrator._routerService = mock(VpcVirtualNetworkApplianceService.class);
        testOrchestrator._networkOfferingDao = mock(NetworkOfferingDao.class);
        testOrchestrator._dcDao = mock(DataCenterDao.class);
        final NetworkVO network = mock(NetworkVO.class);
        when(network.getId()).thenReturn(3L);
        when(testOrchestrator._networksDao.findById(3L)).thenReturn(network);
        final DomainRouterVO router = routerOnHost(VirtualMachine.State.Running, Status.Disconnected);
        when(testOrchestrator.routerDao.findByNetwork(3L)).thenReturn(List.of(router));

        Assert.assertThrows(ResourceUnavailableException.class,
                () -> testOrchestrator.restartNetwork(3L, mock(Account.class), mock(User.class), true, false));

        verify(testOrchestrator, never()).destroyExpendableRouters(ArgumentMatchers.anyList(), any());
        verify(testOrchestrator, never()).destroyReplacedRouters(ArgumentMatchers.anyList(), any());
        verify(testOrchestrator._ntwkSrvcDao, never()).getDistinctProviders(3L);
        Mockito.verifyNoInteractions(testOrchestrator._itMgr, testOrchestrator._routerService);
    }
}
