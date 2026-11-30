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

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.ssh.SshHelper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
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

    @Test
    public void applyAddonsStopsRetryingOnceTheUpgradeTimedOut() {
        mockAddons(true, false);
        worker.upgradeTimeoutTime = 0;
        try (MockedStatic<SshHelper> ssh = mockSsh(new Pair<>(false, "error"))) {
            Assert.assertNotNull(worker.applyAddons());
            verifyApplied(ssh, KubernetesClusterUpgradeWorker.APPLY_PROVIDER_COMMAND, 1);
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
}
