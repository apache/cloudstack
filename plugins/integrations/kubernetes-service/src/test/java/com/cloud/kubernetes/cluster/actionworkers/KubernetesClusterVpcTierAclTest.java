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

package com.cloud.kubernetes.cluster.actionworkers;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.network.Network;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.vpc.NetworkACL;
import com.cloud.network.vpc.NetworkACLItem;
import com.cloud.network.vpc.NetworkACLItemDao;
import com.cloud.network.vpc.NetworkACLItemVO;
import com.cloud.network.vpc.NetworkACLService;
import com.cloud.user.Account;
import com.cloud.uservm.UserVm;
import com.cloud.utils.component.ComponentContext;
import org.apache.cloudstack.api.command.user.network.CreateNetworkACLCmd;
import org.apache.cloudstack.context.CallContext;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterVpcTierAclTest {
    @Mock
    private KubernetesCluster cluster;
    @Mock
    private NetworkACLItemDao networkACLItemDao;
    @Mock
    private NetworkACLService networkACLService;

    private final NetworkVO tier = new NetworkVO();
    private KubernetesClusterStartWorker worker;

    @Before
    public void setUp() {
        ReflectionTestUtils.setField(tier, "id", 42L);
        tier.setVpcId(1L);
        tier.setState(Network.State.Implemented);
        worker = new KubernetesClusterStartWorker(cluster, Mockito.mock(KubernetesClusterManagerImpl.class));
        worker.networkACLItemDao = networkACLItemDao;
        worker.networkACLService = networkACLService;
    }

    private void stubAclCreation(MockedStatic<ComponentContext> components) {
        components.when(() -> ComponentContext.inject(Mockito.any(CreateNetworkACLCmd.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        NetworkACLItem rule = Mockito.mock(NetworkACLItem.class);
        Mockito.when(rule.getAclId()).thenReturn(7L);
        Mockito.when(networkACLService.createNetworkACLItem(Mockito.any(CreateNetworkACLCmd.class))).thenReturn(rule);
    }

    private void verifyTierAclRules(Set<Integer> expectedPorts) throws Exception {
        ArgumentCaptor<CreateNetworkACLCmd> commands = ArgumentCaptor.forClass(CreateNetworkACLCmd.class);
        Mockito.verify(networkACLService, Mockito.times(expectedPorts.size())).createNetworkACLItem(commands.capture());
        for (CreateNetworkACLCmd command : commands.getAllValues()) {
            Assert.assertEquals(Long.valueOf(tier.getId()), command.getNetworkId());
            Assert.assertNull(command.getACLId());
            Assert.assertEquals("TCP", command.getProtocol());
            Assert.assertEquals(NetworkACLItem.TrafficType.Ingress, command.getTrafficType());
            Assert.assertEquals(NetworkACLItem.Action.Allow.toString(), command.getAction());
            Assert.assertEquals(command.getPublicStartPort(), command.getPublicEndPort());
        }
        Assert.assertEquals(expectedPorts, commands.getAllValues().stream()
                .map(CreateNetworkACLCmd::getPublicStartPort).collect(Collectors.toSet()));
        Mockito.verify(networkACLService, Mockito.times(expectedPorts.size())).applyNetworkACL(7L);
    }

    @Test
    public void createVpcTierAclRulesWithoutAclProvisionsRules() throws Exception {
        try (MockedStatic<CallContext> ignored = Mockito.mockStatic(CallContext.class);
                MockedStatic<ComponentContext> components = Mockito.mockStatic(ComponentContext.class)) {
            stubAclCreation(components);
            worker.createVpcTierAclRules(tier);
        }
        verifyTierAclRules(Set.of(6443, 22));
    }

    @Test
    public void defaultAllowSkipsRuleCreationAndRemoval() throws Exception {
        tier.setNetworkACLId(NetworkACL.DEFAULT_ALLOW);

        worker.createVpcTierAclRules(tier);
        worker.removeVpcTierAclRules(tier);

        Mockito.verifyNoInteractions(networkACLItemDao, networkACLService);
    }

    @Test
    public void removeVpcTierAclRulesWithoutAclDoesNotRemoveRules() throws Exception {
        worker.removeVpcTierAclRules(tier);

        Mockito.verifyNoInteractions(networkACLItemDao, networkACLService);
    }

    private NetworkACLItemVO allowRule(long id, int port) {
        NetworkACLItemVO rule = new NetworkACLItemVO();
        ReflectionTestUtils.setField(rule, "id", id);
        rule.setProtocol("TCP");
        rule.setSourcePortStart(port);
        rule.setSourcePortEnd(port);
        rule.setAction(NetworkACLItem.Action.Allow);
        return rule;
    }

    @Test
    public void removeVpcTierAclRulesWithCustomAclRemovesRules() throws Exception {
        tier.setNetworkACLId(3L);
        Mockito.when(networkACLItemDao.listByACL(3L)).thenReturn(List.of(
                allowRule(11L, 6443), allowRule(12L, 22), allowRule(13L, 443)));

        worker.removeVpcTierAclRules(tier);

        Mockito.verify(networkACLService).revokeNetworkACLItem(11L);
        Mockito.verify(networkACLService).revokeNetworkACLItem(12L);
        Mockito.verifyNoMoreInteractions(networkACLService);
    }

    @Test
    public void setupKubernetesEtcdNetworkRulesWithoutAclProvisionsAclRule() throws Exception {
        UserVm etcdVm = Mockito.mock(UserVm.class);
        Mockito.when(etcdVm.getId()).thenReturn(9L);
        IPAddressVO publicIp = Mockito.mock(IPAddressVO.class);
        KubernetesClusterStartWorker startWorker = Mockito.spy(worker);
        startWorker.ipAddressDao = Mockito.mock(IPAddressDao.class);
        startWorker.owner = Mockito.mock(Account.class);
        startWorker.publicIpAddress = "192.0.2.1";
        Mockito.when(startWorker.ipAddressDao.findByIpAndDcId(cluster.getZoneId(), startWorker.publicIpAddress)).thenReturn(publicIp);
        int sourcePort = KubernetesClusterService.KubernetesEtcdNodeStartPort.value();
        Mockito.doNothing().when(startWorker).provisionPublicIpPortForwardingRule(publicIp, tier, startWorker.owner, 9L, sourcePort, 22);

        try (MockedStatic<ComponentContext> components = Mockito.mockStatic(ComponentContext.class)) {
            stubAclCreation(components);
            startWorker.setupKubernetesEtcdNetworkRules(List.of(etcdVm), tier);
        }
        verifyTierAclRules(Set.of(2379));
        Mockito.verify(startWorker).provisionPublicIpPortForwardingRule(publicIp, tier, startWorker.owner, 9L, sourcePort, 22);
    }
}
