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
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.Network;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.vpc.NetworkACL;
import com.cloud.network.vpc.NetworkACLItem;
import com.cloud.network.vpc.NetworkACLItemDao;
import com.cloud.network.vpc.NetworkACLItemVO;
import com.cloud.network.vpc.NetworkACLService;
import com.cloud.user.Account;
import com.cloud.uservm.UserVm;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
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
    private Network network;

    @Mock
    private NetworkACLItemDao networkACLItemDao;

    @Mock
    private NetworkACLService networkACLService;

    private KubernetesClusterResourceModifierActionWorker kubernetesClusterResourceModifierActionWorker;

    @Before
    public void setUp() {
        kubernetesClusterManagerMock.kubernetesClusterDao = kubernetesClusterDaoMock;
        kubernetesClusterManagerMock.kubernetesSupportedVersionDao = kubernetesSupportedVersionDaoMock;
        kubernetesClusterManagerMock.kubernetesClusterDetailsDao = kubernetesClusterDetailsDaoMock;
        kubernetesClusterManagerMock.kubernetesClusterVmMapDao = kubernetesClusterVmMapDaoMock;

        kubernetesClusterResourceModifierActionWorker = new KubernetesClusterResourceModifierActionWorker(kubernetesClusterMock, kubernetesClusterManagerMock);
        kubernetesClusterResourceModifierActionWorker.networkACLItemDao = networkACLItemDao;
        kubernetesClusterResourceModifierActionWorker.networkACLService = networkACLService;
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

    private void prepareTierWithoutAcl(MockedStatic<ComponentContext> components) {
        Mockito.when(network.getNetworkACLId()).thenReturn(null);
        Mockito.when(network.getId()).thenReturn(42L);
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
            Assert.assertEquals(Long.valueOf(42L), command.getNetworkId());
            Assert.assertNull(command.getACLId());
            Assert.assertEquals("TCP", command.getProtocol());
            Assert.assertEquals(NetworkACLItem.TrafficType.Ingress, command.getTrafficType());
            Assert.assertEquals(NetworkACLItem.Action.Allow.toString(), command.getAction());
            Assert.assertEquals(command.getPublicStartPort(), command.getPublicEndPort());
        }
        Assert.assertEquals(expectedPorts, commands.getAllValues().stream().map(CreateNetworkACLCmd::getPublicStartPort).collect(Collectors.toSet()));
        Mockito.verify(networkACLService, Mockito.times(expectedPorts.size())).applyNetworkACL(7L);
    }

    @Test
    public void createVpcTierAclRulesWithoutAclProvisionsRules() throws Exception {
        try (MockedStatic<CallContext> ignored = Mockito.mockStatic(CallContext.class);
                MockedStatic<ComponentContext> components = Mockito.mockStatic(ComponentContext.class)) {
            prepareTierWithoutAcl(components);
            kubernetesClusterResourceModifierActionWorker.createVpcTierAclRules(network);
        }
        verifyTierAclRules(Set.of(6443, 22));
    }

    @Test
    public void createVpcTierAclRulesWithDefaultAllowDoesNotProvisionRules() throws Exception {
        Mockito.when(network.getNetworkACLId()).thenReturn(NetworkACL.DEFAULT_ALLOW);

        kubernetesClusterResourceModifierActionWorker.createVpcTierAclRules(network);

        Mockito.verifyNoInteractions(networkACLItemDao, networkACLService);
    }

    @Test
    public void removeVpcTierAclRulesWithoutAclDoesNotRemoveRules() throws Exception {
        Mockito.when(network.getNetworkACLId()).thenReturn(null);

        kubernetesClusterResourceModifierActionWorker.removeVpcTierAclRules(network);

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
        Mockito.when(network.getNetworkACLId()).thenReturn(3L);
        Mockito.when(networkACLItemDao.listByACL(3L)).thenReturn(List.of(
                allowRule(11L, 6443), allowRule(12L, 22), allowRule(13L, 443)));

        kubernetesClusterResourceModifierActionWorker.removeVpcTierAclRules(network);

        Mockito.verify(networkACLService).revokeNetworkACLItem(11L);
        Mockito.verify(networkACLService).revokeNetworkACLItem(12L);
        Mockito.verifyNoMoreInteractions(networkACLService);
    }

    @Test
    public void setupKubernetesEtcdNetworkRulesWithoutAclProvisionsAclRule() throws Exception {
        Mockito.when(network.getVpcId()).thenReturn(1L);
        UserVm etcdVm = Mockito.mock(UserVm.class);
        Mockito.when(etcdVm.getId()).thenReturn(9L);
        IPAddressVO publicIp = Mockito.mock(IPAddressVO.class);
        KubernetesClusterStartWorker worker = Mockito.spy(new KubernetesClusterStartWorker(kubernetesClusterMock, kubernetesClusterManagerMock));
        worker.networkACLItemDao = networkACLItemDao;
        worker.networkACLService = networkACLService;
        worker.ipAddressDao = Mockito.mock(IPAddressDao.class);
        worker.owner = Mockito.mock(Account.class);
        worker.publicIpAddress = "192.0.2.1";
        Mockito.when(worker.ipAddressDao.findByIpAndDcId(kubernetesClusterMock.getZoneId(), worker.publicIpAddress)).thenReturn(publicIp);
        int sourcePort = KubernetesClusterService.KubernetesEtcdNodeStartPort.value();
        Mockito.doNothing().when(worker).provisionPublicIpPortForwardingRule(publicIp, network, worker.owner, 9L, sourcePort, 22);

        try (MockedStatic<ComponentContext> components = Mockito.mockStatic(ComponentContext.class)) {
            prepareTierWithoutAcl(components);
            worker.setupKubernetesEtcdNetworkRules(List.of(etcdVm), network);
        }
        verifyTierAclRules(Set.of(2379));
        Mockito.verify(worker).provisionPublicIpPortForwardingRule(publicIp, network, worker.owner, 9L, sourcePort, 22);
    }
}
