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
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.exception.CloudRuntimeException;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;


import java.util.HashMap;
import java.util.List;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterResourceModifierActionWorkerTest {
    @Mock
    private KubernetesClusterDao kubernetesClusterDaoMock;

    @Mock
    private KubernetesClusterDetailsDao kubernetesClusterDetailsDaoMock;

    @Mock
    private KubernetesClusterVmMapDao kubernetesClusterVmMapDaoMock;

    @Mock
    private KubernetesSupportedVersionDao kubernetesSupportedVersionDaoMock;

    @Mock
    private KubernetesClusterManagerImpl kubernetesClusterManagerMock;

    @Mock
    private KubernetesCluster kubernetesClusterMock;

    @Mock
    private NetworkOfferingDao networkOfferingDaoMock;

    @Mock
    private NetworkOfferingVO networkOfferingMock;

    @Mock
    private Network networkMock;

    @Mock
    private IpAddress publicIpMock;

    private KubernetesClusterResourceModifierActionWorker kubernetesClusterResourceModifierActionWorker;

    @Before
    public void setUp() {
        kubernetesClusterManagerMock.kubernetesClusterDao = kubernetesClusterDaoMock;
        kubernetesClusterManagerMock.kubernetesSupportedVersionDao = kubernetesSupportedVersionDaoMock;
        kubernetesClusterManagerMock.kubernetesClusterDetailsDao = kubernetesClusterDetailsDaoMock;
        kubernetesClusterManagerMock.kubernetesClusterVmMapDao = kubernetesClusterVmMapDaoMock;

        kubernetesClusterResourceModifierActionWorker = new KubernetesClusterResourceModifierActionWorker(kubernetesClusterMock, kubernetesClusterManagerMock);
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestReturnOriginalPrefixWhenNamingAllRequirementsAreMet() {
        String originalPrefix = "k8s-cluster-01";
        String expectedPrefix = "k8s-cluster-01";

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        Assert.assertEquals(expectedPrefix, kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldOnlyContainLowerCaseCharacters() {
        String originalPrefix = "k8s-CLUSTER-01";
        String expectedPrefix = "k8s-cluster-01";

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        Assert.assertEquals(expectedPrefix, kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldBeTruncatedWhenRequired() {
        int maxPrefixLength = 43;

        String originalPrefix = "c".repeat(maxPrefixLength + 1);
        String expectedPrefix = "c".repeat(maxPrefixLength);

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        String normalizedPrefix = kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix();
        Assert.assertEquals(expectedPrefix, normalizedPrefix);
        Assert.assertEquals(maxPrefixLength, normalizedPrefix.length());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldBeTruncatedWhenRequiredAndWhenOriginalPrefixIsInvalid() {
        int maxPrefixLength = 43;

        String originalPrefix = "1!" + "c".repeat(maxPrefixLength);
        String expectedPrefix = "k8s-1" + "c".repeat(maxPrefixLength - 5);

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        String normalizedPrefix = kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix();
        Assert.assertEquals(expectedPrefix, normalizedPrefix);
        Assert.assertEquals(maxPrefixLength, normalizedPrefix.length());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldOnlyIncludeAlphanumericCharactersAndHyphen() {
        String originalPrefix = "Cluster!@#$%^&*()_+?.-01|<>";
        String expectedPrefix = "k8s-cluster-01";

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        Assert.assertEquals(expectedPrefix, kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldContainClusterUuidWhenAllCharactersAreInvalid() {
        String clusterUuid = "2699b547-cb56-4a59-a2c6-331cfb21d2e4";
        String originalPrefix = "!@#$%^&*()_+?.|<>";
        String expectedPrefix = "k8s-" + clusterUuid;

        Mockito.when(kubernetesClusterMock.getUuid()).thenReturn(clusterUuid);
        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        Assert.assertEquals(expectedPrefix, kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix());
    }

    @Test
    public void getKubernetesClusterNodeNamePrefixTestNormalizedPrefixShouldNotStartWithADigit() {
        String originalPrefix = "1 cluster";
        String expectedPrefix = "k8s-1cluster";

        Mockito.when(kubernetesClusterMock.getName()).thenReturn(originalPrefix);
        Assert.assertEquals(expectedPrefix, kubernetesClusterResourceModifierActionWorker.getKubernetesClusterNodeNamePrefix());
    }

    private KubernetesClusterResourceModifierActionWorker mockWorkerForVpcTierRules(boolean vpcFirewall) throws Exception {
        KubernetesClusterResourceModifierActionWorker worker = Mockito.spy(kubernetesClusterResourceModifierActionWorker);
        worker.networkOfferingDao = networkOfferingDaoMock;
        Mockito.when(networkMock.getNetworkOfferingId()).thenReturn(1L);
        Mockito.when(networkOfferingDaoMock.findById(1L)).thenReturn(networkOfferingMock);
        Mockito.when(networkOfferingMock.isConserveMode()).thenReturn(true);
        Mockito.doNothing().when(worker).createVpcTierAclRules(networkMock);
        Mockito.doReturn(vpcFirewall).when(worker).isVpcFirewallEnabled(networkMock);
        Mockito.doNothing().when(worker).provisionLoadBalancerRule(Mockito.eq(publicIpMock), Mockito.eq(networkMock), Mockito.any(),
                Mockito.anyList(), Mockito.anyInt());
        Mockito.doReturn(new HashMap<>()).when(worker).getVmPortMap();
        Mockito.doNothing().when(worker).provisionSshPortForwardingRules(Mockito.eq(publicIpMock), Mockito.eq(networkMock), Mockito.any(),
                Mockito.anyList(), Mockito.anyMap());
        return worker;
    }

    @Test
    public void setupKubernetesClusterVpcTierRulesTestOpensPublicIpFirewallWhenVpcFirewallIsEnabled() throws Exception {
        List<Long> clusterVmIds = List.of(10L, 11L);
        KubernetesClusterResourceModifierActionWorker worker = mockWorkerForVpcTierRules(true);
        Mockito.doReturn(new HashMap<>()).when(worker).createFirewallRules(publicIpMock, clusterVmIds, true);

        worker.setupKubernetesClusterVpcTierRules(publicIpMock, networkMock, clusterVmIds);

        // Firewall rules on a VPC public IP must follow the LB/PF rules, which associate the IP with the VR
        InOrder inOrder = Mockito.inOrder(worker);
        inOrder.verify(worker).createVpcTierAclRules(networkMock);
        inOrder.verify(worker).provisionLoadBalancerRule(Mockito.eq(publicIpMock), Mockito.eq(networkMock), Mockito.any(),
                Mockito.anyList(), Mockito.anyInt());
        inOrder.verify(worker).provisionSshPortForwardingRules(Mockito.eq(publicIpMock), Mockito.eq(networkMock), Mockito.any(),
                Mockito.anyList(), Mockito.anyMap());
        inOrder.verify(worker).createFirewallRules(publicIpMock, clusterVmIds, true);
    }

    @Test
    public void setupKubernetesClusterVpcTierRulesTestKeepsAclOnlyWhenVpcHasNoFirewall() throws Exception {
        List<Long> clusterVmIds = List.of(10L, 11L);
        KubernetesClusterResourceModifierActionWorker worker = mockWorkerForVpcTierRules(false);

        worker.setupKubernetesClusterVpcTierRules(publicIpMock, networkMock, clusterVmIds);

        Mockito.verify(worker).createVpcTierAclRules(networkMock);
        Mockito.verify(worker, Mockito.never()).createFirewallRules(Mockito.any(), Mockito.anyList(), Mockito.anyBoolean());
    }

    private KubernetesClusterVO createClusterWithNodeOfferings(long clusterOfferingId, Long controlOfferingId, Long workerOfferingId) {
        KubernetesClusterVO cluster = new KubernetesClusterVO();
        cluster.setServiceOfferingId(clusterOfferingId);
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(2);
        cluster.setControlNodeServiceOfferingId(controlOfferingId);
        cluster.setWorkerNodeServiceOfferingId(workerOfferingId);
        return cluster;
    }

    @Test
    public void syncClusterServiceOfferingWithNodeOfferingsSetsCommonOffering() {
        KubernetesClusterVO cluster = createClusterWithNodeOfferings(1L, 2L, 2L);
        kubernetesClusterResourceModifierActionWorker.syncClusterServiceOfferingWithNodeOfferings(cluster);
        Assert.assertEquals(Long.valueOf(2L), cluster.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDaoMock).update(cluster.getId(), cluster);
    }

    @Test
    public void syncClusterServiceOfferingWithNodeOfferingsKeepsOfferingWhenNodeOfferingsDiffer() {
        KubernetesClusterVO cluster = createClusterWithNodeOfferings(1L, 2L, 3L);
        kubernetesClusterResourceModifierActionWorker.syncClusterServiceOfferingWithNodeOfferings(cluster);
        Assert.assertEquals(Long.valueOf(1L), cluster.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDaoMock, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void syncClusterServiceOfferingWithNodeOfferingsKeepsOfferingWhenAlreadyInSync() {
        KubernetesClusterVO cluster = createClusterWithNodeOfferings(2L, null, 2L);
        kubernetesClusterResourceModifierActionWorker.syncClusterServiceOfferingWithNodeOfferings(cluster);
        Assert.assertEquals(Long.valueOf(2L), cluster.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDaoMock, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void updateKubernetesClusterEntrySyncsClusterServiceOfferingAfterNodeOfferingScale() {
        KubernetesClusterVO forUpdate = new KubernetesClusterVO();
        KubernetesClusterVO stored = createClusterWithNodeOfferings(1L, 2L, null);
        Mockito.when(kubernetesClusterDaoMock.createForUpdate(Mockito.anyLong())).thenReturn(forUpdate);
        Mockito.when(kubernetesClusterDaoMock.persist(forUpdate)).thenAnswer(invocation -> {
            stored.setWorkerNodeServiceOfferingId(forUpdate.getWorkerNodeServiceOfferingId());
            return forUpdate;
        });
        Mockito.when(kubernetesClusterDaoMock.findById(Mockito.anyLong())).thenReturn(stored);
        try (MockedStatic<Transaction> transactionMock = Mockito.mockStatic(Transaction.class)) {
            transactionMock.when(() -> Transaction.execute(Mockito.any(TransactionCallback.class))).thenAnswer(invocation ->
                    ((TransactionCallback<?>) invocation.getArgument(0)).doInTransaction(null));
            KubernetesClusterVO result = kubernetesClusterResourceModifierActionWorker.updateKubernetesClusterEntry(null, null, null,
                    2L, false, null, null, WORKER, true, false);
            Assert.assertSame(stored, result);
        }
        Assert.assertEquals(Long.valueOf(2L), forUpdate.getWorkerNodeServiceOfferingId());
        Assert.assertNull(forUpdate.getServiceOfferingId());
        Assert.assertEquals(Long.valueOf(2L), stored.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDaoMock).persist(forUpdate);
        Mockito.verify(kubernetesClusterDaoMock).update(stored.getId(), stored);
    }

    @Test
    public void enterScalingStateTransitionsOnlyOnceForAllStepsOfAnOperation() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(kubernetesClusterMock.getId()).thenReturn(1L);
        Mockito.when(kubernetesClusterMock.getState()).thenReturn(KubernetesCluster.State.Running);
        kubernetesClusterResourceModifierActionWorker = new KubernetesClusterResourceModifierActionWorker(kubernetesClusterMock, kubernetesClusterManagerMock);
        Mockito.when(kubernetesClusterDaoMock.findById(1L)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDaoMock.updateState(KubernetesCluster.State.Running, KubernetesCluster.Event.ScaleUpRequested,
                KubernetesCluster.State.Scaling, cluster, null)).thenReturn(true);

        kubernetesClusterResourceModifierActionWorker.enterScalingState(KubernetesCluster.Event.ScaleUpRequested);
        kubernetesClusterResourceModifierActionWorker.enterScalingState(KubernetesCluster.Event.ScaleDownRequested);

        Mockito.verify(kubernetesClusterDaoMock, Mockito.times(1)).updateState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test(expected = CloudRuntimeException.class)
    public void enterScalingStateFailsWhenAnotherOperationMovedTheClusterFirst() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Upgrading);
        Mockito.when(kubernetesClusterMock.getId()).thenReturn(1L);
        Mockito.when(kubernetesClusterMock.getState()).thenReturn(KubernetesCluster.State.Running);
        kubernetesClusterResourceModifierActionWorker = new KubernetesClusterResourceModifierActionWorker(kubernetesClusterMock, kubernetesClusterManagerMock);
        Mockito.when(kubernetesClusterDaoMock.findById(1L)).thenReturn(cluster);

        kubernetesClusterResourceModifierActionWorker.enterScalingState(KubernetesCluster.Event.ScaleUpRequested);
    }

    private void mockNeverStartedClusterNowIn(KubernetesCluster.State state) {
        Mockito.when(kubernetesClusterMock.getId()).thenReturn(1L);
        Mockito.when(kubernetesClusterMock.getState()).thenReturn(KubernetesCluster.State.Created);
        kubernetesClusterResourceModifierActionWorker = new KubernetesClusterResourceModifierActionWorker(kubernetesClusterMock, kubernetesClusterManagerMock);
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getState()).thenReturn(state);
        Mockito.when(kubernetesClusterDaoMock.findById(1L)).thenReturn(cluster);
    }

    @Test
    public void enterScalingStateLeavesNeverStartedClusterInItsState() {
        mockNeverStartedClusterNowIn(KubernetesCluster.State.Created);

        kubernetesClusterResourceModifierActionWorker.enterScalingState(KubernetesCluster.Event.ScaleUpRequested);

        Mockito.verify(kubernetesClusterDaoMock, Mockito.never()).updateState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test(expected = CloudRuntimeException.class)
    public void enterScalingStateFailsForNeverStartedClusterTakenByAStart() {
        mockNeverStartedClusterNowIn(KubernetesCluster.State.Starting);

        kubernetesClusterResourceModifierActionWorker.enterScalingState(KubernetesCluster.Event.ScaleUpRequested);
    }
}
