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

import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventVO;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterEventTypes;
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.offering.ServiceOffering;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.ssh.SshHelper;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.UserVmService;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.context.CallContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.CONTROL;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.DEFAULT;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterScaleWorkerTest {

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private ServiceOfferingDao serviceOfferingDao;
    @Mock
    private KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    @Mock
    private UserVmDao userVmDao;
    @Mock
    private NetworkDao networkDao;
    @Mock
    private AccountDao accountDao;
    @Mock
    private UserVmService userVmService;
    @Mock
    private UserVmManager userVmManager;
    @Mock
    private KubernetesClusterDao kubernetesClusterDao;
    @Mock
    private VMInstanceDao vmInstanceDao;
    @Mock
    private DataCenterDao dataCenterDao;
    @Mock
    private VMTemplateDao templateDao;

    private KubernetesClusterScaleWorker worker;
    private MockedStatic<Transaction> transactionMock;

    private static final Long defaultOfferingId = 1L;
    private static final Long workerOfferingId = 2L;

    @Before
    public void setUp() {
        worker = new KubernetesClusterScaleWorker(kubernetesCluster, clusterManager);
        worker.serviceOfferingDao = serviceOfferingDao;
        worker.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        worker.userVmDao = userVmDao;
        worker.networkDao = networkDao;
        worker.accountDao = accountDao;
    }

    @Test
    public void testScaleClusterRefusedAfterStateChangeKeepsLaunchPermission() {
        Mockito.when(kubernetesCluster.getState()).thenReturn(KubernetesCluster.State.Running);
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(new KubernetesClusterScaleWorker(kubernetesCluster,
                new java.util.HashMap<>(), 5L, null, false, null, null, clusterManager));
        Mockito.doNothing().when(spyWorker).init();
        Mockito.doNothing().when(spyWorker).validateAndSyncWorkerNodeCount();
        KubernetesClusterVO current = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(current.getState()).thenReturn(KubernetesCluster.State.Scaling);
        spyWorker.kubernetesClusterDao = Mockito.mock(KubernetesClusterDao.class);
        Mockito.when(spyWorker.kubernetesClusterDao.findById(Mockito.anyLong())).thenReturn(current);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, spyWorker::scaleCluster);

        Assert.assertTrue(e.getMessage().contains("went from Running to Scaling state"));
        Mockito.verify(spyWorker, Mockito.never()).deleteTemplateLaunchPermission();
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityAllNodesScaleSize() {
        long controlNodes = 3L;
        long etcdNodes = 2L;
        Mockito.when(kubernetesCluster.getControlNodeCount()).thenReturn(controlNodes);
        Mockito.when(kubernetesCluster.getEtcdNodeCount()).thenReturn(etcdNodes);

        ServiceOffering newOffering = Mockito.mock(ServiceOffering.class);
        int newCores = 4;
        int newMemory = 4096;
        Mockito.when(newOffering.getCpu()).thenReturn(newCores);
        Mockito.when(newOffering.getRamSize()).thenReturn(newMemory);

        long newWorkerSize = 4L;
        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(newWorkerSize, DEFAULT, newOffering);

        long expectedCores = (newCores * newWorkerSize) + (newCores * controlNodes) + (newCores * etcdNodes);
        long expectedMemory = (newMemory * newWorkerSize) + (newMemory * controlNodes) + (newMemory * etcdNodes);
        Assert.assertEquals(expectedCores, newClusterCapacity.first().longValue());
        Assert.assertEquals(expectedMemory, newClusterCapacity.second().longValue());
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityNodeTypeScaleControlOffering() {
        long controlNodes = 2L;
        Mockito.when(kubernetesCluster.getControlNodeCount()).thenReturn(controlNodes);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getControlNodeServiceOfferingId()).thenReturn(null);

        ServiceOfferingVO existingOffering = Mockito.mock(ServiceOfferingVO.class);
        int existingCores = 2;
        int existingMemory = 2048;
        Mockito.when(existingOffering.getCpu()).thenReturn(existingCores);
        Mockito.when(existingOffering.getRamSize()).thenReturn(existingMemory);
        int remainingClusterCpu = 8;
        int remainingClusterMemory = 12288;
        Mockito.when(kubernetesCluster.getCores()).thenReturn(remainingClusterCpu + (controlNodes * existingCores));
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(remainingClusterMemory + (controlNodes * existingMemory));

        Mockito.when(serviceOfferingDao.findById(1L)).thenReturn(existingOffering);

        ServiceOfferingVO newOffering = Mockito.mock(ServiceOfferingVO.class);
        int newCores = 4;
        int newMemory = 2048;
        Mockito.when(newOffering.getCpu()).thenReturn(newCores);
        Mockito.when(newOffering.getRamSize()).thenReturn(newMemory);

        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(null, CONTROL, newOffering);

        long expectedCores = remainingClusterCpu + (controlNodes * newCores);
        long expectedMemory = remainingClusterMemory + (controlNodes * newMemory);
        Assert.assertEquals(expectedCores, newClusterCapacity.first().longValue());
        Assert.assertEquals(expectedMemory, newClusterCapacity.second().longValue());
    }

    private ServiceOfferingVO mockOffering(Long offeringId, int cores, int memory) {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(offering.getCpu()).thenReturn(cores);
        Mockito.when(offering.getRamSize()).thenReturn(memory);
        Mockito.lenient().when(serviceOfferingDao.findById(offeringId)).thenReturn(offering);
        Mockito.lenient().when(serviceOfferingDao.findByIdIncludingRemoved(offeringId)).thenReturn(offering);
        return offering;
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityWorkerOfferingScaleAfterVmUpgrade() {
        long workerNodes = 3L;
        long otherNodesCores = 4L;
        long otherNodesMemory = 4096L;
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(workerNodes);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        mockOffering(workerOfferingId, 2, 2048);
        Mockito.when(kubernetesCluster.getCores()).thenReturn(otherNodesCores + workerNodes * 2);
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(otherNodesMemory + workerNodes * 2048);
        ServiceOfferingVO newOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(newOffering.getCpu()).thenReturn(4);
        Mockito.when(newOffering.getRamSize()).thenReturn(8192);

        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(null, WORKER, newOffering);

        Assert.assertEquals(otherNodesCores + workerNodes * 4, newClusterCapacity.first().longValue());
        Assert.assertEquals(otherNodesMemory + workerNodes * 8192, newClusterCapacity.second().longValue());
        Mockito.verifyNoInteractions(userVmDao);
    }

    private KubernetesClusterVmMapVO mockVmMap(long vmId, boolean externalNode) {
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.lenient().when(vmMap.getVmId()).thenReturn(vmId);
        Mockito.when(vmMap.isExternalNode()).thenReturn(externalNode);
        return vmMap;
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityWorkerOfferingScaleKeepsAddedNodes() {
        long kubernetesClusterId = 10L;
        long cksWorkers = 3L;
        long addedNodeCores = 8L;
        long addedNodeMemory = 16384L;
        long otherNodesCores = 4L;
        long otherNodesMemory = 4096L;
        Mockito.when(kubernetesCluster.getId()).thenReturn(kubernetesClusterId);
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(cksWorkers + 1);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        mockOffering(workerOfferingId, 2, 2048);
        Mockito.when(kubernetesCluster.getCores()).thenReturn(otherNodesCores + addedNodeCores + cksWorkers * 2);
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(otherNodesMemory + addedNodeMemory + cksWorkers * 2048);
        List<KubernetesClusterVmMapVO> workerVmMaps = List.of(mockVmMap(11L, false), mockVmMap(12L, false), mockVmMap(13L, false), mockVmMap(14L, true));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(kubernetesClusterId, WORKER)).thenReturn(workerVmMaps);
        ServiceOfferingVO newOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(newOffering.getCpu()).thenReturn(4);
        Mockito.when(newOffering.getRamSize()).thenReturn(8192);

        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(null, WORKER, newOffering);

        Assert.assertEquals(otherNodesCores + addedNodeCores + cksWorkers * 4, newClusterCapacity.first().longValue());
        Assert.assertEquals(otherNodesMemory + addedNodeMemory + cksWorkers * 8192, newClusterCapacity.second().longValue());
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityWorkerSizeAndOfferingKeepsAddedNodes() {
        long kubernetesClusterId = 10L;
        long cksWorkers = 2L;
        long newWorkerSize = 5L;
        long addedNodeCores = 8L;
        long addedNodeMemory = 16384L;
        Mockito.when(kubernetesCluster.getId()).thenReturn(kubernetesClusterId);
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(cksWorkers + 1);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        mockOffering(workerOfferingId, 2, 2048);
        Mockito.when(kubernetesCluster.getCores()).thenReturn(addedNodeCores + cksWorkers * 2);
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(addedNodeMemory + cksWorkers * 2048);
        List<KubernetesClusterVmMapVO> workerVmMaps = List.of(mockVmMap(11L, false), mockVmMap(12L, false), mockVmMap(14L, true));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(kubernetesClusterId, WORKER)).thenReturn(workerVmMaps);
        ServiceOfferingVO newOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(newOffering.getCpu()).thenReturn(4);
        Mockito.when(newOffering.getRamSize()).thenReturn(8192);

        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(newWorkerSize, WORKER, newOffering);

        Assert.assertEquals(addedNodeCores + (newWorkerSize - 1) * 4, newClusterCapacity.first().longValue());
        Assert.assertEquals(addedNodeMemory + (newWorkerSize - 1) * 8192, newClusterCapacity.second().longValue());
    }

    @Test
    public void testGetExistingOfferingIdForWorkerSkipsAddedNodes() {
        long kubernetesClusterId = 10L;
        Mockito.when(kubernetesCluster.getId()).thenReturn(kubernetesClusterId);
        List<KubernetesClusterVmMapVO> workerVmMaps = List.of(mockVmMap(14L, true), mockVmMap(11L, false));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(kubernetesClusterId, WORKER)).thenReturn(workerVmMaps);
        UserVmVO cksWorker = Mockito.mock(UserVmVO.class);
        Mockito.when(cksWorker.getServiceOfferingId()).thenReturn(workerOfferingId);
        Mockito.when(userVmDao.findById(11L)).thenReturn(cksWorker);

        Assert.assertEquals(workerOfferingId, worker.getExistingOfferingIdForNodeType(WORKER, kubernetesCluster));
        Mockito.verify(userVmDao, Mockito.never()).findById(14L);
    }

    @Test
    public void testGetExistingOfferingIdForWorkerWithOnlyAddedNodesUsesWorkerOffering() {
        long kubernetesClusterId = 10L;
        Mockito.when(kubernetesCluster.getId()).thenReturn(kubernetesClusterId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        List<KubernetesClusterVmMapVO> workerVmMaps = List.of(mockVmMap(14L, true));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(kubernetesClusterId, WORKER)).thenReturn(workerVmMaps);

        Assert.assertEquals(workerOfferingId, worker.getExistingOfferingIdForNodeType(WORKER, kubernetesCluster));
        Mockito.verifyNoInteractions(userVmDao);
    }

    @Test
    public void testCalculateNewClusterCountAndCapacityWorkerSizeFallsBackToClusterOffering() {
        long workerNodes = 3L;
        long newWorkerSize = 1L;
        long otherNodesCores = 4L;
        long otherNodesMemory = 4096L;
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(workerNodes);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(null);
        ServiceOfferingVO clusterOffering = mockOffering(defaultOfferingId, 2, 2048);
        Mockito.when(kubernetesCluster.getCores()).thenReturn(otherNodesCores + workerNodes * 2);
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(otherNodesMemory + workerNodes * 2048);

        Pair<Long, Long> newClusterCapacity = worker.calculateNewClusterCountAndCapacity(newWorkerSize, WORKER, clusterOffering);

        Assert.assertEquals(otherNodesCores + newWorkerSize * 2, newClusterCapacity.first().longValue());
        Assert.assertEquals(otherNodesMemory + newWorkerSize * 2048, newClusterCapacity.second().longValue());
    }

    @Test
    public void testUpdateKubernetesClusterEntryForWorkerSizeUsesWorkerOffering() {
        long workerNodes = 3L;
        long newWorkerSize = 5L;
        int workerCores = 2;
        int workerMemory = 2048;
        long otherNodesCores = 4L;
        long otherNodesMemory = 4096L;
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(workerNodes);
        Mockito.when(kubernetesCluster.getCores()).thenReturn(otherNodesCores + workerNodes * workerCores);
        Mockito.when(kubernetesCluster.getMemory()).thenReturn(otherNodesMemory + workerNodes * workerMemory);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        mockOffering(workerOfferingId, workerCores, workerMemory);

        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        KubernetesClusterVO updatedCluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.doReturn(updatedCluster).when(spyWorker).updateKubernetesClusterEntry(Mockito.anyLong(), Mockito.anyLong(),
                Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyBoolean(), Mockito.anyBoolean());

        Assert.assertSame(updatedCluster, spyWorker.updateKubernetesClusterEntryForNodeType(newWorkerSize, WORKER, null, false, false));

        long expectedCores = otherNodesCores + newWorkerSize * workerCores;
        long expectedMemory = otherNodesMemory + newWorkerSize * workerMemory;
        Mockito.verify(spyWorker).updateKubernetesClusterEntry(Mockito.eq(expectedCores), Mockito.eq(expectedMemory),
                Mockito.eq(newWorkerSize), Mockito.isNull(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.eq(WORKER),
                Mockito.eq(false), Mockito.eq(false));
    }

    @Test
    public void testValidateKubernetesClusterScaleSizeParametersPlansWithWorkerOffering() throws Exception {
        long kubernetesClusterId = 10L;
        long zoneId = 1L;
        long templateId = 3L;
        Mockito.when(kubernetesCluster.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(kubernetesCluster.getId()).thenReturn(kubernetesClusterId);
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(3L);
        Mockito.when(kubernetesCluster.getTotalNodeCount()).thenReturn(4L);
        Mockito.when(kubernetesCluster.getZoneId()).thenReturn(zoneId);
        Mockito.when(kubernetesCluster.getTemplateId()).thenReturn(templateId);
        Mockito.when(kubernetesCluster.getServiceOfferingId()).thenReturn(defaultOfferingId);
        Mockito.when(kubernetesCluster.getWorkerNodeServiceOfferingId()).thenReturn(workerOfferingId);
        ServiceOfferingVO workerOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(workerOfferingId)).thenReturn(workerOffering);
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(dataCenterDao.findById(zoneId)).thenReturn(zone);
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.when(template.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(templateDao.findById(templateId)).thenReturn(template);
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(kubernetesClusterId)).thenReturn(List.of(vmMap, vmMap, vmMap, vmMap));

        KubernetesClusterScaleWorker sizeWorker = new KubernetesClusterScaleWorker(kubernetesCluster, new HashMap<>(), 5L, null, null, null, null, clusterManager);
        sizeWorker.serviceOfferingDao = serviceOfferingDao;
        sizeWorker.dataCenterDao = dataCenterDao;
        sizeWorker.templateDao = templateDao;
        sizeWorker.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        ReflectionTestUtils.setField(sizeWorker, "network", Mockito.mock(Network.class));
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(sizeWorker);
        Mockito.doReturn(null).when(spyWorker).plan(Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any());

        spyWorker.validateKubernetesClusterScaleSizeParameters();

        Mockito.verify(spyWorker).plan(Mockito.eq(2L), Mockito.eq(zone), Mockito.eq(workerOffering), Mockito.any(),
                Mockito.any(), Mockito.eq(Hypervisor.HypervisorType.KVM), Mockito.any());
    }

    @Test
    public void testGetWorkerNodesToRemoveForDownsize_singleRemoval() {
        KubernetesCluster kubernetesCluster = Mockito.mock(KubernetesCluster.class);
        KubernetesClusterManagerImpl clusterManager = Mockito.mock(KubernetesClusterManagerImpl.class);
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(kubernetesCluster, new java.util.HashMap<>(), 2L, null, false, null, null, clusterManager);
        worker.vmInstanceDao = vmInstanceDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);

        KubernetesClusterVmMapVO vm1 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm1.isExternalNode()).thenReturn(false);
        Mockito.when(vm1.isControlNode()).thenReturn(false);
        Mockito.when(vm1.isEtcdNode()).thenReturn(false);

        KubernetesClusterVmMapVO vm2 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm2.isExternalNode()).thenReturn(false);
        Mockito.when(vm2.isControlNode()).thenReturn(false);
        Mockito.when(vm2.isEtcdNode()).thenReturn(false);

        KubernetesClusterVmMapVO vm3 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm3.isExternalNode()).thenReturn(false);
        Mockito.when(vm3.isControlNode()).thenReturn(false);
        Mockito.when(vm3.isEtcdNode()).thenReturn(false);

        Mockito.doReturn(Arrays.asList(vm1, vm2, vm3)).when(spyWorker).getKubernetesClusterVMMaps();

        List<KubernetesClusterVmMapVO> toRemove = spyWorker.getWorkerNodesToRemove();

        Assert.assertEquals(1, toRemove.size());
        Assert.assertSame(vm3, toRemove.get(0));
    }

    @Test
    public void testGetWorkerNodesToRemoveForDownsize_noRemoval() {
        KubernetesCluster kubernetesCluster = Mockito.mock(KubernetesCluster.class);

        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(kubernetesCluster, new java.util.HashMap<>(), 3L, null, false, null, null, clusterManager);
        worker.vmInstanceDao = vmInstanceDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);

        KubernetesClusterVmMapVO vm1 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm1.isExternalNode()).thenReturn(false);
        Mockito.when(vm1.isControlNode()).thenReturn(false);
        Mockito.when(vm1.isEtcdNode()).thenReturn(false);

        KubernetesClusterVmMapVO vm2 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm2.isExternalNode()).thenReturn(false);
        Mockito.when(vm2.isControlNode()).thenReturn(false);
        Mockito.when(vm2.isEtcdNode()).thenReturn(false);

        KubernetesClusterVmMapVO vm3 = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm3.isExternalNode()).thenReturn(false);
        Mockito.when(vm3.isControlNode()).thenReturn(false);
        Mockito.when(vm3.isEtcdNode()).thenReturn(false);

        Mockito.doReturn(Arrays.asList(vm1, vm2, vm3)).when(spyWorker).getKubernetesClusterVMMaps();

        List<KubernetesClusterVmMapVO> toRemove = spyWorker.getWorkerNodesToRemove();

        Assert.assertTrue(toRemove.isEmpty());
    }

    private KubernetesClusterVmMapVO mockWorkerVmMap(boolean external) {
        KubernetesClusterVmMapVO vm = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(vm.isExternalNode()).thenReturn(external);
        Mockito.lenient().when(vm.isControlNode()).thenReturn(false);
        Mockito.lenient().when(vm.isEtcdNode()).thenReturn(false);
        return vm;
    }

    private List<KubernetesClusterVmMapVO> getWorkerNodesToRemoveWithAddedNodes(long controlNodeCount, long newSize, List<KubernetesClusterVmMapVO> vmMaps) {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getControlNodeCount()).thenReturn(controlNodeCount);
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(cluster, new java.util.HashMap<>(), newSize, null, false, null, null, clusterManager);
        worker.vmInstanceDao = vmInstanceDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.doReturn(vmMaps).when(spyWorker).getKubernetesClusterVMMaps();
        return spyWorker.getWorkerNodesToRemove();
    }

    @Test
    public void testGetWorkerNodesToRemoveForDownsizeWithAddedNodes() {
        KubernetesClusterVmMapVO control = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(control.isExternalNode()).thenReturn(false);
        Mockito.when(control.isControlNode()).thenReturn(true);
        KubernetesClusterVmMapVO vm1 = mockWorkerVmMap(false);
        KubernetesClusterVmMapVO added1 = mockWorkerVmMap(true);
        KubernetesClusterVmMapVO added2 = mockWorkerVmMap(true);
        KubernetesClusterVmMapVO vm2 = mockWorkerVmMap(false);
        KubernetesClusterVmMapVO vm3 = mockWorkerVmMap(false);
        KubernetesClusterVmMapVO vm4 = mockWorkerVmMap(false);
        List<KubernetesClusterVmMapVO> vmMaps = Arrays.asList(control, vm1, added1, added2, vm2, vm3, vm4);

        List<KubernetesClusterVmMapVO> toRemove = getWorkerNodesToRemoveWithAddedNodes(1L, 5L, vmMaps);
        Assert.assertEquals(List.of(vm4), toRemove);

        toRemove = getWorkerNodesToRemoveWithAddedNodes(1L, 2L, vmMaps);
        Assert.assertEquals(Arrays.asList(vm1, vm2, vm3, vm4), toRemove);
    }

    private KubernetesClusterVmMapVO mockNodeVmMap(long vmId, boolean control, boolean etcd, boolean external) {
        KubernetesClusterVmMapVO vm = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.lenient().when(vm.getVmId()).thenReturn(vmId);
        Mockito.lenient().when(vm.isControlNode()).thenReturn(control);
        Mockito.lenient().when(vm.isEtcdNode()).thenReturn(etcd);
        Mockito.lenient().when(vm.isExternalNode()).thenReturn(external);
        return vm;
    }

    /** 1 control, 1 etcd, 3 CKS-created workers (ids 3-5) and 2 added nodes (ids 6-7). */
    private KubernetesClusterScaleWorker mockSyncWorker(long storedNodeCount, Long newSize, List<Long> removeNodeIds) {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.lenient().when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getNodeCount()).thenReturn(storedNodeCount);
        Mockito.lenient().when(cluster.getControlNodeCount()).thenReturn(1L);
        Mockito.lenient().when(cluster.getEtcdNodeCount()).thenReturn(1L);
        Mockito.lenient().when(cluster.getState()).thenReturn(KubernetesCluster.State.Running);
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(cluster, new java.util.HashMap<>(), newSize, removeNodeIds, false, null, null, clusterManager);
        worker.kubernetesClusterDao = Mockito.mock(KubernetesClusterDao.class);
        worker.serviceOfferingDao = serviceOfferingDao;
        worker.userVmDao = userVmDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.doReturn(Arrays.asList(mockNodeVmMap(1L, true, false, false), mockNodeVmMap(2L, false, true, false),
                mockNodeVmMap(3L, false, false, false), mockNodeVmMap(4L, false, false, false), mockNodeVmMap(5L, false, false, false),
                mockNodeVmMap(6L, false, false, true), mockNodeVmMap(7L, false, false, true))).when(spyWorker).getKubernetesClusterVMMaps();
        return spyWorker;
    }

    /**
     * Control: 4 vCPU / 4 GB, etcd: 2 / 2 GB, CKS workers: 2 / 2 GB each, added nodes: 8 / 8 GB each. VM 7 has a
     * custom offering, sized by the VM's details.
     */
    private void mockClusterVmOfferings(long lastVmId) {
        for (long vmId = 1; vmId <= lastVmId; vmId++) {
            int cpu = vmId == 1 ? 4 : vmId == 2 ? 2 : vmId <= 5 ? 2 : 8;
            UserVmVO userVm = Mockito.mock(UserVmVO.class);
            Mockito.when(userVm.getId()).thenReturn(vmId);
            Mockito.when(userVm.getServiceOfferingId()).thenReturn(100 + vmId);
            Mockito.when(userVmDao.findById(vmId)).thenReturn(userVm);
            ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
            Mockito.when(offering.getCpu()).thenReturn(cpu);
            Mockito.when(offering.getRamSize()).thenReturn(cpu * 1024);
            if (vmId == 7) {
                ServiceOfferingVO customOffering = Mockito.mock(ServiceOfferingVO.class);
                Mockito.when(customOffering.isDynamic()).thenReturn(true);
                Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(100 + vmId)).thenReturn(customOffering);
                Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(vmId, 100 + vmId)).thenReturn(offering);
            } else {
                Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(100 + vmId)).thenReturn(offering);
            }
        }
    }

    private KubernetesClusterVO mockClusterVO(KubernetesClusterScaleWorker worker) {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.lenient().when(clusterVO.getId()).thenReturn(1L);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(worker.kubernetesClusterDao.lockRow(1L, true)).thenReturn(clusterVO);
        transactionMock = Mockito.mockStatic(Transaction.class);
        transactionMock.when(() -> Transaction.execute(Mockito.any(TransactionCallback.class))).thenAnswer(invocation ->
                ((TransactionCallback<?>) invocation.getArgument(0)).doInTransaction(null));
        return clusterVO;
    }

    @After
    public void closeTransactionMock() {
        if (transactionMock != null) {
            transactionMock.close();
    }
    }

    private KubernetesClusterVmMapVO mockVmMap(long id, long vmId, boolean control, boolean etcd) {
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.lenient().when(vmMap.getId()).thenReturn(id);
        Mockito.lenient().when(vmMap.getVmId()).thenReturn(vmId);
        Mockito.lenient().when(vmMap.isControlNode()).thenReturn(control);
        Mockito.lenient().when(vmMap.isEtcdNode()).thenReturn(etcd);
        return vmMap;
    }

    private static Date settledAt() {
        return new Date(System.currentTimeMillis() - 2 * KubernetesClusterScaleWorker.INTERRUPTED_SCALE_UP_VM_WAIT_MS);
    }

    private UserVmVO mockVm(long id, String hostName, VirtualMachine.State state) {
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.lenient().when(vm.getId()).thenReturn(id);
        Mockito.lenient().when(vm.getHostName()).thenReturn(hostName);
        Mockito.lenient().when(vm.getState()).thenReturn(state);
        Mockito.lenient().when(vm.getUpdateTime()).thenReturn(settledAt());
        Mockito.lenient().when(vm.getCreated()).thenReturn(settledAt());
        Mockito.lenient().when(userVmDao.findById(id)).thenReturn(vm);
        return vm;
    }

    /**
     * A cluster of size 1 with one control node, one etcd node, the original worker and a worker added by a scale-up,
     * listed out of order. The control and etcd maps have the highest ids: they would be taken as the newest if they
     * were counted as workers.
     */
    private KubernetesClusterScaleWorker mockInterruptedScaleUp(VirtualMachine.State addedState) throws Exception {
        Mockito.lenient().when(kubernetesCluster.getNodeCount()).thenReturn(1L);
        Mockito.lenient().when(kubernetesCluster.getTotalNodeCount()).thenReturn(3L);
        Mockito.lenient().when(kubernetesCluster.getId()).thenReturn(1L);
        List<KubernetesClusterVmMapVO> maps = new ArrayList<>(Arrays.asList(mockVmMap(3L, 30L, false, false),
                mockVmMap(2L, 20L, false, false), mockVmMap(9L, 90L, true, false), mockVmMap(8L, 80L, false, true)));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(1L)).thenReturn(maps);
        mockVm(20L, "c-node-a", VirtualMachine.State.Running);
        mockVm(30L, "c-node-B", addedState);
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.lenient().doReturn(null).when(spyWorker).getManagementServerSshPublicKeyFile();
        Mockito.lenient().doNothing().when(spyWorker).reportInterruptedScaleUp(Mockito.anyString());
        Mockito.lenient().doNothing().when(spyWorker).provisionMissingNodeSshRules(Mockito.anyList());
        Mockito.lenient().doNothing().when(spyWorker).detachIsoKubernetesVMs(Mockito.anyList());
        Mockito.lenient().doReturn(null).when(spyWorker).getNodeSshIp();
        return spyWorker;
    }

    private KubernetesClusterVO mockSizeUpdate(KubernetesClusterScaleWorker spyWorker) {
        KubernetesClusterVO updated = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(updated.getNodeCount()).thenReturn(2L);
        Mockito.doReturn(null).when(spyWorker).getServiceOfferingForNodeTypeOnCluster(Mockito.any(), Mockito.any());
        Mockito.doReturn(new Pair<>(4L, 4096L)).when(spyWorker).calculateNewClusterCountAndCapacity(Mockito.eq(2L), Mockito.any(), Mockito.any());
        Mockito.doReturn(updated).when(spyWorker).updateKubernetesClusterEntry(Mockito.eq(4L), Mockito.eq(4096L), Mockito.eq(2L), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        return updated;
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpRemovesNewestWorkerWithoutNode() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();
        Mockito.doReturn(true).when(spyWorker).destroyAndExpungeVm(Mockito.any());

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker).destroyAndExpungeVm(userVmDao.findById(30L));
        Mockito.verify(spyWorker, Mockito.times(1)).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao).expunge(3L);
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.times(1)).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).provisionMissingNodeSshRules(Mockito.anyList());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("Removed worker VMs c-node-B"));
    }

    /**
     * The removed worker's SSH rules are listed before its VM is expunged, then revoked with the firewall rule for
     * exactly their port, and the range firewall rule is shrunk after the remaining nodes' rules are provisioned.
     */
    @Test
    public void removeWorkersOfInterruptedScaleUpRevokesSshRulesOfRemovedWorker() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        NetworkVO isolatedNetwork = Mockito.mock(NetworkVO.class);
        Mockito.when(isolatedNetwork.getVpcId()).thenReturn(null);
        Mockito.when(networkDao.findById(Mockito.anyLong())).thenReturn(isolatedNetwork);
        IpAddress sshIp = Mockito.mock(IpAddress.class);
        Mockito.doReturn(sshIp).when(spyWorker).getNodeSshIp();
        PortForwardingRuleVO addedRule = Mockito.mock(PortForwardingRuleVO.class);
        Mockito.doReturn(List.of(addedRule)).when(spyWorker).listNodeSshPortForwardingRules(sshIp, 30L);
        Mockito.doReturn(true).when(spyWorker).removeNodeSshRules(sshIp, List.of(addedRule), true);
        Mockito.doNothing().when(spyWorker).shrinkNodeSshFirewallRule(sshIp);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();
        Mockito.doReturn(true).when(spyWorker).destroyAndExpungeVm(Mockito.any());

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        InOrder inOrder = Mockito.inOrder(spyWorker);
        inOrder.verify(spyWorker).listNodeSshPortForwardingRules(sshIp, 30L);
        inOrder.verify(spyWorker).destroyAndExpungeVm(userVmDao.findById(30L));
        inOrder.verify(spyWorker).removeNodeSshRules(sshIp, List.of(addedRule), true);
        inOrder.verify(spyWorker).provisionMissingNodeSshRules(Mockito.anyList());
        inOrder.verify(spyWorker).shrinkNodeSshFirewallRule(sshIp);
        Mockito.verify(spyWorker, Mockito.never()).listNodeSshPortForwardingRules(sshIp, 20L);
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpKeepsSshRulesOfAdoptedWorker() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        IpAddress sshIp = Mockito.mock(IpAddress.class);
        Mockito.doReturn(sshIp).when(spyWorker).getNodeSshIp();
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true, "c-node-b", true)).when(spyWorker).getKubernetesNodes();
        mockSizeUpdate(spyWorker);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).removeNodeSshRules(Mockito.any(), Mockito.anyList(), Mockito.anyBoolean());
        Mockito.verify(spyWorker, Mockito.never()).shrinkNodeSshFirewallRule(Mockito.any());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpCountsReadyNodeInSize() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true, "c-node-b", true)).when(spyWorker).getKubernetesNodes();
        mockSizeUpdate(spyWorker);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).updateKubernetesClusterEntry(Mockito.eq(4L), Mockito.eq(4096L), Mockito.eq(2L), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.verify(spyWorker).detachIsoKubernetesVMs(List.of(userVmDao.findById(30L)));
        Mockito.verify(spyWorker).provisionMissingNodeSshRules(Mockito.anyList());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("Counted worker VMs c-node-B"));
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpCountsNodeInDomain() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(Map.of("c-control.cs.local", true, "c-node-a.cs.local", true, "c-node-b.cs.local", true)).when(spyWorker).getKubernetesNodes();
        mockSizeUpdate(spyWorker);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpCountsNodeThatIsNotReadyAndReportsIt() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true, "c-node-b", false)).when(spyWorker).getKubernetesNodes();
        mockSizeUpdate(spyWorker);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("Nodes c-node-B are not Ready"));
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpKeepsWorkerThatCouldNotBeRemoved() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();
        Mockito.doReturn(false).when(spyWorker).destroyAndExpungeVm(Mockito.any());

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("could not be removed"));
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpRemovesNothingWhenNodesCannotBeListed() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.doReturn(null).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("could not be listed"));
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpWaitsForNodesWhileWorkerSettles() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.when(userVmDao.findById(30L).getUpdateTime()).thenReturn(new Date());
        Mockito.when(userVmDao.findById(30L).getCreated()).thenReturn(new Date());
        Mockito.doReturn(null).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.WAIT, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).reportInterruptedScaleUp(Mockito.anyString());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpWaitsWhileWorkerStarts() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Starting);
        Mockito.when(userVmDao.findById(30L).getUpdateTime()).thenReturn(new Date());
        Mockito.when(userVmDao.findById(30L).getCreated()).thenReturn(new Date());
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.WAIT, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpWaitsForRunningWorkerToJoin() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.when(userVmDao.findById(30L).getUpdateTime()).thenReturn(new Date());
        Mockito.when(userVmDao.findById(30L).getCreated()).thenReturn(new Date());
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true, "c-node-b", false)).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.WAIT, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(spyWorker, Mockito.never()).updateKubernetesClusterEntry(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpGivesUpOnWorkerStuckChangingState() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Expunging);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpDropsMapOfVmAlreadyGone() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.when(userVmDao.findById(30L)).thenReturn(null);
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao).expunge(3L);
        Mockito.verify(spyWorker).provisionMissingNodeSshRules(Mockito.anyList());
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpReportsVmsBeyondCountsThatAreNotWorkers() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.when(kubernetesCluster.getTotalNodeCount()).thenReturn(1L);
        List<KubernetesClusterVmMapVO> maps = Arrays.asList(mockVmMap(9L, 90L, true, false), mockVmMap(8L, 80L, false, true));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(1L)).thenReturn(maps);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).getKubernetesNodes();
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("none of them a worker"));
    }

    /**
     * Three VMs beyond the counts and two workers: one of them is not a worker, so the original worker would be taken
     * as added by the scale-up.
     */
    @Test
    public void removeWorkersOfInterruptedScaleUpChangesNothingWhenVmsBeyondCountsOutnumberWorkers() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        Mockito.when(kubernetesCluster.getTotalNodeCount()).thenReturn(1L);

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.LEFT_OVER, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).getKubernetesNodes();
        Mockito.verify(spyWorker, Mockito.never()).destroyAndExpungeVm(Mockito.any());
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(Mockito.anyLong());
        Mockito.verify(spyWorker).reportInterruptedScaleUp(Mockito.contains("more than its 2 workers"));
    }

    @Test
    public void removeWorkersOfInterruptedScaleUpStopsWaitingForWorkerOlderThanScaleTimeout() throws Exception {
        KubernetesClusterScaleWorker spyWorker = mockInterruptedScaleUp(VirtualMachine.State.Running);
        UserVmVO added = userVmDao.findById(30L);
        Mockito.when(added.getUpdateTime()).thenReturn(new Date());
        Mockito.when(added.getCreated()).thenReturn(new Date(0));
        Mockito.doReturn(Map.of("c-control", true, "c-node-a", true)).when(spyWorker).getKubernetesNodes();
        Mockito.doReturn(true).when(spyWorker).destroyAndExpungeVm(Mockito.any());

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker).destroyAndExpungeVm(added);
    }

    /**
     * An old cluster whose control node map is not marked is counted by number: nothing is beyond the counts.
     */
    @Test
    public void removeWorkersOfInterruptedScaleUpDoesNothingWithinCounts() {
        Mockito.when(kubernetesCluster.getTotalNodeCount()).thenReturn(3L);
        Mockito.when(kubernetesCluster.getId()).thenReturn(1L);
        List<KubernetesClusterVmMapVO> maps = Arrays.asList(mockVmMap(1L, 10L, false, false), mockVmMap(2L, 20L, false, false),
                mockVmMap(3L, 30L, false, false));
        Mockito.when(kubernetesClusterVmMapDao.listByClusterId(1L)).thenReturn(maps);
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.doReturn(null).when(spyWorker).getManagementServerSshPublicKeyFile();

        Assert.assertEquals(KubernetesClusterScaleWorker.InterruptedScaleUpCleanup.DONE, spyWorker.removeWorkersOfInterruptedScaleUp());

        Mockito.verify(spyWorker, Mockito.never()).getKubernetesNodes();
        Mockito.verifyNoInteractions(userVmDao);
    }

    private Map<String, Boolean> listNodes(Pair<Boolean, String> result) {
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.doReturn(new Pair<>("10.0.0.1", 2222)).when(spyWorker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn("cloud").when(spyWorker).getControlNodeLoginUser();
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(result);
            return spyWorker.getKubernetesNodes();
        }
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountRefusedOnceAnotherOperationStarted() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 3L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Scaling);
        mockClusterVmOfferings(7);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, worker::validateAndSyncWorkerNodeCount);

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("it went from Running to Scaling state after the request was accepted"));
        Mockito.verify(clusterVO, Mockito.never()).setNodeCount(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
        Mockito.verify(worker, Mockito.never()).deleteTemplateLaunchPermission();
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountRefusedWhenNodesChangedBeforeTheLock() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 3L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        mockClusterVmOfferings(7);
        List<KubernetesClusterVmMapVO> before = worker.getKubernetesClusterVMMaps();
        Mockito.doReturn(before, before.subList(0, 6)).when(worker).getKubernetesClusterVMMaps();

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, worker::validateAndSyncWorkerNodeCount);

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("its nodes changed after the request was accepted"));
        Mockito.verify(clusterVO, Mockito.never()).setNodeCount(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    /** Covers both drift shapes: the stored cores and memory are never read, they are recomputed from the VMs. */
    @Test
    public void testValidateAndSyncWorkerNodeCountCorrectsDriftedSize() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 5L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        mockClusterVmOfferings(7);

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO).setCores(28L);
        Mockito.verify(clusterVO).setMemory(28672L);
        Mockito.verify(clusterVO, Mockito.never()).getCores();
        Mockito.verify(clusterVO, Mockito.never()).getMemory();
        Mockito.verify(worker.kubernetesClusterDao).update(1L, clusterVO);
        Assert.assertSame(clusterVO, ReflectionTestUtils.getField(worker, "kubernetesCluster"));
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountMissingOfferingKeepsCapacity() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 5L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        UserVmVO userVm = Mockito.mock(UserVmVO.class);
        Mockito.when(userVm.getServiceOfferingId()).thenReturn(101L);
        Mockito.when(userVmDao.findById(1L)).thenReturn(userVm);

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(serviceOfferingDao, Mockito.never()).findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong());
        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO, Mockito.never()).setCores(Mockito.anyLong());
        Mockito.verify(clusterVO, Mockito.never()).setMemory(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao).update(1L, clusterVO);
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountMissingVmKeepsCapacity() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 5L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        Mockito.when(userVmDao.findById(Mockito.anyLong())).thenReturn(null);

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO, Mockito.never()).setCores(Mockito.anyLong());
        Mockito.verify(clusterVO, Mockito.never()).setMemory(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao).update(1L, clusterVO);
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountCustomOfferingWithoutDetailsKeepsCapacity() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 5L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        UserVmVO userVm = Mockito.mock(UserVmVO.class);
        Mockito.when(userVm.getId()).thenReturn(1L);
        Mockito.when(userVm.getServiceOfferingId()).thenReturn(101L);
        Mockito.when(userVmDao.findById(1L)).thenReturn(userVm);
        ServiceOfferingVO customOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(customOffering.isDynamic()).thenReturn(true);
        Mockito.when(customOffering.getCpu()).thenReturn(null);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(101L)).thenReturn(customOffering);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(1L, 101L)).thenReturn(customOffering);

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO, Mockito.never()).setCores(Mockito.anyLong());
        Mockito.verify(clusterVO, Mockito.never()).setMemory(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao).update(1L, clusterVO);
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountInvalidCustomDetailsKeepsCapacity() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 5L, null);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        UserVmVO userVm = Mockito.mock(UserVmVO.class);
        Mockito.when(userVm.getId()).thenReturn(1L);
        Mockito.when(userVm.getServiceOfferingId()).thenReturn(101L);
        Mockito.when(userVmDao.findById(1L)).thenReturn(userVm);
        ServiceOfferingVO customOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(customOffering.isDynamic()).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(101L)).thenReturn(customOffering);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(1L, 101L)).thenThrow(new NumberFormatException());

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO, Mockito.never()).setCores(Mockito.anyLong());
        Mockito.verify(clusterVO, Mockito.never()).setMemory(Mockito.anyLong());
        Mockito.verify(worker.kubernetesClusterDao).update(1L, clusterVO);
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountStoredSizePassedBack() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 3L, null);
        mockClusterVO(worker);
        mockClusterVmOfferings(7);
        worker.validateAndSyncWorkerNodeCount();
        Assert.assertEquals(5L, ReflectionTestUtils.getField(worker, "clusterSize"));
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountCorrectsControlAndEtcdCounts() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(4L, 4L, null);
        Mockito.when(worker.kubernetesCluster.getControlNodeCount()).thenReturn(2L);
        Mockito.when(worker.kubernetesCluster.getEtcdNodeCount()).thenReturn(2L);
        KubernetesClusterVO clusterVO = mockClusterVO(worker);
        mockClusterVmOfferings(7);

        worker.validateAndSyncWorkerNodeCount();

        Mockito.verify(clusterVO).setControlNodeCount(1L);
        Mockito.verify(clusterVO).setEtcdNodeCount(1L);
        Mockito.verify(clusterVO).setNodeCount(5L);
        Mockito.verify(clusterVO).setCores(28L);
        Mockito.verify(clusterVO).setMemory(28672L);
        Assert.assertEquals(5L, ReflectionTestUtils.getField(worker, "clusterSize"));
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountWithoutControlNodeFlags() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 3L, null);
        Mockito.doReturn(Arrays.asList(mockNodeVmMap(1L, false, false, false), mockNodeVmMap(2L, false, true, false),
                mockNodeVmMap(3L, false, false, false), mockNodeVmMap(4L, false, false, false), mockNodeVmMap(5L, false, false, false),
                mockNodeVmMap(6L, false, false, true), mockNodeVmMap(7L, false, false, true))).when(worker).getKubernetesClusterVMMaps();
        worker.validateAndSyncWorkerNodeCount();
        Mockito.verify(worker.kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
        Assert.assertEquals(3L, ReflectionTestUtils.getField(worker, "clusterSize"));
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountNoDrift() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(5L, null, List.of(4L));
        worker.validateAndSyncWorkerNodeCount();
        Mockito.verify(worker.kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
        Mockito.verify(userVmDao, Mockito.never()).findById(Mockito.anyLong());
        Assert.assertEquals(4L, ReflectionTestUtils.getField(worker, "clusterSize"));
    }

    private void assertValidateAndSyncFails(KubernetesClusterScaleWorker worker, String message) {
        try {
            worker.validateAndSyncWorkerNodeCount();
            Assert.fail("Expected the scale request to be rejected");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains(message));
        }
        Mockito.verify(worker.kubernetesClusterDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountDriftedNewSize() {
        assertValidateAndSyncFails(mockSyncWorker(3L, 4L, null), "records size 3 but has 5 worker nodes");
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountNoWorkerNodes() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, 3L, null);
        Mockito.doReturn(Arrays.asList(mockNodeVmMap(1L, true, false, false), mockNodeVmMap(2L, false, true, false))).when(worker).getKubernetesClusterVMMaps();
        assertValidateAndSyncFails(worker, "it has no worker nodes");
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountBelowAddedNodes() {
        assertValidateAndSyncFails(mockSyncWorker(5L, 1L, null), "size 1 is below the 2 nodes added");
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountRejectsRemovingAllNodes() {
        KubernetesClusterScaleWorker worker = mockSyncWorker(5L, null, List.of(3L, 4L, 5L));
        Mockito.doReturn(Arrays.asList(mockNodeVmMap(1L, true, false, false), mockNodeVmMap(3L, false, false, false),
                mockNodeVmMap(4L, false, false, false), mockNodeVmMap(5L, false, false, false))).when(worker).getKubernetesClusterVMMaps();
        assertValidateAndSyncFails(worker, "can not remove all nodes");
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountRejectsNonWorkerNodeIds() {
        for (long nodeId : List.of(1L, 2L, 6L, 99L)) {
            assertValidateAndSyncFails(mockSyncWorker(5L, null, List.of(3L, nodeId)), "only CKS-created worker nodes of the cluster can be removed");
        }
    }

    private KubernetesClusterScaleWorker mockSyncWorkerWithoutControlNodeFlags(List<Long> removeNodeIds) {
        KubernetesClusterScaleWorker worker = mockSyncWorker(3L, null, removeNodeIds);
        Mockito.doReturn(Arrays.asList(mockNodeVmMap(1L, false, false, false), mockNodeVmMap(2L, false, true, false),
                mockNodeVmMap(3L, false, false, false), mockNodeVmMap(4L, false, false, false), mockNodeVmMap(5L, false, false, false),
                mockNodeVmMap(6L, false, false, true), mockNodeVmMap(7L, false, false, true))).when(worker).getKubernetesClusterVMMaps();
        return worker;
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountWithoutControlNodeFlagsRejectsControlNodeId() {
        assertValidateAndSyncFails(mockSyncWorkerWithoutControlNodeFlags(List.of(1L)), "only CKS-created worker nodes of the cluster can be removed");
    }

    @Test
    public void testValidateAndSyncWorkerNodeCountWithoutControlNodeFlagsAllowsWorkerNodeId() {
        KubernetesClusterScaleWorker worker = mockSyncWorkerWithoutControlNodeFlags(List.of(3L));
        worker.validateAndSyncWorkerNodeCount();
        Assert.assertEquals(2L, ReflectionTestUtils.getField(worker, "clusterSize"));
    }

    @Test
    public void testGetWorkerNodesToRemoveWithoutControlNodeFlags() {
        KubernetesClusterVmMapVO unflaggedControl = mockWorkerVmMap(false);
        KubernetesClusterVmMapVO vm1 = mockWorkerVmMap(false);
        List<KubernetesClusterVmMapVO> vmMaps = Arrays.asList(unflaggedControl, vm1, mockWorkerVmMap(true), mockWorkerVmMap(true));
        Assert.assertEquals(List.of(vm1), getWorkerNodesToRemoveWithAddedNodes(1L, 2L, vmMaps));
    }

    @Test
    public void testGetWorkerNodesToRemoveForUpsizeWithAddedNodes() {
        List<KubernetesClusterVmMapVO> vmMaps = Arrays.asList(mockWorkerVmMap(false), mockWorkerVmMap(true), mockWorkerVmMap(true), mockWorkerVmMap(false));
        Assert.assertTrue(getWorkerNodesToRemoveWithAddedNodes(0L, 4L, vmMaps).isEmpty());
        Assert.assertTrue(getWorkerNodesToRemoveWithAddedNodes(0L, 6L, vmMaps).isEmpty());
    }

    @Test
    public void getKubernetesNodesReadsReadiness() {
        Assert.assertEquals(Map.of("c-control", true, "c-node-a", false, "c-node-b", false),
                listNodes(new Pair<>(true, "c-control True\nc-node-a Unknown\nc-node-b \n")));
    }

    @Test
    public void getKubernetesNodesIsNullWhenKubectlFails() {
        Assert.assertNull(listNodes(new Pair<>(false, "The connection to the server was refused")));
    }

    @Test
    public void getKubernetesNodesIsNullWhenNoNodeIsListed() {
        Assert.assertNull(listNodes(new Pair<>(true, "")));
    }

    private KubernetesClusterVmMapVO mockWorkerVmMap(long vmId, VirtualMachine.State state) {
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.lenient().when(vmMap.isExternalNode()).thenReturn(false);
        Mockito.lenient().when(vmMap.isControlNode()).thenReturn(false);
        Mockito.lenient().when(vmMap.isEtcdNode()).thenReturn(false);
        Mockito.lenient().when(vmMap.getVmId()).thenReturn(vmId);
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vm.getState()).thenReturn(state);
        Mockito.lenient().when(vmInstanceDao.findById(vmId)).thenReturn(vm);
        return vmMap;
    }

    @Test
    public void testGetWorkerNodesToRemovePrefersNodesDown() {
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(kubernetesCluster, new java.util.HashMap<>(), 2L, null, false, null, null, clusterManager);
        worker.vmInstanceDao = vmInstanceDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);

        KubernetesClusterVmMapVO vm1 = mockWorkerVmMap(1L, VirtualMachine.State.Running);
        KubernetesClusterVmMapVO vm2 = mockWorkerVmMap(2L, VirtualMachine.State.Stopped);
        KubernetesClusterVmMapVO vm3 = mockWorkerVmMap(3L, VirtualMachine.State.Running);
        KubernetesClusterVmMapVO vm4 = mockWorkerVmMap(4L, VirtualMachine.State.Running);
        Mockito.doReturn(Arrays.asList(vm1, vm2, vm3, vm4)).when(spyWorker).getKubernetesClusterVMMaps();

        List<KubernetesClusterVmMapVO> toRemove = spyWorker.getWorkerNodesToRemove();

        Assert.assertEquals(2, toRemove.size());
        Assert.assertTrue(toRemove.contains(vm2));
        Assert.assertTrue(toRemove.contains(vm4));
    }

    @Test
    public void testGetDownNodeCountIgnoresEtcdNodes() {
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(kubernetesCluster, new java.util.HashMap<>(), 2L, null, false, null, null, clusterManager);
        worker.vmInstanceDao = vmInstanceDao;
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);

        KubernetesClusterVmMapVO running = mockWorkerVmMap(1L, VirtualMachine.State.Running);
        KubernetesClusterVmMapVO stopped = mockWorkerVmMap(2L, VirtualMachine.State.Stopped);
        KubernetesClusterVmMapVO etcd = mockWorkerVmMap(3L, VirtualMachine.State.Stopped);
        Mockito.when(etcd.isEtcdNode()).thenReturn(true);
        Mockito.doReturn(Arrays.asList(running, stopped, etcd)).when(spyWorker).getKubernetesClusterVMMaps();

        Assert.assertEquals(1L, spyWorker.getDownNodeCount(Collections.emptySet()));
        Assert.assertEquals(0L, spyWorker.getDownNodeCount(Set.of(2L)));
    }

    @Test
    public void testIsVmDown() {
        Assert.assertTrue(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Stopped));
        Assert.assertTrue(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Shutdown));
        Assert.assertTrue(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Error));
        Assert.assertTrue(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Destroyed));
        Assert.assertTrue(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Expunging));
        Assert.assertFalse(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Running));
        Assert.assertFalse(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Migrating));
        Assert.assertFalse(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Unknown));
        Assert.assertFalse(KubernetesClusterScaleWorker.isVmDown(VirtualMachine.State.Starting));
    }

    private KubernetesClusterScaleWorker spyWorkerForReadyWait(long downNodeCount) {
        KubernetesClusterScaleWorker worker = new KubernetesClusterScaleWorker(kubernetesCluster, new java.util.HashMap<>(), 3L, null, false, null, null, clusterManager);
        KubernetesClusterScaleWorker spyWorker = Mockito.spy(worker);
        Mockito.doReturn("cloud").when(spyWorker).getControlNodeLoginUser();
        Mockito.lenient().doReturn(downNodeCount).when(spyWorker).getDownNodeCount(Mockito.anySet());
        return spyWorker;
    }

    private UserVm mockNewVm(long id, String hostName) {
        UserVm vm = Mockito.mock(UserVm.class);
        Mockito.when(vm.getId()).thenReturn(id);
        Mockito.lenient().when(vm.getHostName()).thenReturn(hostName);
        return vm;
    }

    private static void mockReadyNodesCount(MockedStatic<KubernetesClusterUtil> util, boolean valid) {
        util.when(() -> KubernetesClusterUtil.validateKubernetesClusterReadyNodesCount(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.any(LongSupplier.class), Mockito.anyLong(), Mockito.anyLong())).thenReturn(valid);
    }

    private static void mockNodeReady(MockedStatic<KubernetesClusterUtil> util, String nodeName, boolean ready) {
        util.when(() -> KubernetesClusterUtil.isKubernetesClusterNodeReady(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any(), Mockito.eq(nodeName), Mockito.anyLong(), Mockito.anyInt())).thenReturn(ready);
    }

    @Test
    public void testWaitForScaledUpNodesReadyWaitsForEachNewNode() {
        KubernetesClusterScaleWorker spyWorker = spyWorkerForReadyWait(1L);
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getTotalNodeCount()).thenReturn(6L);
        List<UserVm> newVms = Arrays.asList(mockNewVm(10L, "k8s-node-a"), mockNewVm(11L, "K8s-Node-B"));
        try (MockedStatic<KubernetesClusterUtil> util = Mockito.mockStatic(KubernetesClusterUtil.class)) {
            mockReadyNodesCount(util, true);
            mockNodeReady(util, "k8s-node-a", true);
            mockNodeReady(util, "k8s-node-b", true);

            Assert.assertTrue(spyWorker.waitForScaledUpNodesReady(cluster, newVms));

            ArgumentCaptor<LongSupplier> expected = ArgumentCaptor.forClass(LongSupplier.class);
            util.verify(() -> KubernetesClusterUtil.validateKubernetesClusterReadyNodesCount(Mockito.eq(cluster), Mockito.any(), Mockito.anyInt(),
                    Mockito.eq("cloud"), Mockito.any(), expected.capture(), Mockito.anyLong(), Mockito.anyLong()));
            Assert.assertEquals(5L, expected.getValue().getAsLong());
            Mockito.verify(spyWorker).getDownNodeCount(Set.of(10L, 11L));
            util.verify(() -> KubernetesClusterUtil.isKubernetesClusterNodeReady(Mockito.eq(cluster), Mockito.any(), Mockito.anyInt(),
                    Mockito.eq("cloud"), Mockito.any(), Mockito.eq("k8s-node-b"), Mockito.anyLong(), Mockito.anyInt()));
        }
    }

    @Test
    public void testWaitForScaledUpNodesReadyCountMetButNewNodeNotReady() {
        KubernetesClusterScaleWorker spyWorker = spyWorkerForReadyWait(1L);
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        List<UserVm> newVms = Arrays.asList(mockNewVm(10L, "k8s-node-a"), mockNewVm(11L, "k8s-node-b"));
        try (MockedStatic<KubernetesClusterUtil> util = Mockito.mockStatic(KubernetesClusterUtil.class)) {
            mockReadyNodesCount(util, true);
            mockNodeReady(util, "k8s-node-a", false);

            Assert.assertFalse(spyWorker.waitForScaledUpNodesReady(cluster, newVms));
            util.verify(() -> KubernetesClusterUtil.isKubernetesClusterNodeReady(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                    Mockito.any(), Mockito.any(), Mockito.eq("k8s-node-b"), Mockito.anyLong(), Mockito.anyInt()), Mockito.never());
        }
    }

    @Test
    public void testWaitForScaledUpNodesReadyCountNotMet() {
        KubernetesClusterScaleWorker spyWorker = spyWorkerForReadyWait(0L);
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        List<UserVm> newVms = Collections.singletonList(mockNewVm(10L, "k8s-node-a"));
        try (MockedStatic<KubernetesClusterUtil> util = Mockito.mockStatic(KubernetesClusterUtil.class)) {
            mockReadyNodesCount(util, false);

            Assert.assertFalse(spyWorker.waitForScaledUpNodesReady(cluster, newVms));
            util.verify(() -> KubernetesClusterUtil.isKubernetesClusterNodeReady(Mockito.any(), Mockito.any(), Mockito.anyInt(),
                    Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyInt()), Mockito.never());
        }
    }

    private UserVmVO mockNodeVm(String hostName) {
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.when(vm.getHostName()).thenReturn(hostName);
        return vm;
    }

    @Test
    public void testDrainNodesToRemoveFailureLeavesClusterUnchanged() throws Exception {
        Mockito.when(kubernetesCluster.getId()).thenReturn(10L);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = Long.MAX_VALUE;
        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        UserVmVO node1 = mockNodeVm("node-1");
        UserVmVO node2 = mockNodeVm("node-2");
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.eq("10.0.0.1"), Mockito.eq(2222),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(new Pair<>(true, "drained")).when(spy).drainKubernetesClusterNode(Mockito.eq("10.0.0.1"), Mockito.eq(2222),
                Mockito.eq(node1), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(new Pair<>(false, "Cannot evict pod")).when(spy).drainKubernetesClusterNode(Mockito.eq("10.0.0.1"), Mockito.eq(2222),
                Mockito.eq(node2), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(true).when(spy).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());

        try {
            spy.drainNodesToRemove(Arrays.asList(node1, node2));
            Assert.fail("Expected the scale-down to stop");
        } catch (CloudRuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("node-2"));
            Assert.assertTrue(e.getMessage().contains("Cannot evict pod"));
        }
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, node1);
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, node2);
        Mockito.verify(spy).stateTransitTo(10L, KubernetesCluster.Event.OperationSucceeded);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(10L, KubernetesCluster.Event.OperationFailed);
    }

    @Test
    public void testDrainNodesToRemoveCordonsAllBeforeDraining() throws Exception {
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = Long.MAX_VALUE;
        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        UserVmVO node1 = mockNodeVm("node-1");
        UserVmVO node2 = mockNodeVm("node-2");
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(new Pair<>(true, "drained")).when(spy).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(),
                Mockito.any(), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());

        spy.drainNodesToRemove(Arrays.asList(node1, node2));

        org.mockito.InOrder inOrder = Mockito.inOrder(spy);
        inOrder.verify(spy).executeSshCommand("10.0.0.1", 2222, "sudo /opt/bin/kubectl cordon node-1", 10000, 10000, 30000);
        inOrder.verify(spy).executeSshCommand("10.0.0.1", 2222, "sudo /opt/bin/kubectl cordon node-2", 10000, 10000, 30000);
        inOrder.verify(spy).drainKubernetesClusterNode(Mockito.eq("10.0.0.1"), Mockito.eq(2222), Mockito.eq(node1), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        inOrder.verify(spy).drainKubernetesClusterNode(Mockito.eq("10.0.0.1"), Mockito.eq(2222), Mockito.eq(node2), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testDrainNodesToRemoveFailureKeepsAlertCluster() throws Exception {
        Mockito.when(kubernetesCluster.getId()).thenReturn(10L);
        Mockito.when(kubernetesCluster.getState()).thenReturn(KubernetesCluster.State.Alert);
        KubernetesClusterScaleWorker alertWorker = new KubernetesClusterScaleWorker(kubernetesCluster, null, 1L, null, null, null, null, clusterManager);
        alertWorker.publicIpAddress = "10.0.0.1";
        alertWorker.sshPort = 2222;
        KubernetesClusterScaleWorker spy = Mockito.spy(alertWorker);
        UserVmVO node1 = mockNodeVm("node-1");
        Mockito.doReturn(new Pair<>(false, "connection refused")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> spy.drainNodesToRemove(List.of(node1)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("unable to cordon Kubernetes node: node-1"));
        Mockito.verify(spy).stateTransitTo(10L, KubernetesCluster.Event.OperationFailed);
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
    }

    @Test
    public void testDrainNodesToRemoveStopsAtDeadline() throws Exception {
        Mockito.when(kubernetesCluster.getId()).thenReturn(10L);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = System.currentTimeMillis() - 1;
        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        UserVmVO node1 = mockNodeVm("node-1");
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(true).when(spy).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> spy.drainNodesToRemove(List.of(node1)));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("timed out"));
        Mockito.verify(spy, Mockito.never()).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any(), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, node1);
        Mockito.verify(spy).stateTransitTo(10L, KubernetesCluster.Event.OperationSucceeded);
    }

    @Test
    public void testDrainNodesToRemoveKeepsNodeCordonedBeforehand() throws Exception {
        Mockito.when(kubernetesCluster.getId()).thenReturn(10L);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = Long.MAX_VALUE;
        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        UserVmVO node1 = mockNodeVm("node-1");
        UserVmVO node2 = mockNodeVm("node-2");
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(new Pair<>(true, "sudo: unable to resolve host node-1\ntrue")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.eq("sudo /opt/bin/kubectl get node node-1 -o jsonpath='{.spec.unschedulable}'"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(new Pair<>(false, "Cannot evict pod")).when(spy).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(),
                Mockito.any(), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(true).when(spy).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());

        Assert.assertThrows(CloudRuntimeException.class, () -> spy.drainNodesToRemove(Arrays.asList(node1, node2)));
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode("10.0.0.1", 2222, node1);
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, node2);
    }

    @Test
    public void testDrainNodesToRemoveTakesUnknownCordonAsCordoned() throws Exception {
        Mockito.when(kubernetesCluster.getId()).thenReturn(10L);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = Long.MAX_VALUE;
        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        UserVmVO node1 = mockNodeVm("node-1");
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doThrow(new RuntimeException("timed out")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.startsWith("sudo /opt/bin/kubectl get node"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.doReturn(new Pair<>(false, "Cannot evict pod")).when(spy).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(),
                Mockito.any(), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());

        Assert.assertThrows(CloudRuntimeException.class, () -> spy.drainNodesToRemove(List.of(node1)));
        Mockito.verify(spy).executeSshCommand("10.0.0.1", 2222, "sudo /opt/bin/kubectl cordon node-1", 10000, 10000, 30000);
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
    }

    private MockedStatic<CallContext> callContextMock;
    private MockedStatic<ActionEventUtils> actionEventUtilsMock;

    @After
    public void tearDown() {
        if (callContextMock != null) {
            callContextMock.close();
        }
        if (actionEventUtilsMock != null) {
            actionEventUtilsMock.close();
        }
    }

    private static final long CLUSTER_ID = 10L;
    private static final long WORKER_OFFERING_ID = 5L;

    /**
     * Sets up a worker for {@link KubernetesClusterScaleWorker#removeNodesFromCluster(List)} on a cluster of 3 workers
     * of 2 cores and 2048 MB each, with control and drain steps and the Kubernetes node deletion stubbed out, on a
     * network with no rules to update.
     */
    private KubernetesClusterScaleWorker setUpNodeRemoval() throws Exception {
        callContextMock = Mockito.mockStatic(CallContext.class);
        CallContext callContext = Mockito.mock(CallContext.class);
        callContextMock.when(CallContext::current).thenReturn(callContext);
        callContextMock.when(() -> CallContext.register(Mockito.any(CallContext.class), Mockito.any())).thenReturn(callContext);
        actionEventUtilsMock = Mockito.mockStatic(ActionEventUtils.class);

        Mockito.when(kubernetesCluster.getId()).thenReturn(CLUSTER_ID);
        worker.userVmService = userVmService;
        worker.userVmManager = userVmManager;
        worker.kubernetesClusterDao = kubernetesClusterDao;
        worker.vmInstanceDao = vmInstanceDao;
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        worker.scaleTimeoutTime = Long.MAX_VALUE;

        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.lenient().when(clusterVO.getCores()).thenReturn(10L);
        Mockito.lenient().when(clusterVO.getMemory()).thenReturn(10240L);
        Mockito.lenient().when(clusterVO.getNodeCount()).thenReturn(3L);
        Mockito.lenient().when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(clusterVO);
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.lenient().when(offering.getCpu()).thenReturn(2);
        Mockito.lenient().when(offering.getRamSize()).thenReturn(2048);
        Mockito.lenient().when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.eq(WORKER_OFFERING_ID))).thenReturn(offering);

        KubernetesClusterScaleWorker spy = Mockito.spy(worker);
        Mockito.doAnswer(invocation -> new java.util.ArrayList<>((List<?>) invocation.getArgument(0)))
                .when(spy).drainNodesToRemove(Mockito.anyList());
        Mockito.doReturn(new Pair<>(true, "")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
        Mockito.lenient().doReturn(true).when(spy).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.lenient().doReturn(true).when(spy).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.lenient().doReturn(KubernetesClusterVO.class.cast(null)).when(spy).updateKubernetesClusterEntry(Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.lenient().when(clusterManager.isDirectAccess(Mockito.any())).thenReturn(true);
        return spy;
    }

    private KubernetesClusterVmMapVO mockNodeVmMap(long mapId, long vmId, String hostName) {
        KubernetesClusterVmMapVO vmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.lenient().when(vmMap.getId()).thenReturn(mapId);
        Mockito.lenient().when(vmMap.getVmId()).thenReturn(vmId);
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.lenient().when(vm.getHostName()).thenReturn(hostName);
        Mockito.lenient().when(vm.getId()).thenReturn(vmId);
        Mockito.lenient().when(vm.getServiceOfferingId()).thenReturn(WORKER_OFFERING_ID);
        Mockito.when(userVmDao.findById(vmId)).thenReturn(vm);
        VMInstanceVO vmInstance = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vmInstance.getState()).thenReturn(VirtualMachine.State.Destroyed);
        Mockito.lenient().when(vmInstanceDao.findByIdIncludingRemoved(vmId)).thenReturn(vmInstance);
        return vmMap;
    }

    /**
     * A VM's map entry goes once the VM is expunged, as the expunge still looks it up. The caller updates the
     * cluster entry once every node is removed.
     */
    @Test
    public void testRemoveNodesFromClusterRemovesMapEntriesAndExpungesVms() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        KubernetesClusterVmMapVO map2 = mockNodeVmMap(102L, 202L, "node-2");
        UserVmVO vm1 = userVmDao.findById(201L);
        UserVmVO vm2 = userVmDao.findById(202L);
        Mockito.when(userVmManager.expunge(Mockito.any())).thenReturn(true);

        spy.removeNodesFromCluster(Arrays.asList(map1, map2));

        org.mockito.InOrder inOrder = Mockito.inOrder(kubernetesClusterVmMapDao, userVmService, userVmManager);
        inOrder.verify(userVmService).destroyVm(201L, true);
        inOrder.verify(userVmManager).expunge(vm1);
        inOrder.verify(kubernetesClusterVmMapDao).expunge(101L);
        inOrder.verify(userVmService).destroyVm(202L, true);
        inOrder.verify(userVmManager).expunge(vm2);
        inOrder.verify(kubernetesClusterVmMapDao).expunge(102L);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.verify(spy, Mockito.never()).revokeRemovedNodeVmSshRules(Mockito.any());
        Mockito.verify(spy, Mockito.never()).updateKubernetesClusterEntry(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        actionEventUtilsMock.verifyNoInteractions();
    }

    @Test
    public void testRemoveNodesFromClusterExpungeFailureRemovesMapEntryAndGoesOn() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        KubernetesClusterVmMapVO map2 = mockNodeVmMap(102L, 202L, "node-2");
        UserVmVO vm1 = userVmDao.findById(201L);
        UserVmVO vm2 = userVmDao.findById(202L);
        Mockito.when(userVmManager.expunge(vm1)).thenReturn(false);
        Mockito.when(userVmManager.expunge(vm2)).thenThrow(new CloudRuntimeException("storage unavailable"));

        spy.removeNodesFromCluster(Arrays.asList(map1, map2));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(kubernetesClusterVmMapDao).expunge(102L);
        Mockito.verify(userVmService).destroyVm(201L, true);
        Mockito.verify(userVmService).destroyVm(202L, true);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm1);
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm2);
        actionEventUtilsMock.verify(() -> ActionEventUtils.onCompletedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                Mockito.eq(EventVO.LEVEL_WARN), Mockito.eq(KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_SCALE),
                Mockito.contains("is left in state Destroyed"), Mockito.eq(201L), Mockito.anyString(), Mockito.eq(0L)));
        actionEventUtilsMock.verify(() -> ActionEventUtils.onCompletedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                Mockito.eq(EventVO.LEVEL_WARN), Mockito.eq(KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_SCALE),
                Mockito.contains("Unable to expunge VM"), Mockito.eq(202L), Mockito.anyString(), Mockito.eq(0L)));
    }

    /**
     * node-2 has left the Kubernetes cluster, so its VM leaves the map although it is not destroyed. node-3 is still
     * in the cluster, drained, so it is uncordoned. The cluster entry matches the two map entries removed.
     */
    @Test
    public void testRemoveNodesFromClusterDestroyFailureRemovesMapEntryAndFails() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        KubernetesClusterVmMapVO map2 = mockNodeVmMap(102L, 202L, "node-2");
        KubernetesClusterVmMapVO map3 = mockNodeVmMap(103L, 203L, "node-3");
        UserVmVO vm1 = userVmDao.findById(201L);
        UserVmVO vm2 = userVmDao.findById(202L);
        UserVmVO vm3 = userVmDao.findById(203L);
        Mockito.when(userVmManager.expunge(Mockito.any())).thenReturn(true);
        Mockito.when(userVmService.destroyVm(202L, true)).thenThrow(new ResourceUnavailableException("host down", com.cloud.host.Host.class, 1L));
        Mockito.when(vmInstanceDao.findByIdIncludingRemoved(202L).getState()).thenReturn(VirtualMachine.State.Running);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> spy.removeNodesFromCluster(Arrays.asList(map1, map2, map3)));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("unable to destroy VM"));
        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(kubernetesClusterVmMapDao).expunge(102L);
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(103L);
        Mockito.verify(userVmManager, Mockito.never()).expunge(vm2);
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm2);
        Mockito.verify(userVmService, Mockito.never()).destroyVm(203L, true);
        Mockito.verify(spy).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.OperationFailed);
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm3);
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm1);
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm2);
        Mockito.verify(spy).updateKubernetesClusterEntry(10L - 4L, 10240L - 4096L, 1L, null, false, 0L, 0L, WORKER, false, false);
    }

    @Test
    public void testRemoveNodesFromClusterKubernetesNodeFailureKeepsMapEntry() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        KubernetesClusterVmMapVO map2 = mockNodeVmMap(102L, 202L, "node-2");
        UserVmVO vm2 = userVmDao.findById(202L);
        Mockito.when(userVmManager.expunge(Mockito.any())).thenReturn(true);
        Mockito.doReturn(true).when(spy).sleepBeforeRetry(Mockito.anyLong());
        Mockito.doReturn(new Pair<>(false, "connection refused")).when(spy).executeSshCommand(Mockito.anyString(), Mockito.anyInt(),
                Mockito.eq("sudo /opt/bin/kubectl delete node node-2 --ignore-not-found"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());

        Assert.assertThrows(CloudRuntimeException.class, () -> spy.removeNodesFromCluster(Arrays.asList(map1, map2)));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).expunge(102L);
        Mockito.verify(userVmService, Mockito.never()).destroyVm(202L, true);
        Mockito.verify(spy).uncordonKubernetesClusterNode("10.0.0.1", 2222, vm2);
        Mockito.verify(spy).updateKubernetesClusterEntry(10L - 2L, 10240L - 2048L, 2L, null, false, 0L, 0L, WORKER, false, false);
    }

    /**
     * A failure that is not a CloudRuntimeException, after every node has been removed: as in a full scale-down,
     * every VM removed comes off the node count, so the total matches the map.
     */
    @Test
    public void testRemoveNodesFromClusterLaterFailureMatchesClusterToMap() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO controlMap = mockNodeVmMap(101L, 201L, "control-2");
        KubernetesClusterVmMapVO workerMap = mockNodeVmMap(102L, 202L, "node-2");
        Mockito.when(userVmManager.expunge(Mockito.any())).thenReturn(true);
        Network isolatedNetwork = Mockito.mock(Network.class);
        Mockito.when(isolatedNetwork.getVpcId()).thenReturn(null);
        ReflectionTestUtils.setField(spy, "network", isolatedNetwork);
        IpAddress sshIp = Mockito.mock(IpAddress.class);
        Mockito.doReturn(sshIp).when(spy).getNodeSshIp();
        Mockito.doReturn(Collections.emptyList()).when(spy).listNodeSshPortForwardingRules(Mockito.eq(sshIp), Mockito.anyLong());
        Mockito.doThrow(new IllegalStateException("network gone")).when(spy).shrinkNodeSshFirewallRule(sshIp);

        Assert.assertThrows(IllegalStateException.class, () -> spy.removeNodesFromCluster(Arrays.asList(controlMap, workerMap)));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(kubernetesClusterVmMapDao).expunge(102L);
        Mockito.verify(spy, Mockito.never()).uncordonKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any());
        Mockito.verify(spy).updateKubernetesClusterEntry(10L - 4L, 10240L - 4096L, 1L, null, false, 0L, 0L, WORKER, false, false);
    }

    @Test
    public void testRemoveNodesFromClusterDestroyErrorAfterVmDestroyedGoesOn() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(userVmService.destroyVm(201L, true)).thenThrow(new CloudRuntimeException("Failed to destroy vm with specified vmId"));
        Mockito.when(userVmManager.expunge(vm1)).thenReturn(true);

        spy.removeNodesFromCluster(List.of(map1));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(userVmManager).expunge(vm1);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testRemoveNodesFromClusterDestroyErrorAfterVmExpungedSkipsExpunge() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(vmInstanceDao.findByIdIncludingRemoved(201L).getRemoved()).thenReturn(new java.util.Date());
        Mockito.when(userVmService.destroyVm(201L, true)).thenThrow(new CloudRuntimeException("Failed to destroy vm with specified vmId"));

        spy.removeNodesFromCluster(List.of(map1));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(userVmManager, Mockito.never()).expunge(vm1);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        actionEventUtilsMock.verifyNoInteractions();
    }

    @Test
    public void testRemoveNodesFromClusterExpungedMeanwhileRecordsNoWarning() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(userVmManager.expunge(vm1)).thenReturn(false);
        Mockito.when(vmInstanceDao.findByIdIncludingRemoved(201L).getRemoved()).thenReturn(new java.util.Date());

        spy.removeNodesFromCluster(List.of(map1));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(spy, Mockito.never()).revokeRemovedNodeVmSshRules(Mockito.any());
        actionEventUtilsMock.verifyNoInteractions();
    }

    @Test
    public void testRemoveNodesFromClusterDestroyErrorAndLookupFailureFails() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(userVmService.destroyVm(201L, true)).thenThrow(new CloudRuntimeException("Failed to destroy vm with specified vmId"));
        Mockito.when(vmInstanceDao.findByIdIncludingRemoved(201L)).thenThrow(new CloudRuntimeException("database unavailable"));

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> spy.removeNodesFromCluster(List.of(map1)));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("unable to destroy VM"));
        Assert.assertFalse(e.getMessage(), e.getMessage().contains("left in state"));
        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(userVmManager, Mockito.never()).expunge(vm1);
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm1);
        Mockito.verify(spy).stateTransitTo(CLUSTER_ID, KubernetesCluster.Event.OperationFailed);
    }

    @Test
    public void testRemoveNodesFromClusterExpungeFailureAndLookupFailureGoesOn() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(userVmManager.expunge(vm1)).thenReturn(false);
        Mockito.when(vmInstanceDao.findByIdIncludingRemoved(201L)).thenThrow(new CloudRuntimeException("database unavailable"));

        spy.removeNodesFromCluster(List.of(map1));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm1);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        actionEventUtilsMock.verifyNoInteractions();
    }

    /** The cluster's state change is left to the caller. */
    @Test
    public void testRemoveNodesFromClusterUnexpectedDestroyErrorRevokesSshRule() throws Exception {
        KubernetesClusterScaleWorker spy = setUpNodeRemoval();
        KubernetesClusterVmMapVO map1 = mockNodeVmMap(101L, 201L, "node-1");
        UserVmVO vm1 = userVmDao.findById(201L);
        Mockito.when(userVmService.destroyVm(201L, true)).thenThrow(new IllegalStateException("unexpected"));

        Assert.assertThrows(IllegalStateException.class, () -> spy.removeNodesFromCluster(List.of(map1)));

        Mockito.verify(kubernetesClusterVmMapDao).expunge(101L);
        Mockito.verify(userVmManager, Mockito.never()).expunge(vm1);
        Mockito.verify(spy).revokeRemovedNodeVmSshRules(vm1);
        Mockito.verify(spy, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
    }

    private com.cloud.network.rules.PortForwardingRuleVO mockPfRule(long id, long ipId, long networkId, int sourcePort, int destinationPort) {
        com.cloud.network.rules.PortForwardingRuleVO rule = Mockito.mock(com.cloud.network.rules.PortForwardingRuleVO.class);
        Mockito.lenient().when(rule.getSourceIpAddressId()).thenReturn(ipId);
        Mockito.lenient().when(rule.getId()).thenReturn(id);
        Mockito.lenient().when(rule.getNetworkId()).thenReturn(networkId);
        Mockito.lenient().when(rule.getSourcePortStart()).thenReturn(sourcePort);
        Mockito.lenient().when(rule.getDestinationPortStart()).thenReturn(destinationPort);
        return rule;
    }

    @Test
    public void testRevokeRemovedNodeVmSshRulesRevokesOnlyTheClusterSshRule() throws Exception {
        callContextMock = Mockito.mockStatic(CallContext.class);
        CallContext callContext = Mockito.mock(CallContext.class);
        callContextMock.when(CallContext::current).thenReturn(callContext);
        worker.publicIpAddress = "10.0.0.1";
        worker.sshPort = 2222;
        com.cloud.network.dao.IPAddressDao ipAddressDao = Mockito.mock(com.cloud.network.dao.IPAddressDao.class);
        worker.ipAddressDao = ipAddressDao;
        com.cloud.network.dao.IPAddressVO clusterIp = Mockito.mock(com.cloud.network.dao.IPAddressVO.class);
        Mockito.when(clusterIp.getAddress()).thenReturn(new com.cloud.utils.net.Ip("10.0.0.1"));
        com.cloud.network.dao.IPAddressVO otherIp = Mockito.mock(com.cloud.network.dao.IPAddressVO.class);
        Mockito.when(otherIp.getAddress()).thenReturn(new com.cloud.utils.net.Ip("10.0.0.2"));
        Mockito.when(ipAddressDao.findById(7L)).thenReturn(clusterIp);
        Mockito.when(ipAddressDao.findById(8L)).thenReturn(otherIp);
        com.cloud.network.dao.NetworkVO network = Mockito.mock(com.cloud.network.dao.NetworkVO.class);
        Mockito.when(network.getId()).thenReturn(5L);
        worker.networkModel = Mockito.mock(com.cloud.network.NetworkModel.class);
        java.lang.reflect.Field networkField = KubernetesClusterScaleWorker.class.getDeclaredField("network");
        networkField.setAccessible(true);
        networkField.set(worker, network);
        com.cloud.network.rules.dao.PortForwardingRulesDao pfRulesDao = Mockito.mock(com.cloud.network.rules.dao.PortForwardingRulesDao.class);
        com.cloud.network.rules.RulesService rulesService = Mockito.mock(com.cloud.network.rules.RulesService.class);
        worker.portForwardingRulesDao = pfRulesDao;
        worker.rulesService = rulesService;
        UserVmVO vm = Mockito.mock(UserVmVO.class);
        Mockito.when(vm.getId()).thenReturn(201L);
        com.cloud.network.rules.PortForwardingRuleVO ruleOfPortScaleReachesClusterThrough = mockPfRule(5L, 7L, 5L, 2222, 22);
        List<com.cloud.network.rules.PortForwardingRuleVO> rules = List.of(
                mockPfRule(1L, 7L, 5L, 8080, 80),
                mockPfRule(2L, 7L, 6L, 2223, 22),
                mockPfRule(3L, 8L, 5L, 3022, 22),
                mockPfRule(4L, 7L, 5L, 2223, 22),
                ruleOfPortScaleReachesClusterThrough);
        Mockito.when(pfRulesDao.listByVm(201L)).thenReturn(rules);

        worker.revokeRemovedNodeVmSshRules(vm);

        Mockito.verify(rulesService).revokePortForwardingRule(4L, true);
        Mockito.verifyNoMoreInteractions(rulesService);
    }

    @Test
    public void testRevokeRemovedNodeVmSshRulesLeavesNsxRulesAlone() throws Exception {
        com.cloud.network.dao.NetworkVO network = Mockito.mock(com.cloud.network.dao.NetworkVO.class);
        Mockito.when(network.getId()).thenReturn(5L);
        java.lang.reflect.Field networkField = KubernetesClusterScaleWorker.class.getDeclaredField("network");
        networkField.setAccessible(true);
        networkField.set(worker, network);
        worker.publicIpAddress = "10.0.0.1";
        worker.networkModel = Mockito.mock(com.cloud.network.NetworkModel.class);
        Mockito.when(worker.networkModel.isProviderSupportServiceInNetwork(5L, com.cloud.network.Network.Service.PortForwarding,
                com.cloud.network.Network.Provider.Nsx)).thenReturn(true);
        com.cloud.network.rules.dao.PortForwardingRulesDao pfRulesDao = Mockito.mock(com.cloud.network.rules.dao.PortForwardingRulesDao.class);
        worker.portForwardingRulesDao = pfRulesDao;

        worker.revokeRemovedNodeVmSshRules(Mockito.mock(UserVmVO.class));

        Mockito.verifyNoInteractions(pfRulesDao);
    }

    private KubernetesClusterScaleWorker mockScaleCluster(Map<String, ServiceOffering> offeringMap, Long clusterSize,
                                                          Boolean autoscalingEnabled, Long minSize, Long maxSize) {
        long clusterOfferingId = 1L;
        long workerOfferingId = 2L;
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(3L);
        Mockito.lenient().when(kubernetesCluster.getServiceOfferingId()).thenReturn(clusterOfferingId);
        Mockito.lenient().when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(false);

        ServiceOfferingVO clusterOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.lenient().when(clusterOffering.getId()).thenReturn(clusterOfferingId);
        ServiceOfferingVO workerOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.lenient().when(workerOffering.getId()).thenReturn(workerOfferingId);
        Mockito.lenient().when(serviceOfferingDao.findById(clusterOfferingId)).thenReturn(clusterOffering);
        Mockito.lenient().when(serviceOfferingDao.findById(workerOfferingId)).thenReturn(workerOffering);

        KubernetesClusterScaleWorker scaleWorker = new KubernetesClusterScaleWorker(kubernetesCluster, offeringMap, clusterSize,
                null, autoscalingEnabled, minSize, maxSize, clusterManager);
        scaleWorker.serviceOfferingDao = serviceOfferingDao;
        scaleWorker.kubernetesClusterDao = Mockito.mock(KubernetesClusterDao.class);
        scaleWorker = Mockito.spy(scaleWorker);
        Mockito.doNothing().when(scaleWorker).init();
        Mockito.lenient().doNothing().when(scaleWorker).validateAndSyncWorkerNodeCount();
        Mockito.lenient().doReturn(clusterOfferingId).when(scaleWorker).getExistingOfferingIdForNodeType(Mockito.any(), Mockito.any());
        Mockito.lenient().doReturn(workerOfferingId).when(scaleWorker).getExistingOfferingIdForNodeType(WORKER, kubernetesCluster);
        Mockito.lenient().doReturn(true).when(scaleWorker).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.lenient().doNothing().when(scaleWorker).scaleKubernetesClusterSize(Mockito.any());
        Mockito.lenient().doNothing().when(scaleWorker).scaleKubernetesClusterOffering(Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.lenient().doReturn(true).when(scaleWorker).autoscaleCluster(Mockito.anyBoolean(), Mockito.any(), Mockito.any());
        return scaleWorker;
    }

    @Test
    public void testScaleClusterSizeOnlyKeepsNodeOfferings() {
        KubernetesClusterScaleWorker scaleWorker = mockScaleCluster(new HashMap<>(), 2L, null, null, null);
        Assert.assertTrue(scaleWorker.scaleCluster());
        Mockito.verify(scaleWorker).scaleKubernetesClusterSize(WORKER);
        Mockito.verify(scaleWorker, Mockito.never()).scaleKubernetesClusterOffering(Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @Test
    public void testScaleClusterAutoscalingOnlyKeepsNodeOfferings() {
        KubernetesClusterScaleWorker scaleWorker = mockScaleCluster(new HashMap<>(), null, true, 1L, 5L);
        Assert.assertTrue(scaleWorker.scaleCluster());
        Mockito.verify(scaleWorker).autoscaleCluster(true, 1L, 5L);
        Mockito.verify(scaleWorker, Mockito.never()).scaleKubernetesClusterOffering(Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @Test
    public void testScaleClusterAutoscalingDisableKeepsNodeOfferings() {
        KubernetesClusterScaleWorker scaleWorker = mockScaleCluster(new HashMap<>(), null, false, null, null);
        Mockito.when(kubernetesCluster.getAutoscalingEnabled()).thenReturn(true);
        Assert.assertTrue(scaleWorker.scaleCluster());
        Mockito.verify(scaleWorker).autoscaleCluster(false, null, null);
        Mockito.verify(scaleWorker, Mockito.never()).scaleKubernetesClusterOffering(Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @Test
    public void testScaleClusterDefaultOfferingScalesDifferingNodeType() {
        ServiceOfferingVO clusterOffering = Mockito.mock(ServiceOfferingVO.class);
        Map<String, ServiceOffering> offeringMap = new HashMap<>();
        offeringMap.put(DEFAULT.name(), clusterOffering);
        KubernetesClusterScaleWorker scaleWorker = mockScaleCluster(offeringMap, 2L, null, null, null);
        Mockito.when(clusterOffering.getId()).thenReturn(1L);
        Assert.assertTrue(scaleWorker.scaleCluster());
        Mockito.verify(scaleWorker).scaleKubernetesClusterSize(WORKER);
        Mockito.verify(scaleWorker).scaleKubernetesClusterOffering(WORKER, clusterOffering, true, true);
        Mockito.verify(scaleWorker, Mockito.times(1)).scaleKubernetesClusterOffering(Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }
}
