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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.commons.io.IOUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterAffinityGroupMapDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.FirewallRuleVO;
import com.cloud.network.vpc.dao.VpcServiceMapDao;
import com.cloud.utils.Pair;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;
import com.cloud.utils.ssh.SshHelper;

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
    KubernetesClusterAffinityGroupMapDao kubernetesClusterAffinityGroupMapDao;

    @Mock
    AffinityGroupDao affinityGroupDao;

    @Mock
    VpcServiceMapDao vpcServiceMapDao;

    @Mock
    FirewallRulesDao firewallRulesDao;

    @Mock
    ConfigurationDao configurationDao;

    KubernetesClusterActionWorker actionWorker = null;

    final static Long DEFAULT_ID = 1L;
    final static Long PUBLIC_IP_ID = 7L;
    final static int NODE_SSH_PORT = 2224;

    @Before
    public void setUp() throws Exception {
        kubernetesClusterManager.kubernetesClusterDao = kubernetesClusterDao;
        kubernetesClusterManager.kubernetesSupportedVersionDao = kubernetesSupportedVersionDao;
        kubernetesClusterManager.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        kubernetesClusterManager.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        kubernetesClusterManager.kubernetesClusterAffinityGroupMapDao = kubernetesClusterAffinityGroupMapDao;
        KubernetesCluster kubernetesCluster = Mockito.mock(KubernetesCluster.class);
        Mockito.lenient().when(kubernetesCluster.getId()).thenReturn(DEFAULT_ID);
        actionWorker = new KubernetesClusterActionWorker(kubernetesCluster, kubernetesClusterManager);
        actionWorker.ipAddressDao = ipAddressDao;
        actionWorker.affinityGroupDao = affinityGroupDao;
        actionWorker.vpcServiceMapDao = vpcServiceMapDao;
        actionWorker.firewallRulesDao = firewallRulesDao;
        actionWorker.configurationDao = configurationDao;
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

    private Network mockIsolatedNetwork() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getVpcId()).thenReturn(null);
        return network;
    }

    private Network mockVpcTier(boolean vpcFirewall) {
        Network network = mockNetworkForGetVpcTierKubernetesPublicIpTest();
        Mockito.when(vpcServiceMapDao.canProviderSupportServiceInVpc(DEFAULT_ID, Network.Service.Firewall, Network.Provider.VPCVirtualRouter))
                .thenReturn(vpcFirewall);
        return network;
    }

    @Test
    public void testIsVpcFirewallEnabledIsolatedNetwork() {
        Assert.assertFalse(actionWorker.isVpcFirewallEnabled(mockIsolatedNetwork()));
        Mockito.verifyNoInteractions(vpcServiceMapDao);
    }

    @Test
    public void testIsVpcFirewallEnabledNullNetwork() {
        Assert.assertFalse(actionWorker.isVpcFirewallEnabled(null));
        Mockito.verifyNoInteractions(vpcServiceMapDao);
    }

    @Test
    public void testIsVpcFirewallEnabledVpcWithoutVirtualRouterFirewall() {
        Assert.assertFalse(actionWorker.isVpcFirewallEnabled(mockVpcTier(false)));
    }

    @Test
    public void testIsVpcFirewallEnabledVpcWithVirtualRouterFirewall() {
        Assert.assertTrue(actionWorker.isVpcFirewallEnabled(mockVpcTier(true)));
    }

    @Test
    public void testIsPublicIpFirewallRequiredIsolatedNetwork() {
        Assert.assertTrue(actionWorker.isPublicIpFirewallRequired(mockIsolatedNetwork()));
    }

    @Test
    public void testIsPublicIpFirewallRequiredVpcTierWithoutFirewall() {
        Assert.assertFalse(actionWorker.isPublicIpFirewallRequired(mockVpcTier(false)));
    }

    @Test
    public void testIsPublicIpFirewallRequiredVpcTierWithFirewall() {
        Assert.assertTrue(actionWorker.isPublicIpFirewallRequired(mockVpcTier(true)));
    }

    @Test
    public void testFindIngressFirewallRuleForPortsIsolatedNetworkLooksUpByNetwork() {
        Network network = mockIsolatedNetwork();
        Mockito.when(network.getId()).thenReturn(DEFAULT_ID);
        FirewallRuleVO rule = Mockito.mock(FirewallRuleVO.class);
        Mockito.when(firewallRulesDao.findByNetworkIdAndPorts(DEFAULT_ID, NODE_SSH_PORT, NODE_SSH_PORT)).thenReturn(rule);

        Assert.assertEquals(rule, actionWorker.findIngressFirewallRuleForPorts(network, PUBLIC_IP_ID, NODE_SSH_PORT, NODE_SSH_PORT));
        Mockito.verify(firewallRulesDao, Mockito.never()).listByIpPurposePortsProtocolAndNotRevoked(
                Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testFindIngressFirewallRuleForPortsVpcTierLooksUpByPublicIp() {
        FirewallRuleVO rule = Mockito.mock(FirewallRuleVO.class);
        Mockito.when(firewallRulesDao.listByIpPurposePortsProtocolAndNotRevoked(PUBLIC_IP_ID, NODE_SSH_PORT, NODE_SSH_PORT,
                NetUtils.TCP_PROTO, FirewallRule.Purpose.Firewall)).thenReturn(List.of(rule));

        Assert.assertEquals(rule, actionWorker.findIngressFirewallRuleForPorts(mockNetworkForGetVpcTierKubernetesPublicIpTest(),
                PUBLIC_IP_ID, NODE_SSH_PORT, NODE_SSH_PORT));
        Mockito.verify(firewallRulesDao, Mockito.never()).findByNetworkIdAndPorts(Mockito.anyLong(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void testFindIngressFirewallRuleForPortsVpcTierNoRule() {
        Mockito.when(firewallRulesDao.listByIpPurposePortsProtocolAndNotRevoked(PUBLIC_IP_ID, NODE_SSH_PORT, NODE_SSH_PORT,
                NetUtils.TCP_PROTO, FirewallRule.Purpose.Firewall)).thenReturn(new ArrayList<>());

        Assert.assertNull(actionWorker.findIngressFirewallRuleForPorts(mockNetworkForGetVpcTierKubernetesPublicIpTest(),
                PUBLIC_IP_ID, NODE_SSH_PORT, NODE_SSH_PORT));
    }

    @Test
    public void testFindIngressFirewallRuleForPortsVpcTierWithoutPublicIp() {
        Assert.assertNull(actionWorker.findIngressFirewallRuleForPorts(mockNetworkForGetVpcTierKubernetesPublicIpTest(),
                null, NODE_SSH_PORT, NODE_SSH_PORT));
        Mockito.verifyNoInteractions(firewallRulesDao);
    }

    @Test
    public void testGetAffinityGroupIdsForNodeTypeReturnsIds() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "CONTROL"))
            .thenReturn(Arrays.asList(1L, 2L));

        List<Long> result = actionWorker.getAffinityGroupIdsForNodeType(KubernetesClusterNodeType.CONTROL);

        Assert.assertEquals(2, result.size());
        Assert.assertTrue(result.containsAll(Arrays.asList(1L, 2L)));
    }

    @Test
    public void testGetAffinityGroupIdsForNodeTypeReturnsEmptyList() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "WORKER"))
            .thenReturn(Collections.emptyList());

        List<Long> result = actionWorker.getAffinityGroupIdsForNodeType(KubernetesClusterNodeType.WORKER);

        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void testGetMergedAffinityGroupIdsWithExplicitDedication() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "CONTROL"))
            .thenReturn(new ArrayList<>(Arrays.asList(1L)));

        AffinityGroupVO explicitGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(explicitGroup.getId()).thenReturn(99L);
        Mockito.when(affinityGroupDao.findByAccountAndType(Mockito.anyLong(), Mockito.eq("ExplicitDedication")))
            .thenReturn(explicitGroup);

        List<Long> result = actionWorker.getMergedAffinityGroupIds(KubernetesClusterNodeType.CONTROL, 1L, 1L);

        Assert.assertEquals(2, result.size());
        Assert.assertTrue(result.contains(1L));
        Assert.assertTrue(result.contains(99L));
    }

    @Test
    public void testGetMergedAffinityGroupIdsNoExplicitDedication() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "WORKER"))
            .thenReturn(new ArrayList<>(Arrays.asList(1L, 2L)));
        Mockito.when(affinityGroupDao.findByAccountAndType(Mockito.anyLong(), Mockito.eq("ExplicitDedication")))
            .thenReturn(null);
        Mockito.when(affinityGroupDao.findDomainLevelGroupByType(Mockito.anyLong(), Mockito.eq("ExplicitDedication")))
            .thenReturn(null);

        List<Long> result = actionWorker.getMergedAffinityGroupIds(KubernetesClusterNodeType.WORKER, 1L, 1L);

        Assert.assertEquals(2, result.size());
    }

    @Test
    public void testGetMergedAffinityGroupIdsReturnsNullWhenEmpty() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "ETCD"))
            .thenReturn(new ArrayList<>());
        Mockito.when(affinityGroupDao.findByAccountAndType(Mockito.anyLong(), Mockito.anyString()))
            .thenReturn(null);
        Mockito.when(affinityGroupDao.findDomainLevelGroupByType(Mockito.anyLong(), Mockito.anyString()))
            .thenReturn(null);

        List<Long> result = actionWorker.getMergedAffinityGroupIds(KubernetesClusterNodeType.ETCD, 1L, 1L);

        Assert.assertNull(result);
    }

    @Test
    public void testGetMergedAffinityGroupIdsExplicitDedicationAlreadyInList() {
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(DEFAULT_ID, "CONTROL"))
            .thenReturn(new ArrayList<>(Arrays.asList(99L, 2L)));

        AffinityGroupVO explicitGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(explicitGroup.getId()).thenReturn(99L);
        Mockito.when(affinityGroupDao.findByAccountAndType(Mockito.anyLong(), Mockito.eq("ExplicitDedication")))
            .thenReturn(explicitGroup);

        List<Long> result = actionWorker.getMergedAffinityGroupIds(KubernetesClusterNodeType.CONTROL, 1L, 1L);

        Assert.assertEquals(2, result.size());
        Assert.assertTrue(result.contains(99L));
        Assert.assertTrue(result.contains(2L));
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
        Assert.assertTrue(config.contains("- bash -x /opt/bin/setup-containerd"));
        Assert.assertTrue(config.contains("registry.mirrors.\\\"index.docker.io/v1/\\\""));
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsControlNodeNoRegistry() throws IOException {
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(new ArrayList<>());
        String config = actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/k8s-control-node.yml"));
        Assert.assertTrue(config.contains("{% if \"false\" == \"true\" %}"));
        Assert.assertFalse(config.contains("{{ registry.enabled }}"));
        Assert.assertFalse(config.contains("- bash -x /opt/bin/setup-containerd"));
    }

    @Test
    public void testGetKubernetesNodeConfigSetsKubernetesVersion() throws IOException {
        KubernetesSupportedVersionVO version = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(version.getSemanticVersion()).thenReturn("1.33.1");
        Mockito.when(actionWorker.kubernetesCluster.getKubernetesVersionId()).thenReturn(DEFAULT_ID);
        Mockito.when(actionWorker.kubernetesCluster.getUuid()).thenReturn(UUID.randomUUID().toString());
        Mockito.when(kubernetesSupportedVersionDao.findById(DEFAULT_ID)).thenReturn(version);
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        String template = IOUtils.toString(getClass().getResourceAsStream("/conf/k8s-node.yml"), StandardCharsets.UTF_8);
        Mockito.doReturn(template).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        String config = worker.getKubernetesNodeConfig("10.1.1.1", false, false);
        Assert.assertTrue(config.contains("K8S_VERSION=\"1.33.1\""));
        Assert.assertFalse(config.contains("{{ k8s.version }}"));
    }

    @Test
    public void testGetCephCsiConfigFillsTheClusterValuesIntoTheTemplate() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        Mockito.doReturn(Files.readString(Paths.get("src/main/resources/conf/ceph-csi-rbd.yml"))).when(worker).readK8sConfigFile("/conf/ceph-csi-rbd.yml");
        Mockito.when(kubernetesClusterDetailsDao.listDetailsKeyPairs(DEFAULT_ID, List.of(ApiConstants.CEPH_CSI_MONITORS,
                ApiConstants.CEPH_CSI_POOL, ApiConstants.CEPH_CSI_USER, ApiConstants.CEPH_CSI_SECRET_KEY))).thenReturn(Map.of(
                ApiConstants.CEPH_CSI_MONITORS, "10.0.0.1:6789, 10.0.0.2:6789",
                ApiConstants.CEPH_CSI_POOL, "k8s-rbd",
                ApiConstants.CEPH_CSI_USER, "k8s",
                ApiConstants.CEPH_CSI_SECRET_KEY, "encrypted-key"));
        try (MockedStatic<DBEncryptionUtil> encryption = Mockito.mockStatic(DBEncryptionUtil.class)) {
            encryption.when(() -> DBEncryptionUtil.decrypt("encrypted-key")).thenReturn("plain-key");

            String config = worker.getCephCsiConfig();

            Assert.assertTrue(config.contains("\"monitors\": [\"10.0.0.1:6789\", \"10.0.0.2:6789\"]"));
            Assert.assertTrue(config.contains("pool: \"k8s-rbd\""));
            Assert.assertTrue(config.contains("userID: \"k8s\""));
            Assert.assertTrue(config.contains("userKey: \"plain-key\""));
            Assert.assertFalse(config.contains("{{"));
        }
    }

    private KubernetesClusterActionWorker mockCephCsiDeploy() throws Exception {
        KubernetesClusterActionWorker worker = Mockito.spy(actionWorker);
        Mockito.doReturn(null).when(worker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn(new Pair<>("192.0.2.10", 2222)).when(worker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn("cloud").when(worker).getControlNodeLoginUser();
        Mockito.doReturn("ceph-csi config").when(worker).getCephCsiConfig();
        return worker;
    }

    private void mockKubectlApply(MockedStatic<SshHelper> sshHelper, boolean success) {
        sshHelper.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(new Pair<>(success, "kubectl output"));
    }

    @Test
    public void testDeployCephCsiCopiesTheConfigAsAPrivateFileAndRemovesItBeforeApplying() throws Exception {
        KubernetesClusterActionWorker worker = mockCephCsiDeploy();
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockKubectlApply(sshHelper, true);

            worker.deployCephCsi();

            sshHelper.verify(() -> SshHelper.scpTo("192.0.2.10", 2222, "cloud", null, null, "~/",
                    "ceph-csi config".getBytes(), "ceph-csi-rbd.yml", "0600"));
            sshHelper.verify(() -> SshHelper.sshExecute("192.0.2.10", 2222, "cloud", null, null,
                    "{ rm -f ~/ceph-csi-rbd.yml; sudo /opt/bin/kubectl apply --server-side -f - -f /opt/ceph-csi/; } < ~/ceph-csi-rbd.yml",
                    10000, 10000, 60000));
            Mockito.verify(kubernetesClusterDetailsDao).removeDetail(DEFAULT_ID, ApiConstants.CEPH_CSI_SECRET_KEY);
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDeployCephCsiFailsTheClusterWhenTheManifestsCannotBeApplied() throws Exception {
        KubernetesClusterActionWorker worker = mockCephCsiDeploy();
        Mockito.doReturn(true).when(worker).stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationFailed);
        Mockito.doNothing().when(worker).deleteTemplateLaunchPermission();
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockKubectlApply(sshHelper, false);

            worker.deployCephCsi();
        } finally {
            Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).removeDetail(DEFAULT_ID, ApiConstants.CEPH_CSI_SECRET_KEY);
        }
    }

    @Test
    public void testDeployCephCsiRemovesTheConfigFileWhenTheApplyFails() throws Exception {
        KubernetesClusterActionWorker worker = mockCephCsiDeploy();
        Mockito.doReturn(true).when(worker).stateTransitTo(DEFAULT_ID, KubernetesCluster.Event.OperationFailed);
        Mockito.doNothing().when(worker).deleteTemplateLaunchPermission();
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockKubectlApply(sshHelper, false);

            Assert.assertThrows(CloudRuntimeException.class, worker::deployCephCsi);

            sshHelper.verify(() -> SshHelper.sshExecute("192.0.2.10", 2222, "cloud", null, null, "rm -f ~/ceph-csi-rbd.yml", 10000, 10000, 10000));
        }
    }
}
