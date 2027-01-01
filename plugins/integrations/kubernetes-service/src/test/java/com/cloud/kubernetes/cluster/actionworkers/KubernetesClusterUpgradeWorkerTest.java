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

import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;
import com.cloud.utils.ssh.SshHelper;
import org.apache.cloudstack.resourcedetail.dao.FirewallRuleDetailsDao;
import org.apache.logging.log4j.Level;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterUpgradeWorkerTest {

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesSupportedVersion kubernetesSupportedVersion;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    @Mock
    private KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    private IPAddressDao ipAddressDao;
    @Mock
    private PortForwardingRulesDao portForwardingRulesDao;
    @Mock
    private NetworkDao networkDao;
    @Mock
    private NetworkVO network;

    private KubernetesClusterUpgradeWorker worker;

    @Before
    public void setUp() {
        String[] keys = {};
        worker = new KubernetesClusterUpgradeWorker(kubernetesCluster, kubernetesSupportedVersion, clusterManager, keys);
        worker.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        worker.networkDao = networkDao;
        worker.addonApplyRetrySleepMs = 0;
        worker.upgradeTimeoutTime = Long.MAX_VALUE;
    }

    private void mockAddons(boolean isolated, boolean csi) {
        Mockito.when(kubernetesCluster.getNetworkId()).thenReturn(10L);
        Mockito.when(networkDao.findById(10L)).thenReturn(network);
        Mockito.when(clusterManager.isDirectAccess(network)).thenReturn(!isolated);
        Mockito.when(kubernetesCluster.isCsiEnabled()).thenReturn(csi);
    }

    private MockedStatic<SshHelper> mockSsh(Pair<Boolean, String> result) {
        MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class);
        ssh.when(() -> SshHelper.sshExecute(Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(result);
        return ssh;
    }

    private void verifyApplied(MockedStatic<SshHelper> ssh, String command, int times) {
        ssh.verify(() -> SshHelper.sshExecute(Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any(),
                ArgumentMatchers.eq(command), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()), Mockito.times(times));
    }

    @Test
    public void applyAddonsAppliesTheProviderAndTheCsiDriver() {
        mockAddons(true, true);
        try (MockedStatic<SshHelper> ssh = mockSsh(new Pair<>(true, "deployment \"cloud-controller-manager\" successfully rolled out"))) {
            Assert.assertNull(worker.applyAddons());
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, 1);
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_CSI_DRIVER_COMMAND, 1);
        }
    }

    @Test
    public void applyProviderCommandSetsMinReadySecondsBeforeTheRollout() {
        String command = KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND;
        int beforeApply = command.indexOf(KubernetesClusterUpgradeWorker.SET_PROVIDER_MIN_READY);
        int apply = command.indexOf("apply -f /opt/provider/provider.yaml");
        int afterApply = command.indexOf(KubernetesClusterUpgradeWorker.SET_PROVIDER_MIN_READY, apply);
        Assert.assertTrue(command, beforeApply >= 0 && beforeApply < apply);
        Assert.assertTrue(command, afterApply > apply && afterApply < command.indexOf("rollout status"));
        Assert.assertTrue(KubernetesClusterUpgradeWorker.SET_PROVIDER_MIN_READY.contains("{\\\"spec\\\":{\\\"minReadySeconds\\\":30}}"));
    }

    @Test
    public void applyProviderCommandReadsTheKindFromTheManifestBeforeUsingIt() {
        String command = KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND;
        Assert.assertTrue(KubernetesClusterUpgradeWorker.SET_PROVIDER_KIND,
                KubernetesClusterUpgradeWorker.SET_PROVIDER_KIND.contains("grep -q \"^kind: DaemonSet\" /opt/provider/provider.yaml && kind=daemonset"));
        int kind = command.indexOf(KubernetesClusterUpgradeWorker.SET_PROVIDER_KIND);
        Assert.assertTrue(command, kind >= 0 && kind < command.indexOf("$kind"));
        Assert.assertTrue(KubernetesClusterUpgradeWorker.SET_PROVIDER_MIN_READY.contains("patch $kind cloud-controller-manager"));
        Assert.assertTrue(command, command.contains("rollout status $kind/cloud-controller-manager --timeout=300s"));
        Assert.assertFalse(command, command.contains("deployment/cloud-controller-manager"));
    }

    @Test
    public void applyProviderCommandDeletesTheOldDeploymentOfADaemonSetOnlyOnceTheDaemonSetIsAvailable() {
        String command = KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND;
        Assert.assertEquals("{ [ $kind = deployment ] || /opt/bin/kubectl -n kube-system delete deployment cloud-controller-manager --ignore-not-found; }",
                KubernetesClusterUpgradeWorker.DELETE_PROVIDER_DEPLOYMENT);
        Assert.assertTrue(command, command.endsWith("exit 1; }; } && " + KubernetesClusterUpgradeWorker.DELETE_PROVIDER_DEPLOYMENT + "'"));
    }

    @Test
    public void applyProviderCommandDeletesAHostNetworkDeploymentOfADaemonSetBeforeTheRollout() {
        String command = KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND;
        String delete = KubernetesClusterUpgradeWorker.DELETE_HOST_NETWORK_PROVIDER_DEPLOYMENT;
        Assert.assertTrue(delete, delete.startsWith("{ [ $kind = deployment ] || "));
        Assert.assertTrue(delete, delete.contains("get deployment cloud-controller-manager --ignore-not-found -o jsonpath=\"{.spec.template.spec.hostNetwork}\")\" != true ] || "));
        int index = command.indexOf(delete);
        Assert.assertTrue(command, index > command.indexOf("apply -f /opt/provider/provider.yaml") && index < command.indexOf("rollout status"));
    }

    @Test
    public void applyCsiDriverCommandCreatesOnlyMissingCrdsAndOnlyWarnsOnTheNodeDaemonSet() {
        String command = KubernetesClusterUpgradeWorker.APPLY_CSI_DRIVER_COMMAND;
        Assert.assertTrue(command, command.contains("create -f /opt/csi/snapshot-crds.yaml"));
        Assert.assertFalse(command, command.contains("apply -f /opt/csi/snapshot-crds.yaml"));
        Assert.assertTrue(command, command.contains("rollout status deployment/cloudstack-csi-controller --timeout=300s || exit 1; "));
        Assert.assertTrue(command, command.endsWith("rollout status daemonset/cloudstack-csi-node --timeout=300s || "
                + "echo Warning: not every CSI node pod is ready; exit 0'"));
    }

    @Test
    public void applyProviderCommandSkipsAnIsoWithoutTheManifest() {
        String command = KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND;
        int guard = command.indexOf("[ -e /opt/provider/from-upgrade-iso ] || { echo The binaries ISO has no provider manifest, not applied; exit 0; }");
        Assert.assertTrue(command, guard >= 0 && guard < command.indexOf(KubernetesClusterUpgradeWorker.SET_PROVIDER_MIN_READY));
    }

    @Test
    public void applyCsiDriverCommandSkipsAnIsoWithoutTheManifests() {
        String command = KubernetesClusterUpgradeWorker.APPLY_CSI_DRIVER_COMMAND;
        int guard = command.indexOf("[ -e /opt/csi/from-upgrade-iso ] || { echo The binaries ISO has no CSI driver manifest, not applied; exit 0; }");
        Assert.assertTrue(command, guard >= 0 && guard < command.indexOf("create -f /opt/csi/snapshot-crds.yaml"));
    }

    @Test
    public void upgradeScriptMarksOnlyTheManifestsOfThisIso() throws IOException {
        String script;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("script/upgrade-kubernetes.sh")) {
            Assert.assertNotNull(in);
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int clear = script.indexOf("rm -f /opt/provider/from-upgrade-iso /opt/csi/from-upgrade-iso\n");
        String providerCopy = "cp \"${BINARIES_DIR}/provider.yaml\" /opt/provider/provider.yaml\n    touch /opt/provider/from-upgrade-iso\n";
        String csiCopy = "cp \"${BINARIES_DIR}/manifest.yaml\" /opt/csi/manifest.yaml\n    touch /opt/csi/from-upgrade-iso\n";
        Assert.assertTrue(clear >= 0);
        Assert.assertTrue(script.indexOf(providerCopy) > clear);
        Assert.assertTrue(script.indexOf(csiCopy) > clear);
    }

    @Test
    public void applyAddonsSkipsTheProviderOnASharedNetworkAndTheCsiDriverWhenNotEnabled() {
        mockAddons(false, false);
        try (MockedStatic<SshHelper> ssh = mockSsh(new Pair<>(true, ""))) {
            Assert.assertNull(worker.applyAddons());
            ssh.verifyNoInteractions();
        }
    }

    @Test
    public void applyAddonsRetriesThenReportsTheFailure() {
        mockAddons(true, false);
        Mockito.when(kubernetesSupportedVersion.getSemanticVersion()).thenReturn("1.34.7");
        try (MockedStatic<SshHelper> ssh = mockSsh(new Pair<>(false, "error: timed out waiting for the condition"))) {
            String error = worker.applyAddons();
            Assert.assertNotNull(error);
            Assert.assertTrue(error, error.contains("provider") && error.contains("1.34.7") && error.contains("timed out waiting"));
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, KubernetesClusterService.KubernetesClusterUpgradeRetries.value() + 1);
        }
    }

    @Test
    public void applyAddonsReportsAFailureWhoseExceptionHasNoMessage() {
        mockAddons(true, false);
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyString(),
                    Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenThrow(new NullPointerException());
            Assert.assertNotNull(worker.applyAddons());
        }
    }

    private MockedStatic<SshHelper> mockSshTimingOutTheUpgrade(Pair<Boolean, String> result) {
        MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class);
        ssh.when(() -> SshHelper.sshExecute(Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenAnswer(invocation -> {
                    worker.upgradeTimeoutTime = 0;
                    return result;
                });
        return ssh;
    }

    @Test
    public void applyAddonsStopsRetryingOnceTheUpgradeTimedOut() {
        mockAddons(true, false);
        try (MockedStatic<SshHelper> ssh = mockSshTimingOutTheUpgrade(new Pair<>(false, "rollout failed"))) {
            String error = worker.applyAddons();
            Assert.assertNotNull(error);
            Assert.assertTrue(error, error.contains("timed out") && error.contains("provider") && error.contains("rollout failed"));
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, 1);
        }
    }

    @Test
    public void applyAddonsStartsNoAddonOnceTheUpgradeTimedOut() {
        mockAddons(true, true);
        try (MockedStatic<SshHelper> ssh = mockSshTimingOutTheUpgrade(new Pair<>(true, ""))) {
            String error = worker.applyAddons();
            Assert.assertNotNull(error);
            Assert.assertTrue(error, error.contains("timed out") && error.contains("CSI driver"));
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, 1);
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_CSI_DRIVER_COMMAND, 0);
        }
    }

    @Test
    public void applyAddonsRetriesAfterAFailure() {
        mockAddons(true, false);
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.any(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyString(),
                    Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenThrow(new RuntimeException("connection refused")).thenReturn(new Pair<>(true, ""));
            Assert.assertNull(worker.applyAddons());
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, 2);
        }
    }

    @Test
    public void testFilterOutManualUpgradeNodesFromClusterUpgrade() {
        long controlNodeId = 1L;
        long workerNode1Id = 2L;
        long workerNode2Id = 3L;
        UserVm controlNode = Mockito.mock(UserVm.class);
        Mockito.when(controlNode.getId()).thenReturn(controlNodeId);
        UserVm workerNode1 = Mockito.mock(UserVm.class);
        Mockito.when(workerNode1.getId()).thenReturn(workerNode1Id);
        UserVm workerNode2 = Mockito.mock(UserVm.class);
        Mockito.when(workerNode2.getId()).thenReturn(workerNode2Id);
        KubernetesClusterVmMapVO controlNodeMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        KubernetesClusterVmMapVO workerNode1Map = Mockito.mock(KubernetesClusterVmMapVO.class);
        KubernetesClusterVmMapVO workerNode2Map = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(workerNode2Map.isManualUpgrade()).thenReturn(true);
        Mockito.when(kubernetesClusterVmMapDao.getClusterMapFromVmId(controlNodeId)).thenReturn(controlNodeMap);
        Mockito.when(kubernetesClusterVmMapDao.getClusterMapFromVmId(workerNode1Id)).thenReturn(workerNode1Map);
        Mockito.when(kubernetesClusterVmMapDao.getClusterMapFromVmId(workerNode2Id)).thenReturn(workerNode2Map);
        worker.clusterVMs = Arrays.asList(controlNode, workerNode1, workerNode2);
        worker.filterOutManualUpgradeNodesFromClusterUpgrade();
        Assert.assertEquals(2, worker.clusterVMs.size());
        List<Long> ids = worker.clusterVMs.stream().map(UserVm::getId).collect(Collectors.toList());
        Assert.assertTrue(ids.contains(controlNodeId) && ids.contains(workerNode1Id));
        Assert.assertFalse(ids.contains(workerNode2Id));
    }

    private static final String SSH_IP = "203.0.113.10";
    private static final long SSH_IP_ID = 5L;

    private UserVm mockNode(long id, String hostName) {
        UserVm vm = Mockito.mock(UserVm.class);
        Mockito.when(vm.getId()).thenReturn(id);
        Mockito.when(vm.getHostName()).thenReturn(hostName);
        return vm;
    }

    private PortForwardingRuleVO sshRule(long vmId, int publicPort) {
        PortForwardingRuleVO rule = new PortForwardingRuleVO(null, SSH_IP_ID, publicPort, new Ip("10.1.1.10"), 22, "tcp", 1L, 1L, 1L, vmId);
        rule.setState(FirewallRule.State.Active);
        return rule;
    }

    private KubernetesClusterUpgradeWorker prepareUpgradeWorker(List<UserVm> vms, List<PortForwardingRuleVO> rules) throws Exception {
        worker.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        worker.ipAddressDao = ipAddressDao;
        worker.portForwardingRulesDao = portForwardingRulesDao;
        worker.firewallRuleDetailsDao = Mockito.mock(FirewallRuleDetailsDao.class);
        worker.publicIpAddress = SSH_IP;
        worker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        worker.clusterVMs = vms;
        Mockito.when(kubernetesCluster.getZoneId()).thenReturn(1L);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getId()).thenReturn(SSH_IP_ID);
        Mockito.when(ipAddressDao.findByIpAndDcId(1L, SSH_IP)).thenReturn(address);
        Mockito.when(portForwardingRulesDao.listByIpAndNotRevoked(SSH_IP_ID)).thenReturn(rules);
        java.lang.reflect.Field timeout = KubernetesClusterUpgradeWorker.class.getDeclaredField("upgradeTimeoutTime");
        timeout.setAccessible(true);
        timeout.setLong(worker, System.currentTimeMillis() + 3600 * 1000L);
        java.lang.reflect.Field script = KubernetesClusterUpgradeWorker.class.getDeclaredField("upgradeScriptFile");
        script.setAccessible(true);
        script.set(worker, new File("upgrade-k8s.sh"));
        KubernetesClusterUpgradeWorker spy = Mockito.spy(worker);
        Mockito.doReturn("cloud").when(spy).getControlNodeLoginUser();
        return spy;
    }

    @Test
    public void testUpgradeReachesEachNodeOnItsPortForwardingRule() throws Exception {
        UserVm control = mockNode(10L, "cks-control");
        UserVm worker1 = mockNode(11L, "cks-node-1");
        UserVm external = mockNode(13L, "cks-external");
        Mockito.when(control.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(worker1.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(external.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(kubernetesSupportedVersion.getSemanticVersion()).thenReturn("1.30.2");
        KubernetesClusterUpgradeWorker spy = prepareUpgradeWorker(Arrays.asList(control, worker1, external),
                Arrays.asList(sshRule(10L, 2222), sshRule(11L, 2223), sshRule(13L, 2225)));
        Mockito.doReturn(true).when(spy).deployProvider();
        Mockito.doReturn(null).when(spy).getManagementServerSshPublicKeyFile();
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class);
             MockedStatic<KubernetesClusterUtil> util = Mockito.mockStatic(KubernetesClusterUtil.class)) {
            ssh.when(() -> SshHelper.sshExecute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()))
                    .thenReturn(new Pair<>(true, ""));
            util.when(() -> KubernetesClusterUtil.uncordonKubernetesClusterNode(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyInt(),
                    ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyLong(), ArgumentMatchers.anyInt())).thenReturn(true);
            util.when(() -> KubernetesClusterUtil.isKubernetesClusterNodeReady(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyInt(),
                    ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyLong(), ArgumentMatchers.anyInt())).thenReturn(true);
            util.when(() -> KubernetesClusterUtil.clusterNodeVersionMatches(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyInt(),
                    ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyLong(), ArgumentMatchers.anyLong(),
                    ArgumentMatchers.anyLong(), ArgumentMatchers.any())).thenReturn(true);

            spy.upgradeKubernetesClusterNodes(spy.resolveNodeSshIpPorts());

            for (int port : new int[]{2222, 2223, 2225}) {
                ssh.verify(() -> SshHelper.scpTo(ArgumentMatchers.eq(SSH_IP), ArgumentMatchers.eq(port), ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString()));
                ssh.verify(() -> SshHelper.sshExecute(ArgumentMatchers.eq(SSH_IP), ArgumentMatchers.eq(port), ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.any(), ArgumentMatchers.startsWith("sudo ./upgrade-k8s.sh"), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()));
            }
            ssh.verify(() -> SshHelper.scpTo(ArgumentMatchers.anyString(), ArgumentMatchers.eq(2224), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), ArgumentMatchers.anyString()), Mockito.never());
        }
    }

    private MockedStatic<SshHelper> mockAutoscalerSsh(KubernetesClusterUpgradeWorker spyWorker, Pair<Boolean, String> result) {
        Mockito.doReturn("cloud").when(spyWorker).getControlNodeLoginUser();
        MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class);
        sshHelper.when(() -> SshHelper.sshExecute(ArgumentMatchers.any(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt())).thenReturn(result);
        return sshHelper;
    }

    @Test
    public void testUpdateAutoscalerSkippedWhenAutoscalingDisabled() {
        Mockito.when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(false);
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            worker.updateAutoscaler();
            sshHelper.verifyNoInteractions();
        }
    }

    @Test
    public void testUpdateAutoscalerSkippedWithoutMinMaxSize() {
        Mockito.when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(true);
        Mockito.when(kubernetesCluster.getMinSize()).thenReturn(null);
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            worker.updateAutoscaler();
            sshHelper.verifyNoInteractions();
        }
    }

    @Test
    public void testUpdateAutoscalerRedeploysWithClusterSettings() {
        Mockito.when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(true);
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("cluster-uuid");
        Mockito.when(kubernetesCluster.getMinSize()).thenReturn(1L);
        Mockito.when(kubernetesCluster.getMaxSize()).thenReturn(5L);
        KubernetesClusterUpgradeWorker spyWorker = Mockito.spy(worker);
        try (MockedStatic<SshHelper> sshHelper = mockAutoscalerSsh(spyWorker, new Pair<>(true, ""))) {
            spyWorker.updateAutoscaler();
            sshHelper.verify(() -> SshHelper.sshExecute(ArgumentMatchers.any(), ArgumentMatchers.anyInt(), ArgumentMatchers.eq("cloud"),
                    ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.eq("sudo /opt/bin/autoscale-kube-cluster -i cluster-uuid -e -M 5 -m 1"),
                    ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()));
        }
    }

    @Test
    public void testUpgradeFailsBeforeAnyChangeWhenANodeHasNoSshRule() throws Exception {
        UserVm control = mockNode(10L, "cks-control");
        UserVm external = mockNode(13L, "cks-external");
        List<UserVm> vms = Arrays.asList(control, external);
        KubernetesClusterUpgradeWorker spy = prepareUpgradeWorker(vms, List.of(sshRule(10L, 2222)));
        Mockito.doNothing().when(spy).init();
        Mockito.doReturn(new Pair<>(SSH_IP, KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT)).when(spy).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn(vms).when(spy).getKubernetesClusterVMs();
        KubernetesClusterVmMapVO nodeMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(kubernetesClusterVmMapDao.getClusterMapFromVmId(ArgumentMatchers.anyLong())).thenReturn(nodeMap);
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            try {
                spy.upgradeCluster();
                Assert.fail("Expected a CloudRuntimeException");
            } catch (CloudRuntimeException e) {
                Assert.assertTrue(e.getMessage().contains("cks-external"));
            }
            ssh.verifyNoInteractions();
            Mockito.verify(spy, Mockito.never()).stateTransitTo(ArgumentMatchers.anyLong(), ArgumentMatchers.any());
            Mockito.verify(spy, Mockito.never()).attachIsoKubernetesVMs(ArgumentMatchers.any(), ArgumentMatchers.any());
        }
    }

    @Test
    public void testUpdateAutoscalerDoesNotThrowOnFailure() {
        Mockito.when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(true);
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("cluster-uuid");
        Mockito.when(kubernetesCluster.getMinSize()).thenReturn(1L);
        Mockito.when(kubernetesCluster.getMaxSize()).thenReturn(5L);
        KubernetesClusterUpgradeWorker spyWorker = Mockito.spy(worker);
        try (MockedStatic<SshHelper> sshHelper = mockAutoscalerSsh(spyWorker, new Pair<>(false, "autoscale-kube-cluster: not found"))) {
            spyWorker.updateAutoscaler();
            sshHelper.when(() -> SshHelper.sshExecute(ArgumentMatchers.any(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyString(),
                    ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                    ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt())).thenThrow(new RuntimeException("ssh failed"));
            spyWorker.updateAutoscaler();
            sshHelper.verify(() -> SshHelper.sshExecute(ArgumentMatchers.any(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyString(),
                    ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.eq("sudo /opt/bin/autoscale-kube-cluster -i cluster-uuid -e -M 5 -m 1"),
                    ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()), Mockito.times(2));
        }
    }

    private static final String VERSION_COMMAND = String.format(KubernetesClusterUtil.CLUSTER_NODE_VERSION_COMMAND, "node-1");
    private static final String READY_COMMAND = String.format(KubernetesClusterUpgradeWorker.NODE_STATUS_COMMAND, "node-1");

    private KubernetesClusterUpgradeWorker mockNodeAtVersion(String storedVersion) {
        Mockito.when(kubernetesSupportedVersion.getSemanticVersion()).thenReturn("1.29.2");
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vmMap.getNodeVersion()).thenReturn(storedVersion);
        Mockito.when(kubernetesClusterVmMapDao.getClusterMapFromVmId(5L)).thenReturn(vmMap);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        return Mockito.spy(worker);
    }

    private UserVm mockVm() {
        UserVm vm = Mockito.mock(UserVm.class);
        Mockito.when(vm.getId()).thenReturn(5L);
        return vm;
    }

    @Test
    public void testIsNodeUpgradedWhenRecordedAndReported() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.29.2");
        Mockito.doReturn(new Pair<>(true, "v1.29.2\n")).when(spy).executeSshCommand("10.0.0.1", 2222, VERSION_COMMAND, 10000, 10000, 20000);
        Mockito.doReturn(new Pair<>(true, "Ready\n")).when(spy).executeSshCommand("10.0.0.1", 2222, READY_COMMAND, 10000, 10000, 20000);
        Assert.assertTrue(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testIsNodeUpgradedWhenCordonedAfterUpgrade() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.29.2");
        Mockito.doReturn(new Pair<>(true, "v1.29.2\n")).when(spy).executeSshCommand("10.0.0.1", 2222, VERSION_COMMAND, 10000, 10000, 20000);
        Mockito.doReturn(new Pair<>(true, "Ready,SchedulingDisabled\n")).when(spy).executeSshCommand("10.0.0.1", 2222, READY_COMMAND, 10000, 10000, 20000);
        Assert.assertTrue(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testIsNodeUpgradedNotWhenNodeNotReady() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.29.2");
        Mockito.doReturn(new Pair<>(true, "v1.29.2\n")).when(spy).executeSshCommand("10.0.0.1", 2222, VERSION_COMMAND, 10000, 10000, 20000);
        Mockito.doReturn(new Pair<>(true, "NotReady")).when(spy).executeSshCommand("10.0.0.1", 2222, READY_COMMAND, 10000, 10000, 20000);
        Assert.assertFalse(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testIsNodeUpgradedNotTrustingRecordedVersionAlone() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.29.2");
        Mockito.doReturn(new Pair<>(true, "v1.28.9")).when(spy).executeSshCommand("10.0.0.1", 2222, VERSION_COMMAND, 10000, 10000, 20000);
        Assert.assertFalse(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testIsNodeUpgradedWhenNodeUnreachable() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("1.29.2");
        Mockito.doThrow(new RuntimeException("connection refused")).when(spy).executeSshCommand("10.0.0.1", 2222, VERSION_COMMAND, 10000, 10000, 20000);
        Assert.assertFalse(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testIsNodeUpgradedWhenRecordedAtOldVersion() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.28.9");
        Assert.assertFalse(spy.isNodeUpgraded(mockVm(), "node-1"));
        Mockito.verify(spy, Mockito.never()).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void testIsNodeUpgradedComparesWholeVersion() throws Exception {
        KubernetesClusterUpgradeWorker spy = mockNodeAtVersion("v1.29.20");
        Assert.assertFalse(spy.isNodeUpgraded(mockVm(), "node-1"));
    }

    @Test
    public void testUpgradeTimingOutAfterNodeUpgradeUncordonsNodeCordonedBefore() throws Exception {
        Mockito.when(kubernetesSupportedVersion.getSemanticVersion()).thenReturn("1.29.2");
        UserVm vm = mockVm();
        Mockito.when(vm.getHostName()).thenReturn("node-1");
        Mockito.when(vm.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.clusterVMs = List.of(vm);
        ReflectionTestUtils.setField(worker, "upgradeScriptFile", new File("upgrade-kubernetes.sh"));
        KubernetesClusterUpgradeWorker spy = Mockito.spy(worker);
        ReflectionTestUtils.setField(spy, "upgradeTimeoutTime", Long.MAX_VALUE);
        Mockito.doReturn(false).when(spy).isNodeUpgraded(vm, "node-1");
        Mockito.doReturn(true).when(spy).isNodeCordoned(vm);
        Mockito.doReturn(new Pair<>(true, "")).when(spy).drainKubernetesClusterNode(Mockito.eq("10.0.0.1"), Mockito.eq(2222),
                Mockito.eq(vm), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doAnswer(invocation -> {
            ReflectionTestUtils.setField(spy, "upgradeTimeoutTime", 0L);
            return true;
        }).when(spy).deployProvider();
        Mockito.doReturn("cloud").when(spy).getControlNodeLoginUser();
        Mockito.doReturn(true).when(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm);
        Mockito.doThrow(new CloudRuntimeException("timed out")).when(spy).logTransitStateDetachIsoAndThrow(Mockito.eq(Level.ERROR),
                Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.eq(KubernetesCluster.Event.OperationFailed), Mockito.any());

        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(new Pair<>(true, ""));

            Assert.assertThrows(CloudRuntimeException.class,
                    () -> spy.upgradeKubernetesClusterNodes(Map.of(vm.getId(), new Pair<>("10.0.0.1", 2222))));
        }
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm);
    }
}
