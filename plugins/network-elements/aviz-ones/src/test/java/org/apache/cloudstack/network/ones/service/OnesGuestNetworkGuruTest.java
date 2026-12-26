//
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
//

package org.apache.cloudstack.network.ones.service;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantAnswer;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantCommand;
import org.apache.cloudstack.network.ones.agent.api.DeallocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.DeleteOnesTenantCommand;
import org.apache.cloudstack.network.ones.dao.OnesProviderDao;
import org.apache.cloudstack.network.ones.dao.OnesProviderVO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVO;
import com.cloud.network.rules.FirewallRule;
import org.apache.cloudstack.api.command.user.network.UpdateNetworkCmd;
import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.dc.DataCenter.NetworkType;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.Network.GuestType;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.NetworkProfile;
import com.cloud.network.Networks.BroadcastDomainType;
import com.cloud.network.Networks.Mode;
import com.cloud.network.Networks.TrafficType;
import com.cloud.network.dao.NetworkDetailVO;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.offering.NetworkOffering;
import com.cloud.offerings.NetworkOfferingServiceMapVO;
import com.cloud.offerings.dao.NetworkOfferingServiceMapDao;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.NicProfile;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;
import com.cloud.vm.dao.NicDao;

@RunWith(MockitoJUnitRunner.Silent.class)
public class OnesGuestNetworkGuruTest {

    private static final long ZONE_ID = 1L;
    private static final long PHYSNET_ID = 200L;
    private static final long OFFERING_ID = 10L;
    private static final long ONES_HOST_ID = 5L;
    private static final long NETWORK_ID = 42L;
    private static final String FABRIC = "fab1";

    @Mock
    private OnesProviderDao onesProviderDao;
    @Mock
    private AgentManager agentMgr;
    @Mock
    private NetworkDetailsDao networkDetailsDao;
    @Mock
    private NetworkOfferingServiceMapDao offeringServiceMapDao;
    @Mock
    private PhysicalNetworkDao physicalNetworkDao;
    @Mock
    private DataCenterDao dataCenterDao;
    @Mock
    private NicDao nicDao;
    @Mock
    private NetworkModel networkModel;

    @Mock
    private OnesProviderVO provider;
    @Mock
    private PhysicalNetworkVO physicalNetwork;
    @Mock
    private DataCenterVO zone;
    @Mock
    private DeploymentPlan plan;
    @Mock
    private NetworkOffering offering;

    private OnesGuestNetworkGuru guru;

    @Mock
    private IPAddressDao ipAddressDao;
    @Mock
    private LoadBalancerDao loadBalancerDao;

    private final List<String> locks = new java.util.ArrayList<>();
    private Runnable onLock = () -> { };
    private String unlockable;          // a lock that cannot be had

    @Before
    public void setUp() {
        guru = new OnesGuestNetworkGuru() {
            @Override
            protected boolean underLock(final String name, final java.util.function.BooleanSupplier work) {
                locks.add(name);
                if (name.equals(unlockable)) {
                    return false;
                }
                onLock.run();
                return work.getAsBoolean();      // GlobalLock needs the database
            }
        };
        guru.onesProviderDao = onesProviderDao;
        guru.agentMgr = agentMgr;
        guru.networkDetailsDao = networkDetailsDao;
        guru.ntwkOfferingSrvcDao = offeringServiceMapDao;
        ReflectionTestUtils.setField(guru, "_physicalNetworkDao", physicalNetworkDao);   // GuestNetworkGuru's, protected
        ReflectionTestUtils.setField(guru, "_dcDao", dataCenterDao);   // GuestNetworkGuru's, protected
        ReflectionTestUtils.setField(guru, "_nicDao", nicDao);   // GuestNetworkGuru's, protected
        ReflectionTestUtils.setField(guru, "_networkModel", networkModel);   // GuestNetworkGuru's, protected
        guru.ipAddressDao = ipAddressDao;
        guru.loadBalancerDao = loadBalancerDao;

        Mockito.when(provider.getHostId()).thenReturn(ONES_HOST_ID);
        Mockito.when(provider.getFabricName()).thenReturn(FABRIC);
        Mockito.when(offering.isEgressDefaultPolicy()).thenReturn(true);
        Mockito.when(provider.getId()).thenReturn(9L);
        Mockito.when(provider.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Mockito.when(onesProviderDao.findById(9L)).thenReturn(provider);
        Mockito.when(onesProviderDao.listByPhysicalNetwork(PHYSNET_ID)).thenReturn(Collections.singletonList(provider));

        Mockito.when(physicalNetwork.getId()).thenReturn(PHYSNET_ID);
        Mockito.when(physicalNetwork.getIsolationMethods()).thenReturn(Collections.singletonList("ONES"));
        Mockito.when(physicalNetworkDao.findById(PHYSNET_ID)).thenReturn(physicalNetwork);
        Mockito.when(zone.getNetworkType()).thenReturn(NetworkType.Advanced);
        Mockito.when(zone.getGuestNetworkCidr()).thenReturn("10.1.1.0/24");
        Mockito.when(dataCenterDao.findById(ZONE_ID)).thenReturn(zone);
        Mockito.when(plan.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Mockito.when(plan.getDataCenterId()).thenReturn(ZONE_ID);
        Mockito.when(offering.getId()).thenReturn(OFFERING_ID);
        Mockito.when(offering.getTrafficType()).thenReturn(TrafficType.Guest);
        Mockito.when(offering.getGuestType()).thenReturn(GuestType.Isolated);
        Mockito.when(offeringServiceMapDao.canProviderSupportServiceInNetworkOffering(OFFERING_ID, Network.Service.Connectivity,
                OnesElement.AVIZ_ONES)).thenReturn(true);
    }

    // ------------------------------------------------------------------ helpers

    private CreateOnesTenantAnswer onesSays(final String subnet, final String gateway) {
        CreateOnesTenantAnswer a = new CreateOnesTenantAnswer(new CreateOnesTenantCommand(FABRIC, "x", null, -1), "{}",
                1001, 20001, 30001, subnet, subnet.replace("0.0/16", "64.0/18"), gateway);
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(CreateOnesTenantCommand.class))).thenReturn(a);
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeleteOnesTenantCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));
        return a;
    }

    private <T extends Command> List<T> sent(final Class<T> type) {
        ArgumentCaptor<T> c = ArgumentCaptor.forClass(type);
        Mockito.verify(agentMgr, Mockito.atLeast(0)).easySend(ArgumentMatchers.eq(ONES_HOST_ID), c.capture());
        List<T> out = new java.util.ArrayList<>();
        for (Object o : c.getAllValues()) {
            if (type.isInstance(o)) {
                out.add(type.cast(o));
            }
        }
        return out;
    }

    private void detail(final long networkId, final String key, final String value) {
        NetworkDetailVO d = new NetworkDetailVO(networkId, key, value, false);
        Mockito.when(networkDetailsDao.findDetail(networkId, key)).thenReturn(d);
    }

    private static Network userSpecified(final String cidr, final String gateway) {
        Network n = Mockito.mock(Network.class);
        Mockito.when(n.getCidr()).thenReturn(cidr);
        Mockito.when(n.getGateway()).thenReturn(gateway);
        return n;
    }

    // ------------------------------------------------------------------ tenant names

    @Test
    public void tenantNamesFitOnesRules() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String name = OnesGuestNetworkGuru.newTenantName();
            Assert.assertTrue(name, name.matches("^cs[0-9a-f]{10}$"));
            Assert.assertTrue(name, name.matches("^[A-Za-z][A-Za-z0-9_-]{0,11}$"));     // ONES's own pattern
            Assert.assertTrue("duplicate tenant name " + name, seen.add(name));
        }
    }

    // ------------------------------------------------------------------ canHandle / design

    @Test
    public void ignoresPhysicalNetworksWithoutTheOnesIsolationMethod() {
        Mockito.when(physicalNetwork.getIsolationMethods()).thenReturn(Collections.singletonList("VLAN"));

        Assert.assertNull(guru.design(offering, plan, null, "n1", null, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void ignoresOfferingsWithoutAvizOnesConnectivity() {
        Mockito.when(offeringServiceMapDao.canProviderSupportServiceInNetworkOffering(OFFERING_ID, Network.Service.Connectivity,
                OnesElement.AVIZ_ONES)).thenReturn(false);

        Assert.assertNull(guru.design(offering, plan, null, "n1", null, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void ignoresSharedAndL2Offerings() {
        Assert.assertFalse(guru.canHandle(offering, NetworkType.Basic, physicalNetwork));
        Mockito.when(offering.getGuestType()).thenReturn(GuestType.Shared);
        Assert.assertFalse(guru.canHandle(offering, NetworkType.Advanced, physicalNetwork));
        Mockito.when(offering.getGuestType()).thenReturn(GuestType.Isolated);
        Assert.assertTrue(guru.canHandle(offering, NetworkType.Advanced, physicalNetwork));
    }

    @Test
    public void aSpecifyVlanOfferingIsRefusedBeforeAnyTenantIsCreated() {
        Mockito.when(offering.isSpecifyVlan()).thenReturn(true);

        // core would keep the caller's VLAN and skip implement(): ONES's VLAN would never be used
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
    }

    private void offers(final Network.Service service, final Network.Provider provider) {
        List<NetworkOfferingServiceMapVO> map = new java.util.ArrayList<>(Arrays.asList(
                new NetworkOfferingServiceMapVO(OFFERING_ID, Network.Service.Connectivity, OnesElement.AVIZ_ONES),
                new NetworkOfferingServiceMapVO(OFFERING_ID, Network.Service.Dhcp, Network.Provider.VirtualRouter),
                new NetworkOfferingServiceMapVO(OFFERING_ID, Network.Service.Dns, Network.Provider.VirtualRouter),
                new NetworkOfferingServiceMapVO(OFFERING_ID, Network.Service.UserData, Network.Provider.VirtualRouter)));
        if (service != null) {
            map.add(new NetworkOfferingServiceMapVO(OFFERING_ID, service, provider));
        }
        Mockito.when(offeringServiceMapDao.listByNetworkOfferingId(OFFERING_ID)).thenReturn(map);
    }

    @Test
    public void aRouterSourceNatWithOnesConnectivityIsRefusedBeforeAnyTenantIsCreated() {
        // the router would take the fabric's gateway address on its guest NIC
        offers(Network.Service.SourceNat, Network.Provider.VirtualRouter);

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("SourceNat by VirtualRouter"));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void aRouterFirewallWithGatewayMappingsIsRefused() {
        // its ingress rules would never see the gateway's traffic
        offers(Network.Service.Firewall, Network.Provider.VirtualRouter);

        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void dhcpDnsAndUserDataFromTheRouterAndEdgeServicesFromOnesAreFine() {
        offers(Network.Service.SourceNat, OnesElement.AVIZ_ONES);
        onesSays("192.1.0.0/16", "192.1.0.1");

        Assert.assertNotNull(guru.design(offering, plan, null, "n1", null, null));
        Assert.assertEquals(1, sent(CreateOnesTenantCommand.class).size());
    }

    @Test
    public void aZoneWithoutAGuestCidrStillGetsOnesAddressing() {
        // optional in an Advanced zone; GuestNetworkGuru.design() would refuse without it
        Mockito.when(zone.getGuestNetworkCidr()).thenReturn(null);
        onesSays("192.1.0.0/16", "192.1.0.1");
        Network asked = userSpecified(null, null);                     // a SourceNat network: no gateway/netmask
        Mockito.when(asked.getPublicMtu()).thenReturn(1450);
        Mockito.when(asked.getPrivateMtu()).thenReturn(1400);
        Mockito.when(asked.getDns1()).thenReturn("192.0.2.53");
        Mockito.when(asked.getIp6Dns1()).thenReturn(" ");

        Network n = guru.design(offering, plan, asked, "n1", null, null);

        Assert.assertEquals("192.1.64.0/18", n.getCidr());
        Assert.assertEquals("192.1.0.1", n.getGateway());
        Assert.assertEquals(Integer.valueOf(1450), n.getPublicMtu());
        Assert.assertEquals(Integer.valueOf(1400), n.getPrivateMtu());
        Assert.assertEquals("192.0.2.53", n.getDns1());
        Assert.assertNull(n.getIp6Dns1());
        Assert.assertEquals(Network.State.Allocated, n.getState());
    }

    @Test
    public void aCidrWithoutAGatewayIsRefusedBeforeAnyTenantIsCreated() {
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> guru.design(offering, plan, userSpecified("10.9.0.0/24", null), "n1", null, null));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
    }

    // ------------------------------------------------------------------ updateNetwork

    private Network onesNetwork() {
        Network n = Mockito.mock(Network.class);
        Mockito.when(n.getName()).thenReturn("n1");
        Mockito.when(n.getCidr()).thenReturn("10.5.64.0/18");
        Mockito.when(n.getNetworkCidr()).thenReturn("10.5.0.0/16");
        return n;
    }

    private static UpdateNetworkCmd update(final String guestVmCidr, final boolean changeCidr, final String sourceNatIp) {
        UpdateNetworkCmd cmd = Mockito.mock(UpdateNetworkCmd.class);
        Mockito.when(cmd.getGuestVmCidr()).thenReturn(guestVmCidr);
        Mockito.when(cmd.getChangeCidr()).thenReturn(changeCidr);
        Mockito.when(cmd.getSourceNatIP()).thenReturn(sourceNatIp);
        return cmd;
    }

    @Test
    public void theSourceNatCannotMoveOntoAVip() {
        Network n = onesNetwork();
        Mockito.when(n.getId()).thenReturn(NETWORK_ID);
        IPAddressVO vipAddress = Mockito.mock(IPAddressVO.class);
        Mockito.when(vipAddress.getId()).thenReturn(77L);
        Mockito.when(vipAddress.getAssociatedWithNetworkId()).thenReturn(NETWORK_ID);
        Mockito.when(ipAddressDao.findByIp("203.0.113.102")).thenReturn(vipAddress);
        LoadBalancerVO lb = Mockito.mock(LoadBalancerVO.class);
        Mockito.when(lb.getState()).thenReturn(FirewallRule.State.Active);
        Mockito.when(lb.getName()).thenReturn("web");
        Mockito.when(loadBalancerDao.listByIpAddress(77L)).thenReturn(Collections.singletonList(lb));

        // the gateway cannot translate outbound traffic onto a VIP's address
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> guru.validateNetworkUpdate(n, null, update(null, false, "203.0.113.102")));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("web"));

        // a revoked rule is on its way out
        Mockito.when(lb.getState()).thenReturn(FirewallRule.State.Revoke);
        guru.validateNetworkUpdate(n, null, update(null, false, "203.0.113.102"));
        // an address of another network, or no change at all: core ignores it
        Mockito.when(ipAddressDao.findByIp("203.0.113.103")).thenReturn(null);
        guru.validateNetworkUpdate(n, null, update(null, false, "203.0.113.103"));
    }

    @Test
    public void anIpReservationIsRefused() {
        Network n = onesNetwork();
        // the whole subnet would let CloudStack hand out the fabric's addresses
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> guru.validateNetworkUpdate(n, null, update("10.5.0.0/16", false, null)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("10.5.64.0/18"));
        // narrowing it would leave the plugin's allocator on the old pool
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(n, null, update("10.5.64.0/24", false, null)));
        guru.validateNetworkUpdate(n, null, update("10.5.64.0/18", false, null));          // unchanged: nothing to refuse
        guru.validateNetworkUpdate(n, null, update(null, false, null));
    }

    @Test
    public void aCidrChangeIsRefused() {
        // core would make the whole tenant subnet the network's CIDR when it reimplements it
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> guru.validateNetworkUpdate(onesNetwork(), offering, update(null, true, null)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("changecidr"));
    }

    @Test
    public void aSpecifyIpRangesOfferingIsRefusedBeforeAnyTenantIsCreated() {
        // core would allocate from IP ranges the plugin never creates
        Mockito.when(offering.isSpecifyIpRanges()).thenReturn(true);

        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(onesNetwork(), offering, update(null, false, null)));
    }

    @Test
    public void anOfferingChangeMustKeepAnOfferingOnesCanRun() {
        Network n = onesNetwork();
        offers(Network.Service.SourceNat, Network.Provider.VirtualRouter);
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(n, offering, update(null, false, null)));

        offers(Network.Service.Firewall, OnesElement.AVIZ_ONES);
        guru.validateNetworkUpdate(n, offering, update(null, false, null));

        Mockito.when(offering.isSpecifyVlan()).thenReturn(true);
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(n, offering, update(null, false, null)));
        Mockito.when(offering.isSpecifyVlan()).thenReturn(false);

        // leaving ONES connectivity would orphan the tenant
        Mockito.when(offeringServiceMapDao.canProviderSupportServiceInNetworkOffering(OFFERING_ID, Network.Service.Connectivity,
                OnesElement.AVIZ_ONES)).thenReturn(false);
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(n, offering, update(null, false, null)));
    }

    @Test
    public void designCreatesTheTenantAndTakesItsSubnetAndGateway() {
        onesSays("192.1.0.0/16", "192.1.0.1");

        Network n = guru.design(offering, plan, null, "n1", null, null);

        List<CreateOnesTenantCommand> creates = sent(CreateOnesTenantCommand.class);
        Assert.assertEquals(1, creates.size());
        CreateOnesTenantCommand cmd = creates.get(0);
        Assert.assertEquals(FABRIC, cmd.getFabricName());
        Assert.assertTrue(cmd.getTenantName(), cmd.getTenantName().matches("^cs[0-9a-f]{10}$"));
        Assert.assertEquals(-1, cmd.getMaxGpusAllowed());
        Assert.assertEquals(900, cmd.getWait());
        // CloudStack's reserved-IP-range layout: addresses from the pool, netmask from the subnet
        Assert.assertEquals("192.1.64.0/18", n.getCidr());
        Assert.assertEquals("192.1.0.0/16", n.getNetworkCidr());
        Assert.assertEquals("192.1.0.1", n.getGateway());
        Assert.assertEquals(BroadcastDomainType.Vlan, n.getBroadcastDomainType());
        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void designReChecksItsProviderUnderTheLockProviderDeletionTakes() {
        onesSays("192.1.0.0/16", "192.1.0.1");

        guru.design(offering, plan, null, "n1", null, null);

        Assert.assertEquals(Collections.singletonList("ones.provider." + PHYSNET_ID), locks);
    }

    @Test
    public void aProviderDeletedWhileTheTenantWasMadeFailsTheNetworkAndTheTenantGoes() {
        onesSays("192.1.0.0/16", "192.1.0.1");
        onLock = () -> Mockito.when(onesProviderDao.findById(9L)).thenReturn(null);     // deleteOnesProvider got there first

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> guru.design(offering, plan, null, "n1", null, null));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("was deleted while network n1 was being created"));
        String tenant = sent(CreateOnesTenantCommand.class).get(0).getTenantName();
        Assert.assertEquals(tenant, sent(DeleteOnesTenantCommand.class).get(0).getTenantName());
    }

    @Test
    public void aProviderReCheckThatCannotBeLockedDeletesTheTenant() {
        onesSays("192.1.0.0/16", "192.1.0.1");
        unlockable = "ones.provider." + PHYSNET_ID;

        Assert.assertThrows(CloudRuntimeException.class, () -> guru.design(offering, plan, null, "n1", null, null));

        String tenant = sent(CreateOnesTenantCommand.class).get(0).getTenantName();
        Assert.assertEquals("no network will record it", tenant, sent(DeleteOnesTenantCommand.class).get(0).getTenantName());
    }

    @Test
    public void aLongNetworkNameStillFitsTheTenantDescription() {
        onesSays("192.1.0.0/16", "192.1.0.1");
        String name = String.join("", java.util.Collections.nCopies(255, "n"));

        guru.design(offering, plan, null, name, null, null);

        String description = sent(CreateOnesTenantCommand.class).get(0).getDescription();
        Assert.assertTrue(description, description.length() <= 60 && description.startsWith("CloudStack network nnn"));
    }

    @Test
    public void anOfferingThatDeniesEgressByDefaultIsRefused() {
        offers(Network.Service.Firewall, OnesElement.AVIZ_ONES);
        Mockito.when(offering.isEgressDefaultPolicy()).thenReturn(false);     // the gateway filters ingress only

        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.validateNetworkUpdate(onesNetwork(), offering, update(null, false, null)));
        Assert.assertTrue(sent(CreateOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void designKeepsARequestedGatewayInsideTheTenantSubnet() {
        onesSays("192.2.0.0/16", "192.2.255.253");

        Network n = guru.design(offering, plan, userSpecified("192.2.0.0/16", "192.2.128.3"), "n1", null, null);

        Assert.assertEquals("192.2.0.0/16", n.getNetworkCidr());
        Assert.assertEquals("192.2.128.3", n.getGateway());
    }

    @Test
    public void aComputePoolOutsideTheSubnetIsRefusedAndTheTenantDeleted() {
        CreateOnesTenantAnswer a = new CreateOnesTenantAnswer(new CreateOnesTenantCommand(FABRIC, "x", null, -1), "{}",
                1001, 20001, 30001, "192.4.0.0/16", "10.9.0.0/18", "192.4.0.1");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(CreateOnesTenantCommand.class))).thenReturn(a);
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeleteOnesTenantCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));

        Assert.assertThrows(CloudRuntimeException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertEquals(1, sent(DeleteOnesTenantCommand.class).size());
    }

    @Test
    public void designTakesARequestedGatewayOutsideTheSubnetAsAPlaceholder() {
        onesSays("192.3.0.0/16", "192.3.0.1");

        Network n = guru.design(offering, plan, userSpecified("10.255.255.0/24", "10.255.255.1"), "n1", null, null);

        Assert.assertEquals("192.3.0.0/16", n.getNetworkCidr());
        Assert.assertEquals("192.3.0.1", n.getGateway());
        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void designDeletesTheTenantWhenThereIsNoUsableGateway() {
        onesSays("192.5.0.0/16", "10.9.9.9");       // ONES's gateway is outside its own subnet

        try {
            guru.design(offering, plan, null, "n1", null, null);
            Assert.fail("designed a network with no usable gateway");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("No usable gateway"));
        }
        List<CreateOnesTenantCommand> creates = sent(CreateOnesTenantCommand.class);
        List<DeleteOnesTenantCommand> deletes = sent(DeleteOnesTenantCommand.class);
        Assert.assertEquals(1, deletes.size());
        Assert.assertEquals(creates.get(0).getTenantName(), deletes.get(0).getTenantName());
    }

    @Test
    public void designDeletesTheTenantWhenOnesGaveNoVlan() {
        CreateOnesTenantAnswer noVlan = new CreateOnesTenantAnswer(new CreateOnesTenantCommand(FABRIC, "x", null, -1), "{}",
                null, null, null, "192.6.0.0/16", "192.6.64.0/18", "192.6.0.1");
        onesSays("192.6.0.0/16", "192.6.0.1");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(CreateOnesTenantCommand.class))).thenReturn(noVlan);

        Assert.assertThrows(CloudRuntimeException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertEquals(1, sent(DeleteOnesTenantCommand.class).size());
    }

    @Test
    public void designFailsWhenOnesCannotCreateTheTenant() {
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(CreateOnesTenantCommand.class)))
                .thenAnswer(i -> new CreateOnesTenantAnswer(i.getArgument(1), new Exception("fabric busy")));

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> guru.design(offering, plan, null, "n1", null, null));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("could not create tenant"));
        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());
    }

    @Test
    public void designFailsWithoutAProvider() {
        Mockito.when(onesProviderDao.listByPhysicalNetwork(PHYSNET_ID)).thenReturn(Collections.emptyList());

        Assert.assertThrows(CloudRuntimeException.class, () -> guru.design(offering, plan, null, "n1", null, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    // ------------------------------------------------------------------ setup / implement

    @Test
    public void setupRecordsTheTenantOnTheNetwork() {
        onesSays("192.7.0.0/16", "192.7.0.1");
        Network designed = guru.design(offering, plan, null, "n1", null, null);
        String tenant = sent(CreateOnesTenantCommand.class).get(0).getTenantName();

        guru.setup(designed, NETWORK_ID);

        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, tenant, false);
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_VLAN, "1001", false);
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_POOL, "192.7.64.0/18", false);
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_L3VNI, "30001", false);

        // a second setup of the same network (e.g. a retry) finds nothing pending
        Mockito.clearInvocations(networkDetailsDao);
        guru.setup(designed, NETWORK_ID + 1);
        Mockito.verifyNoInteractions(networkDetailsDao);
    }

    @Test
    public void twoNewNetworksWithTheSameCidrEachGetTheirOwnTenant() {
        onesSays("192.7.0.0/16", "192.7.0.1");
        Network first = guru.design(offering, plan, null, "n1", null, null);
        Network second = guru.design(offering, plan, null, "n2", null, null);     // another fabric could give the same subnet
        List<CreateOnesTenantCommand> created = sent(CreateOnesTenantCommand.class);
        Assert.assertEquals(first.getCidr(), second.getCidr());

        guru.setup(second, NETWORK_ID + 1);
        guru.setup(first, NETWORK_ID);

        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, created.get(0).getTenantName(), false);
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID + 1, OnesElement.DETAIL_TENANT_NAME, created.get(1).getTenantName(), false);
    }

    @Test
    public void setupOfANetworkThisGuruDidNotDesignDoesNothing() {
        NetworkVO other = new NetworkVO(TrafficType.Guest, Mode.Dhcp, BroadcastDomainType.Vlan, OFFERING_ID,
                Network.State.Allocated, ZONE_ID, PHYSNET_ID, false);
        other.setCidr("172.16.0.0/24");

        guru.setup(other, NETWORK_ID);

        Mockito.verifyNoInteractions(networkDetailsDao);
    }

    private Network implementing() {
        Network n = Mockito.mock(Network.class);
        Mockito.when(n.getId()).thenReturn(NETWORK_ID);
        Mockito.when(n.getUuid()).thenReturn("net-uuid");
        Mockito.when(n.getState()).thenReturn(Network.State.Implementing);
        Mockito.when(n.getTrafficType()).thenReturn(TrafficType.Guest);
        Mockito.when(n.getMode()).thenReturn(Mode.Dhcp);
        Mockito.when(n.getNetworkOfferingId()).thenReturn(OFFERING_ID);
        Mockito.when(n.getDataCenterId()).thenReturn(ZONE_ID);
        Mockito.when(n.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Mockito.lenient().when(n.getCidr()).thenReturn("192.1.64.0/18");
        Mockito.lenient().when(n.getNetworkCidr()).thenReturn("192.1.0.0/16");
        Mockito.when(n.getGateway()).thenReturn("192.1.128.3");
        return n;
    }

    @Test
    public void implementPutsTheNetworkOnTheTenantVlan() throws Exception {
        detail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_VLAN, "1001");

        Network n = guru.implement(implementing(), offering, null, null);

        Assert.assertEquals("vlan://1001", n.getBroadcastUri().toString());
        Assert.assertEquals(BroadcastDomainType.Vlan, n.getBroadcastDomainType());
        Assert.assertEquals("192.1.64.0/18", n.getCidr());
        Assert.assertEquals("192.1.0.0/16", n.getNetworkCidr());
        Assert.assertEquals("192.1.128.3", n.getGateway());
    }

    @Test
    public void implementFailsWithoutARecordedVlan() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> guru.implement(implementing(), offering, null, null));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("net-uuid"));
    }

    // ------------------------------------------------------------------ NIC addresses

    private VirtualMachineProfile vmOfType(final VirtualMachine.Type type) {
        VirtualMachineProfile vm = Mockito.mock(VirtualMachineProfile.class);
        Mockito.lenient().when(vm.getType()).thenReturn(type);
        return vm;
    }

    @Test
    public void aNicWithoutAProfileStillGetsAPoolAddress() throws Exception {
        Network n = implementing();
        detail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_POOL, "192.1.64.0/18");
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(new java.util.ArrayList<>());

        NicProfile nic = guru.inPool(n, null, vmOfType(VirtualMachine.Type.User));

        Assert.assertEquals("192.1.64.1", nic.getRequestedIPv4());
    }

    @Test
    public void anInstanceMayAskForAPoolAddressOnly() throws Exception {
        Network n = implementing();
        detail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_POOL, "192.1.64.0/18");
        NicProfile inside = new NicProfile("192.1.64.77", null);
        NicProfile outside = new NicProfile("192.1.128.3", null);     // in the subnet, but the fabric's

        Assert.assertEquals("192.1.64.77", guru.inPool(n, inside, vmOfType(VirtualMachine.Type.User)).getRequestedIPv4());
        Assert.assertThrows(InvalidParameterValueException.class, () -> guru.inPool(n, outside, vmOfType(VirtualMachine.Type.User)));
    }

    @Test
    public void theRoutersOwnAddressIsLeftToCloudStack() throws Exception {
        Network n = implementing();
        detail(NETWORK_ID, OnesGuestNetworkGuru.DETAIL_POOL, "192.1.64.0/18");
        NicProfile router = new NicProfile("192.1.128.3", null);

        Assert.assertEquals("192.1.128.3", guru.inPool(n, router, vmOfType(VirtualMachine.Type.DomainRouter)).getRequestedIPv4());
    }

    @Test
    public void noPoolOnRecordIsAnError() {
        Network n = implementing();

        Assert.assertThrows(CloudRuntimeException.class, () -> guru.inPool(n, null, vmOfType(VirtualMachine.Type.User)));
    }

    @Test
    public void secondaryAndOtherReservedAddressesAreSkipped() throws Exception {
        Network n = implementing();
        // getUsedIpsInNetwork: NIC, secondary NIC and internal load-balancer addresses alike
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(new java.util.ArrayList<>(Arrays.asList("192.1.64.1", "192.1.64.2")));

        Assert.assertEquals("192.1.64.3", guru.freeAddress(n, "192.1.64.0/18"));
        Mockito.verifyNoInteractions(nicDao);
    }

    @Test
    public void nicAddressesStartAtTheBottomOfThePoolAndSkipUsedOnes() throws Exception {
        Network n = implementing();
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Collections.emptyList());
        Assert.assertEquals("192.1.64.1", guru.freeAddress(n, "192.1.64.0/18"));     // no address held back

        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Arrays.asList("192.1.64.1", "192.1.64.2"));
        Assert.assertEquals("192.1.64.3", guru.freeAddress(n, "192.1.64.0/18"));
    }

    @Test
    public void nicAddressesNeverTakeTheGateway() throws Exception {
        Network n = implementing();
        Mockito.when(n.getGateway()).thenReturn("192.1.64.1");
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Collections.emptyList());

        Assert.assertEquals("192.1.64.2", guru.freeAddress(n, "192.1.64.0/18"));
    }

    @Test
    public void everyPoolSizeIsUsedFromDotOne() throws Exception {
        Network n = implementing();
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Collections.emptyList());

        Assert.assertEquals("10.0.0.1", guru.freeAddress(n, "10.0.0.0/27"));
        Assert.assertEquals("10.0.0.1", guru.freeAddress(n, "10.0.0.0/28"));      // 14 usable
        Assert.assertEquals("10.0.0.1", guru.freeAddress(n, "10.0.0.0/29"));      // 6 usable: used to be always "full"
        Assert.assertEquals("10.0.0.1", guru.freeAddress(n, "10.0.0.0/30"));      // 2 usable
    }

    @Test
    public void aSmallPoolStillSkipsTheGatewayAndUsedAddresses() throws Exception {
        Network n = implementing();
        Mockito.when(n.getGateway()).thenReturn("10.0.0.1");
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Arrays.asList("10.0.0.2", "10.0.0.3"));

        Assert.assertEquals("10.0.0.4", guru.freeAddress(n, "10.0.0.0/29"));
    }

    @Test
    public void aFullPoolIsReported() {
        Network n = implementing();
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Arrays.asList("10.0.0.1", "10.0.0.2"));

        Assert.assertThrows(InsufficientAddressCapacityException.class, () -> guru.freeAddress(n, "10.0.0.0/30"));
    }

    @Test
    public void aFullLargePoolIsReported() {
        Network n = implementing();
        Mockito.when(networkModel.getUsedIpsInNetwork(n)).thenReturn(Arrays.asList("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4",
                "10.0.0.5", "10.0.0.6", "10.0.0.7", "10.0.0.8", "10.0.0.9", "10.0.0.10", "10.0.0.11", "10.0.0.12",
                "10.0.0.13", "10.0.0.14", "10.0.0.15", "10.0.0.16", "10.0.0.17", "10.0.0.18", "10.0.0.19", "10.0.0.20", "10.0.0.21",
                "10.0.0.22", "10.0.0.23", "10.0.0.24", "10.0.0.25", "10.0.0.26", "10.0.0.27", "10.0.0.28", "10.0.0.29", "10.0.0.30"));

        Assert.assertThrows(InsufficientAddressCapacityException.class, () -> guru.freeAddress(n, "10.0.0.0/27"));
    }

    // ------------------------------------------------------------------ shutdown / trash

    private NetworkProfile profile() {
        NetworkProfile p = Mockito.mock(NetworkProfile.class);
        Mockito.when(p.getId()).thenReturn(NETWORK_ID);
        Mockito.when(p.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        return p;
    }

    @Test
    public void shutdownTakesTheNetworksHostsOutOfTheTenant() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        detail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01,gpu-02");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeallocateOnesServersCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));

        guru.shutdown(profile(), offering);

        DeallocateOnesServersCommand cmd = sent(DeallocateOnesServersCommand.class).get(0);
        Assert.assertEquals(FABRIC, cmd.getFabricName());
        Assert.assertEquals("cs0123456789", cmd.getTenantName());
        Assert.assertEquals(Arrays.asList("gpu-01", "gpu-02"), cmd.getServerNames());
        Mockito.verify(networkDetailsDao).removeDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS);
        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());      // the tenant stays until trash
        // read, removed and cleared under the lock prepare() records hosts under
        Assert.assertEquals(Collections.singletonList("ones.hosts." + NETWORK_ID), locks);
    }

    @Test
    public void hostsWhoseListCannotBeLockedStayRecordedAndInTheTenant() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        detail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01");
        unlockable = "ones.hosts." + NETWORK_ID;

        Network n = Mockito.mock(Network.class);
        Mockito.when(n.getId()).thenReturn(NETWORK_ID);
        Mockito.when(n.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Assert.assertFalse("the tenant is kept while hosts may be in it", guru.trash(n, offering));

        Assert.assertTrue(sent(DeallocateOnesServersCommand.class).isEmpty());
        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());
        Mockito.verify(networkDetailsDao, Mockito.never()).removeDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS);
    }

    @Test
    public void shutdownKeepsTheHostListWhenOnesFails() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        detail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeallocateOnesServersCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1), false, "fabric busy"));

        guru.shutdown(profile(), offering);

        Mockito.verify(networkDetailsDao, Mockito.never()).removeDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS);
    }

    @Test
    public void shutdownWithNoHostsSendsNothing() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");

        guru.shutdown(profile(), offering);

        Mockito.verifyNoInteractions(agentMgr);
    }

    private Network trashed() {
        Network n = Mockito.mock(Network.class);
        Mockito.when(n.getId()).thenReturn(NETWORK_ID);
        Mockito.when(n.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        return n;
    }

    @Test
    public void trashDeletesTheTenant() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeleteOnesTenantCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));

        Assert.assertTrue(guru.trash(trashed(), offering));

        DeleteOnesTenantCommand cmd = sent(DeleteOnesTenantCommand.class).get(0);
        Assert.assertEquals(FABRIC, cmd.getFabricName());
        Assert.assertEquals("cs0123456789", cmd.getTenantName());
        Mockito.verify(networkDetailsDao).removeDetails(NETWORK_ID);
    }

    @Test
    public void trashFailsAndKeepsTheDetailsWhenOnesCannotDelete() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeleteOnesTenantCommand.class)))
                .thenReturn(null);

        Assert.assertFalse(guru.trash(trashed(), offering));
        Mockito.verify(networkDetailsDao, Mockito.never()).removeDetails(NETWORK_ID);
    }

    @Test
    public void trashKeepsTheTenantWhileHostsCannotBeTakenOut() {
        detail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME, "cs0123456789");
        detail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01");
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(DeallocateOnesServersCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1), false, "could not release the DPU VFs of gpu-01"));

        Assert.assertFalse(guru.trash(trashed(), offering));

        Assert.assertTrue(sent(DeleteOnesTenantCommand.class).isEmpty());
        Mockito.verify(networkDetailsDao, Mockito.never()).removeDetails(NETWORK_ID);
    }

    @Test
    public void trashOfANetworkWithoutATenantSendsNothing() {
        Assert.assertTrue(guru.trash(trashed(), offering));
        Mockito.verifyNoInteractions(agentMgr);
    }
}
