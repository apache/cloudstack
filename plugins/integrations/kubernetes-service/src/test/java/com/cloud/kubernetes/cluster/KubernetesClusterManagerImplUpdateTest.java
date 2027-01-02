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

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.CONTROL;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.ETCD;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.UpdateKubernetesClusterCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobDao;
import org.apache.cloudstack.storage.datastore.db.TemplateDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.TemplateDataStoreVO;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.cpu.CPU;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterRollingUpdateWorker;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterAffinityGroupMapDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.Storage;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;

/** Tests of updateKubernetesCluster: validation, the stored settings, cancel, and the Updating state */
@RunWith(MockitoJUnitRunner.Silent.class)
public class KubernetesClusterManagerImplUpdateTest {

    private static final long CLUSTER_ID = 1L;
    private static final long CLUSTER_OFFERING = 3L;

    @Mock
    KubernetesClusterDao kubernetesClusterDao;
    @Mock
    KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    KubernetesClusterAffinityGroupMapDao kubernetesClusterAffinityGroupMapDao;
    @Mock
    KubernetesSupportedVersionDao kubernetesSupportedVersionDao;
    @Mock
    ServiceOfferingDao serviceOfferingDao;
    @Mock
    VolumeDao volumeDao;
    @Mock
    DiskOfferingDao diskOfferingDao;
    @Mock
    VMInstanceDao vmInstanceDao;
    @Mock
    AffinityGroupDao affinityGroupDao;
    @Mock
    AffinityGroupVMMapDao affinityGroupVMMapDao;
    @Mock
    AsyncJobDao asyncJobDao;
    @Mock
    AccountManager accountManager;
    @Mock
    AccountDao accountDao;
    @Mock
    VMTemplateDao templateDao;
    @Mock
    TemplateDataStoreDao templateDataStoreDao;
    @Mock
    com.cloud.dc.dao.DataCenterDao dataCenterDao;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl manager;

    MockedStatic<Transaction> transactionMock;
    KubernetesClusterVO cluster;
    final List<KubernetesClusterVmMapVO> vmMaps = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(KubernetesClusterService.KubernetesServiceEnabled, "true");
        transactionMock = Mockito.mockStatic(Transaction.class);
        transactionMock.when(() -> Transaction.execute(Mockito.any(TransactionCallback.class)))
                .thenAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0)).doInTransaction(null));
        cluster = Mockito.spy(new KubernetesClusterVO());
        Mockito.doReturn(CLUSTER_ID).when(cluster).getId();
        Mockito.doReturn("cluster").when(cluster).getName();
        cluster.setState(KubernetesCluster.State.Running);
        cluster.setClusterType(KubernetesCluster.ClusterType.CloudManaged);
        cluster.setServiceOfferingId(CLUSTER_OFFERING);
        cluster.setTemplateId(4L);
        cluster.setKubernetesVersionId(5L);
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDao.lockRow(CLUSTER_ID, true)).thenReturn(cluster);
        Mockito.when(kubernetesSupportedVersionDao.findById(5L)).thenReturn(Mockito.mock(KubernetesSupportedVersionVO.class));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(CLUSTER_ID)).thenReturn(vmMaps);
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(Mockito.anyLong(), Mockito.anyString())).thenReturn(List.of());
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(Mockito.anyLong())).thenReturn(List.of());
        Mockito.when(volumeDao.findByInstanceAndType(Mockito.anyLong(), Mockito.eq(Volume.Type.ROOT))).thenReturn(List.of());
    }

    @After
    public void tearDown() {
        transactionMock.close();
        CallContext.unregister();
    }

    private UpdateKubernetesClusterCmd cmd(boolean rollout, Integer maxUnavailable, Map<String, Long> offerings, Map<String, Long> rootDiskSizes,
                                           Map<String, List<Long>> affinityGroups) {
        UpdateKubernetesClusterCmd cmd = Mockito.mock(UpdateKubernetesClusterCmd.class);
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(cmd.getActualCommandName()).thenReturn(BaseCmd.getCommandNameByClass(UpdateKubernetesClusterCmd.class));
        Mockito.when(cmd.isRollout()).thenReturn(rollout);
        Mockito.when(cmd.getMaxUnavailable()).thenReturn(maxUnavailable);
        Mockito.when(cmd.getServiceOfferingNodeTypeMap()).thenReturn(offerings);
        Mockito.when(cmd.getRootDiskSizeNodeTypeMap()).thenReturn(rootDiskSizes);
        Mockito.when(cmd.getAffinityGroupNodeTypeMap()).thenReturn(affinityGroups);
        return cmd;
    }

    private UpdateKubernetesClusterCmd templateCmd(boolean rollout, Map<String, Long> templates) {
        UpdateKubernetesClusterCmd cmd = cmd(rollout, null, null, null, null);
        Mockito.when(cmd.getTemplateNodeTypeMap()).thenReturn(templates);
        return cmd;
    }

    /** A template the nodes can run from: active, ready in the zone, for KVM and x86_64, and marked for CKS */
    private VMTemplateVO mockTemplate(long id) {
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(template.getId()).thenReturn(id);
        Mockito.when(template.getName()).thenReturn("template" + id);
        Mockito.when(template.getFormat()).thenReturn(Storage.ImageFormat.QCOW2);
        Mockito.when(template.getState()).thenReturn(VirtualMachineTemplate.State.Active);
        Mockito.when(template.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(template.getArch()).thenReturn(CPU.CPUArch.amd64);
        Mockito.when(template.getTemplateType()).thenReturn(Storage.TemplateType.USER);
        Mockito.when(template.isForCks()).thenReturn(true);
        Mockito.when(templateDao.findById(id)).thenReturn(template);
        Mockito.when(templateDao.findByIdIncludingRemoved(id)).thenReturn(template);
        Mockito.when(templateDataStoreDao.findByTemplateZoneReady(Mockito.eq(id), Mockito.any())).thenReturn(Mockito.mock(TemplateDataStoreVO.class));
        return template;
    }

    private UpdateKubernetesClusterCmd cancelCmd() {
        UpdateKubernetesClusterCmd cmd = cmd(false, null, null, null, null);
        Mockito.when(cmd.isCancelRollout()).thenReturn(true);
        return cmd;
    }

    private void mockOffering(long id) {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(offering.getId()).thenReturn(id);
        Mockito.when(serviceOfferingDao.findById(id)).thenReturn(offering);
        Mockito.doNothing().when(manager).checkServiceOfferingForNodesScale(Mockito.eq(offering), Mockito.any(), Mockito.any());
    }

    private VMInstanceVO addVm(long vmId, KubernetesServiceHelper.KubernetesClusterNodeType type, long offeringId, Long rootSizeGb) {
        KubernetesClusterVmMapVO vmMap = new KubernetesClusterVmMapVO(CLUSTER_ID, vmId, type == CONTROL);
        vmMap.setEtcdNode(type == ETCD);
        vmMaps.add(vmMap);
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(vmId);
        Mockito.when(vm.getHostName()).thenReturn("vm" + vmId);
        Mockito.when(vm.getServiceOfferingId()).thenReturn(offeringId);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.findById(vmId)).thenReturn(vm);
        if (rootSizeGb != null) {
            VolumeVO root = Mockito.mock(VolumeVO.class);
            Mockito.when(root.getSize()).thenReturn(rootSizeGb << 30);
            Mockito.when(root.getDiskOfferingId()).thenReturn(50L);
            Mockito.when(volumeDao.findByInstanceAndType(vmId, Volume.Type.ROOT)).thenReturn(List.of(root));
        }
        return vm;
    }

    private KubernetesClusterRollingUpdateWorker mockWorker() {
        KubernetesClusterRollingUpdateWorker worker = Mockito.mock(KubernetesClusterRollingUpdateWorker.class);
        Mockito.doReturn(worker).when(manager).createRollingUpdateWorker(Mockito.any(), Mockito.anyInt());
        Mockito.when(worker.rollout()).thenReturn(true);
        return worker;
    }

    /**
     * Going from gen 1 to gen 2 settings, the other node types keep the offering of the cluster.
     */
    @Test
    public void updateWithoutRolloutOnlyStoresTheSettings() {
        cluster.setState(KubernetesCluster.State.Stopped);
        mockOffering(7L);
        Mockito.when(accountDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(com.cloud.user.AccountVO.class));
        Mockito.when(affinityGroupDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(AffinityGroupVO.class));
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(WORKER.name(), 7L), Map.of(CONTROL.name(), 40L),
                Map.of(WORKER.name(), List.of(8L, 8L, 9L)))));

        Assert.assertEquals(Long.valueOf(7L), cluster.getWorkerNodeServiceOfferingId());
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getControlNodeServiceOfferingId());
        Assert.assertNull(cluster.getEtcdNodeServiceOfferingId());
        Assert.assertEquals(Long.valueOf(40L), cluster.getControlNodeRootDiskSize());
        Assert.assertNull(cluster.getWorkerNodeRootDiskSize());
        Mockito.verify(kubernetesClusterAffinityGroupMapDao).removeByClusterIdAndNodeType(CLUSTER_ID, WORKER.name());
        Mockito.verify(kubernetesClusterAffinityGroupMapDao, Mockito.times(2)).persist(Mockito.any());
        Mockito.verify(worker, Mockito.never()).rollout();
    }

    @Test
    public void nodeRootDiskSizeFallsBackToTheClusterSizeExceptForEtcd() {
        KubernetesClusterVO sized = new KubernetesClusterVO();
        sized.setNodeRootDiskSize(50L);
        sized.setControlNodeRootDiskSize(40L);
        Assert.assertEquals(Long.valueOf(40L), manager.getNodeRootDiskSizeOrNull(sized, CONTROL));
        Assert.assertEquals(Long.valueOf(50L), manager.getNodeRootDiskSizeOrNull(sized, WORKER));
        Assert.assertNull(manager.getNodeRootDiskSizeOrNull(sized, ETCD));
        sized.setNodeRootDiskSize(0L);
        Assert.assertNull(manager.getNodeRootDiskSizeOrNull(sized, WORKER));
    }

    @Test
    public void updateRefusesWhileAnotherOperationRuns() {
        for (KubernetesCluster.State state : List.of(KubernetesCluster.State.Updating, KubernetesCluster.State.Scaling, KubernetesCluster.State.Destroying)) {
            cluster.setState(state);
            Assert.assertThrows(state.name(), InvalidParameterValueException.class,
                    () -> manager.updateKubernetesCluster(cmd(false, null, null, Map.of(WORKER.name(), 40L), null)));
        }
        Assert.assertNull(cluster.getWorkerNodeRootDiskSize());
    }

    @Test
    public void rolloutNeedsRunningOrAlert() {
        KubernetesClusterRollingUpdateWorker worker = mockWorker();
        cluster.setState(KubernetesCluster.State.Stopped);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd(true, null, null, null, null)));

        cluster.setState(KubernetesCluster.State.Alert);
        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, null, null, null)));
        Mockito.verify(manager).createRollingUpdateWorker(cluster, 1);
        Mockito.verify(worker).rollout();
    }

    @Test
    public void rolloutTakesTheClusterToUpdatingBeforeStoringTheSettings() {
        KubernetesClusterRollingUpdateWorker worker = mockWorker();
        mockOffering(7L);
        Mockito.doAnswer(i -> {
            Assert.assertNull("stored before the cluster was Updating", cluster.getWorkerNodeServiceOfferingId());
            return null;
        }).when(worker).begin();

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(WORKER.name(), 7L), null, null)));

        InOrder order = Mockito.inOrder(worker);
        order.verify(worker).begin();
        order.verify(worker).rollout();
        Assert.assertEquals(Long.valueOf(7L), cluster.getWorkerNodeServiceOfferingId());
    }

    /**
     * The last error, of a rollout that did node work, stays.
     */
    @Test
    public void rolloutReleasesTheClusterIfTheSettingsCanNotBeStored() {
        KubernetesClusterRollingUpdateWorker worker = mockWorker();
        Mockito.doThrow(new CloudRuntimeException("db down")).when(manager).convertToNodeTypeSettings(Mockito.any());

        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesCluster(cmd(true, null, null, null, null)));

        Mockito.verify(worker).abort();
        Mockito.verify(worker, Mockito.never()).release(Mockito.any());
        Mockito.verify(worker, Mockito.never()).rollout();
    }

    @Test
    public void rolloutWithoutSettingsResumes() {
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(), Map.of(), Map.of())));

        Mockito.verify(worker).rollout();
    }

    /**
     * A scale takes the offering of the cluster as the one the nodes should run.
     */
    @Test
    public void updateWithoutRolloutKeepsTheClusterOfferingWhileTheNodesRunAnother() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(1);
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, WORKER, CLUSTER_OFFERING, null);
        mockOffering(7L);

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(CONTROL.name(), 7L, WORKER.name(), 7L), null, null)));

        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getServiceOfferingId());
        Assert.assertEquals(Long.valueOf(7L), cluster.getControlNodeServiceOfferingId());
        Assert.assertEquals(Long.valueOf(7L), cluster.getWorkerNodeServiceOfferingId());
    }

    /**
     * The control nodes keep the offering of the cluster.
     */
    @Test
    public void updateWithoutRolloutSetsTheClusterOfferingOnceAllNodeTypesShareTheOneTheNodesRun() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(1);
        addVm(10L, CONTROL, 7L, null);
        addVm(11L, WORKER, 7L, null);
        mockOffering(7L);

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(WORKER.name(), 7L), null, null)));
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getServiceOfferingId());

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(CONTROL.name(), 7L), null, null)));
        Assert.assertEquals(Long.valueOf(7L), cluster.getServiceOfferingId());
    }

    @Test
    public void updateKeepsTheClusterOfferingWhenTheNodeTypesDiffer() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(2);
        cluster.setEtcdNodeCount(3L);
        mockOffering(7L);

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(CONTROL.name(), 7L, WORKER.name(), 7L), null, null)));

        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getServiceOfferingId());
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getEtcdNodeServiceOfferingId());
    }

    @Test
    public void updateIgnoresNodeTypesWithoutNodesForTheClusterOffering() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(0);
        addVm(10L, CONTROL, 7L, null);
        mockOffering(7L);

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, Map.of(CONTROL.name(), 7L), null, null)));

        Assert.assertEquals(Long.valueOf(7L), cluster.getServiceOfferingId());
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getWorkerNodeServiceOfferingId());
    }

    @Test
    public void updateOfAnotherSettingFixesADriftedClusterOffering() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(1);
        cluster.setControlNodeServiceOfferingId(7L);
        cluster.setWorkerNodeServiceOfferingId(7L);
        addVm(10L, CONTROL, 7L, null);
        addVm(11L, WORKER, 7L, null);

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(false, null, null, Map.of(WORKER.name(), 40L), null)));

        Assert.assertEquals(Long.valueOf(7L), cluster.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDao, Mockito.atLeastOnce()).update(CLUSTER_ID, cluster);
    }

    @Test
    public void rolloutLeavesTheClusterOfferingToItsRelease() {
        cluster.setControlNodeCount(3);
        cluster.setNodeCount(2);
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, WORKER, CLUSTER_OFFERING, null);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();
        mockOffering(7L);
        Mockito.doReturn(Set.of()).when(manager).getUnrollableNodeTypes(Mockito.any());

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 7L, WORKER.name(), 7L), null, null)));

        Mockito.verify(worker).rollout();
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getServiceOfferingId());
    }

    @Test
    public void syncClusterServiceOfferingOnceAllNodesRunTheOfferingOfTheirType() {
        cluster.setControlNodeCount(1);
        cluster.setNodeCount(2);
        cluster.setControlNodeServiceOfferingId(7L);
        cluster.setWorkerNodeServiceOfferingId(7L);
        addVm(10L, CONTROL, 7L, null);
        addVm(11L, WORKER, 7L, null);
        VMInstanceVO notRestarted = addVm(12L, WORKER, CLUSTER_OFFERING, null);
        Mockito.when(addVm(13L, WORKER, CLUSTER_OFFERING, null).getState()).thenReturn(VirtualMachine.State.Destroyed);
        KubernetesClusterVmMapVO external = new KubernetesClusterVmMapVO(CLUSTER_ID, 14L, false);
        external.setExternalNode(true);
        vmMaps.add(external);
        KubernetesClusterVO update = new KubernetesClusterVO();
        Mockito.when(kubernetesClusterDao.createForUpdate(CLUSTER_ID)).thenReturn(update);

        manager.syncClusterServiceOffering(CLUSTER_ID);
        Mockito.verify(kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getServiceOfferingId());

        Mockito.when(notRestarted.getServiceOfferingId()).thenReturn(7L);
        manager.syncClusterServiceOffering(CLUSTER_ID);
        Assert.assertEquals(Long.valueOf(7L), update.getServiceOfferingId());
        Mockito.verify(kubernetesClusterDao).update(CLUSTER_ID, update);
    }

    /**
     * The workers share group 20, the explicit dedication group left out; the control nodes share none.
     */
    @Test
    public void convertCopiesTheClusterOfferingAndCommonAffinityGroupsButNotTemplates() {
        cluster.setEtcdNodeCount(3L);
        cluster.setWorkerNodeServiceOfferingId(9L);
        addVm(10L, WORKER, 9L, null);
        addVm(11L, WORKER, 9L, null);
        addVm(12L, CONTROL, CLUSTER_OFFERING, null);
        addVm(13L, CONTROL, CLUSTER_OFFERING, null);
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(10L)).thenReturn(List.of(20L, 30L));
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(11L)).thenReturn(List.of(20L, 30L));
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(12L)).thenReturn(List.of(20L));
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(13L)).thenReturn(List.of(21L));
        AffinityGroupVO antiAffinity = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(antiAffinity.getType()).thenReturn("host anti-affinity");
        AffinityGroupVO dedication = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(dedication.getType()).thenReturn("ExplicitDedication");
        Mockito.when(affinityGroupDao.findById(20L)).thenReturn(antiAffinity);
        Mockito.when(affinityGroupDao.findById(21L)).thenReturn(antiAffinity);
        Mockito.when(affinityGroupDao.findById(30L)).thenReturn(dedication);

        manager.convertToNodeTypeSettings(cluster);

        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getControlNodeServiceOfferingId());
        Assert.assertEquals(Long.valueOf(9L), cluster.getWorkerNodeServiceOfferingId());
        Assert.assertEquals(Long.valueOf(CLUSTER_OFFERING), cluster.getEtcdNodeServiceOfferingId());
        Assert.assertNull(cluster.getControlNodeTemplateId());
        Assert.assertNull(cluster.getWorkerNodeTemplateId());
        Mockito.verify(kubernetesClusterAffinityGroupMapDao).persist(Mockito.argThat(map -> WORKER.name().equals(map.getNodeType()) && map.getAffinityGroupId() == 20L));
        Mockito.verify(kubernetesClusterAffinityGroupMapDao, Mockito.times(1)).persist(Mockito.any());
    }

    /**
     * A rollout only grows disks; a smaller size is stored for new nodes only.
     */
    @Test
    public void validationRefusesBadParameters() {
        addVm(10L, WORKER, CLUSTER_OFFERING, 20L);
        addVm(11L, WORKER, CLUSTER_OFFERING, 20L);
        addVm(12L, WORKER, CLUSTER_OFFERING, 20L);
        List<UpdateKubernetesClusterCmd> refused = List.of(
                cmd(false, null, null, null, null),
                cmd(false, 1, null, Map.of(WORKER.name(), 30L), null),
                cmd(true, 0, null, null, null),
                cmd(true, 3, null, null, null),
                cmd(false, null, null, Map.of(ETCD.name(), 30L), null),
                cmd(false, null, null, Map.of(WORKER.name(), 0L), null),
                cmd(true, null, null, Map.of(WORKER.name(), 10L), null));
        for (UpdateKubernetesClusterCmd cmd : refused) {
            Assert.assertThrows(InvalidParameterValueException.class, () -> manager.validateKubernetesClusterUpdateParameters(cmd, cluster));
        }
        manager.validateKubernetesClusterUpdateParameters(cmd(true, 2, null, Map.of(WORKER.name(), 30L), null), cluster);
        manager.validateKubernetesClusterUpdateParameters(cmd(true, 1, null, null, null), cluster);
        manager.validateKubernetesClusterUpdateParameters(cmd(false, null, null, Map.of(WORKER.name(), 10L), null), cluster);
    }

    @Test
    public void rolloutRefusesSettingsOfAControlNodeThatCanNotBeRestarted() {
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, WORKER, CLUSTER_OFFERING, null);
        mockOffering(7L);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 7L), null, null)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("The 1 control node(s)"));
        Mockito.verify(worker).abort();
        Mockito.verify(worker, Mockito.never()).rollout();
    }

    /**
     * With two control nodes and external etcd, one control node serves the API while the other restarts.
     */
    @Test
    public void rolloutRefusesSettingsOfTwoEtcdNodes() {
        cluster.setEtcdNodeCount(2L);
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, CONTROL, CLUSTER_OFFERING, null);
        addVm(12L, ETCD, CLUSTER_OFFERING, null);
        addVm(13L, ETCD, CLUSTER_OFFERING, null);
        mockOffering(7L);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.updateKubernetesCluster(cmd(true, null, Map.of(ETCD.name(), 7L), null, null)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("The 2 etcd node(s)"));
        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 7L), null, null)));
        Mockito.verify(worker).rollout();
    }

    @Test
    public void rolloutRefusesSettingsOfEtcdNodesBehindAnExternalLoadBalancer() {
        cluster.setEtcdNodeCount(3L);
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, CONTROL, CLUSTER_OFFERING, null);
        addVm(12L, ETCD, CLUSTER_OFFERING, null);
        addVm(13L, ETCD, CLUSTER_OFFERING, null);
        addVm(14L, ETCD, CLUSTER_OFFERING, null);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(CLUSTER_ID, ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS))
                .thenReturn(new KubernetesClusterDetailsVO(CLUSTER_ID, ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS, "198.51.100.7", true));
        mockOffering(7L);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.updateKubernetesCluster(cmd(true, null, Map.of(ETCD.name(), 7L), null, null)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("The 3 etcd node(s)") && e.getMessage().contains("external load balancer"));
        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 7L), null, null)));
        Mockito.verify(worker).rollout();
    }

    /**
     * A node that differed from the settings before the call is skipped and reported by the rollout.
     */
    @Test
    public void rolloutLeavesAnUnrollableNodeThatDifferedAlreadyOrIsStoppedToTheRollout() {
        VMInstanceVO control = addVm(10L, CONTROL, 9L, null);
        addVm(11L, WORKER, CLUSTER_OFFERING, null);
        mockOffering(7L);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 7L), null, null)));

        Mockito.when(control.getServiceOfferingId()).thenReturn(7L);
        Mockito.when(control.getState()).thenReturn(VirtualMachine.State.Stopped);
        mockOffering(8L);
        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), 8L), null, null)));
        Mockito.verify(worker, Mockito.times(2)).rollout();
    }

    /**
     * The control node has the offering already, with the template size of its disk, so there is nothing to restart it
     * for.
     */
    @Test
    public void rolloutAcceptsSettingsThatRestartNoUnrollableNode() {
        addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        addVm(11L, WORKER, CLUSTER_OFFERING, null);
        mockOffering(7L);
        mockOffering(CLUSTER_OFFERING);
        KubernetesClusterRollingUpdateWorker worker = mockWorker();

        Assert.assertTrue(manager.updateKubernetesCluster(cmd(true, null, Map.of(CONTROL.name(), CLUSTER_OFFERING, WORKER.name(), 7L), null, null)));
        Mockito.verify(worker).rollout();
    }

    @Test
    public void explicitDedicationGroupIsRefusedForANodeType() {
        Mockito.when(accountDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(com.cloud.user.AccountVO.class));
        AffinityGroupVO dedication = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(dedication.getType()).thenReturn("ExplicitDedication");
        Mockito.when(affinityGroupDao.findById(30L)).thenReturn(dedication);

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(cmd(false, null, null, null, Map.of(WORKER.name(), List.of(30L))), cluster));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("explicit dedication"));
    }

    @Test
    public void rolloutRefusesToGrowADiskOfAStrictOffering() {
        addVm(10L, WORKER, CLUSTER_OFFERING, 20L);
        DiskOfferingVO strict = Mockito.mock(DiskOfferingVO.class);
        Mockito.when(strict.getDiskSizeStrictness()).thenReturn(true);
        Mockito.when(diskOfferingDao.findById(50L)).thenReturn(strict);

        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(cmd(true, null, null, Map.of(WORKER.name(), 30L), null), cluster));
    }

    @Test
    public void cancelMarksTheRolloutInProgress() {
        cluster.setState(KubernetesCluster.State.Updating);

        Assert.assertTrue(manager.updateKubernetesCluster(cancelCmd()));

        Mockito.verify(kubernetesClusterDetailsDao).addDetail(CLUSTER_ID, KubernetesClusterManagerImpl.ROLLOUT_CANCEL_DETAIL, "true", false);
    }

    @Test
    public void cancelRefusesWithoutARolloutOrWithOtherParameters() {
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cancelCmd()));
        cluster.setState(KubernetesCluster.State.Updating);
        UpdateKubernetesClusterCmd cmd = cancelCmd();
        Mockito.when(cmd.isRollout()).thenReturn(true);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd));
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
    }

    @Test
    public void noOtherOperationCanStartWhileUpdating() {
        for (KubernetesCluster.Event event : List.of(KubernetesCluster.Event.StartRequested, KubernetesCluster.Event.StopRequested,
                KubernetesCluster.Event.DestroyRequested, KubernetesCluster.Event.RecoveryRequested, KubernetesCluster.Event.AutoscaleRequested,
                KubernetesCluster.Event.ScaleUpRequested, KubernetesCluster.Event.ScaleDownRequested, KubernetesCluster.Event.AddNodeRequested,
                KubernetesCluster.Event.RemoveNodeRequested, KubernetesCluster.Event.UpgradeRequested, KubernetesCluster.Event.UpdateRequested,
                KubernetesCluster.Event.FaultsDetected)) {
            Assert.assertThrows(event.name(), NoTransitionException.class,
                    () -> KubernetesCluster.State.getStateMachine().getNextState(KubernetesCluster.State.Updating, event));
        }
    }

    @Test
    public void updatingEndsInRunningOrAlert() throws NoTransitionException {
        Assert.assertEquals(KubernetesCluster.State.Updating, KubernetesCluster.State.getStateMachine().getNextState(KubernetesCluster.State.Running,
                KubernetesCluster.Event.UpdateRequested));
        Assert.assertEquals(KubernetesCluster.State.Updating, KubernetesCluster.State.getStateMachine().getNextState(KubernetesCluster.State.Alert,
                KubernetesCluster.Event.UpdateRequested));
        Assert.assertEquals(KubernetesCluster.State.Running, KubernetesCluster.State.getStateMachine().getNextState(KubernetesCluster.State.Updating,
                KubernetesCluster.Event.OperationSucceeded));
        Assert.assertEquals(KubernetesCluster.State.Alert, KubernetesCluster.State.getStateMachine().getNextState(KubernetesCluster.State.Updating,
                KubernetesCluster.Event.OperationFailed));
        Assert.assertTrue(KubernetesClusterManagerImpl.OPERATION_STATES.contains(KubernetesCluster.State.Updating));
    }

    @Test
    public void orphanedRolloutGoesToAlertAndRecountsCapacity() throws Exception {
        cluster.setState(KubernetesCluster.State.Updating);
        Mockito.when(asyncJobDao.findInstancePendingAsyncJob(ApiCommandResourceType.KubernetesCluster.toString(), CLUSTER_ID)).thenReturn(null);
        Mockito.when(kubernetesClusterDao.updateState(KubernetesCluster.State.Updating, KubernetesCluster.Event.OperationFailed,
                KubernetesCluster.State.Alert, cluster, null)).thenReturn(true);
        Mockito.doNothing().when(manager).updateKubernetesClusterCapacity(CLUSTER_ID);

        manager.recoverOrphanedOperationState(CLUSTER_ID);

        Mockito.verify(manager).updateKubernetesClusterCapacity(CLUSTER_ID);
    }

    /**
     * With no groups recorded for the type, the nodes keep theirs.
     */
    @Test
    public void nodeOutOfDateReason() {
        cluster.setWorkerNodeServiceOfferingId(7L);
        cluster.setWorkerNodeRootDiskSize(30L);
        VMInstanceVO upToDate = addVm(10L, WORKER, 7L, 30L);
        VMInstanceVO oldOffering = addVm(11L, WORKER, CLUSTER_OFFERING, 30L);
        VMInstanceVO smallDisk = addVm(12L, WORKER, 7L, 20L);
        VMInstanceVO largeDisk = addVm(13L, WORKER, 7L, 50L);
        VMInstanceVO otherGroups = addVm(14L, WORKER, 7L, 30L);
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(14L)).thenReturn(List.of(20L));
        Mockito.when(affinityGroupDao.findById(20L)).thenReturn(Mockito.mock(AffinityGroupVO.class));

        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), upToDate));
        Assert.assertEquals("its service offering differs", manager.getNodeOutOfDateReason(cluster, vmMaps.get(1), oldOffering));
        Assert.assertEquals("its root disk is smaller than 30 GB", manager.getNodeOutOfDateReason(cluster, vmMaps.get(2), smallDisk));
        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(3), largeDisk));
        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(4), otherGroups));
        Assert.assertEquals(Map.of(CONTROL, 0, WORKER, 2), manager.countOutOfDateNodes(cluster));

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(CLUSTER_ID, WORKER.name())).thenReturn(List.of(21L));
        Mockito.when(affinityGroupDao.findById(21L)).thenReturn(Mockito.mock(AffinityGroupVO.class));
        Assert.assertEquals("its affinity groups differ", manager.getNodeOutOfDateReason(cluster, vmMaps.get(4), otherGroups));
        Assert.assertEquals("its affinity groups differ", manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), upToDate));
    }

    /**
     * With only a dedication group recorded, the nodes keep their groups.
     */
    @Test
    public void explicitDedicationGroupOfTheTypeIsNotADifference() {
        VMInstanceVO vm = addVm(10L, WORKER, CLUSTER_OFFERING, null);
        AffinityGroupVO dedication = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(dedication.getType()).thenReturn("ExplicitDedication");
        Mockito.when(affinityGroupDao.findById(30L)).thenReturn(dedication);
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(CLUSTER_ID, WORKER.name())).thenReturn(List.of(30L));

        Assert.assertNull(manager.getNodeTypeWantedAffinityGroupIds(CLUSTER_ID, WORKER));
        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), vm));
    }

    @Test
    public void explicitDedicationGroupIsNotADifference() {
        VMInstanceVO vm = addVm(10L, WORKER, CLUSTER_OFFERING, null);
        AffinityGroupVO dedication = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(dedication.getType()).thenReturn("ExplicitDedication");
        Mockito.when(affinityGroupDao.findById(30L)).thenReturn(dedication);
        Mockito.when(affinityGroupVMMapDao.listAffinityGroupIdsByVmId(10L)).thenReturn(List.of(30L));

        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), vm));
        Assert.assertEquals(Set.of(30L), manager.getVmAffinityGroupIds(10L, true));
    }

    @Test
    public void capacityIsCountedFromTheOfferingsOfAllVms() {
        addVm(10L, CONTROL, 1L, null);
        addVm(11L, WORKER, 2L, null);
        addVm(12L, WORKER, 2L, null);
        vmMaps.get(2).setExternalNode(true);
        Map<Long, ServiceOfferingVO> offerings = new HashMap<>();
        for (long id : List.of(1L, 2L)) {
            ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
            Mockito.when(offering.getCpu()).thenReturn((int) id * 2);
            Mockito.when(offering.getRamSize()).thenReturn((int) id * 1024);
            offerings.put(id, offering);
        }
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenAnswer(i -> offerings.get((Long) i.getArgument(1)));
        KubernetesClusterVO update = new KubernetesClusterVO();
        Mockito.when(kubernetesClusterDao.createForUpdate(CLUSTER_ID)).thenReturn(update);

        manager.updateKubernetesClusterCapacity(CLUSTER_ID);

        Assert.assertEquals(10L, update.getCores());
        Assert.assertEquals(5120L, update.getMemory());
        Mockito.verify(kubernetesClusterDao).update(CLUSTER_ID, update);
    }

    private void mockClusterTemplateAndIso() {
        mockTemplate(4L);
        KubernetesSupportedVersionVO version = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(version.getIsoId()).thenReturn(6L);
        Mockito.when(kubernetesSupportedVersionDao.findById(5L)).thenReturn(version);
        VMTemplateVO iso = mockTemplate(6L);
        Mockito.when(iso.getFormat()).thenReturn(Storage.ImageFormat.ISO);
        Mockito.when(accountDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(com.cloud.user.AccountVO.class));
    }

    @Test
    public void updateStoresTheTemplateOfANodeType() {
        mockClusterTemplateAndIso();
        mockTemplate(40L);
        VMInstanceVO worker = addVm(10L, WORKER, CLUSTER_OFFERING, null);
        Mockito.when(worker.getTemplateId()).thenReturn(4L);

        Assert.assertTrue(manager.updateKubernetesCluster(templateCmd(false, Map.of(WORKER.name(), 40L))));

        Assert.assertEquals(Long.valueOf(40L), cluster.getWorkerNodeTemplateId());
        Assert.assertNull(cluster.getControlNodeTemplateId());
        Assert.assertEquals("its template differs", manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), worker));
    }

    /**
     * The system VM template CKS deploys new nodes from is accepted without being marked for CKS, and without access
     * checks: CKS gives the owner access to it, while a control node type still has the cluster's own template. It is
     * refused if the same request takes the cluster's own template from the control node type. A template the cluster
     * uses already is accepted as it is; another system VM template is not. A direct download template is not in the
     * zone, but has to be bypassed, as restore checks.
     */
    @Test
    public void templateValidationRefusesTemplatesTheNodesCanNotRunFrom() {
        mockClusterTemplateAndIso();
        VMTemplateVO iso = mockTemplate(41L);
        Mockito.when(iso.getFormat()).thenReturn(Storage.ImageFormat.ISO);
        VMTemplateVO inactive = mockTemplate(42L);
        Mockito.when(inactive.getState()).thenReturn(VirtualMachineTemplate.State.Inactive);
        mockTemplate(43L);
        Mockito.when(templateDataStoreDao.findByTemplateZoneReady(Mockito.eq(43L), Mockito.any())).thenReturn(null);
        VMTemplateVO otherHypervisor = mockTemplate(44L);
        Mockito.when(otherHypervisor.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.VMware);
        VMTemplateVO otherArch = mockTemplate(45L);
        Mockito.when(otherArch.getArch()).thenReturn(CPU.CPUArch.arm64);
        VMTemplateVO notForCks = mockTemplate(46L);
        Mockito.when(notForCks.isForCks()).thenReturn(false);

        for (long id : List.of(41L, 42L, 43L, 44L, 45L, 46L, 99L)) {
            Assert.assertThrows(String.valueOf(id), InvalidParameterValueException.class,
                    () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), id)), cluster));
        }
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(false, Map.of(ETCD.name(), 4L)), cluster));

        Mockito.when(notForCks.getTemplateType()).thenReturn(Storage.TemplateType.SYSTEM);
        Mockito.doReturn(notForCks).when(manager).getKubernetesServiceTemplate(Mockito.any(), Mockito.any(), Mockito.isNull(),
                Mockito.eq(KubernetesServiceHelper.KubernetesClusterNodeType.DEFAULT), Mockito.any());
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 46L)), cluster));
        cluster.setControlNodeTemplateId(4L);
        manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 46L)), cluster);
        Mockito.verify(accountManager, Mockito.never()).checkAccess(Mockito.any(Account.class), Mockito.isNull(), Mockito.eq(false), Mockito.eq(notForCks));
        cluster.setControlNodeTemplateId(4L);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.validateKubernetesClusterUpdateParameters(
                templateCmd(false, Map.of(WORKER.name(), 46L, CONTROL.name(), 46L)), cluster));
        VMTemplateVO inUse = mockTemplate(48L);
        Mockito.when(inUse.isForCks()).thenReturn(false);
        Mockito.when(inUse.getTemplateType()).thenReturn(Storage.TemplateType.ROUTING);
        cluster.setWorkerNodeTemplateId(48L);
        manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 48L)), cluster);
        VMTemplateVO otherSystem = mockTemplate(47L);
        Mockito.when(otherSystem.getTemplateType()).thenReturn(Storage.TemplateType.SYSTEM);
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 47L)), cluster));
        Mockito.when(inactive.getState()).thenReturn(VirtualMachineTemplate.State.Active);
        Mockito.when(inactive.isDirectDownload()).thenReturn(true);
        Mockito.when(templateDataStoreDao.findByTemplateZoneReady(Mockito.eq(42L), Mockito.any())).thenReturn(null);
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 42L)), cluster));
        TemplateDataStoreVO bypassed = Mockito.mock(TemplateDataStoreVO.class);
        Mockito.when(bypassed.getDownloadState()).thenReturn(com.cloud.storage.VMTemplateStorageResourceAssoc.Status.BYPASSED);
        Mockito.when(templateDataStoreDao.findByTemplate(42L, com.cloud.storage.DataStoreRole.Image)).thenReturn(bypassed);
        manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(WORKER.name(), 42L)), cluster);
    }

    @Test
    public void templateValidationChecksTheCallerAndTheOwnerCanUseTheTemplate() {
        mockClusterTemplateAndIso();
        VMTemplateVO template = mockTemplate(40L);
        Mockito.doThrow(new com.cloud.exception.PermissionDeniedException("no")).when(accountManager)
                .checkAccess(Mockito.any(Account.class), Mockito.isNull(), Mockito.eq(false), Mockito.eq(template));

        Assert.assertThrows(com.cloud.exception.PermissionDeniedException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(false, Map.of(WORKER.name(), 40L)), cluster));
    }

    /**
     * A cluster with no nodes yet gets the template its nodes are created from. Control nodes are not compared with the
     * template of their type.
     */
    @Test
    public void controlAndEtcdNodesTakeOnlyTheTemplateTheyHave() {
        mockClusterTemplateAndIso();
        mockTemplate(40L);
        manager.validateKubernetesClusterUpdateParameters(templateCmd(false, Map.of(CONTROL.name(), 40L)), cluster);

        VMInstanceVO control = addVm(10L, CONTROL, CLUSTER_OFFERING, null);
        Mockito.when(control.getTemplateId()).thenReturn(4L);
        Assert.assertThrows(InvalidParameterValueException.class,
                () -> manager.validateKubernetesClusterUpdateParameters(templateCmd(false, Map.of(CONTROL.name(), 40L)), cluster));
        manager.validateKubernetesClusterUpdateParameters(templateCmd(true, Map.of(CONTROL.name(), 4L)), cluster);

        cluster.setControlNodeTemplateId(40L);
        Assert.assertNull(manager.getNodeOutOfDateReason(cluster, vmMaps.get(0), control));
    }

    @Test
    public void cancelRefusesATemplate() {
        cluster.setState(KubernetesCluster.State.Updating);
        UpdateKubernetesClusterCmd cmd = cancelCmd();
        Mockito.when(cmd.getTemplateNodeTypeMap()).thenReturn(Map.of(WORKER.name(), 40L));
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd));
    }
}
