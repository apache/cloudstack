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
package com.cloud.kubernetes.cluster;

import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.apache.cloudstack.api.command.user.kubernetes.cluster.UpgradeKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.ScaleKubernetesClusterCmd;
import org.apache.cloudstack.config.ApiServiceConfiguration;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.StopKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.CreateKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.DeleteKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.ScaleKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.UpdateKubernetesClusterNodeCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.UpdateKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.response.KubernetesClusterNodeGroupResponse;
import org.apache.cloudstack.api.response.KubernetesClusterNodeResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterScaleWorker;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.DataCenterVO;
import com.cloud.api.query.vo.TemplateJoinVO;
import com.cloud.api.query.dao.TemplateJoinDao;
import com.cloud.api.ApiDBUtils;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterNodeGroupWorker;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterNodeGroupDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.LaunchPermissionVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.LaunchPermissionDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.dao.VMInstanceDao;

/**
 * Tests the life cycle of the operations on the node groups, with a cluster having a default node group of 2 nodes
 * and a node group of 1 node
 */
@RunWith(MockitoJUnitRunner.Silent.class)
public class KubernetesClusterNodeGroupOperationsTest {

    private static final long CLUSTER_ID = 1L;
    private static final long OTHER_CLUSTER_ID = 2L;
    private static final long ACCOUNT_ID = 7L;
    private static final long DEFAULT_GROUP_ID = 10L;
    private static final long GROUP_ID = 11L;
    private static final long SMALL_OFFERING_ID = 20L;
    private static final long LARGE_OFFERING_ID = 21L;
    private static final long TEMPLATE_ID = 30L;

    @Mock
    KubernetesClusterDao kubernetesClusterDao;
    @Mock
    KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    @Mock
    KubernetesClusterNodeGroupDao kubernetesClusterNodeGroupDao;
    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    KubernetesSupportedVersionDao kubernetesSupportedVersionDao;
    @Mock
    ServiceOfferingDao serviceOfferingDao;
    @Mock
    VMInstanceDao vmInstanceDao;
    @Mock
    VMTemplateDao templateDao;
    @Mock
    TemplateJoinDao templateJoinDao;
    @Mock
    DataCenterDao dataCenterDao;
    @Mock
    LaunchPermissionDao launchPermissionDao;
    @Mock
    AccountManager accountManager;
    @Mock
    KubernetesClusterNodeGroupWorker worker;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl manager;

    private KubernetesClusterVO cluster;
    private KubernetesClusterNodeGroupVO defaultGroup;
    private KubernetesClusterNodeGroupVO group;
    private final List<KubernetesClusterNodeGroupVO> groups = new ArrayList<>();
    private final List<KubernetesClusterVmMapVO> nodes = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        setDefault(KubernetesClusterService.KubernetesServiceEnabled, "true");
        setDefault(ApiServiceConfiguration.ApiServletPath, "http://10.0.0.1:8080/client/api");
        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "");

        mockOffering(SMALL_OFFERING_ID, 2, 2048);
        mockOffering(LARGE_OFFERING_ID, 4, 8192);
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(template.getId()).thenReturn(TEMPLATE_ID);

        KubernetesSupportedVersionVO version = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(version.getSemanticVersion()).thenReturn("1.33.1");
        Mockito.when(kubernetesSupportedVersionDao.findById(Mockito.anyLong())).thenReturn(version);

        cluster = Mockito.spy(new KubernetesClusterVO());
        Mockito.doReturn(CLUSTER_ID).when(cluster).getId();
        Mockito.doReturn(ACCOUNT_ID).when(cluster).getAccountId();
        cluster.setName("cluster");
        cluster.setState(KubernetesCluster.State.Running);
        cluster.setClusterType(KubernetesCluster.ClusterType.CloudManaged);
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(2);
        cluster.setNodeGroupNodeCount(1);
        cluster.setKubernetesVersionId(5L);
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDao.findByIdIncludingRemoved(CLUSTER_ID)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDao.lockRow(CLUSTER_ID, true)).thenReturn(cluster);

        defaultGroup = mockGroup(DEFAULT_GROUP_ID, "default", 2);
        defaultGroup.setDefault(true);
        group = mockGroup(GROUP_ID, "db", 1);
        Mockito.when(kubernetesClusterNodeGroupDao.listByClusterId(CLUSTER_ID)).thenReturn(groups);
        Mockito.when(kubernetesClusterNodeGroupDao.findDefaultByClusterId(CLUSTER_ID)).thenReturn(defaultGroup);
        Mockito.when(kubernetesClusterNodeGroupDao.listByStates(KubernetesClusterNodeGroup.State.Scaling))
                .thenAnswer(invocation -> groups.stream().filter(g -> g.getState() == KubernetesClusterNodeGroup.State.Scaling).collect(Collectors.toList()));
        Mockito.when(kubernetesClusterNodeGroupDao.listByStates(KubernetesClusterNodeGroup.State.Scaling,
                        KubernetesClusterNodeGroup.State.Updating, KubernetesClusterNodeGroup.State.Deleting))
                .thenAnswer(invocation -> groups.stream().filter(g -> g.getState().isBusy()).collect(Collectors.toList()));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(CLUSTER_ID)).thenReturn(nodes);
        addNode(100L, null, SMALL_OFFERING_ID).setControlNode(true);
        addNode(101L, DEFAULT_GROUP_ID, SMALL_OFFERING_ID);
        addNode(102L, DEFAULT_GROUP_ID, SMALL_OFFERING_ID);
        addNode(103L, GROUP_ID, SMALL_OFFERING_ID);

        Mockito.doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(manager).executeWithLock(Mockito.anyString(), Mockito.any());
        Mockito.doAnswer(invocation -> {
            KubernetesCluster.Event event = invocation.getArgument(1);
            cluster.setState(event == KubernetesCluster.Event.ScaleUpRequested ? KubernetesCluster.State.Scaling : KubernetesCluster.State.Running);
            return true;
        }).when(manager).stateTransitTo(Mockito.eq(CLUSTER_ID), Mockito.any());
        Mockito.doReturn(cluster).when(manager).validateClusterForNodeGroupOperation(Mockito.any(), Mockito.any());
        Mockito.doReturn(template).when(manager).validateNodeGroupTemplate(Mockito.any(), Mockito.any());
        Mockito.doAnswer(invocation -> serviceOfferingDao.findById((Long) invocation.getArgument(0)))
                .when(manager).validateNodeGroupServiceOffering(Mockito.any(), Mockito.any());
        Mockito.doNothing().when(manager).ensureResourceLimitsForNodeGroup(Mockito.any(), Mockito.anyLong(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(worker).when(manager).createNodeGroupWorker(Mockito.any(), Mockito.any());
        Mockito.doReturn(worker).when(manager).createNodeGroupAutoscalerWorker(Mockito.any(), Mockito.any());
    }

    @After
    public void tearDown() throws Exception {
        setDefault(ApiServiceConfiguration.ApiServletPath, "http://localhost:8080/client/api");
        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "");
        CallContext.unregister();
    }

    private static void setDefault(ConfigKey<?> key, String value) throws Exception {
        Field field = ConfigKey.class.getDeclaredField("_defaultValue");
        field.setAccessible(true);
        field.set(key, value);
        Field cached = ConfigKey.class.getDeclaredField("_value");
        cached.setAccessible(true);
        cached.set(key, null);
    }

    private void mockOffering(long id, int cpu, int memory) {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(offering.getId()).thenReturn(id);
        Mockito.when(offering.getCpu()).thenReturn(cpu);
        Mockito.when(offering.getSpeed()).thenReturn(1000);
        Mockito.when(offering.getRamSize()).thenReturn(memory);
        Mockito.when(serviceOfferingDao.findById(id)).thenReturn(offering);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(id)).thenReturn(offering);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.eq(id))).thenReturn(offering);
    }

    private KubernetesClusterNodeGroupVO mockGroup(long id, String name, long nodeCount) {
        KubernetesClusterNodeGroupVO vo = Mockito.spy(new KubernetesClusterNodeGroupVO(CLUSTER_ID, name, SMALL_OFFERING_ID, TEMPLATE_ID, null, null));
        Mockito.doReturn(id).when(vo).getId();
        vo.setState(KubernetesClusterNodeGroup.State.Ready);
        vo.setNodeCount(nodeCount);
        groups.add(vo);
        Mockito.when(kubernetesClusterNodeGroupDao.findById(id)).thenReturn(vo);
        Mockito.when(kubernetesClusterNodeGroupDao.findByIdIncludingRemoved(id)).thenReturn(vo);
        Mockito.when(kubernetesClusterVmMapDao.listByNodeGroupId(id)).thenAnswer(invocation -> {
            List<KubernetesClusterVmMapVO> result = new ArrayList<>(nodes);
            result.removeIf(node -> !Long.valueOf(id).equals(node.getNodeGroupId()));
            return result;
        });
        return vo;
    }

    private KubernetesClusterVmMapVO addNode(long vmId, Long nodeGroupId, long offeringId) {
        KubernetesClusterVmMapVO node = Mockito.spy(new KubernetesClusterVmMapVO(CLUSTER_ID, vmId, false));
        Mockito.doReturn(vmId).when(node).getId();
        node.setNodeGroupId(nodeGroupId);
        nodes.add(node);
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getServiceOfferingId()).thenReturn(offeringId);
        Mockito.when(vmInstanceDao.findById(vmId)).thenReturn(vm);
        Mockito.when(kubernetesClusterVmMapDao.findById(vmId)).thenReturn(node);
        Mockito.when(kubernetesClusterVmMapDao.findByVmId(vmId)).thenReturn(node);
        return node;
    }

    private void assertOperationFinished(KubernetesClusterNodeGroupVO nodeGroup, KubernetesClusterNodeGroup.State state) {
        Assert.assertEquals(state, nodeGroup.getState());
        Assert.assertNull(nodeGroup.getTargetNodeCount());
        Assert.assertNull(nodeGroup.getManagementServerId());
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    private void setBusy(KubernetesClusterNodeGroupVO nodeGroup, Long managementServerId, Date updated) {
        nodeGroup.setState(KubernetesClusterNodeGroup.State.Scaling);
        nodeGroup.setManagementServerId(managementServerId);
        nodeGroup.setUpdated(updated);
        cluster.setState(KubernetesCluster.State.Scaling);
    }

    // Counters

    @Test
    public void testSyncNodeGroupEntriesAfterScaleUp() {
        addNode(104L, GROUP_ID, SMALL_OFFERING_ID);

        manager.syncNodeGroupEntries(CLUSTER_ID, GROUP_ID, null);

        Assert.assertEquals(2, group.getNodeCount());
        Assert.assertEquals(2, cluster.getNodeGroupNodeCount());
        Assert.assertEquals(2, cluster.getNodeCount());
        Assert.assertEquals(5 * 2, cluster.getCores());
        Assert.assertEquals(5 * 2048, cluster.getMemory());
        Assert.assertEquals(SMALL_OFFERING_ID, group.getServiceOfferingId());
    }

    @Test
    public void testSyncNodeGroupEntriesDefaultNodeGroup() {
        nodes.removeIf(node -> node.getVmId() == 102L);

        manager.syncNodeGroupEntries(CLUSTER_ID, DEFAULT_GROUP_ID, LARGE_OFFERING_ID);

        Assert.assertEquals(1, defaultGroup.getNodeCount());
        Assert.assertEquals(1, cluster.getNodeCount());
        Assert.assertEquals(1, cluster.getNodeGroupNodeCount());
        Assert.assertEquals(LARGE_OFFERING_ID, defaultGroup.getServiceOfferingId());
        Assert.assertEquals(Long.valueOf(LARGE_OFFERING_ID), cluster.getWorkerNodeServiceOfferingId());
    }

    @Test
    public void testSyncNodeGroupEntriesPartialOfferingChange() {
        // Only one of the nodes got the new service offering
        addNode(104L, GROUP_ID, LARGE_OFFERING_ID);

        manager.syncNodeGroupEntries(CLUSTER_ID, GROUP_ID, null);

        Assert.assertEquals(4 * 2 + 4, cluster.getCores());
        Assert.assertEquals(4 * 2048 + 8192, cluster.getMemory());
        Assert.assertEquals(SMALL_OFFERING_ID, group.getServiceOfferingId());
    }

    // Create

    private CreateKubernetesClusterNodeGroupCmd mockCreateCmd(String name, Long size) {
        CreateKubernetesClusterNodeGroupCmd cmd = Mockito.mock(CreateKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getClusterId()).thenReturn(CLUSTER_ID);
        Mockito.when(cmd.getName()).thenReturn(name);
        Mockito.when(cmd.getSize()).thenReturn(size);
        Mockito.when(cmd.getServiceOfferingId()).thenReturn(SMALL_OFFERING_ID);
        Mockito.when(cmd.getMinSize()).thenReturn(null);
        Mockito.when(cmd.getMaxSize()).thenReturn(null);
        Mockito.when(kubernetesClusterNodeGroupDao.persist(Mockito.any())).thenAnswer(invocation -> {
            KubernetesClusterNodeGroupVO created = Mockito.spy((KubernetesClusterNodeGroupVO) invocation.getArgument(0));
            Mockito.doReturn(12L).when(created).getId();
            groups.add(created);
            Mockito.when(kubernetesClusterNodeGroupDao.findById(12L)).thenReturn(created);
            return created;
        });
        return cmd;
    }

    @Test
    public void testCreateNodeGroup() {
        KubernetesClusterNodeGroup created = manager.createKubernetesClusterNodeGroup(mockCreateCmd("gpu", 2L));

        Assert.assertEquals("gpu", created.getName());
        Mockito.verify(worker).scaleNodeGroup(2L, null, null);
        assertOperationFinished((KubernetesClusterNodeGroupVO) created, KubernetesClusterNodeGroup.State.Ready);
    }

    @Test
    public void testCreateNodeGroupRemovedWhenNoNodeProvisioned() {
        CreateKubernetesClusterNodeGroupCmd cmd = mockCreateCmd("gpu", 2L);
        Mockito.when(worker.scaleNodeGroup(2L, null, null)).thenThrow(new CloudRuntimeException("no capacity"));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.createKubernetesClusterNodeGroup(cmd));

        Mockito.verify(kubernetesClusterNodeGroupDao).remove(12L);
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    @Test
    public void testCreateNodeGroupKeptWhenSomeNodesProvisioned() {
        CreateKubernetesClusterNodeGroupCmd cmd = mockCreateCmd("gpu", 2L);
        Mockito.when(worker.scaleNodeGroup(2L, null, null)).thenThrow(new CloudRuntimeException("no capacity"));
        Mockito.when(kubernetesClusterVmMapDao.listByNodeGroupId(12L)).thenReturn(List.of(nodes.get(0)));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.createKubernetesClusterNodeGroup(cmd));

        Mockito.verify(kubernetesClusterNodeGroupDao, Mockito.never()).remove(Mockito.anyLong());
        assertOperationFinished(kubernetesClusterNodeGroupDao.findById(12L), KubernetesClusterNodeGroup.State.Error);
    }

    @Test
    public void testCreateNodeGroupWithExistingName() {
        CreateKubernetesClusterNodeGroupCmd cmd = mockCreateCmd("db", 1L);
        Mockito.when(kubernetesClusterNodeGroupDao.findByClusterIdAndName(CLUSTER_ID, "db")).thenReturn(group);

        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.createKubernetesClusterNodeGroup(cmd));

        Mockito.verify(kubernetesClusterNodeGroupDao, Mockito.never()).persist(Mockito.any());
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    // Autoscaling with the cluster autoscaler image

    @Test
    public void testCreateNodeGroupInAutoscaledClusterRequiresImage() throws Exception {
        cluster.setAutoscalingEnabled(true);
        CreateKubernetesClusterNodeGroupCmd cmd = mockCreateCmd("gpu", 1L);

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class, () -> manager.createKubernetesClusterNodeGroup(cmd));
        Assert.assertTrue(e.getMessage().contains(KubernetesClusterService.KubernetesClusterAutoscalerImage.key()));

        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "registry.example.com/cluster-autoscaler:v1");
        manager.createKubernetesClusterNodeGroup(cmd);
        Mockito.verify(worker).scaleNodeGroup(1L, null, null);
    }

    @Test
    public void testDefaultNodeGroupAutoscalingWithOtherNodeGroupsRequiresImage() throws Exception {
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateNodeGroupAutoscaling(cluster, defaultGroup, true, 1L, 3L));

        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "registry.example.com/cluster-autoscaler:v1");
        manager.validateNodeGroupAutoscaling(cluster, defaultGroup, true, 1L, 3L);
    }

    @Test
    public void testDefaultNodeGroupAutoscalingWithoutOtherNodeGroups() {
        groups.remove(group);
        manager.validateNodeGroupAutoscaling(cluster, defaultGroup, true, 1L, 3L);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testNodeGroupAutoscalingInvalidImage() throws Exception {
        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "autoscaler:v1' && reboot #");
        manager.validateNodeGroupAutoscaling(cluster, group, false, 1L, 3L);
    }

    // Size reservation

    @Test
    public void testScaleTakesNodesOfOtherOperationsIntoAccount() throws Exception {
        setDefault(KubernetesClusterService.KubernetesMaxClusterSize, "6");
        try {
            ScaleKubernetesClusterNodeGroupCmd cmd = Mockito.mock(ScaleKubernetesClusterNodeGroupCmd.class);
            Mockito.when(cmd.getId()).thenReturn(GROUP_ID);
            Mockito.when(cmd.getSize()).thenReturn(3L);
            Mockito.when(cmd.getServiceOfferingId()).thenReturn(null);
            // 4 nodes in the cluster and 2 being added to the default node group
            setBusy(defaultGroup, 1L, new Date());
            defaultGroup.setTargetNodeCount(4L);
            Assert.assertThrows(InvalidParameterValueException.class, () -> manager.scaleKubernetesClusterNodeGroup(cmd));
            Assert.assertEquals(KubernetesClusterNodeGroup.State.Ready, group.getState());

            defaultGroup.setTargetNodeCount(2L);
            manager.scaleKubernetesClusterNodeGroup(cmd);
            Mockito.verify(worker).scaleNodeGroup(3L, Collections.emptyList(), null);
        } finally {
            setDefault(KubernetesClusterService.KubernetesMaxClusterSize, "10");
        }
    }

    @Test
    public void testStartOperationRecordsTargetAndOwner() {
        manager.startNodeGroupOperation(CLUSTER_ID, group, KubernetesClusterNodeGroup.State.Scaling, false, (c, g) -> 5L);

        Assert.assertEquals(Long.valueOf(5), group.getTargetNodeCount());
        Assert.assertEquals(5, group.getReservedNodeCount());
        Assert.assertEquals(Long.valueOf(ManagementServerNode.getManagementServerId()), group.getManagementServerId());
        Assert.assertEquals(KubernetesCluster.State.Scaling, cluster.getState());
    }

    @Test
    public void testScaleForeignNodeIds() {
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateNodeGroupScale(cluster, group, null, List.of(101L), null));
    }

    @Test
    public void testScaleToSmallerOffering() {
        group.setServiceOfferingId(LARGE_OFFERING_ID);
        ServiceOfferingVO small = serviceOfferingDao.findById(SMALL_OFFERING_ID);
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateNodeGroupScale(cluster, group, null, null, small));
    }

    @Test
    public void testDeleteNodeGroup() {
        DeleteKubernetesClusterNodeGroupCmd cmd = Mockito.mock(DeleteKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getId()).thenReturn(GROUP_ID);
        manager.deleteKubernetesClusterNodeGroup(cmd);
        Mockito.verify(worker).deleteNodeGroup();
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    // Labels and taints

    @Test
    public void testUpdateLabelsRestoredOnFailure() {
        group.setLabels("a=1");
        group.setTaints("gpu=true:NoSchedule");
        UpdateKubernetesClusterNodeGroupCmd cmd = Mockito.mock(UpdateKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getId()).thenReturn(GROUP_ID);
        Mockito.when(cmd.isAutoscalingEnabled()).thenReturn(null);
        Mockito.when(cmd.getMinSize()).thenReturn(null);
        Mockito.when(cmd.getMaxSize()).thenReturn(null);
        Mockito.when(cmd.isCleanupLabels()).thenReturn(true);
        Mockito.when(worker.updateNodeGroupLabelsAndTaints("a=1", "gpu=true:NoSchedule")).thenAnswer(invocation -> {
            Assert.assertNull(group.getLabels());
            throw new CloudRuntimeException("kubectl failed");
        });

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesClusterNodeGroup(cmd));

        Assert.assertEquals("a=1", group.getLabels());
        Assert.assertEquals("gpu=true:NoSchedule", group.getTaints());
        assertOperationFinished(group, KubernetesClusterNodeGroup.State.Error);
    }

    @Test
    public void testUpdateAutoscalingRestoredOnFailure() {
        groups.remove(group);
        UpdateKubernetesClusterNodeGroupCmd cmd = Mockito.mock(UpdateKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getId()).thenReturn(DEFAULT_GROUP_ID);
        Mockito.when(cmd.isAutoscalingEnabled()).thenReturn(true);
        Mockito.when(cmd.getMinSize()).thenReturn(1L);
        Mockito.when(cmd.getMaxSize()).thenReturn(3L);
        Mockito.when(worker.updateClusterAutoscaler()).thenThrow(new CloudRuntimeException("failed"));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesClusterNodeGroup(cmd));

        Assert.assertFalse(defaultGroup.isAutoscalingEnabled());
        assertOperationFinished(defaultGroup, KubernetesClusterNodeGroup.State.Error);
    }

    private UpdateKubernetesClusterNodeGroupCmd mockAutoscalingCmd(long nodeGroupId, Boolean enabled, Long minSize, Long maxSize) {
        UpdateKubernetesClusterNodeGroupCmd cmd = Mockito.mock(UpdateKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getId()).thenReturn(nodeGroupId);
        Mockito.when(cmd.isAutoscalingEnabled()).thenReturn(enabled);
        Mockito.when(cmd.getMinSize()).thenReturn(minSize);
        Mockito.when(cmd.getMaxSize()).thenReturn(maxSize);
        return cmd;
    }

    @Test
    public void testAutoscalingSavedBeforeOtherOperationsStart() {
        groups.remove(group);
        CreateKubernetesClusterNodeGroupCmd createCmd = mockCreateCmd("web", 1L);
        Mockito.when(worker.updateClusterAutoscaler()).thenAnswer(invocation -> {
            Assert.assertTrue(cluster.getAutoscalingEnabled());
            Assert.assertThrows(InvalidParameterValueException.class, () -> manager.createKubernetesClusterNodeGroup(createCmd));
            return true;
        });

        manager.updateKubernetesClusterNodeGroup(mockAutoscalingCmd(DEFAULT_GROUP_ID, true, 1L, 3L));

        Assert.assertTrue(defaultGroup.isAutoscalingEnabled());
        assertOperationFinished(defaultGroup, KubernetesClusterNodeGroup.State.Ready);
    }

    @Test
    public void testNodeGroupNotCreatedWhileDisablingAutoscaling() {
        groups.remove(group);
        manager.setNodeGroupAutoscaling(defaultGroup, true, 1L, 3L);
        CreateKubernetesClusterNodeGroupCmd createCmd = mockCreateCmd("web", 1L);
        Mockito.when(worker.updateClusterAutoscaler()).thenAnswer(invocation -> {
            // The autoscaling is enabled again when the update fails
            Assert.assertThrows(PermissionDeniedException.class, () -> manager.createKubernetesClusterNodeGroup(createCmd));
            throw new CloudRuntimeException("failed");
        }).thenReturn(true);

        Assert.assertThrows(CloudRuntimeException.class,
                () -> manager.updateKubernetesClusterNodeGroup(mockAutoscalingCmd(DEFAULT_GROUP_ID, false, null, null)));

        Assert.assertTrue(cluster.getAutoscalingEnabled());
        Assert.assertEquals(Long.valueOf(3), defaultGroup.getMaxSize());
        assertOperationFinished(defaultGroup, KubernetesClusterNodeGroup.State.Error);
    }

    @Test
    public void testConcurrentAutoscalingUpdatesRespectMaxClusterSize() throws Exception {
        setDefault(KubernetesClusterService.KubernetesClusterAutoscalerImage, "registry.example.com/cluster-autoscaler:v1");
        // 1 control node, up to 5 nodes in the default node group, so at most 4 nodes in the other one
        UpdateKubernetesClusterNodeGroupCmd other = mockAutoscalingCmd(GROUP_ID, true, 1L, 5L);
        Mockito.when(worker.updateClusterAutoscaler()).thenAnswer(invocation -> {
            Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesClusterNodeGroup(other));
            return true;
        }).thenReturn(true);

        manager.updateKubernetesClusterNodeGroup(mockAutoscalingCmd(DEFAULT_GROUP_ID, true, 1L, 5L));
        Assert.assertFalse(group.isAutoscalingEnabled());

        manager.updateKubernetesClusterNodeGroup(mockAutoscalingCmd(GROUP_ID, true, 1L, 4L));
        Assert.assertTrue(group.isAutoscalingEnabled());

        // The previous maximum size is still reserved while it is being lowered
        Mockito.when(worker.updateClusterAutoscaler()).thenAnswer(invocation -> {
            Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesClusterNodeGroup(other));
            return true;
        });
        manager.updateKubernetesClusterNodeGroup(mockAutoscalingCmd(DEFAULT_GROUP_ID, null, null, 2L));
        Assert.assertEquals(Long.valueOf(2), defaultGroup.getMaxSize());
    }

    @Test
    public void testDeleteNodeGroupKeepsAutoscalingWhenAutoscalerFails() {
        manager.setNodeGroupAutoscaling(group, true, 1L, 3L);
        DeleteKubernetesClusterNodeGroupCmd cmd = Mockito.mock(DeleteKubernetesClusterNodeGroupCmd.class);
        Mockito.when(cmd.getId()).thenReturn(GROUP_ID);
        Mockito.when(worker.updateClusterAutoscaler()).thenThrow(new CloudRuntimeException("failed"));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.deleteKubernetesClusterNodeGroup(cmd));

        Mockito.verify(worker, Mockito.never()).deleteNodeGroup();
        Assert.assertTrue(group.isAutoscalingEnabled());
        Assert.assertEquals(Long.valueOf(3), group.getMaxSize());
        assertOperationFinished(group, KubernetesClusterNodeGroup.State.Error);
    }

    @Test
    public void testUpdateNodeLabelsRestoredOnFailure() {
        KubernetesClusterVmMapVO node = kubernetesClusterVmMapDao.findByVmId(103L);
        node.setLabels("disk=ssd");
        UpdateKubernetesClusterNodeCmd cmd = Mockito.mock(UpdateKubernetesClusterNodeCmd.class);
        Mockito.when(cmd.getId()).thenReturn(103L);
        Mockito.when(cmd.isCleanupLabels()).thenReturn(true);
        Mockito.when(worker.updateNodeLabelsAndTaints(node, "disk=ssd", null)).thenThrow(new CloudRuntimeException("kubectl failed"));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesClusterNode(cmd));

        Assert.assertEquals("disk=ssd", node.getLabels());
        assertOperationFinished(group, KubernetesClusterNodeGroup.State.Error);
    }

    // Interrupted operations

    @Test
    public void testFailStaleNodeGroupOperations() {
        setBusy(group, 1L, new Date(0));
        manager.failStaleNodeGroupOperations();
        assertOperationFinished(group, KubernetesClusterNodeGroup.State.Error);
    }

    @Test
    public void testFailStaleNodeGroupOperationsKeepsRunningOnes() {
        setBusy(group, 1L, new Date());
        manager.failStaleNodeGroupOperations();
        Assert.assertEquals(KubernetesClusterNodeGroup.State.Scaling, group.getState());
        Assert.assertEquals(KubernetesCluster.State.Scaling, cluster.getState());
    }

    @Test
    public void testRunningOperationIsNotStale() {
        manager.startNodeGroupOperation(CLUSTER_ID, group, KubernetesClusterNodeGroup.State.Scaling, false, (c, g) -> 5L);
        group.setUpdated(new Date(0));
        manager.refreshRunningNodeGroupOperations();
        manager.failStaleNodeGroupOperations();
        Assert.assertEquals(KubernetesClusterNodeGroup.State.Scaling, group.getState());

        manager.finishNodeGroupOperation(CLUSTER_ID, GROUP_ID, true);
        group.setUpdated(new Date(0));
        manager.refreshRunningNodeGroupOperations();
        Assert.assertEquals(new Date(0), group.getUpdated());
    }

    @Test
    public void testFailInterruptedNodeGroupOperations() {
        long self = ManagementServerNode.getManagementServerId();
        setBusy(group, self, new Date());
        setBusy(defaultGroup, self + 1, new Date());

        manager.failInterruptedNodeGroupOperations();

        Assert.assertEquals(KubernetesClusterNodeGroup.State.Error, group.getState());
        // Run by another management server
        Assert.assertEquals(KubernetesClusterNodeGroup.State.Scaling, defaultGroup.getState());
        Assert.assertEquals(KubernetesCluster.State.Scaling, cluster.getState());
    }

    @Test
    public void testStopClusterWithNodeGroupOperationInProgress() {
        setBusy(group, 1L, new Date());
        StopKubernetesClusterCmd cmd = Mockito.mock(StopKubernetesClusterCmd.class);
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.doReturn(true).when(manager).isCommandSupported(Mockito.any(), Mockito.any());
        Assert.assertThrows(PermissionDeniedException.class, () -> manager.stopKubernetesCluster(cmd));
    }

    // Default node group label of the clusters created before node groups existed

    @Test
    public void testLabelPendingDefaultNodeGroups() {
        manager.labelPendingDefaultNodeGroups();
        Mockito.verifyNoInteractions(worker);

        Mockito.when(kubernetesClusterDetailsDao.findDetails(KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL))
                .thenReturn(List.of(new KubernetesClusterDetailsVO(CLUSTER_ID, KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL, "true", false)));
        // The labels can not be updated while the nodes are being labelled
        Mockito.when(worker.updateNodeGroupLabelsAndTaints(null, null)).thenAnswer(invocation -> {
            Assert.assertEquals(KubernetesClusterNodeGroup.State.Updating, defaultGroup.getState());
            throw new CloudRuntimeException("unreachable");
        }).thenReturn(true);
        long before = System.currentTimeMillis();
        manager.labelPendingDefaultNodeGroups();
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).removeDetail(Mockito.anyLong(), Mockito.anyString());
        assertOperationFinished(defaultGroup, KubernetesClusterNodeGroup.State.Ready);
        ArgumentCaptor<String> pending = ArgumentCaptor.forClass(String.class);
        Mockito.verify(kubernetesClusterDetailsDao).addDetail(Mockito.eq(CLUSTER_ID),
                Mockito.eq(KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL), pending.capture(), Mockito.eq(false));
        Assert.assertTrue(pending.getValue(), pending.getValue().startsWith("1:"));
        Assert.assertTrue(Long.parseLong(pending.getValue().substring(2)) >= before + 600 * 1000L);

        // Not retried before the time of the next attempt
        mockLabelPending(pending.getValue());
        manager.labelPendingDefaultNodeGroups();
        Mockito.verify(worker, Mockito.times(1)).updateNodeGroupLabelsAndTaints(null, null);

        // An operation in progress is not a failed attempt
        mockLabelPending("1:" + (before - 1));
        setBusy(defaultGroup, 1L, new Date());
        manager.labelPendingDefaultNodeGroups();
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.times(1)).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
        manager.finishNodeGroupOperation(CLUSTER_ID, DEFAULT_GROUP_ID, true);

        manager.labelPendingDefaultNodeGroups();
        Mockito.verify(kubernetesClusterDetailsDao).removeDetail(CLUSTER_ID, KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL);
    }

    private void mockLabelPending(String value) {
        Mockito.when(kubernetesClusterDetailsDao.findDetails(KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL))
                .thenReturn(List.of(new KubernetesClusterDetailsVO(CLUSTER_ID, KubernetesClusterManagerImpl.DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL, value, false)));
    }

    @Test
    public void testLabelRetryDelay() {
        Assert.assertEquals(600, KubernetesClusterManagerImpl.getLabelRetryDelay(1));
        Assert.assertEquals(1200, KubernetesClusterManagerImpl.getLabelRetryDelay(2));
        Assert.assertEquals(24 * 3600, KubernetesClusterManagerImpl.getLabelRetryDelay(9));
        Assert.assertEquals(24 * 3600, KubernetesClusterManagerImpl.getLabelRetryDelay(1000));
    }

    // Launch permission of the template

    @Test
    public void testTemplateLaunchPermissionRevokedByLastOperation() {
        group.setState(KubernetesClusterNodeGroup.State.Scaling);
        defaultGroup.setState(KubernetesClusterNodeGroup.State.Scaling);
        Mockito.when(launchPermissionDao.findByTemplateAndAccount(TEMPLATE_ID, ACCOUNT_ID)).thenReturn(null)
                .thenReturn(Mockito.mock(LaunchPermissionVO.class));

        manager.grantNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.grantNodeGroupTemplateLaunchPermission(DEFAULT_GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Mockito.verify(launchPermissionDao, Mockito.times(1)).persist(Mockito.any());

        manager.revokeNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Mockito.verify(launchPermissionDao, Mockito.never()).removePermissions(Mockito.anyLong(), Mockito.any());

        manager.revokeNodeGroupTemplateLaunchPermission(DEFAULT_GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Mockito.verify(launchPermissionDao).removePermissions(TEMPLATE_ID, List.of(ACCOUNT_ID));
    }

    @Test
    public void testExistingTemplateLaunchPermissionNotRevoked() {
        group.setState(KubernetesClusterNodeGroup.State.Scaling);
        Mockito.when(launchPermissionDao.findByTemplateAndAccount(TEMPLATE_ID, ACCOUNT_ID)).thenReturn(Mockito.mock(LaunchPermissionVO.class));

        manager.grantNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.revokeNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);

        Mockito.verify(launchPermissionDao, Mockito.never()).removePermissions(Mockito.anyLong(), Mockito.any());
    }

    /**
     * Keeps the launch permissions and the details of the clusters in memory
     */
    private AtomicBoolean mockTemplateLaunchPermission() {
        AtomicBoolean granted = new AtomicBoolean();
        Mockito.when(launchPermissionDao.findByTemplateAndAccount(TEMPLATE_ID, ACCOUNT_ID))
                .thenAnswer(invocation -> granted.get() ? Mockito.mock(LaunchPermissionVO.class) : null);
        Mockito.when(launchPermissionDao.persist(Mockito.any())).thenAnswer(invocation -> {
            granted.set(true);
            return invocation.getArgument(0);
        });
        Mockito.doAnswer(invocation -> {
            granted.set(false);
            return null;
        }).when(launchPermissionDao).removePermissions(TEMPLATE_ID, List.of(ACCOUNT_ID));

        Map<Long, KubernetesClusterDetailsVO> details = new HashMap<>();
        String name = KubernetesClusterManagerImpl.TEMPLATE_PERMISSION_HELD_DETAIL;
        Mockito.doAnswer(invocation -> details.put(invocation.getArgument(0),
                        new KubernetesClusterDetailsVO(invocation.getArgument(0), name, invocation.getArgument(2), false)))
                .when(kubernetesClusterDetailsDao).addDetail(Mockito.anyLong(), Mockito.eq(name), Mockito.anyString(), Mockito.anyBoolean());
        Mockito.doAnswer(invocation -> details.remove((Long) invocation.getArgument(0)))
                .when(kubernetesClusterDetailsDao).removeDetail(Mockito.anyLong(), Mockito.eq(name));
        Mockito.when(kubernetesClusterDetailsDao.findDetail(Mockito.anyLong(), Mockito.eq(name)))
                .thenAnswer(invocation -> details.get((Long) invocation.getArgument(0)));
        Mockito.when(kubernetesClusterDetailsDao.findDetails(name, String.valueOf(TEMPLATE_ID), null))
                .thenAnswer(invocation -> new ArrayList<>(details.values()));
        return granted;
    }

    private void mockOtherCluster(KubernetesCluster.State state) {
        KubernetesClusterVO other = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(other.getAccountId()).thenReturn(ACCOUNT_ID);
        Mockito.when(other.getState()).thenReturn(state);
        Mockito.when(kubernetesClusterDao.findById(OTHER_CLUSTER_ID)).thenReturn(other);
    }

    @Test
    public void testClusterOperationKeepsTemplateLaunchPermissionOfNodeGroup() {
        AtomicBoolean granted = mockTemplateLaunchPermission();
        mockOtherCluster(KubernetesCluster.State.Scaling);
        group.setState(KubernetesClusterNodeGroup.State.Scaling);

        manager.grantNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.grantClusterTemplateLaunchPermission(OTHER_CLUSTER_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.revokeClusterTemplateLaunchPermission(OTHER_CLUSTER_ID);
        Assert.assertTrue(granted.get());

        manager.revokeNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Assert.assertFalse(granted.get());
    }

    @Test
    public void testNodeGroupOperationSharesTemplateLaunchPermissionOfCluster() {
        AtomicBoolean granted = mockTemplateLaunchPermission();
        mockOtherCluster(KubernetesCluster.State.Starting);
        group.setState(KubernetesClusterNodeGroup.State.Scaling);

        manager.grantClusterTemplateLaunchPermission(OTHER_CLUSTER_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.grantNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Assert.assertTrue(group.isTemplatePermissionHeld());
        manager.revokeClusterTemplateLaunchPermission(OTHER_CLUSTER_ID);
        Assert.assertTrue(granted.get());

        manager.revokeNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Assert.assertFalse(granted.get());
    }

    @Test
    public void testClusterWithoutOperationDoesNotHoldTemplateLaunchPermission() {
        AtomicBoolean granted = mockTemplateLaunchPermission();
        // Left by a management server stopped during the operation
        mockOtherCluster(KubernetesCluster.State.Alert);
        manager.grantClusterTemplateLaunchPermission(OTHER_CLUSTER_ID, TEMPLATE_ID, ACCOUNT_ID);
        granted.set(false);

        group.setState(KubernetesClusterNodeGroup.State.Scaling);
        manager.grantNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.revokeNodeGroupTemplateLaunchPermission(GROUP_ID, TEMPLATE_ID, ACCOUNT_ID);
        Assert.assertFalse(granted.get());
    }

    @Test
    public void testClusterOperationKeepsExistingTemplateLaunchPermission() {
        AtomicBoolean granted = mockTemplateLaunchPermission();
        granted.set(true);
        manager.grantClusterTemplateLaunchPermission(CLUSTER_ID, TEMPLATE_ID, ACCOUNT_ID);
        manager.revokeClusterTemplateLaunchPermission(CLUSTER_ID);
        Assert.assertTrue(granted.get());
    }

    // Operations on the cluster itself

    private ScaleKubernetesClusterCmd mockScaleClusterCmd(KubernetesClusterScaleWorker scaleWorker) {
        ScaleKubernetesClusterCmd cmd = Mockito.mock(ScaleKubernetesClusterCmd.class);
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.doNothing().when(manager).validateKubernetesClusterScaleParameters(cmd);
        Mockito.doReturn(scaleWorker).when(manager).createScaleWorker(Mockito.eq(cmd), Mockito.any());
        return cmd;
    }

    @Test
    public void testNodeGroupOperationRefusedWhileScalingCluster() {
        KubernetesClusterScaleWorker scaleWorker = Mockito.mock(KubernetesClusterScaleWorker.class);
        ScaleKubernetesClusterCmd cmd = mockScaleClusterCmd(scaleWorker);
        CreateKubernetesClusterNodeGroupCmd createCmd = mockCreateCmd("web", 1L);
        Mockito.when(scaleWorker.scaleCluster()).thenAnswer(invocation -> {
            Assert.assertEquals(KubernetesCluster.State.Scaling, cluster.getState());
            Assert.assertThrows(PermissionDeniedException.class, () -> manager.createKubernetesClusterNodeGroup(createCmd));
            return true;
        });

        Assert.assertTrue(manager.scaleKubernetesCluster(cmd));

        Mockito.verify(scaleWorker).setClusterStateManagedByCaller(true);
        Mockito.verify(manager).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.OperationSucceeded);
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    @Test
    public void testScaleClusterFailureReleasesCluster() {
        KubernetesClusterScaleWorker scaleWorker = Mockito.mock(KubernetesClusterScaleWorker.class);
        ScaleKubernetesClusterCmd cmd = mockScaleClusterCmd(scaleWorker);
        Mockito.when(scaleWorker.scaleCluster()).thenThrow(new CloudRuntimeException("failed"));

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.scaleKubernetesCluster(cmd));

        Mockito.verify(manager).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.OperationFailed);
        Assert.assertEquals(KubernetesCluster.State.Running, cluster.getState());
    }

    @Test
    public void testClusterOperationsRefusedWithNodeGroupOperationInProgress() {
        setBusy(group, 1L, new Date());
        KubernetesClusterScaleWorker scaleWorker = Mockito.mock(KubernetesClusterScaleWorker.class);
        ScaleKubernetesClusterCmd cmd = mockScaleClusterCmd(scaleWorker);

        Assert.assertThrows(PermissionDeniedException.class, () -> manager.scaleKubernetesCluster(cmd));
        Assert.assertThrows(PermissionDeniedException.class, () -> manager.startClusterOperation(cluster, KubernetesCluster.Event.UpgradeRequested));

        Mockito.verifyNoInteractions(scaleWorker);
        Mockito.verify(manager, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Assert.assertEquals(KubernetesCluster.State.Scaling, cluster.getState());
    }

    @Test
    public void testClusterOperationRefusedWhenStateChanged() {
        Mockito.doReturn(false).when(manager).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.UpgradeRequested);
        Mockito.doReturn(false).when(manager).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.DestroyRequested);
        cluster.setState(KubernetesCluster.State.Scaling);
        for (KubernetesCluster.Event event : List.of(KubernetesCluster.Event.UpgradeRequested, KubernetesCluster.Event.DestroyRequested)) {
            PermissionDeniedException e = Assert.assertThrows(PermissionDeniedException.class, () -> manager.startClusterOperation(cluster, event));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("is in Scaling state"));
        }

        // The deletion can be attempted again after a failure
        cluster.setState(KubernetesCluster.State.Destroying);
        manager.startClusterOperation(cluster, KubernetesCluster.Event.DestroyRequested);

        // Another deletion started since this one was requested
        KubernetesClusterVO requested = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(requested.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(requested.getState()).thenReturn(KubernetesCluster.State.Running);
        Assert.assertThrows(PermissionDeniedException.class, () -> manager.startClusterOperation(requested, KubernetesCluster.Event.DestroyRequested));
    }

    @Test
    public void testClusterOperationRefusedInStateWithoutOperation() {
        Mockito.doReturn(false).when(manager).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.StopRequested);
        cluster.setState(KubernetesCluster.State.Error);
        PermissionDeniedException e = Assert.assertThrows(PermissionDeniedException.class,
                () -> manager.startClusterOperation(cluster, KubernetesCluster.Event.StopRequested));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("can not be performed on Kubernetes cluster cluster in Error state"));
    }

    // Maximum cluster size

    @Test
    public void testClusterSizeReservesMaxSizeOfAutoscaledNodeGroups() {
        // 1 control node, 2 nodes in the default node group, up to 6 in the autoscaled one: 1 node left out of 10
        manager.setNodeGroupAutoscaling(group, true, 1L, 6L);

        manager.validateNodeGroupClusterSize(cluster, null, 1);
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateNodeGroupClusterSize(cluster, null, 2));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("at most 1 nodes"));
        manager.validateNodeGroupClusterSize(cluster, defaultGroup, 3);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.validateNodeGroupClusterSize(cluster, defaultGroup, 4));
        // The cluster autoscaler can use the size reserved for the node group
        manager.validateNodeGroupClusterSize(cluster, group, 6);
    }

    @Test
    public void testScaleClusterSizeReservesMaxSizeOfAutoscaledNodeGroups() {
        manager.setNodeGroupAutoscaling(group, true, 1L, 6L);
        cluster.setTemplateId(TEMPLATE_ID);
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(templateDao.findById(Mockito.anyLong())).thenReturn(template);
        Mockito.when(templateJoinDao.newTemplateView(Mockito.eq(template), Mockito.anyLong(), Mockito.eq(true))).thenReturn(List.of(Mockito.mock(TemplateJoinVO.class)));
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);

        manager.validateKubernetesClusterScaleSize(cluster, 3L, 10, zone);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.validateKubernetesClusterScaleSize(cluster, 4L, 10, zone));
    }

    // Responses

    @Test
    public void testNodeGroupSummaryResponseHasNoNodes() throws Exception {
        Field field = KubernetesClusterNodeGroupResponse.class.getDeclaredField("nodes");
        field.setAccessible(true);
        Mockito.doReturn(new KubernetesClusterNodeResponse()).when(manager).createKubernetesClusterNodeResponse(Mockito.any(), Mockito.any());
        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class)) {
            Assert.assertNull(field.get(manager.createNodeGroupSummaryResponse(group, cluster)));
            Assert.assertEquals(1, ((List<?>) field.get(manager.createKubernetesClusterNodeGroupResponse(GROUP_ID))).size());
        }
    }

    @Test
    public void testUpgradeChecksNodeGroupOfferings() {
        cluster.setServiceOfferingId(LARGE_OFFERING_ID);
        Mockito.doReturn(true).when(manager).isCommandSupported(Mockito.any(), Mockito.any());
        Mockito.doReturn(List.of(serviceOfferingDao.findById(LARGE_OFFERING_ID))).when(manager).getEffectiveServiceOfferingsForCluster(cluster);
        Mockito.when(dataCenterDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(DataCenterVO.class));
        KubernetesSupportedVersionVO upgradeVersion = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(upgradeVersion.getState()).thenReturn(KubernetesSupportedVersion.State.Enabled);
        Mockito.when(upgradeVersion.getSemanticVersion()).thenReturn("1.34.0");
        Mockito.when(upgradeVersion.getName()).thenReturn("v1.34.0");
        Mockito.when(upgradeVersion.getMinimumCpu()).thenReturn(4);
        Mockito.when(upgradeVersion.getMinimumRamSize()).thenReturn(4096);
        Mockito.when(kubernetesSupportedVersionDao.findById(6L)).thenReturn(upgradeVersion);
        VMTemplateVO iso = Mockito.mock(VMTemplateVO.class);
        Mockito.when(templateDao.findById(Mockito.anyLong())).thenReturn(iso);
        Mockito.when(templateJoinDao.newTemplateView(Mockito.eq(iso), Mockito.anyLong(), Mockito.eq(true))).thenReturn(List.of(Mockito.mock(TemplateJoinVO.class)));
        UpgradeKubernetesClusterCmd cmd = Mockito.mock(UpgradeKubernetesClusterCmd.class);
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(cmd.getKubernetesVersionId()).thenReturn(6L);

        // Only the offering of the node group is too small
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpgradeParameters(cmd));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("needs minimum 4 vCPUs"));

        group.setServiceOfferingId(LARGE_OFFERING_ID);
        manager.validateKubernetesClusterUpgradeParameters(cmd);
    }
}
