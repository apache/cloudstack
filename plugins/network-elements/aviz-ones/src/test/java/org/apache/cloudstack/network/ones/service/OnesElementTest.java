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
import java.util.function.BooleanSupplier;

import org.apache.cloudstack.network.ones.agent.api.AllocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.apache.cloudstack.network.ones.agent.api.RemoveOnesEdgeCommand;
import org.apache.cloudstack.network.ones.api.command.DeleteOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.command.ListOnesProvidersCmd;
import org.apache.cloudstack.network.ones.api.command.UpdateOnesProviderCmd;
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

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.deploy.DeployDestination;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.network.Network.Capability;
import com.cloud.network.Network.Service;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVMMapDao;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkDetailVO;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.network.dao.NetworkServiceMapDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.lb.LoadBalancingRule;
import com.cloud.network.rules.LoadBalancer;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.utils.exception.CloudRuntimeException;

@RunWith(MockitoJUnitRunner.Silent.class)
public class OnesElementTest {

    private static final long NETWORK_ID = 42L;
    private static final long PHYSNET_ID = 200L;
    private static final long ONES_HOST_ID = 5L;
    private static final String TENANT = "cs0123456789";

    @Mock
    private OnesProviderDao onesProviderDao;
    @Mock
    private HostDao hostDao;
    @Mock
    private AgentManager agentMgr;
    @Mock
    private NetworkDetailsDao networkDetailsDao;
    @Mock
    private NetworkModel networkModel;
    @Mock
    private NetworkServiceMapDao ntwkSrvcDao;

    @Mock
    private OnesProviderVO provider;
    @Mock
    private HostVO onesHost;
    @Mock
    private Network network;
    @Mock
    private DeployDestination dest;
    @Mock
    private Host gpuHost;

    @Mock
    private PortForwardingRulesDao portForwardingRulesDao;
    @Mock
    private LoadBalancerDao loadBalancerDao;
    @Mock
    private LoadBalancerVMMapDao lbVmMapDao;
    @Mock
    private IPAddressDao ipAddressDao;

    @Mock
    private OnesEdgeBuilder edgeBuilder;
    @Mock
    private NetworkDao networkDao;

    private OnesElement element;
    private final List<String> locks = new java.util.ArrayList<>();

    @Before
    public void setUp() {
        element = new OnesElement() {
            @Override
            protected OnesEdgeBuilder edgeBuilder() {
                return edgeBuilder;
            }

            @Override
            protected boolean underLock(final String name, final BooleanSupplier work) {
                locks.add(name);
                return work.getAsBoolean();      // GlobalLock needs the database
            }
        };
        element.onesProviderDao = onesProviderDao;
        element.hostDao = hostDao;
        element.agentMgr = agentMgr;
        element.networkDetailsDao = networkDetailsDao;
        element.networkModel = networkModel;
        element.ntwkSrvcDao = ntwkSrvcDao;
        element.portForwardingRulesDao = portForwardingRulesDao;
        element.loadBalancerDao = loadBalancerDao;
        element.lbVmMapDao = lbVmMapDao;
        element.ipAddressDao = ipAddressDao;
        element.networkDao = networkDao;

        Mockito.when(network.getId()).thenReturn(NETWORK_ID);
        Mockito.when(network.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Mockito.when(networkModel.isProviderForNetwork(OnesElement.AVIZ_ONES, NETWORK_ID)).thenReturn(true);
        Mockito.when(ntwkSrvcDao.canProviderSupportServiceInNetwork(NETWORK_ID, Service.Connectivity, OnesElement.AVIZ_ONES)).thenReturn(true);
        Mockito.when(provider.getHostId()).thenReturn(ONES_HOST_ID);
        Mockito.when(provider.getFabricName()).thenReturn("fab1");
        Mockito.when(onesProviderDao.listByPhysicalNetwork(PHYSNET_ID)).thenReturn(Collections.singletonList(provider));
        Mockito.when(onesHost.getId()).thenReturn(ONES_HOST_ID);
        Mockito.when(hostDao.findById(ONES_HOST_ID)).thenReturn(onesHost);
        Mockito.when(gpuHost.getName()).thenReturn("gpu-02");
        Mockito.when(dest.getHost()).thenReturn(gpuHost);
        detail(OnesElement.DETAIL_TENANT_NAME, TENANT);
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(AllocateOnesServersCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));
    }

    private void detail(final String key, final String value) {
        Mockito.when(networkDetailsDao.findDetail(NETWORK_ID, key)).thenReturn(new NetworkDetailVO(NETWORK_ID, key, value, false));
    }

    private AllocateOnesServersCommand allocateSent() {
        ArgumentCaptor<AllocateOnesServersCommand> c = ArgumentCaptor.forClass(AllocateOnesServersCommand.class);
        Mockito.verify(agentMgr).easySend(ArgumentMatchers.eq(ONES_HOST_ID), c.capture());
        return c.getValue();
    }

    // ------------------------------------------------------------------ prepare: hosts join the tenant

    @Test
    public void theFirstVmOnAHostAddsTheHostToTheTenantShared() throws Exception {
        Assert.assertTrue(element.prepare(network, null, null, dest, null));

        AllocateOnesServersCommand cmd = allocateSent();
        Assert.assertEquals("fab1", cmd.getFabricName());
        Assert.assertEquals(TENANT, cmd.getTenantName());
        Assert.assertEquals(Collections.singletonList("gpu-02"), cmd.getServerNames());
        Assert.assertTrue(cmd.isShared());
        Assert.assertEquals(900, cmd.getWait());
        Mockito.verify(networkDetailsDao).removeDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS);
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02", false);
    }

    @Test
    public void theHostListIsReadAllocatedAndWrittenUnderTheNetworksLock() throws Exception {
        Assert.assertTrue(element.prepare(network, null, null, dest, null));

        Assert.assertEquals(Collections.singletonList("ones.hosts." + NETWORK_ID), locks);
    }

    @Test
    public void aSecondHostIsAppended() throws Exception {
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01");

        Assert.assertTrue(element.prepare(network, null, null, dest, null));

        Assert.assertEquals(Collections.singletonList("gpu-02"), allocateSent().getServerNames());
        Mockito.verify(networkDetailsDao).addDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01,gpu-02", false);
    }

    @Test
    public void aHostAlreadyInTheTenantIsNotAddedAgain() throws Exception {
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-01,gpu-02");

        Assert.assertTrue(element.prepare(network, null, null, dest, null));

        Mockito.verifyNoInteractions(agentMgr);
        Mockito.verify(networkDetailsDao, Mockito.never()).addDetail(ArgumentMatchers.anyLong(), ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.anyBoolean());
    }

    @Test
    public void aRefusedAllocationFailsTheDeploymentAndRecordsNothing() {
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(AllocateOnesServersCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1), false, "server not in fabric"));

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> element.prepare(network, null, null, dest, null));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("server not in fabric"));
        Mockito.verify(networkDetailsDao, Mockito.never()).addDetail(ArgumentMatchers.anyLong(), ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.anyBoolean());
    }

    @Test
    public void noAnswerFromTheResourceFailsTheDeployment() {
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(AllocateOnesServersCommand.class)))
                .thenReturn(null);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> element.prepare(network, null, null, dest, null));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("no answer"));
    }

    @Test
    public void aNetworkWithoutATenantRecordFails() {
        Mockito.when(networkDetailsDao.findDetail(NETWORK_ID, OnesElement.DETAIL_TENANT_NAME)).thenReturn(null);

        Assert.assertThrows(CloudRuntimeException.class, () -> element.prepare(network, null, null, dest, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void networksOfOtherProvidersAreLeftAlone() throws Exception {
        Mockito.when(networkModel.isProviderForNetwork(OnesElement.AVIZ_ONES, NETWORK_ID)).thenReturn(false);

        Assert.assertFalse(element.prepare(network, null, null, dest, null));
        Assert.assertFalse(element.implement(network, null, null, null));
        Assert.assertFalse(element.release(network, null, null, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void aPlacementWithoutAHostDoesNothing() throws Exception {
        Mockito.when(dest.getHost()).thenReturn(null);

        Assert.assertFalse(element.prepare(network, null, null, dest, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void releasingANicNeverTakesTheHostOut() throws Exception {
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02");

        Assert.assertTrue(element.release(network, null, null, null));
        Assert.assertTrue(element.shutdown(network, null, true));
        Assert.assertTrue(element.destroy(network, null));
        Mockito.verifyNoInteractions(agentMgr);
    }

    // ------------------------------------------------------------------ edge on the Aviz Gateway

    private void edgeServices(final Service... services) {
        for (Service svc : services) {
            Mockito.when(ntwkSrvcDao.canProviderSupportServiceInNetwork(NETWORK_ID, svc, OnesElement.AVIZ_ONES)).thenReturn(true);
        }
    }

    private void gateway() {
        Mockito.when(provider.getGatewayUrl()).thenReturn("https://gw.example.com:8090");
        Mockito.when(provider.getGatewayToken()).thenReturn("token");
    }

    private ConfigureOnesEdgeCommand edge() {
        ConfigureOnesEdgeCommand cmd = new ConfigureOnesEdgeCommand(TENANT, "203.0.113.100", Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList());
        Mockito.when(edgeBuilder.build(ArgumentMatchers.eq(network), ArgumentMatchers.eq(TENANT), ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.anyBoolean(), ArgumentMatchers.anyBoolean(), ArgumentMatchers.anyBoolean())).thenReturn(cmd);
        return cmd;
    }

    private void gatewayAnswers(final boolean ok) {
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(ConfigureOnesEdgeCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1), ok, ok ? null : "gateway said no"));
    }

    @Test
    public void rulesBeforeTheFirstHostWaitForItButAreCheckedNow() throws Exception {
        edgeServices(Service.PortForwarding);
        edge();

        Assert.assertTrue(element.applyPFRules(network, Collections.emptyList()));
        Mockito.verify(edgeBuilder).build(network, TENANT, false, true, false, false);
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void aRuleTheGatewayCouldNotTakeIsRefusedBeforeTheFirstHost() {
        edgeServices(Service.PortForwarding);
        Mockito.when(edgeBuilder.build(ArgumentMatchers.eq(network), ArgumentMatchers.eq(TENANT), ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.anyBoolean(), ArgumentMatchers.anyBoolean(), ArgumentMatchers.anyBoolean()))
                .thenThrow(new CloudRuntimeException("Port forward pf covers 300 ports"));

        ResourceUnavailableException e = Assert.assertThrows(ResourceUnavailableException.class,
                () -> element.applyPFRules(network, Collections.emptyList()));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("300 ports"));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void aPortForwardPutsTheWholeEdgeOnTheGateway() throws Exception {
        edgeServices(Service.SourceNat, Service.PortForwarding, Service.Firewall);
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02");
        gateway();
        ConfigureOnesEdgeCommand cmd = edge();
        gatewayAnswers(true);

        Assert.assertTrue(element.applyPFRules(network, Collections.emptyList()));

        Mockito.verify(edgeBuilder).build(network, TENANT, true, true, false, true);
        Mockito.verify(agentMgr).easySend(ONES_HOST_ID, cmd);
        Assert.assertEquals(OnesElement.EDGE_WAIT_S, cmd.getWait());
    }

    @Test
    public void aGatewayFailureFailsTheRule() throws Exception {
        edgeServices(Service.Lb);
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02");
        gateway();
        edge();
        gatewayAnswers(false);

        ResourceUnavailableException e = Assert.assertThrows(ResourceUnavailableException.class,
                () -> element.applyLBRules(network, Collections.emptyList()));      // false would read as "not mine"
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("gateway said no"));
    }

    @Test
    public void edgeServicesWithoutAGatewayFail() throws Exception {
        edgeServices(Service.PortForwarding);
        detail(OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02");

        ResourceUnavailableException e = Assert.assertThrows(ResourceUnavailableException.class,
                () -> element.applyPFRules(network, Collections.emptyList()));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("no Aviz Gateway"));
        Mockito.verifyNoInteractions(agentMgr, edgeBuilder);
    }

    @Test
    public void rulesOfAServiceTheNetworkDoesNotGetFromUsAreNotOurs() throws Exception {
        Assert.assertFalse(element.applyPFRules(network, Collections.emptyList()));
        Assert.assertFalse(element.applyLBRules(network, Collections.emptyList()));
        Assert.assertFalse(element.applyFWRules(network, Collections.emptyList()));
        Mockito.verifyNoInteractions(agentMgr);
    }

    @Test
    public void theFirstHostBringsTheEdgeAndItsFailureDoesNotFailTheVm() throws Exception {
        edgeServices(Service.SourceNat);
        gateway();
        edge();
        gatewayAnswers(false);
        Mockito.when(networkDetailsDao.findDetail(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS))
                .thenReturn(null, new NetworkDetailVO(NETWORK_ID, OnesElement.DETAIL_ALLOCATED_HOSTS, "gpu-02", false));

        Assert.assertTrue(element.prepare(network, null, null, dest, null));

        Mockito.verify(agentMgr).easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(ConfigureOnesEdgeCommand.class));
    }

    @Test
    public void shutdownTakesTheEdgeOffTheGateway() throws Exception {
        edgeServices(Service.SourceNat);
        gateway();
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(RemoveOnesEdgeCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1)));

        Assert.assertTrue(element.shutdown(network, null, true));

        ArgumentCaptor<RemoveOnesEdgeCommand> c = ArgumentCaptor.forClass(RemoveOnesEdgeCommand.class);
        Mockito.verify(agentMgr).easySend(ArgumentMatchers.eq(ONES_HOST_ID), c.capture());
        Assert.assertEquals(TENANT, c.getValue().getTenantName());
    }

    @Test
    public void aGatewayCleanupFailureFailsTheTeardownSoItIsRetried() {
        edgeServices(Service.SourceNat);
        gateway();
        Mockito.when(agentMgr.easySend(ArgumentMatchers.eq(ONES_HOST_ID), ArgumentMatchers.any(RemoveOnesEdgeCommand.class)))
                .thenAnswer(i -> new Answer(i.getArgument(1), false, "gateway unreachable"));

        ResourceUnavailableException e = Assert.assertThrows(ResourceUnavailableException.class, () -> element.shutdown(network, null, true));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("gateway unreachable"));
        Assert.assertThrows(ResourceUnavailableException.class, () -> element.destroy(network, null));
    }

    private LoadBalancingRule lbRule(final String algorithm, final String protocol, final boolean onSourceNat) {
        LoadBalancer lb = Mockito.mock(LoadBalancer.class);
        Mockito.lenient().when(lb.getSourceIpAddressId()).thenReturn(77L);
        IPAddressVO ip = Mockito.mock(IPAddressVO.class);
        Mockito.lenient().when(ip.isSourceNat()).thenReturn(onSourceNat);
        Mockito.lenient().when(ipAddressDao.findById(77L)).thenReturn(ip);
        LoadBalancingRule rule = Mockito.mock(LoadBalancingRule.class);
        Mockito.lenient().when(rule.getLb()).thenReturn(lb);
        Mockito.lenient().when(rule.getAlgorithm()).thenReturn(algorithm);
        Mockito.lenient().when(rule.getLbProtocol()).thenReturn(protocol);
        Mockito.lenient().when(rule.getSourcePortStart()).thenReturn(80);
        Mockito.lenient().when(rule.getSourcePortEnd()).thenReturn(80);
        return rule;
    }

    @Test
    public void loadBalancerRulesMustFitTheGatewayVips() {
        edgeServices(Service.Lb);

        Assert.assertTrue(element.validateLBRule(network, lbRule("roundrobin", "tcp", false)));
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.validateLBRule(network, lbRule("leastconn", "tcp", false)));
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.validateLBRule(network, lbRule("roundrobin", "ssl", false)));
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.validateLBRule(network, lbRule("roundrobin", "tcp", true)));

        // a source allow-list the gateway would not enforce: refused (create and update both validate)
        LoadBalancingRule limited = lbRule("roundrobin", "tcp", false);
        Mockito.when(limited.getCidrList()).thenReturn("198.51.100.0/24");
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.validateLBRule(network, limited));
        LoadBalancingRule blank = lbRule("roundrobin", "udp", false);
        Mockito.when(blank.getCidrList()).thenReturn(" ");
        Assert.assertTrue(element.validateLBRule(network, blank));
    }

    // ------------------------------------------------------------------ provider description

    @Test
    public void describesItsServices() {
        Assert.assertEquals("AvizOnes", element.getProvider().getName());
        Assert.assertEquals(new HashSet<>(Arrays.asList(Service.Connectivity, Service.SourceNat, Service.Firewall, Service.PortForwarding,
                Service.Lb)), element.getCapabilities().keySet());
        String stickiness = element.getCapabilities().get(Service.Lb).get(Capability.SupportedStickinessMethods);
        Assert.assertTrue(stickiness, stickiness.contains("SourceBased") && !stickiness.contains("LbCookie") && !stickiness.contains("AppCookie"));
        Assert.assertEquals("roundrobin", element.getCapabilities().get(Service.Lb).get(Capability.SupportedLBAlgorithms));
        Assert.assertFalse(element.getCapabilities().get(Service.Firewall).containsKey(Capability.TrafficStatistics));
        Assert.assertTrue(element.verifyServicesCombination(new HashSet<>(Arrays.asList(Service.Connectivity, Service.Dhcp))));
        Assert.assertFalse(element.verifyServicesCombination(Collections.singleton(Service.Dhcp)));
        // the gateway keeps port forwards in the tenant's internet access, which SourceNat makes
        Assert.assertFalse(element.verifyServicesCombination(new HashSet<>(Arrays.asList(Service.Connectivity, Service.PortForwarding))));
        Assert.assertTrue(element.verifyServicesCombination(new HashSet<>(Arrays.asList(Service.Connectivity, Service.SourceNat,
                Service.PortForwarding))));
        // core gives an isolated network public addresses only with SourceNat, and a VIP needs one
        Assert.assertFalse(element.verifyServicesCombination(new HashSet<>(Arrays.asList(Service.Connectivity, Service.Lb))));
        Assert.assertTrue(element.verifyServicesCombination(new HashSet<>(Arrays.asList(Service.Connectivity, Service.SourceNat,
                Service.Lb))));
        Assert.assertEquals(4, element.getCommands().size());
        // core checks a port forward's protocol against this: sctp and the like never reach the gateway
        Assert.assertEquals("tcp,udp", element.getCapabilities().get(Service.PortForwarding).get(Capability.SupportedProtocols));
    }

    // ------------------------------------------------------------------ provider API

    private UpdateOnesProviderCmd update(final String gatewayUrl) {
        UpdateOnesProviderCmd cmd = Mockito.mock(UpdateOnesProviderCmd.class);
        Mockito.when(cmd.getId()).thenReturn(7L);
        Mockito.when(cmd.getGatewayUrl()).thenReturn(gatewayUrl);
        return cmd;
    }

    @Test
    public void updateStoresKeepsAndClearsAGatewaySetting() {
        OnesProviderVO vo = new OnesProviderVO();
        ReflectionTestUtils.setField(vo, "id", 7L);       // as the DAO would return it
        Mockito.when(onesProviderDao.findById(7L)).thenReturn(vo);

        element.updateOnesProvider(update(" https://gw.example.com:8090 "));
        Assert.assertEquals("https://gw.example.com:8090", vo.getGatewayUrl());
        Mockito.verify(onesProviderDao).update(7L, vo);

        element.updateOnesProvider(update(null));           // not given: unchanged
        Assert.assertEquals("https://gw.example.com:8090", vo.getGatewayUrl());

        element.updateOnesProvider(update(""));             // blank: cleared
        Assert.assertNull(vo.getGatewayUrl());
    }

    private OnesProviderVO providerWithGateway(final Network.State networkState, final Service edgeService) {
        OnesProviderVO vo = new OnesProviderVO();
        ReflectionTestUtils.setField(vo, "id", 7L);
        ReflectionTestUtils.setField(vo, "physicalNetworkId", PHYSNET_ID);
        vo.setGatewayUrl("https://gw-a.example.com:8090");
        Mockito.when(onesProviderDao.findById(7L)).thenReturn(vo);
        NetworkVO n = Mockito.mock(NetworkVO.class);
        Mockito.lenient().when(n.getId()).thenReturn(NETWORK_ID);
        Mockito.lenient().when(n.getName()).thenReturn("tenant-a");
        Mockito.lenient().when(n.getState()).thenReturn(networkState);
        Mockito.when(networkDao.listByPhysicalNetwork(PHYSNET_ID)).thenReturn(Collections.singletonList(n));
        if (edgeService != null) {
            Mockito.lenient().when(ntwkSrvcDao.canProviderSupportServiceInNetwork(NETWORK_ID, edgeService, OnesElement.AVIZ_ONES)).thenReturn(true);
        }
        return vo;
    }

    @Test
    public void theGatewayCannotBeReplacedWhileANetworkHasItsEdgeOnIt() {
        OnesProviderVO vo = providerWithGateway(Network.State.Implemented, Service.Lb);

        // the new gateway would get the updates and the old one would keep the NAT, VIPs and rules
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> element.updateOnesProvider(update("https://gw-b.example.com:8090")));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("tenant-a"));
        Assert.assertEquals("https://gw-a.example.com:8090", vo.getGatewayUrl());
        Mockito.verify(onesProviderDao, Mockito.never()).update(ArgumentMatchers.anyLong(), ArgumentMatchers.any());

        // the same gateway (a new token or CA) is fine
        element.updateOnesProvider(update("https://gw-a.example.com:8090"));
        element.updateOnesProvider(update(null));
        Mockito.verify(onesProviderDao, Mockito.times(2)).update(7L, vo);

        // clearing it is how an operator gives up on a gateway that is gone for good
        element.updateOnesProvider(update(""));
        Assert.assertNull(vo.getGatewayUrl());
    }

    @Test
    public void theGatewayCanBeReplacedWhenNoNetworkHasAnEdge() {
        OnesProviderVO vo = providerWithGateway(Network.State.Allocated, Service.Lb);     // never implemented
        element.updateOnesProvider(update("https://gw-b.example.com:8090"));
        Assert.assertEquals("https://gw-b.example.com:8090", vo.getGatewayUrl());
    }

    @Test
    public void theGatewayCanBeReplacedUnderNetworksWithConnectivityOnly() {
        OnesProviderVO vo = providerWithGateway(Network.State.Implemented, null);
        element.updateOnesProvider(update("https://gw-b.example.com:8090"));
        Assert.assertEquals("https://gw-b.example.com:8090", vo.getGatewayUrl());
    }

    private DeleteOnesProviderCmd deleteProvider(final Network.State state) {
        NetworkVO n = Mockito.mock(NetworkVO.class);
        Mockito.when(n.getId()).thenReturn(NETWORK_ID);
        Mockito.lenient().when(n.getState()).thenReturn(state);
        Mockito.when(provider.getPhysicalNetworkId()).thenReturn(PHYSNET_ID);
        Mockito.when(onesProviderDao.findById(7L)).thenReturn(provider);
        Mockito.when(networkDao.listByPhysicalNetwork(PHYSNET_ID)).thenReturn(Collections.singletonList(n));
        DeleteOnesProviderCmd cmd = Mockito.mock(DeleteOnesProviderCmd.class);
        Mockito.when(cmd.getId()).thenReturn(7L);
        return cmd;
    }

    @Test
    public void aProviderWhoseNetworkIsOnlyShutDownCannotBeDeleted() {
        // a Shutdown network still owns its ONES tenant, and deleting it needs the provider
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> element.deleteOnesProvider(deleteProvider(Network.State.Shutdown)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("still uses it"));
        Mockito.verify(onesProviderDao, Mockito.never()).remove(ArgumentMatchers.anyLong());
    }

    @Test
    public void aDestroyedNetworkThatStillHasItsTenantBlocksTheDeleteToo() {
        Assert.assertThrows(CloudRuntimeException.class, () -> element.deleteOnesProvider(deleteProvider(Network.State.Destroy)));
    }

    @Test
    public void updateOfAnUnknownProviderFails() {
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.updateOnesProvider(update(null)));
    }

    @Test
    public void listNeedsAnIdOrAPhysicalNetwork() {
        ListOnesProvidersCmd cmd = Mockito.mock(ListOnesProvidersCmd.class);
        Assert.assertThrows(InvalidParameterValueException.class, () -> element.listOnesProviders(cmd));

        Mockito.when(cmd.getId()).thenReturn(7L);
        Mockito.when(onesProviderDao.findById(7L)).thenReturn(provider);
        Assert.assertEquals(Collections.singletonList(provider), element.listOnesProviders(cmd));
    }
}
