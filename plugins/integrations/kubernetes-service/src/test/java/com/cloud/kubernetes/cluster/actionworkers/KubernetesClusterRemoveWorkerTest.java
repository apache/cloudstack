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

import java.util.Arrays;
import java.util.List;

import org.apache.cloudstack.resourcedetail.dao.FirewallRuleDetailsDao;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.utils.net.Ip;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterRemoveWorkerTest {

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private PortForwardingRulesDao portForwardingRulesDao;
    @Mock
    private FirewallRuleDetailsDao firewallRuleDetailsDao;

    private KubernetesClusterRemoveWorker worker;

    @Before
    public void setUp() {
        worker = new KubernetesClusterRemoveWorker(kubernetesCluster, clusterManager);
        worker.portForwardingRulesDao = portForwardingRulesDao;
        worker.firewallRuleDetailsDao = firewallRuleDetailsDao;
        Mockito.when(kubernetesCluster.getId()).thenReturn(1L);
    }

    private PortForwardingRuleVO sshRule(long id, int publicPort) {
        PortForwardingRuleVO rule = Mockito.spy(new PortForwardingRuleVO(null, 5L, publicPort, new Ip("10.1.1.10"), 22, "tcp", 1L, 1L, 1L, 12L));
        Mockito.lenient().doReturn(id).when(rule).getId();
        return rule;
    }

    private void mockClusterRuleIds(List<Long> ids) {
        Mockito.when(firewallRuleDetailsDao.findResourceIdsByNameAndValueIn(Mockito.eq(KubernetesClusterActionWorker.KUBERNETES_CLUSTER_RULE_DETAIL),
                Mockito.argThat(values -> Arrays.equals(values, new Object[]{"1"})))).thenReturn(ids);
    }

    @Test
    public void testGetNodeSshRulePrefersClusterRuleOverUserRule() {
        List<PortForwardingRuleVO> rules = Arrays.asList(sshRule(7L, 2230), sshRule(8L, 2225));
        Mockito.when(portForwardingRulesDao.listByVm(12L)).thenReturn(rules);
        mockClusterRuleIds(List.of(8L));
        Assert.assertEquals(2225, worker.getNodeSshRule(12L).get().getSourcePortStart().intValue());
    }

    @Test
    public void testGetNodeSshRuleWithoutClusterRuleTakesFirst() {
        List<PortForwardingRuleVO> rules = Arrays.asList(sshRule(7L, 2230), sshRule(8L, 2225));
        Mockito.when(portForwardingRulesDao.listByVm(12L)).thenReturn(rules);
        mockClusterRuleIds(List.of());
        Assert.assertEquals(2230, worker.getNodeSshRule(12L).get().getSourcePortStart().intValue());
    }
}
