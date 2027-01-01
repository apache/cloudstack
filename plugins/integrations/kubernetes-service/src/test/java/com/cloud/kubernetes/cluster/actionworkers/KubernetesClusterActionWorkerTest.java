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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.resourcedetail.dao.FirewallRuleDetailsDao;
import org.apache.commons.io.FileUtils;
import org.apache.cloudstack.userdata.UserDataManager;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.NetworkModel;
import com.cloud.network.Network;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.RulesService;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.user.Account;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallbackWithException;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;
import com.cloud.utils.ssh.SshHelper;
import com.cloud.vm.Nic;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.dao.UserVmDao;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterActionWorkerTest {

    @Mock
    KubernetesClusterDao kubernetesClusterDao;

    @Mock
    KubernetesClusterVmMapDao kubernetesClusterVmMapDao;

    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;

    @Mock
    KubernetesSupportedVersionDao kubernetesSupportedVersionDao;

    @Mock
    KubernetesClusterManagerImpl kubernetesClusterManager;

    @Mock
    IPAddressDao ipAddressDao;

    @Mock
    ConfigurationDao configurationDao;

    @Mock
    PortForwardingRulesDao portForwardingRulesDao;

    @Mock
    FirewallRuleDetailsDao firewallRuleDetailsDao;
    KubernetesCluster kubernetesCluster;

    @Mock
    UserVmDao userVmDao;

    KubernetesClusterActionWorker actionWorker = null;

    final static Long DEFAULT_ID = 1L;

    @Before
    public void setUp() throws Exception {
        kubernetesClusterManager.kubernetesClusterDao = kubernetesClusterDao;
        kubernetesClusterManager.kubernetesSupportedVersionDao = kubernetesSupportedVersionDao;
        kubernetesClusterManager.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        kubernetesClusterManager.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        kubernetesCluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(kubernetesCluster.getId()).thenReturn(DEFAULT_ID);
        actionWorker = new KubernetesClusterActionWorker(kubernetesCluster, kubernetesClusterManager);
        actionWorker.ipAddressDao = ipAddressDao;
        actionWorker.configurationDao = configurationDao;
        actionWorker.portForwardingRulesDao = portForwardingRulesDao;
        actionWorker.firewallRuleDetailsDao = firewallRuleDetailsDao;
        actionWorker.userVmDao = userVmDao;
    }

    private KubernetesClusterActionWorker joinIpWorker(String printedIp) {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        Mockito.doReturn(new Pair<>("203.0.113.5", 2222)).when(worker).getKubernetesClusterServerIpSshPort(Mockito.nullable(UserVm.class));
        Mockito.doReturn("cloud").when(worker).getControlNodeLoginUser();
        Mockito.doReturn(new File("id_rsa")).when(worker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn("10.1.1.10").when(worker).getControlVmPrivateIp();
        worker.joinEndpointIp = printedIp;
        return worker;
    }

    private String getNodeJoinIp(KubernetesClusterActionWorker worker, Pair<Boolean, String> checkResult) {
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            sshHelper.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(),
                    Mockito.any(), Mockito.contains("-checkip 10.1.1.10"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenReturn(checkResult);
            String joinIp = worker.getNodeJoinIp();
            sshHelper.verify(() -> SshHelper.sshExecute(Mockito.eq("203.0.113.5"), Mockito.eq(2222), Mockito.eq("cloud"), Mockito.any(),
                    Mockito.any(), Mockito.contains("-checkip 10.1.1.10"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()));
            return joinIp;
        }
    }

    @Test
    public void testNodeJoinIpIsTheControlNodeIpWhenTheCertificateCoversIt() {
        Assert.assertEquals("10.1.1.10", getNodeJoinIp(joinIpWorker("203.0.113.5"), new Pair<>(true, "IP 10.1.1.10 does match certificate\n")));
    }

    @Test
    public void testNodeJoinIpIsThePrintedEndpointWhenTheCertificateDoesNotCoverTheControlNodeIp() {
        Assert.assertEquals("203.0.113.5", getNodeJoinIp(joinIpWorker("203.0.113.5"), new Pair<>(true, "IP 10.1.1.10 does NOT match certificate\n")));
    }

    @Test
    public void testNodeJoinIpIsTheControlNodeIpWhenTheCertificateCanNotBeChecked() {
        Assert.assertEquals("10.1.1.10", getNodeJoinIp(joinIpWorker("203.0.113.5"), new Pair<>(true, "Could not read certificate from <stdin>\nUnable to load certificate\n")));
    }

    @Test
    public void testNodeJoinIpIsTheControlNodeIpWithoutAPrintedEndpoint() {
        KubernetesClusterActionWorker worker = joinIpWorker(null);
        Assert.assertEquals("10.1.1.10", worker.getNodeJoinIp());
        Mockito.verify(worker, Mockito.never()).isApiServerCertificateValidFor(Mockito.anyString());
    }

    @Test
    public void testDeleteJoinTokenOnlyOnce() {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        Mockito.doReturn(new Pair<>("10.1.1.1", 2222)).when(worker).getKubernetesClusterServerIpSshPort(Mockito.nullable(UserVm.class));
        Mockito.doReturn("cloud").when(worker).getControlNodeLoginUser();
        Mockito.doReturn(new File("id_rsa")).when(worker).getManagementServerSshPublicKeyFile();
        worker.joinToken = "abcdef.0123456789abcdef";
        worker.joinCaCertHash = "sha256:9826a516d7c2f8974dd0a09a64048c5cba6ff67780b01568b13cd3acf92a409f";
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            sshHelper.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(),
                    Mockito.any(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenReturn(new Pair<>(true, ""));
            worker.deleteJoinToken();
            worker.deleteJoinToken();
            sshHelper.verify(() -> SshHelper.sshExecute(Mockito.eq("10.1.1.1"), Mockito.eq(2222), Mockito.eq("cloud"), Mockito.any(),
                    Mockito.any(), Mockito.eq("sudo /opt/bin/kubeadm token delete abcdef"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()));
            sshHelper.verifyNoMoreInteractions();
        }
        Assert.assertNull(worker.joinToken);
        Assert.assertNull(worker.joinCaCertHash);
    }

    @Test
    public void testDeleteJoinTokenControlNodeUnreachable() {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        Mockito.doThrow(new CloudRuntimeException("no control node")).when(worker).getKubernetesClusterServerIpSshPort(Mockito.nullable(UserVm.class));
        worker.joinToken = "abcdef.0123456789abcdef";
        worker.deleteJoinToken();
        Assert.assertNull(worker.joinToken);
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullDetail() {
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(Mockito.mock(Network.class));
        Assert.assertNull(result);
    }

    private String mockClusterPublicIpDetail(boolean isNull) {
        String uuid = isNull ? null : UUID.randomUUID().toString();
        KubernetesClusterDetailsVO detailsVO = new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.PUBLIC_IP_ID, uuid, false);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(DEFAULT_ID, ApiConstants.PUBLIC_IP_ID)).thenReturn(detailsVO);
        return uuid;
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullDetailValue() {
        mockClusterPublicIpDetail(true);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(Mockito.mock(Network.class));
        Assert.assertNull(result);
    }

    private Network mockNetworkForGetVpcTierKubernetesPublicIpTest() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getVpcId()).thenReturn(DEFAULT_ID);
        return network;
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullVpc() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNull(result);
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpDifferentVpc() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getVpcId()).thenReturn(2L);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNull(result);
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpValid() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getVpcId()).thenReturn(DEFAULT_ID);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNotNull(result);
    }

    @Test
    public void testGetKubernetesNodeConfigSetsKubernetesVersion() throws IOException {
        KubernetesSupportedVersionVO version = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(version.getSemanticVersion()).thenReturn("1.33.1");
        Mockito.when(actionWorker.kubernetesCluster.getKubernetesVersionId()).thenReturn(DEFAULT_ID);
        Mockito.when(kubernetesSupportedVersionDao.findById(DEFAULT_ID)).thenReturn(version);
        actionWorker.joinToken = "abcdef.0123456789abcdef";
        actionWorker.joinCaCertHash = "sha256:" + "ab".repeat(32);
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        String template = IOUtils.toString(getClass().getResourceAsStream("/conf/k8s-node.yml"), StandardCharsets.UTF_8);
        Mockito.doReturn(template).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        String config = worker.getKubernetesNodeConfig("10.1.1.1", false, false);
        Assert.assertTrue(config.contains("K8S_VERSION=\"1.33.1\""));
        Assert.assertFalse(config.contains("{{ k8s.version }}"));
    }

    private static final String SSH_IP = "203.0.113.10";
    private static final long SSH_IP_ID = 5L;

    private UserVm mockNode(long id) {
        UserVm vm = Mockito.mock(UserVm.class);
        Mockito.when(vm.getId()).thenReturn(id);
        return vm;
    }

    private PortForwardingRuleVO sshRule(long vmId, int publicPort, int privatePort, String protocol) {
        PortForwardingRuleVO rule = new PortForwardingRuleVO(null, SSH_IP_ID, publicPort, new Ip("10.1.1.10"), privatePort, protocol, 1L, 1L, 1L, vmId);
        rule.setState(FirewallRule.State.Active);
        return rule;
    }

    private void mockSshIpRules(List<PortForwardingRuleVO> rules) {
        Mockito.when(actionWorker.kubernetesCluster.getZoneId()).thenReturn(DEFAULT_ID);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getId()).thenReturn(SSH_IP_ID);
        Mockito.when(ipAddressDao.findByIpAndDcId(DEFAULT_ID, SSH_IP)).thenReturn(address);
        Mockito.when(portForwardingRulesDao.listByIpAndNotRevoked(SSH_IP_ID)).thenReturn(rules);
    }

    @Test
    public void testGetClusterNodesSshIpPortsUsesNodeActiveCksRuleNotPosition() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        PortForwardingRuleVO staleRule = sshRule(12L, 2225, 22, "tcp");
        staleRule.setState(FirewallRule.State.Add);
        PortForwardingRuleVO activeRule = sshRule(12L, 2226, 22, "tcp");
        activeRule.setState(FirewallRule.State.Active);
        PortForwardingRuleVO userRule = sshRule(12L, 2022, 22, "tcp");
        userRule.setState(FirewallRule.State.Active);
        mockSshIpRules(Arrays.asList(
                sshRule(10L, 2222, 22, "tcp"),
                sshRule(11L, 2223, 22, "tcp"),
                sshRule(12L, 2224, 22, "udp"),
                sshRule(12L, 8080, 80, "tcp"),
                staleRule,
                userRule,
                activeRule));
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(Arrays.asList(mockNode(10L), mockNode(12L)));
        Assert.assertEquals(2, result.size());
        Assert.assertEquals(SSH_IP, result.get(12L).first());
        Assert.assertEquals(2226, result.get(12L).second().intValue());
        Assert.assertEquals(2222, result.get(10L).second().intValue());
    }

    private PortForwardingRuleVO sshRuleWithId(long id, long vmId, int publicPort) {
        PortForwardingRuleVO rule = Mockito.spy(sshRule(vmId, publicPort, 22, "tcp"));
        Mockito.doReturn(id).when(rule).getId();
        return rule;
    }

    private void mockClusterRuleIds(Long... ids) {
        Mockito.when(firewallRuleDetailsDao.findResourceIdsByNameAndValueIn(Mockito.eq(KubernetesClusterActionWorker.KUBERNETES_CLUSTER_RULE_DETAIL),
                Mockito.argThat(values -> Arrays.equals(values, new Object[]{String.valueOf(DEFAULT_ID)})))).thenReturn(Arrays.asList(ids));
    }

    /** Node 12 has a user rule and a marked rule; node 10 has only a rule created before CKS marked its rules, which is still used. */
    @Test
    public void testGetClusterNodesSshIpPortsPrefersClusterRuleOverUserRule() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        mockSshIpRules(Arrays.asList(sshRuleWithId(7L, 12L, 2223), sshRuleWithId(8L, 12L, 2225), sshRuleWithId(9L, 10L, 2222)));
        mockClusterRuleIds(8L);
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(Arrays.asList(mockNode(10L), mockNode(12L)));
        Assert.assertEquals(2225, result.get(12L).second().intValue());
        Assert.assertEquals(2222, result.get(10L).second().intValue());
    }

    @Test
    public void testProvisionPublicIpPortForwardingRuleMarksRuleAsClusters() throws Exception {
        NetworkModel networkModel = Mockito.mock(NetworkModel.class);
        RulesService rulesService = Mockito.mock(RulesService.class);
        actionWorker.networkModel = networkModel;
        actionWorker.rulesService = rulesService;
        Nic nic = Mockito.mock(Nic.class);
        Mockito.when(nic.getIPv4Address()).thenReturn("10.1.1.10");
        Mockito.when(networkModel.getNicInNetwork(12L, 3L)).thenReturn(nic);
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getId()).thenReturn(3L);
        IpAddress publicIp = Mockito.mock(IpAddress.class);
        Mockito.when(publicIp.getId()).thenReturn(SSH_IP_ID);
        Mockito.lenient().when(publicIp.getAddress()).thenReturn(new Ip(SSH_IP));
        Account account = Mockito.mock(Account.class);
        PortForwardingRuleVO persisted = Mockito.mock(PortForwardingRuleVO.class);
        Mockito.when(persisted.getId()).thenReturn(9L);
        Mockito.when(portForwardingRulesDao.persist(Mockito.any(PortForwardingRuleVO.class))).thenReturn(persisted);
        try (MockedStatic<Transaction> transaction = Mockito.mockStatic(Transaction.class)) {
            transaction.when(() -> Transaction.execute(Mockito.any(TransactionCallbackWithException.class)))
                    .thenAnswer(invocation -> ((TransactionCallbackWithException<?, ?>) invocation.getArgument(0)).doInTransaction(null));
            actionWorker.provisionPublicIpPortForwardingRule(publicIp, network, account, 12L, 2225, 22);
        }
        Mockito.verify(firewallRuleDetailsDao).addDetail(9L, KubernetesClusterActionWorker.KUBERNETES_CLUSTER_RULE_DETAIL, String.valueOf(DEFAULT_ID), false);
    }

    @Test
    public void testGetClusterNodesSshIpPortsEtcdNodeBelowDefaultStartPort() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        actionWorker.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        List<KubernetesClusterVmMapVO> maps = Arrays.asList(vmMap(1L, true, true), vmMap(10L, false, false), vmMap(11L, false, false));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(maps);
        mockSshIpRules(Arrays.asList(sshRule(1L, 2000, 22, "tcp"), sshRule(10L, 2222, 22, "tcp"), sshRule(11L, 2001, 22, "tcp")));
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(Arrays.asList(mockNode(1L), mockNode(10L)));
        Assert.assertEquals(2000, result.get(1L).second().intValue());
        Assert.assertEquals(2222, result.get(10L).second().intValue());
        UserVm worker = mockNode(11L);
        Assert.assertThrows(CloudRuntimeException.class, () -> actionWorker.getClusterNodesSshIpPorts(List.of(worker)));
    }

    @Test
    public void testGetClusterNodesSshIpPortsSkipsDeletingAndPrefersAddOverStaged() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        PortForwardingRuleVO stagedRule = sshRule(12L, 2223, 22, "tcp");
        stagedRule.setState(FirewallRule.State.Staged);
        PortForwardingRuleVO deletingRule = sshRule(12L, 2224, 22, "tcp");
        deletingRule.setState(FirewallRule.State.Deleting);
        PortForwardingRuleVO newRule = sshRule(12L, 2227, 22, "tcp");
        newRule.setState(FirewallRule.State.Add);
        mockSshIpRules(Arrays.asList(stagedRule, deletingRule, newRule));
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(List.of(mockNode(12L)));
        Assert.assertEquals(2227, result.get(12L).second().intValue());
    }

    @Test
    public void testGetClusterNodesSshIpPortsNoRuleFailsNamingNode() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        mockSshIpRules(Arrays.asList(sshRule(10L, 2222, 22, "tcp"), sshRule(11L, 2223, 22, "tcp")));
        UserVm vm = mockNode(12L);
        Mockito.when(vm.getHostName()).thenReturn("cks1-node-ext");
        try {
            actionWorker.getClusterNodesSshIpPorts(Arrays.asList(mockNode(10L), vm));
            Assert.fail("Expected a CloudRuntimeException");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("cks1-node-ext"));
            Assert.assertTrue(e.getMessage().contains(SSH_IP));
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testGetClusterNodesSshIpPortsUnknownIpFails() {
        actionWorker.publicIpAddress = SSH_IP;
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        Mockito.when(actionWorker.kubernetesCluster.getZoneId()).thenReturn(DEFAULT_ID);
        actionWorker.getClusterNodesSshIpPorts(List.of(Mockito.mock(UserVm.class)));
    }

    @Test
    public void testGetClusterNodesSshIpPortsDirectAccessUsesNodeIp() {
        actionWorker.publicIpAddress = "10.1.1.5";
        actionWorker.sshPort = KubernetesClusterActionWorker.DEFAULT_SSH_PORT;
        UserVm vm = mockNode(12L);
        Mockito.when(vm.getPrivateIpAddress()).thenReturn("10.1.1.20");
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(List.of(vm));
        Assert.assertEquals("10.1.1.20", result.get(12L).first());
        Assert.assertEquals(KubernetesClusterActionWorker.DEFAULT_SSH_PORT, result.get(12L).second().intValue());
        Mockito.verifyNoInteractions(portForwardingRulesDao);
    }

    private KubernetesClusterVmMapVO vmMap(long vmId, boolean etcd) {
        return vmMap(vmId, etcd, !etcd);
    }

    private KubernetesClusterVmMapVO vmMap(long vmId, boolean etcd, boolean idUsed) {
        KubernetesClusterVmMapVO map = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(map.isEtcdNode()).thenReturn(etcd);
        if (idUsed) {
            Mockito.when(map.getVmId()).thenReturn(vmId);
        }
        return map;
    }

    @Test
    public void testGetClusterNodesSshIpPortsExternalLoadBalancerUsesClusterPosition() {
        actionWorker.publicIpAddress = "198.51.100.7";
        actionWorker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        actionWorker.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        Mockito.when(kubernetesClusterDetailsDao.findDetail(DEFAULT_ID, ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS))
                .thenReturn(new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS, "198.51.100.7", true));
        List<KubernetesClusterVmMapVO> maps = Arrays.asList(vmMap(1L, true), vmMap(10L, false), vmMap(11L, false), vmMap(12L, false));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(maps);
        Map<Long, Pair<String, Integer>> result = actionWorker.getClusterNodesSshIpPorts(Arrays.asList(mockNode(10L), mockNode(12L)));
        Assert.assertEquals("198.51.100.7", result.get(12L).first());
        Assert.assertEquals(KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT, result.get(10L).second().intValue());
        Assert.assertEquals(KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT + 2, result.get(12L).second().intValue());
        UserVm etcd = mockNode(1L);
        Mockito.when(etcd.getHostName()).thenReturn("cks1-etcd-1");
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> actionWorker.getClusterNodesSshIpPorts(List.of(etcd)));
        Assert.assertTrue(e.getMessage().contains("cks1-etcd-1"));
        Mockito.verifyNoInteractions(portForwardingRulesDao);
    }

    private KubernetesClusterVO mockClusterInState(KubernetesCluster.State state) {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getState()).thenReturn(state);
        Mockito.when(kubernetesClusterDao.findById(DEFAULT_ID)).thenReturn(cluster);
        return cluster;
    }

    @Test
    public void testTransitToOperationStateMovesCluster() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Running, KubernetesCluster.Event.UpgradeRequested,
                KubernetesCluster.State.Upgrading, cluster, null)).thenReturn(true);
        Assert.assertTrue(actionWorker.transitToOperationState(KubernetesCluster.Event.UpgradeRequested));
    }

    /**
     * The compare-and-set misses even where the operation could go on without a transition: the other operation owns
     * the state now.
     */
    @Test(expected = CloudRuntimeException.class)
    public void testTransitToOperationStateFailsWhenAnotherOperationMovedClusterFirst() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Running, KubernetesCluster.Event.StopRequested,
                KubernetesCluster.State.Stopping, cluster, null)).thenReturn(false);
        actionWorker.transitToOperationState(KubernetesCluster.Event.StopRequested, KubernetesCluster.State.Running);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testTransitToOperationStateFailsWithoutTransitionInOtherStates() {
        mockClusterInState(KubernetesCluster.State.Scaling);
        actionWorker.transitToOperationState(KubernetesCluster.Event.DestroyRequested, KubernetesCluster.State.Created, KubernetesCluster.State.Destroying);
    }

    @Test
    public void testTransitToOperationStateGoesOnWithoutTransitionInGivenStates() {
        mockClusterInState(KubernetesCluster.State.Destroying);
        Assert.assertFalse(actionWorker.transitToOperationState(KubernetesCluster.Event.DestroyRequested, KubernetesCluster.State.Created, KubernetesCluster.State.Destroying));
        Mockito.verify(kubernetesClusterDao, Mockito.never()).updateState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    /**
     * A step that failed and was retried successfully still completes the operation.
     */
    @Test
    public void testStateTransitToFollowsTheStatesTheOperationMovesTheClusterTo() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterDao.updateState(Mockito.eq(KubernetesCluster.State.Running), Mockito.eq(KubernetesCluster.Event.UpgradeRequested),
                Mockito.eq(KubernetesCluster.State.Upgrading), Mockito.eq(cluster), Mockito.isNull())).thenAnswer(invocation -> {
                    Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Upgrading);
                    return true;
                });
        Mockito.when(kubernetesClusterDao.updateState(Mockito.eq(KubernetesCluster.State.Upgrading), Mockito.eq(KubernetesCluster.Event.OperationFailed),
                Mockito.eq(KubernetesCluster.State.Alert), Mockito.eq(cluster), Mockito.isNull())).thenAnswer(invocation -> {
                    Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Alert);
                    return true;
                });
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Alert, KubernetesCluster.Event.OperationSucceeded,
                KubernetesCluster.State.Running, cluster, null)).thenReturn(true);

        actionWorker.transitToOperationState(KubernetesCluster.Event.UpgradeRequested);
        Assert.assertTrue(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationFailed));
        Assert.assertTrue(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationSucceeded));
    }

    @Test
    public void testStateTransitToLeavesClusterAnotherOperationMovedOn() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterDao.updateState(Mockito.eq(KubernetesCluster.State.Running), Mockito.eq(KubernetesCluster.Event.UpgradeRequested),
                Mockito.eq(KubernetesCluster.State.Upgrading), Mockito.eq(cluster), Mockito.isNull())).thenAnswer(invocation -> {
                    Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Upgrading);
                    return true;
                });
        actionWorker.transitToOperationState(KubernetesCluster.Event.UpgradeRequested);
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Scaling);

        Assert.assertFalse(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationFailed));
    }

    @Test
    public void testStateTransitToLeavesClusterTheOperationWentOnWithoutMoving() {
        mockClusterInState(KubernetesCluster.State.Error);
        Assert.assertFalse(actionWorker.transitToOperationState(KubernetesCluster.Event.StopRequested, KubernetesCluster.State.Error));
        Assert.assertFalse(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationSucceeded));
        Mockito.verify(kubernetesClusterDao, Mockito.never()).updateState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testStartTakesClusterInAlert() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Alert);
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Alert, KubernetesCluster.Event.StartRequested,
                KubernetesCluster.State.Starting, cluster, null)).thenReturn(true);
        Assert.assertTrue(actionWorker.transitToOperationState(KubernetesCluster.Event.StartRequested));
    }

    @Test
    public void testStateTransitToKeepsTheStateAfterAnEventWithoutTransition() {
        KubernetesClusterVO cluster = mockClusterInState(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterDao.updateState(Mockito.eq(KubernetesCluster.State.Running), Mockito.eq(KubernetesCluster.Event.ScaleUpRequested),
                Mockito.eq(KubernetesCluster.State.Scaling), Mockito.eq(cluster), Mockito.isNull())).thenAnswer(invocation -> {
                    Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Scaling);
                    return true;
                });
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Scaling, KubernetesCluster.Event.OperationFailed,
                KubernetesCluster.State.Alert, cluster, null)).thenReturn(true);

        actionWorker.transitToOperationState(KubernetesCluster.Event.ScaleUpRequested);
        Assert.assertFalse(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.CreateFailed));
        Assert.assertTrue(actionWorker.stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationFailed));
    }

    private UserVm mockNodeVm() {
        UserVm vm = Mockito.mock(UserVm.class);
        Mockito.when(vm.getHostName()).thenReturn("Node-1");
        return vm;
    }

    private static final String DRAIN_COMMAND = "sudo /opt/bin/kubectl drain node-1 --ignore-daemonsets --delete-emptydir-data --timeout=300s";

    @Test
    public void testDrainKubernetesClusterNodeRetriesUntilSuccess() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        UserVm vm = mockNodeVm();
        Mockito.doReturn(new Pair<>(false, "Cannot evict pod as it would violate the pod's disruption budget"), new Pair<>(true, "node/node-1 drained"))
                .when(worker).executeSshCommand("10.0.0.1", 2222, DRAIN_COMMAND, 10000, 10000, 360000);
        Mockito.doReturn(true).when(worker).sleepBeforeRetry(Mockito.anyLong());

        Pair<Boolean, String> result = worker.drainKubernetesClusterNode("10.0.0.1", 2222, vm, 3, 5, Long.MAX_VALUE);

        Assert.assertTrue(result.first());
        Assert.assertEquals("node/node-1 drained", result.second());
        Mockito.verify(worker, Mockito.times(2)).executeSshCommand("10.0.0.1", 2222, DRAIN_COMMAND, 10000, 10000, 360000);
        Mockito.verify(worker, Mockito.times(1)).sleepBeforeRetry(5);
    }

    /** The node is not uncordoned: the caller does that, as only it knows whether it cordoned the node. */
    @Test
    public void testDrainKubernetesClusterNodeUsesEveryAttempt() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        UserVm vm = mockNodeVm();
        Mockito.doThrow(new RuntimeException("connection refused")).doReturn(new Pair<>(false, "pdb"))
                .when(worker).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(true).when(worker).sleepBeforeRetry(Mockito.anyLong());

        Pair<Boolean, String> result = worker.drainKubernetesClusterNode("10.0.0.1", 2222, vm, 3, 5, Long.MAX_VALUE);

        Assert.assertFalse(result.first());
        Assert.assertEquals("pdb", result.second());
        Mockito.verify(worker, Mockito.times(3)).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.verify(worker, Mockito.times(2)).sleepBeforeRetry(5);
        Mockito.verify(worker, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
    }

    /**
     * With 90 seconds left there is one attempt, with kubectl's timeout cut to what is left after the SSH margin.
     */
    @Test
    public void testDrainKubernetesClusterNodeStopsRetryingAtDeadline() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        UserVm vm = mockNodeVm();
        Mockito.doReturn(new Pair<>(false, "timed out"))
                .when(worker).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());

        Pair<Boolean, String> result = worker.drainKubernetesClusterNode("10.0.0.1", 2222, vm, 3, 60000, System.currentTimeMillis() + 90500);

        Assert.assertFalse(result.first());
        Mockito.verify(worker, Mockito.times(1)).executeSshCommand(Mockito.eq("10.0.0.1"), Mockito.eq(2222),
                Mockito.matches(".*--timeout=(29|30)s"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.verify(worker, Mockito.never()).sleepBeforeRetry(Mockito.anyLong());
    }

    @Test
    public void testDrainKubernetesClusterNodeWithNoTimeLeft() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        UserVm vm = mockNodeVm();

        Pair<Boolean, String> result = worker.drainKubernetesClusterNode("10.0.0.1", 2222, vm, 3, 60000, System.currentTimeMillis() + 30000);

        Assert.assertFalse(result.first());
        Assert.assertTrue(result.second().contains("timed out"));
        Mockito.verify(worker, Mockito.never()).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void testDrainKubernetesClusterNodeStopsRetryingWhenInterrupted() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        UserVm vm = mockNodeVm();
        Mockito.doReturn(new Pair<>(false, "pdb"))
                .when(worker).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(false).when(worker).sleepBeforeRetry(Mockito.anyLong());

        Assert.assertFalse(worker.drainKubernetesClusterNode("10.0.0.1", 2222, vm, 3, 5, Long.MAX_VALUE).first());
        Mockito.verify(worker, Mockito.times(1)).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
    }

    private void mockExternalCloudProviderDetail(String value) {
        KubernetesClusterDetailsVO detail = value == null ? null :
                new KubernetesClusterDetailsVO(DEFAULT_ID, KubernetesClusterActionWorker.EXTERNAL_CLOUD_PROVIDER_DETAIL, value, false);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(DEFAULT_ID, KubernetesClusterActionWorker.EXTERNAL_CLOUD_PROVIDER_DETAIL)).thenReturn(detail);
    }

    @Test
    public void testReplaceKubeletCloudProviderArgEnabled() {
        mockExternalCloudProviderDetail("true");
        String config = "KUBELET_EXTRA_ARGS=--cgroup-driver=systemd" + KubernetesClusterActionWorker.KUBELET_CLOUD_PROVIDER_ARG_KEY;
        String result = actionWorker.replaceKubeletCloudProviderArg(config);
        Assert.assertTrue(result.startsWith("KUBELET_EXTRA_ARGS=--cgroup-driver=systemd --cloud-provider=external"));
        Assert.assertFalse(result.contains("{{"));
    }

    @Test
    public void testReplaceKubeletCloudProviderArgClusterWithoutDetail() {
        mockExternalCloudProviderDetail(null);
        String config = "KUBELET_EXTRA_ARGS=--cgroup-driver=systemd" + KubernetesClusterActionWorker.KUBELET_CLOUD_PROVIDER_ARG_KEY;
        Assert.assertEquals("KUBELET_EXTRA_ARGS=--cgroup-driver=systemd", actionWorker.replaceKubeletCloudProviderArg(config));
    }

    @Test
    public void testIsExternalCloudProviderEnabledFalseValue() {
        mockExternalCloudProviderDetail("false");
        Assert.assertFalse(actionWorker.isExternalCloudProviderEnabled());
    }

    @Test
    public void testValidateNodeUserDataLengthUnderLimit() {
        actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', UserDataManager.VM_USERDATA_MAX_LENGTH.value() - 1), KubernetesClusterNodeType.CONTROL);
    }

    @Test
    public void testValidateNodeUserDataLengthAtLimit() {
        actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', UserDataManager.VM_USERDATA_MAX_LENGTH.value()), KubernetesClusterNodeType.WORKER);
    }

    @Test
    public void testValidateNodeUserDataLengthOverLimit() {
        Mockito.when(kubernetesCluster.getName()).thenReturn("test-cluster");
        int limit = UserDataManager.VM_USERDATA_MAX_LENGTH.value();
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class, () ->
                actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', limit + 1), KubernetesClusterNodeType.ETCD));
        Assert.assertEquals(String.format("User data for etcd node of Kubernetes cluster test-cluster is %d bytes after base64 encoding, over vm.userdata.max.length (%d). Raise vm.userdata.max.length.",
                limit + 1, limit), e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowKeepsInvalidParameterMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Provisioning failed", null, null, new InvalidParameterValueException("User data is too big")));
        Assert.assertEquals("Provisioning failed: User data is too big", e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowDropsOtherCauseMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Provisioning failed", null, null, new CloudRuntimeException("internal detail")));
        Assert.assertEquals("Provisioning failed", e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowDoesNotRepeatCauseMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Scaling failed due to bad offering", null, null, new InvalidParameterValueException("bad offering")));
        Assert.assertEquals("Scaling failed due to bad offering", e.getMessage());
    }

    private static final String SCRIPT = "#!/bin/bash -e\n\nif [[ -f /home/cloud/success ]]; then\n  exit 0\nfi\n" +
            StringUtils.repeat("echo \"Waiting for the binaries\"; sleep 5\n", 20);

    private static String literalBlock(String value) {
        return "      " + value.replace("\n", "\n      ").replace("      \n", "\n").stripTrailing() + "\n";
    }

    private static String gunzipBase64(String value) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.decodeBase64(value)))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void testCompressWriteFilesContentEncodesScript() throws IOException {
        String config = "#cloud-config\nwrite_files:\n  - path: /opt/bin/setup\n    permissions: '0700'\n    content: |\n" +
                literalBlock(SCRIPT) + "\n\n  - path: /etc/conf.d/nfs\n    content: |\n      OPTS=\"\"\n    owner: root:root\n\nruncmd:\n  - /opt/bin/setup\n";

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        String[] lines = compressed.split("\n");
        Assert.assertEquals("    permissions: '0700'", lines[3]);
        Assert.assertEquals("    encoding: gz+b64", lines[4]);
        Assert.assertTrue(lines[5].startsWith("    content: "));
        Assert.assertEquals(SCRIPT, gunzipBase64(lines[5].substring("    content: ".length())));
        Assert.assertTrue(compressed.endsWith("  - path: /etc/conf.d/nfs\n    content: |\n      OPTS=\"\"\n    owner: root:root\n\nruncmd:\n  - /opt/bin/setup\n"));
        Assert.assertTrue(compressed.length() < config.length() / 2);
    }

    @Test
    public void testCompressWriteFilesContentKeepsIndentationBeyondTheBlocks() throws IOException {
        String value = "[Service]\n  ExecStart=/opt/bin/deploy\n\n  Restart=on-failure\n" + StringUtils.repeat("# comment\n", 40);
        String config = "write_files:\n  - path: /etc/systemd/system/x.service\n    content: |\n" + literalBlock(value);

        String[] lines = KubernetesClusterActionWorker.compressWriteFilesContent(config).split("\n");

        Assert.assertEquals(value, gunzipBase64(lines[3].substring("    content: ".length())));
    }

    @Test
    public void testCompressWriteFilesContentLeavesJinjaForCloudInit() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT + "url={{registry.url}}\n");
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEntryWithEncoding() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    encoding: b64\n    content: |\n" +
                literalBlock(StringUtils.repeat("IyEvYmluL2Jhc2gK\n", 40));
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEntryWithEncodingAsFirstKey() {
        String config = "write_files:\n  - encoding: b64\n    path: /opt/bin/setup\n    content: |\n" +
                literalBlock(StringUtils.repeat("IyEvYmluL2Jhc2gK\n", 40));
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    private static String block(String value, int indent) {
        String pad = " ".repeat(indent);
        return pad + value.replace("\n", "\n" + pad).replace(pad + "\n", "\n").stripTrailing() + "\n";
    }

    @Test
    public void testCompressWriteFilesContentLeavesBlocksWithCarriageReturnsOrWhitespaceLines() {
        String withCr = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT).replace("\n", "\r\n");
        String withSpaces = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT) + "        \n";
        Assert.assertEquals(withCr, KubernetesClusterActionWorker.compressWriteFilesContent(withCr));
        Assert.assertEquals(withSpaces, KubernetesClusterActionWorker.compressWriteFilesContent(withSpaces));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEverythingOutsideWriteFiles() {
        String runcmdScriptWritingYaml = "cat > /etc/x.yaml <<EOF\ncontent: |\n" + block(SCRIPT, 2) + "EOF\n";
        String before = "#cloud-config\nruncmd:\n  - |\n" + block(runcmdScriptWritingYaml, 4) + "other_module:\n  content: |\n" + block(SCRIPT, 4);
        String config = before + "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT);

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        Assert.assertTrue(compressed.startsWith(before + "write_files:\n  - path: /opt/bin/setup\n    encoding: gz+b64\n"));
    }

    @Test
    public void testCompressWriteFilesContentLeavesOtherBlockScalarsInWriteFiles() {
        String other = "  - path: /opt/bin/setup\n    description: |\n      content: |\n" + block(SCRIPT, 8);
        String config = "write_files:\n" + other + "    content: |\n" + literalBlock(SCRIPT);

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        Assert.assertTrue(compressed.startsWith("write_files:\n" + other + "    encoding: gz+b64\n"));
        Assert.assertEquals(1, StringUtils.countMatches(compressed, "encoding: gz+b64"));
    }

    @Test
    public void testCompressWriteFilesContentLeavesContentThatDoesNotShrink() {
        String config = "write_files:\n  - path: /etc/conf.d/nfs\n    content: |\n      OPTS_RPC_MOUNTD=\"\"\n";
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testEncodeNodeUserData() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT);
        Assert.assertEquals(KubernetesClusterActionWorker.compressWriteFilesContent(config),
                new String(Base64.decodeBase64(KubernetesClusterActionWorker.encodeNodeUserData(config)), StandardCharsets.UTF_8));
    }

    @Test
    public void testGetKubernetesNodeNameLowercasesHostName() {
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.when(vm.getHostName()).thenReturn("External-Node-1");
        Assert.assertEquals("external-node-1", actionWorker.getKubernetesNodeName(vm));
        Mockito.verify(vm, Mockito.never()).getDisplayName();
    }

    @Test
    public void testGetKubernetesNodeNameBlankHostName() {
        for (String hostName : new String[] {null, "", " "}) {
            UserVmVO vm = Mockito.mock(UserVmVO.class);
            Mockito.when(vm.getHostName()).thenReturn(hostName);
            Assert.assertNull("hostName=" + hostName, actionWorker.getKubernetesNodeName(vm));
        }
    }

    @Test
    public void testGetKubernetesNodeNameNullVm() {
        Assert.assertNull(actionWorker.getKubernetesNodeName(null));
    }

    private KubernetesClusterVmMapVO mockClusterVm(long vmId, boolean control, boolean etcd, boolean external, String ip) {
        KubernetesClusterVmMapVO vmMap = new KubernetesClusterVmMapVO(DEFAULT_ID, vmId, control);
        vmMap.setEtcdNode(etcd);
        vmMap.setExternalNode(external);
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.lenient().when(vm.getPrivateIpAddress()).thenReturn(ip);
        Mockito.lenient().when(userVmDao.findById(vmId)).thenReturn(vm);
        return vmMap;
    }

    @Test
    public void testGetControlVmPrivateIpIgnoresExternalNodeWithLowerVmId() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(7L, true, false, false, "10.0.0.7"),
                mockClusterVm(8L, false, false, false, "10.0.0.8"),
                mockClusterVm(4L, false, false, true, "10.0.0.4"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.7", actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpPicksLowestControlVmIdOverEtcdNodes() {
        Mockito.lenient().when(actionWorker.kubernetesCluster.getEtcdNodeCount()).thenReturn(2L);
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(2L, false, true, false, "10.0.0.2"),
                mockClusterVm(3L, false, true, false, "10.0.0.3"),
                mockClusterVm(6L, true, false, false, "10.0.0.6"),
                mockClusterVm(4L, true, false, false, "10.0.0.4"),
                mockClusterVm(5L, false, false, false, "10.0.0.5"),
                mockClusterVm(1L, false, false, true, "10.0.0.1"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.4", actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpSkipsRemovedControlVm() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(3L, true, false, false, "10.0.0.3"),
                mockClusterVm(5L, true, false, false, "10.0.0.5"));
        Mockito.when(userVmDao.findById(3L)).thenReturn(null);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.5", actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpLegacyClusterWithoutControlFlag() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(9L, false, false, false, "10.0.0.9"),
                mockClusterVm(7L, false, false, false, "10.0.0.7"),
                mockClusterVm(4L, false, false, true, "10.0.0.4"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.7", actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpUnflaggedFallbackSkipsEtcdNodes() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(1L, false, true, false, "10.0.0.1"),
                mockClusterVm(6L, false, false, false, "10.0.0.6"),
                mockClusterVm(3L, false, false, false, "10.0.0.3"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.3", actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpUnflaggedFallbackDoesNotPickNextVm() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(3L, false, false, false, "10.0.0.3"),
                mockClusterVm(6L, false, false, false, "10.0.0.6"));
        Mockito.when(userVmDao.findById(3L)).thenReturn(null);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertNull(actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpFlaggedControlGoneDoesNotFallBack() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(5L, true, false, false, "10.0.0.5"),
                mockClusterVm(3L, false, false, false, "10.0.0.3"));
        Mockito.when(userVmDao.findById(5L)).thenReturn(null);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertNull(actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetKubernetesClusterServerIpSshPortForSharedNetworkUsesControlVm() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(7L, true, false, false, "10.0.0.7"),
                mockClusterVm(4L, false, false, true, "10.0.0.4"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertEquals("10.0.0.7", actionWorker.getKubernetesClusterServerIpSshPortForSharedNetwork(null).first());
    }

    @Test
    public void testGetControlVmPrivateIpNoClusterVms() {
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(List.of());
        Assert.assertNull(actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testGetControlVmPrivateIpOnlyExternalNodes() {
        List<KubernetesClusterVmMapVO> vmMaps = List.of(
                mockClusterVm(1L, false, false, true, "10.0.0.1"));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(DEFAULT_ID)).thenReturn(vmMaps);
        Assert.assertNull(actionWorker.getControlVmPrivateIp());
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsRunsSetupAfterContainerdConfig() throws IOException {
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(Arrays.asList(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, "user", true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, "pass", false),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, "http://registry.example:5000", true)));
        for (String template : Arrays.asList("k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml")) {
            String config = actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/" + template));
            Assert.assertTrue(template, config.contains("  - sed -i 's/SystemdCgroup = false/SystemdCgroup = true/g' /etc/containerd/config.toml\n" +
                    "  - bash /opt/bin/setup-containerd\n"));
            Assert.assertTrue(template, config.contains("url=$(echo 'aHR0cDovL3JlZ2lzdHJ5LmV4YW1wbGU6NTAwMA==' | base64 -d)"));
            Assert.assertTrue(template, config.contains("\"dXNlcjpwYXNz\" >> \"$config_new\""));
            Assert.assertFalse(template, config.contains("bash -x"));
            Assert.assertFalse(template, config.contains("set -x"));
        }
    }

    private static String getSetupContainerdScript(String config) {
        int start = config.indexOf("\n", config.indexOf("    content: |", config.indexOf("  - path: /opt/bin/setup-containerd"))) + 1;
        StringBuilder script = new StringBuilder();
        for (String line : config.substring(start).split("\n", -1)) {
            if (!line.isEmpty() && !line.startsWith("      ")) {
                break;
            }
            script.append(line.isEmpty() ? "" : line.substring(6)).append("\n");
        }
        return script.toString();
    }

    private static void runScript(File script, File dir) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("bash", "-e", script.getPath()).redirectErrorStream(true);
        builder.environment().put("PATH", new File(dir, "bin").getPath() + File.pathSeparator + System.getenv("PATH"));
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Assert.assertTrue(output, process.waitFor(60, TimeUnit.SECONDS));
        Assert.assertEquals(output, 0, process.exitValue());
    }

    @Test
    public void testSetupContainerdReplacesExistingRegistryAuth() throws IOException, InterruptedException {
        Assume.assumeTrue(new File("/bin/bash").canExecute());
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(Arrays.asList(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, "user", true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, "pass", false),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, "http://registry.example:5000", true)));
        String v2 = "version = 2\n\n[plugins]\n  [plugins.\"io.containerd.grpc.v1.cri\"]\n    [plugins.\"io.containerd.grpc.v1.cri\".registry]\n      config_path = \"\"\n\n" +
                "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".auth]\n  username = \"old-user\"\n  password = \"old-pass\"\n\n" +
                "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".tls]\n  insecure_skip_verify = true\n";
        String v3 = "version = 3\n\n[plugins]\n  [plugins.'io.containerd.cri.v1.images']\n    [plugins.'io.containerd.cri.v1.images'.registry]\n      config_path = ''\n\n" +
                "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.auth]\n  auth = \"b2xkLXVzZXI6b2xkLXBhc3M=\"\n\n" +
                "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.tls]\n  insecure_skip_verify = true\n";
        String v2Auth = "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".auth]\n  auth = \"dXNlcjpwYXNz\"\n";
        String v3Auth = "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.auth]\n  auth = \"dXNlcjpwYXNz\"\n";
        for (String template : Arrays.asList("k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml")) {
            String script = getSetupContainerdScript(actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/" + template)));
            for (String[] existing : new String[][] {{v2, v2Auth}, {v3, v3Auth}}) {
                File dir = Files.createTempDirectory("setup-containerd").toFile();
                try {
                    File bin = new File(dir, "bin");
                    Assert.assertTrue(bin.mkdir());
                    File systemctl = new File(bin, "systemctl");
                    Files.writeString(systemctl.toPath(), "#!/bin/sh\nexit 0\n");
                    Assert.assertTrue(systemctl.setExecutable(true));
                    File config = new File(dir, "config.toml");
                    Files.writeString(config.toPath(), existing[0]);
                    File scriptFile = new File(dir, "setup-containerd");
                    Files.writeString(scriptFile.toPath(), script.replace("/etc/containerd", dir.getPath()));

                    runScript(scriptFile, dir);
                    runScript(scriptFile, dir);

                    String result = Files.readString(config.toPath());
                    Assert.assertFalse(template + "\n" + result, result.contains("old-"));
                    Assert.assertFalse(template + "\n" + result, result.contains("b2xkLXVzZXI6b2xkLXBhc3M="));
                    Assert.assertEquals(template + "\n" + result, result.indexOf(".auth]"), result.lastIndexOf(".auth]"));
                    Assert.assertTrue(template + "\n" + result, result.endsWith(existing[1]));
                    Assert.assertTrue(template + "\n" + result, result.contains("registry.example:5000'.tls]\n  insecure_skip_verify = true\n")
                            || result.contains("registry.example:5000\".tls]\n  insecure_skip_verify = true\n"));
                    Assert.assertTrue(template + "\n" + result, result.contains("config_path = \"" + dir.getPath() + "/certs.d\""));
                } finally {
                    FileUtils.deleteQuietly(dir);
                }
            }
        }
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsControlNodeWritesSetupScript() throws IOException {
        List<KubernetesClusterDetailsVO> details = Arrays.asList(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, "user", true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, "pass", false),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, "https://index.docker.io/v1/", true));
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(details);
        String config = actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/k8s-control-node.yml"));
        Assert.assertTrue(config.startsWith("## template: jinja"));
        Assert.assertTrue(config.contains("{% if \"true\" == \"true\" %}"));
        Assert.assertTrue(config.contains("- path: /opt/bin/setup-containerd"));
        Assert.assertTrue(config.contains("- bash /opt/bin/setup-containerd"));
        Assert.assertTrue(config.contains("aHR0cHM6Ly9pbmRleC5kb2NrZXIuaW8vdjEv"));
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsControlNodeNoRegistry() throws IOException {
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(new ArrayList<>());
        String config = actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/k8s-control-node.yml"));
        Assert.assertTrue(config.contains("{% if \"false\" == \"true\" %}"));
        Assert.assertFalse(config.contains("{{ registry.enabled }}"));
        Assert.assertFalse(config.contains("- bash /opt/bin/setup-containerd"));
    }

    private static final String REGISTRY_URL = "https://registry.example.com:5000/p'$(x)&y";
    private static final String REGISTRY_USERNAME = "fake\"user";
    private static final String REGISTRY_PASSWORD = "fake{{pass}}{% if %}'\"\\: $(x)\nline";

    private String renderWithRegistry(String template) throws IOException {
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(List.of(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, REGISTRY_URL, true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, REGISTRY_USERNAME, true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, REGISTRY_PASSWORD, false)));
        return actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/" + template));
    }

    private static String encode(String value) {
        return java.util.Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsSpecialCharacters() throws IOException {
        for (String template : new String[] {"k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml"}) {
            String config = renderWithRegistry(template);
            Assert.assertFalse(template, config.contains(REGISTRY_URL));
            Assert.assertFalse(template, config.contains(REGISTRY_USERNAME));
            Assert.assertFalse(template, config.contains(REGISTRY_PASSWORD));
            Assert.assertFalse(template, config.contains("{{pass}}"));
            Assert.assertFalse(template, config.contains("{{registry."));
            Assert.assertTrue(template, config.contains("url=$(echo '" + encode(REGISTRY_URL) + "' | base64 -d)"));
            Assert.assertTrue(template, config.contains("host=$(echo '" + encode("registry.example.com:5000/p'$(x)&y") + "' | base64 -d)"));
            Assert.assertTrue(template, config.contains("\"$auth_table\" \"" + encode(REGISTRY_USERNAME + ":" + REGISTRY_PASSWORD) + "\" >> \"$config_new\""));
        }
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsDoesNotTraceSetupScript() throws IOException {
        for (String template : new String[] {"k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml"}) {
            String config = renderWithRegistry(template);
            Assert.assertTrue(template, config.contains("\n  - bash /opt/bin/setup-containerd\n"));
            Assert.assertFalse(template, config.contains("bash -x"));
            Assert.assertTrue(template, config.contains("  - path: /opt/bin/setup-containerd\n    permissions: '0700'\n"));
        }
    }
}
