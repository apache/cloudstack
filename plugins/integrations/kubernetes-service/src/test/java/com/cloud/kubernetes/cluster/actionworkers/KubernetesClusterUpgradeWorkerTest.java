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
