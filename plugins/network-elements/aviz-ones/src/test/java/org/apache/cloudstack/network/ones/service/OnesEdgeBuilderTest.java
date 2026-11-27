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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.FirewallRule;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.PortMapping;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.Vip;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.dao.FirewallRulesCidrsDao;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LBStickinessPolicyDao;
import com.cloud.network.dao.LBStickinessPolicyVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVMMapDao;
import com.cloud.network.dao.LoadBalancerVMMapVO;
import com.cloud.network.dao.LoadBalancerVO;
import com.cloud.network.rules.FirewallRule.Purpose;
import com.cloud.network.rules.FirewallRule.State;
import com.cloud.network.rules.FirewallRule.TrafficType;
import com.cloud.network.rules.FirewallRuleVO;
import com.cloud.network.rules.LoadBalancerContainer.Scheme;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;

@RunWith(MockitoJUnitRunner.Silent.class)
public class OnesEdgeBuilderTest {

    private static final long NETWORK_ID = 42L;
    private static final String TENANT = "cs0123456789";
    private static final long SNAT_ID = 1L;
    private static final long PF_IP_ID = 2L;
    private static final long LB_IP_ID = 3L;

    @Mock
    private IPAddressDao ipAddressDao;
    @Mock
    private PortForwardingRulesDao portForwardingRulesDao;
    @Mock
    private LoadBalancerDao loadBalancerDao;
    @Mock
    private LoadBalancerVMMapDao lbVmMapDao;
    @Mock
    private LBStickinessPolicyDao lbStickinessPolicyDao;
    @Mock
    private FirewallRulesDao firewallRulesDao;
    @Mock
    private FirewallRulesCidrsDao firewallRulesCidrsDao;
    @Mock
    private NetworkModel networkModel;
    @Mock
    private Network network;

    private OnesEdgeBuilder builder;
    private final List<PortForwardingRuleVO> forwards = new ArrayList<>();
    private final List<FirewallRuleVO> ingress = new ArrayList<>();

    @Before
    public void setUp() {
        builder = new OnesEdgeBuilder(ipAddressDao, portForwardingRulesDao, loadBalancerDao, lbVmMapDao, lbStickinessPolicyDao,
                firewallRulesDao, firewallRulesCidrsDao, networkModel);
        Mockito.when(network.getId()).thenReturn(NETWORK_ID);
        IPAddressVO snat = ip(SNAT_ID, "203.0.113.100");
        Mockito.when(snat.getState()).thenReturn(IpAddress.State.Allocated);
        Mockito.when(ipAddressDao.listByAssociatedNetwork(NETWORK_ID, true)).thenReturn(Collections.singletonList(snat));
        ip(PF_IP_ID, "203.0.113.101");
        ip(LB_IP_ID, "203.0.113.102");
        Mockito.when(portForwardingRulesDao.listByNetwork(NETWORK_ID)).thenReturn(forwards);
        Mockito.when(firewallRulesDao.listByNetworkPurposeTrafficType(NETWORK_ID, Purpose.Firewall, TrafficType.Ingress)).thenReturn(ingress);
        Mockito.when(loadBalancerDao.listByNetworkIdAndScheme(NETWORK_ID, Scheme.Public)).thenReturn(new ArrayList<>());
    }

    private IPAddressVO ip(final long id, final String address) {
        IPAddressVO ip = Mockito.mock(IPAddressVO.class);
        Mockito.when(ip.getAddress()).thenReturn(new Ip(address));
        Mockito.when(ipAddressDao.findById(id)).thenReturn(ip);
        return ip;
    }

    private void forward(final State state, final String protocol, final int publicStart, final int publicEnd, final String vm, final int privateStart) {
        forward(PF_IP_ID, state, protocol, publicStart, publicEnd, vm, privateStart);
    }

    private void forward(final long ipId, final State state, final String protocol, final int publicStart, final int publicEnd, final String vm,
            final int privateStart) {
        PortForwardingRuleVO r = Mockito.mock(PortForwardingRuleVO.class);
        Mockito.when(r.getState()).thenReturn(state);
        Mockito.when(r.getProtocol()).thenReturn(protocol);
        Mockito.when(r.getSourceIpAddressId()).thenReturn(ipId);
        Mockito.when(r.getSourcePortStart()).thenReturn(publicStart);
        Mockito.when(r.getSourcePortEnd()).thenReturn(publicEnd);
        Mockito.when(r.getDestinationIpAddress()).thenReturn(new Ip(vm));
        Mockito.when(r.getDestinationPortStart()).thenReturn(privateStart);
        Mockito.when(r.getUuid()).thenReturn("pf-uuid");
        forwards.add(r);
    }

    private void allow(final long id, final long ipId, final String protocol, final Integer start, final Integer end, final String... cidrs) {
        FirewallRuleVO r = Mockito.mock(FirewallRuleVO.class);
        Mockito.when(r.getId()).thenReturn(id);
        Mockito.when(r.getState()).thenReturn(State.Active);
        Mockito.when(r.getSourceIpAddressId()).thenReturn(ipId);
        Mockito.when(r.getProtocol()).thenReturn(protocol);
        Mockito.when(r.getSourcePortStart()).thenReturn(start);
        Mockito.when(r.getSourcePortEnd()).thenReturn(end);
        Mockito.when(firewallRulesCidrsDao.getSourceCidrs(id)).thenReturn(Arrays.asList(cidrs));
        ingress.add(r);
    }

    private LoadBalancerVO loadBalancer(final long id, final String protocol, final int publicPort, final int privatePort, final String... members) {
        LoadBalancerVO lb = Mockito.mock(LoadBalancerVO.class);
        Mockito.when(lb.getId()).thenReturn(id);
        Mockito.when(lb.getState()).thenReturn(State.Active);
        Mockito.when(lb.getSourceIpAddressId()).thenReturn(LB_IP_ID);
        Mockito.when(lb.getSourcePortStart()).thenReturn(publicPort);
        Mockito.when(lb.getDefaultPortStart()).thenReturn(privatePort);
        Mockito.when(lb.getLbProtocol()).thenReturn(protocol);
        List<LoadBalancerVMMapVO> maps = new ArrayList<>();
        for (String m : members) {
            LoadBalancerVMMapVO map = Mockito.mock(LoadBalancerVMMapVO.class);
            Mockito.when(map.getInstanceIp()).thenReturn(m);
            maps.add(map);
        }
        Mockito.when(lbVmMapDao.listByLoadBalancerId(id, false)).thenReturn(maps);
        Mockito.when(loadBalancerDao.listByNetworkIdAndScheme(NETWORK_ID, Scheme.Public)).thenReturn(Collections.singletonList(lb));
        return lb;
    }

    private ConfigureOnesEdgeCommand build(final boolean firewall) {
        return builder.build(network, TENANT, true, true, true, firewall);
    }

    private static List<String> rules(final ConfigureOnesEdgeCommand cmd) {
        List<String> out = new ArrayList<>();
        for (FirewallRule r : cmd.getFirewallRules()) {
            out.add((r.isPermit() ? "permit " : "deny ") + r.getSource() + " " + r.getDestination() + " " + r.getProtocol() + " " + r.getPort());
        }
        return out;
    }

    @Test
    public void outboundTranslationUsesTheNetworksSourceNatAddress() {
        Assert.assertEquals("203.0.113.100", build(false).getSourceNatAddress());
        Assert.assertNull(builder.build(network, TENANT, false, true, true, false).getSourceNatAddress());
    }

    @Test
    public void aReleasedSourceNatAddressIsNotUsed() {
        IPAddressVO releasing = Mockito.mock(IPAddressVO.class);
        Mockito.when(releasing.getState()).thenReturn(IpAddress.State.Releasing);
        Mockito.when(ipAddressDao.listByAssociatedNetwork(NETWORK_ID, true)).thenReturn(Collections.singletonList(releasing));

        Assert.assertNull(build(false).getSourceNatAddress());
    }

    @Test
    public void portForwardsAreMappedPortByPortAndRevokedOnesLeftOut() {
        forward(State.Active, "TCP", 2222, 2223, "10.1.64.10", 22);
        forward(State.Revoke, "tcp", 8080, 8080, "10.1.64.12", 80);

        List<PortMapping> m = build(false).getPortMappings();

        Assert.assertEquals(Arrays.asList(new PortMapping("203.0.113.101", "10.1.64.10", "tcp", 2222, 22),
                new PortMapping("203.0.113.101", "10.1.64.10", "tcp", 2223, 23)), m);
    }

    @Test
    public void aPortForwardTooWideForTheGatewayIsRefused() {
        forward(State.Add, "udp", 10000, 10000 + OnesEdgeBuilder.MAX_PORTS_PER_FORWARD, "10.1.64.10", 10000);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> build(false));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("at most " + OnesEdgeBuilder.MAX_PORTS_PER_FORWARD));
    }

    @Test
    public void aLoadBalancerIsOneVipWithEveryMemberAndSourceStickiness() {
        loadBalancer(9L, "tcp", 80, 8080, "10.1.64.10", "10.1.64.12", "10.1.64.10");
        LBStickinessPolicyVO sticky = Mockito.mock(LBStickinessPolicyVO.class);
        Mockito.when(sticky.getMethodName()).thenReturn("SourceBased");
        Mockito.when(lbStickinessPolicyDao.listByLoadBalancerId(9L, false)).thenReturn(Collections.singletonList(sticky));

        List<Vip> vips = build(false).getVips();

        Assert.assertEquals(1, vips.size());
        Vip v = vips.get(0);
        Assert.assertEquals("cs-lb-9", v.getName());
        Assert.assertEquals("203.0.113.102", v.getAddress());
        Assert.assertEquals(80, v.getPort());
        Assert.assertEquals(8080, v.getBackendPort());
        Assert.assertEquals("tcp", v.getProtocol());
        Assert.assertEquals(Arrays.asList("10.1.64.10", "10.1.64.12"), v.getBackends());
        Assert.assertTrue(v.isSourceSticky());
    }

    @Test
    public void aLoadBalancerCreatedWithAnEmptyProtocolIsTcp() {
        // createLoadBalancerRule keeps an empty lbprotocol and validateLBRule accepts it
        loadBalancer(9L, "", 80, 8080, "10.1.64.10");

        List<Vip> vips = build(false).getVips();

        Assert.assertEquals(1, vips.size());
        Assert.assertEquals("tcp", vips.get(0).getProtocol());
        Assert.assertEquals("tcp", OnesEdgeBuilder.protocolOf(" "));
    }

    @Test
    public void aMappingNoIngressRuleCoversStaysClosed() {
        forward(State.Active, "tcp", 22, 22, "10.1.64.10", 22);

        Assert.assertEquals(Collections.singletonList("deny 0.0.0.0/0 10.1.64.10/32 tcp 22"), rules(build(true)));
    }

    @Test
    public void ingressRulesBecomePermitsOnTheTranslatedAddressAheadOfADeny() {
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "198.51.100.0/24", "192.0.2.7/32");

        ConfigureOnesEdgeCommand cmd = build(true);

        Assert.assertEquals(Arrays.asList("deny 0.0.0.0/0 10.1.64.10/32 tcp 22", "permit 192.0.2.7/32 10.1.64.10/32 tcp 22",
                "permit 198.51.100.0/24 10.1.64.10/32 tcp 22"), rules(cmd));
    }

    @Test
    public void ruleNamesSayWhatTheRuleDoesNotWhereItIs() {
        FirewallRule permit = OnesEdgeBuilder.rule(TENANT, "198.51.100.0/24", "10.1.64.10/32", "tcp", 22, true);

        Assert.assertTrue(permit.getName(), permit.getName().matches(TENANT + "-fw-[0-9a-f]{16}"));
        Assert.assertTrue(permit.getName().matches("^[a-z0-9][a-z0-9-]{0,39}$"));     // the gateway's name rule
        Assert.assertEquals(permit.getName(), OnesEdgeBuilder.rule(TENANT, "198.51.100.0/24", "10.1.64.10/32", "tcp", 22, true).getName());
        Assert.assertNotEquals(permit.getName(), OnesEdgeBuilder.rule(TENANT, "198.51.100.0/24", "10.1.64.10/32", "tcp", 22, false).getName());
        Assert.assertNotEquals(permit.getName(), OnesEdgeBuilder.rule(TENANT, "198.51.100.0/25", "10.1.64.10/32", "tcp", 22, true).getName());

        // adding a mapping leaves the rules of the existing one, names and all, as they were
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "198.51.100.0/24");
        List<String> before = names(build(true));
        forward(State.Active, "tcp", 8080, 8080, "10.1.64.11", 80);
        Assert.assertTrue(names(build(true)).containsAll(before));
    }

    private static List<String> names(final ConfigureOnesEdgeCommand cmd) {
        List<String> out = new ArrayList<>();
        for (FirewallRule r : cmd.getFirewallRules()) {
            out.add(r.getName());
        }
        return out;
    }

    @Test
    public void twoForwardsToOneVmPortMustAllowTheSameSources() {
        ip(SNAT_ID + 100, "203.0.113.110");
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        forward(SNAT_ID + 100, State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "198.51.100.0/24");     // the second address allows nothing

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> build(true));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("10.1.64.10:22/tcp") && e.getMessage().contains("none"));

        allow(2L, SNAT_ID + 100, "tcp", 2222, 2222, "198.51.100.0/24");
        Assert.assertEquals(Arrays.asList("deny 0.0.0.0/0 10.1.64.10/32 tcp 22", "permit 198.51.100.0/24 10.1.64.10/32 tcp 22"),
                rules(build(true)));
    }

    @Test
    public void sourcesThatAdmitTheSameAddressesAreTheSamePolicy() {
        ip(SNAT_ID + 100, "203.0.113.110");
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        forward(SNAT_ID + 100, State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "198.51.100.0/24");
        allow(2L, SNAT_ID + 100, "tcp", 2222, 2222, "198.51.100.128/25", "198.51.100.0/25");

        Assert.assertEquals(Arrays.asList("deny 0.0.0.0/0 10.1.64.10/32 tcp 22", "permit 198.51.100.0/24 10.1.64.10/32 tcp 22"),
                rules(build(true)));
    }

    @Test
    public void sourcesThatOverlapButDifferAreStillRefused() {
        ip(SNAT_ID + 100, "203.0.113.110");
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        forward(SNAT_ID + 100, State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "198.51.100.0/24");
        allow(2L, SNAT_ID + 100, "tcp", 2222, 2222, "198.51.100.0/25", "198.51.101.0/25");

        Assert.assertThrows(CloudRuntimeException.class, () -> build(true));
    }

    @Test
    public void sourcesAreWrittenInTheirCanonicalForm() {
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        allow(1L, PF_IP_ID, "tcp", 2222, 2222, "0.0.0.0/00");

        // any source, however spelled: a permit and no deny that would sort ahead of it
        Assert.assertEquals(Collections.singletonList("permit 0.0.0.0/0 10.1.64.10/32 tcp 22"), rules(build(true)));

        allow(1L, PF_IP_ID, "tcp", 2222, 2222, " 198.51.100.7/24", "198.51.100.0/024");
        Assert.assertEquals(Arrays.asList("deny 0.0.0.0/0 10.1.64.10/32 tcp 22", "permit 198.51.100.0/24 10.1.64.10/32 tcp 22"),
                rules(build(true)));
        Assert.assertEquals("2001:db8::/32", OnesEdgeBuilder.canonical("2001:db8::/32"));
    }

    @Test
    public void coverageMergesAdjacentAndContainedRanges() {
        Assert.assertEquals(OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("10.0.0.0/8"))),
                OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("10.0.0.0/9", "10.128.0.0/9", "10.1.2.0/24"))));
        Assert.assertNotEquals(OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("10.0.0.0/8"))),
                OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("10.0.0.0/9"))));
        // host bits set: the network the CIDR names
        Assert.assertEquals(OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("198.51.100.0/24"))),
                OnesEdgeBuilder.coverage(new java.util.TreeSet<>(Arrays.asList("198.51.100.7/24"))));
    }

    @Test
    public void aVipOnTheSourceNatAddressIsRefused() {
        // e.g. after updateNetwork sourcenatip=<the VIP's address>
        LoadBalancerVO lb = loadBalancer(9L, "tcp", 80, 8080, "10.1.64.10");
        Mockito.when(lb.getSourceIpAddressId()).thenReturn(SNAT_ID);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> build(false));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("203.0.113.100"));
    }

    @Test
    public void aPortForwardOfAnotherProtocolIsRefusedNotTurnedIntoTcp() {
        forward(State.Active, "sctp", 2222, 2222, "10.1.64.10", 22);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> build(false));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("sctp"));
        Assert.assertEquals("tcp", OnesEdgeBuilder.protocolOf(null));
        Assert.assertEquals("udp", OnesEdgeBuilder.protocolOf("UDP"));
    }

    @Test
    public void ingressRulesMatchByAddressProtocolAndPortRange() {
        forward(State.Active, "udp", 5000, 5001, "10.1.64.10", 5000);
        allow(1L, PF_IP_ID, "tcp", 5000, 5001, "198.51.100.0/24");      // wrong protocol
        allow(2L, LB_IP_ID, "udp", 5000, 5001, "198.51.100.1/32");      // another address
        allow(3L, PF_IP_ID, "all", null, null);                         // every port, any source

        // open to any source: a permit, and no deny to tie with it
        Assert.assertEquals(Arrays.asList("permit 0.0.0.0/0 10.1.64.10/32 udp 5000", "permit 0.0.0.0/0 10.1.64.10/32 udp 5001"),
                rules(build(true)));
    }

    @Test
    public void theRuleCoreOpensWithAUdpVipAdmitsUdp() {
        loadBalancer(9L, "udp", 53, 5353, "10.1.64.10", "10.1.64.12");
        // createLoadBalancerRule with openfirewall=true (the default): core opens the port with a rule
        // related to the load balancer, and always as tcp
        allow(1L, LB_IP_ID, "tcp", 53, 53);
        Mockito.when(ingress.get(0).getRelated()).thenReturn(9L);

        Assert.assertEquals(Arrays.asList("permit 0.0.0.0/0 10.1.64.10/32 udp 5353", "permit 0.0.0.0/0 10.1.64.12/32 udp 5353"),
                rules(build(true)));
    }

    @Test
    public void anUnrelatedTcpRuleDoesNotOpenAUdpVip() {
        loadBalancer(9L, "udp", 53, 5353, "10.1.64.10");
        allow(1L, LB_IP_ID, "tcp", 53, 53);         // made by hand, not with the VIP

        List<String> r = rules(build(true));
        Assert.assertTrue(r.toString(), r.contains("deny 0.0.0.0/0 10.1.64.10/32 udp 5353"));
        Assert.assertTrue(r.toString(), r.stream().noneMatch(x -> x.startsWith("permit")));
    }

    @Test
    public void vipBackendsAreGuardedOnTheirBackendPort() {
        loadBalancer(9L, "tcp", 443, 8443, "10.1.64.10", "10.1.64.12");
        allow(1L, LB_IP_ID, "tcp", 443, 443, "198.51.100.0/24");

        Assert.assertEquals(Arrays.asList("deny 0.0.0.0/0 10.1.64.10/32 tcp 8443", "permit 198.51.100.0/24 10.1.64.10/32 tcp 8443",
                "deny 0.0.0.0/0 10.1.64.12/32 tcp 8443", "permit 198.51.100.0/24 10.1.64.12/32 tcp 8443"), rules(build(true)));
    }

    @Test
    public void aVmPortBehindALoadBalancerCannotAlsoBePortForwarded() {
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 22);
        loadBalancer(9L, "tcp", 2223, 22, "10.1.64.10", "10.1.64.12");

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> build(false));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("10.1.64.10:22/tcp"));
    }

    @Test
    public void aPortForwardToAnotherPortOrProtocolOfAMemberIsFine() {
        forward(State.Active, "tcp", 2222, 2222, "10.1.64.10", 2222);
        forward(State.Active, "udp", 53, 53, "10.1.64.10", 22);
        loadBalancer(9L, "tcp", 2223, 22, "10.1.64.10", "10.1.64.12");

        Assert.assertEquals(2, build(false).getPortMappings().size());
    }

    @Test
    public void twoVipsCannotShareAMemberPort() {
        Vip a = new Vip("cs-lb-1", "203.0.113.102", 80, "tcp", 8080, Collections.singletonList("10.1.64.10"), false);
        Vip b = new Vip("cs-lb-2", "203.0.113.103", 81, "tcp", 8080, Collections.singletonList("10.1.64.10"), false);

        Assert.assertThrows(CloudRuntimeException.class, () -> OnesEdgeBuilder.checkBackendPorts(Collections.emptyList(), Arrays.asList(a, b)));
    }

    @Test
    public void aPortForwardWithoutASourceNatAddressIsRefused() {
        forward(State.Active, "tcp", 22, 22, "10.1.64.10", 22);
        Mockito.when(network.getUuid()).thenReturn("net-uuid");

        // the network does not get SourceNat from AvizOnes
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> builder.build(network, TENANT, false, true, false, false));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("source NAT"));
        // nor without one recorded yet
        Mockito.when(ipAddressDao.listByAssociatedNetwork(NETWORK_ID, true)).thenReturn(Collections.emptyList());
        Assert.assertThrows(CloudRuntimeException.class, () -> build(false));
    }

    @Test
    public void withoutTheFirewallServiceNothingIsFiltered() {
        forward(State.Active, "tcp", 22, 22, "10.1.64.10", 22);

        Assert.assertTrue(build(false).getFirewallRules().isEmpty());
    }
}
