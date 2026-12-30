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
import org.springframework.test.util.ReflectionTestUtils;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.utils.Pair;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.dao.UserVmDao;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.KubernetesClusterNodeGroupVO;
import com.cloud.offering.ServiceOffering;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.logging.log4j.Level;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterNodeGroupWorkerTest {

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private ServiceOfferingDao serviceOfferingDao;
    @Mock
    private KubernetesClusterDetailsDao kubernetesClusterDetailsDao;

    private KubernetesClusterNodeGroupVO nodeGroup;
    private KubernetesClusterNodeGroupWorker worker;

    @Before
    public void setUp() {
        nodeGroup = new KubernetesClusterNodeGroupVO(1L, "gpu", 10L, 20L, "disktype=ssd", "gpu=true:NoSchedule");
        worker = new KubernetesClusterNodeGroupWorker(kubernetesCluster, nodeGroup, clusterManager);
        worker.serviceOfferingDao = serviceOfferingDao;
        worker.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
    }

    @Test
    public void testGetWorkerNodeHostName() {
        worker.kubernetesClusterNodeNamePrefix = "mycluster";
        Assert.assertEquals("mycluster-gpu-18f2a3b4c5d", worker.getWorkerNodeHostName("18f2a3b4c5d"));
    }

    @Test
    public void testGetWorkerNodeHostNameTruncatesPrefix() {
        worker.kubernetesClusterNodeNamePrefix = "a-very-long-kubernetes-cluster-name-prefix-of-43-chars";
        String hostName = worker.getWorkerNodeHostName("18f2a3b4c5d");
        Assert.assertTrue(hostName.length() <= 63);
        Assert.assertTrue(hostName.endsWith("-gpu-18f2a3b4c5d"));
        Assert.assertFalse(hostName.contains("--"));
        Assert.assertTrue(hostName, hostName.matches("[a-z0-9-]+"));
    }

    @Test
    public void testGetWorkerNodeKubeletExtraArgs() {
        Assert.assertEquals("--node-labels=cloudstack.apache.org/nodegroup=gpu,disktype=ssd --register-with-taints=gpu=true:NoSchedule",
                worker.getWorkerNodeKubeletExtraArgs());
    }

    @Test
    public void testGetServiceOfferingForWorkerNodeIsNodeGroupOffering() {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(10L)).thenReturn(offering);
        ServiceOffering result = worker.getServiceOfferingForNodeTypeOnCluster(WORKER, kubernetesCluster);
        Assert.assertSame(offering, result);
    }
    @Test
    public void testGetWorkerNodeHostNameDefaultNodeGroup() {
        nodeGroup.setDefault(true);
        worker.kubernetesClusterNodeNamePrefix = "mycluster";
        Assert.assertEquals("mycluster-node-18f2a3b4c5d", worker.getWorkerNodeHostName("18f2a3b4c5d"));
    }

    @Test
    public void testGetWorkerNodeGroupId() {
        Assert.assertSame(nodeGroup, worker.getWorkerNodeGroup());
    }

    @Test
    public void testFailureDoesNotChangeClusterState() {
        KubernetesClusterNodeGroupWorker spyWorker = Mockito.spy(worker);
        try {
            spyWorker.logTransitStateAndThrow(Level.ERROR, "failure", 1L, KubernetesCluster.Event.OperationFailed, null);
            Assert.fail("Expected an exception");
        } catch (CloudRuntimeException e) {
            Assert.assertEquals("failure", e.getMessage());
        }
        Mockito.verify(spyWorker, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
    }

    private KubernetesClusterNodeGroupWorker spyWorkerWithNodes(KubernetesClusterVmMapVO... nodes) {
        KubernetesClusterNodeGroupWorker spyWorker = Mockito.spy(worker);
        Mockito.doNothing().when(spyWorker).init();
        Mockito.doReturn(new Pair<>("10.0.0.1", 2222)).when(spyWorker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn(List.of(nodes)).when(spyWorker).getNodeGroupVmMaps();
        return spyWorker;
    }

    @Test
    public void testUpdateNodeGroupLabelsRevertedWhenNodeFails() {
        KubernetesClusterVmMapVO node1 = new KubernetesClusterVmMapVO(1L, 101L, false);
        KubernetesClusterVmMapVO node2 = new KubernetesClusterVmMapVO(1L, 102L, false);
        KubernetesClusterVmMapVO node3 = new KubernetesClusterVmMapVO(1L, 103L, false);
        nodeGroup.setLabels("b=2");
        nodeGroup.setTaints(null);
        KubernetesClusterNodeGroupWorker spyWorker = spyWorkerWithNodes(node1, node2, node3);
        Mockito.doNothing().when(spyWorker).applyNodeLabelsAndTaints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.doThrow(new CloudRuntimeException("kubectl failed")).when(spyWorker).applyNodeLabelsAndTaints(node2, "a=1", "b=2", null, null);

        Assert.assertThrows(CloudRuntimeException.class, () -> spyWorker.updateNodeGroupLabelsAndTaints("a=1", null));

        Mockito.verify(spyWorker).applyNodeLabelsAndTaints(node1, "b=2", "a=1", null, null);
        Mockito.verify(spyWorker).applyNodeLabelsAndTaints(node2, "b=2", "a=1", null, null);
        Mockito.verify(spyWorker, Mockito.never()).applyNodeLabelsAndTaints(Mockito.eq(node3), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testUpdateNodeLabelsRevertedOnFailure() {
        KubernetesClusterVmMapVO node = new KubernetesClusterVmMapVO(1L, 101L, false);
        node.setLabels("zone=b");
        nodeGroup.setTaints(null);
        KubernetesClusterNodeGroupWorker spyWorker = spyWorkerWithNodes(node);
        // The failure to revert does not hide the original one
        Mockito.doThrow(new CloudRuntimeException("kubectl failed")).doThrow(new CloudRuntimeException("revert failed"))
                .when(spyWorker).applyNodeLabelsAndTaints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> spyWorker.updateNodeLabelsAndTaints(node, "zone=a", null));

        Assert.assertEquals("kubectl failed", e.getMessage());
        Mockito.verify(spyWorker).applyNodeLabelsAndTaints(node, "disktype=ssd,zone=b", "disktype=ssd,zone=a", null, null);
    }

    @Test
    public void testLeftoverLabelsRemovedByNextUpdate() {
        KubernetesClusterVmMapVO node = new KubernetesClusterVmMapVO(1L, 101L, false);
        String labelsDetail = KubernetesClusterNodeGroupWorker.LEFTOVER_LABELS_DETAIL_PREFIX + 101;
        String taintsDetail = KubernetesClusterNodeGroupWorker.LEFTOVER_TAINTS_DETAIL_PREFIX + 101;
        KubernetesClusterNodeGroupWorker spyWorker = spyWorkerWithNodes(node);
        Mockito.doThrow(new CloudRuntimeException("kubectl failed")).when(spyWorker)
                .applyNodeLabelsAndTaints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        // Neither the update from a=1 to a=2,b=2 nor its revert succeed
        nodeGroup.setLabels("a=2,b=2");
        nodeGroup.setTaints("t=1:NoSchedule");
        Assert.assertThrows(CloudRuntimeException.class, () -> spyWorker.updateNodeGroupLabelsAndTaints("a=1", null));
        Mockito.verify(kubernetesClusterDetailsDao).addDetail(0L, labelsDetail, "b=2", false);
        Mockito.verify(kubernetesClusterDetailsDao).addDetail(0L, taintsDetail, "t=1:NoSchedule", false);

        Mockito.when(kubernetesClusterDetailsDao.findDetail(0L, labelsDetail)).thenReturn(new KubernetesClusterDetailsVO(0L, labelsDetail, "b=2", false));
        Mockito.when(kubernetesClusterDetailsDao.findDetail(0L, taintsDetail)).thenReturn(new KubernetesClusterDetailsVO(0L, taintsDetail, "t=1:NoSchedule", false));
        Mockito.doNothing().when(spyWorker).applyNodeLabelsAndTaints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        nodeGroup.setLabels("c=3");
        nodeGroup.setTaints(null);
        spyWorker.updateNodeGroupLabelsAndTaints("a=1", null);
        Mockito.verify(spyWorker).applyNodeLabelsAndTaints(node, "b=2,a=1", "c=3", "t=1:NoSchedule", null);
        Mockito.verify(kubernetesClusterDetailsDao).removeDetail(0L, labelsDetail);
        Mockito.verify(kubernetesClusterDetailsDao).removeDetail(0L, taintsDetail);
    }

    @Test
    public void testLeftoversRemovedWithNode() {
        worker.removeNodeDetails(101L);
        Mockito.verify(kubernetesClusterDetailsDao).removeDetail(0L, KubernetesClusterActionWorker.LEFTOVER_LABELS_DETAIL_PREFIX + 101);
        Mockito.verify(kubernetesClusterDetailsDao).removeDetail(0L, KubernetesClusterActionWorker.LEFTOVER_TAINTS_DETAIL_PREFIX + 101);
    }

    @Test
    public void testScaleNodeGroupOfferingSyncsEntriesOnFailure() throws Exception {
        KubernetesClusterVmMapVO node1 = new KubernetesClusterVmMapVO(1L, 101L, false);
        KubernetesClusterVmMapVO node2 = new KubernetesClusterVmMapVO(1L, 102L, false);
        KubernetesClusterNodeGroupWorker spyWorker = spyWorkerWithNodes(node1, node2);
        spyWorker.userVmDao = Mockito.mock(UserVmDao.class);
        spyWorker.userVmManager = Mockito.mock(UserVmManager.class);
        for (long id : new long[] {101L, 102L}) {
            UserVmVO vm = Mockito.mock(UserVmVO.class);
            Mockito.when(vm.getId()).thenReturn(id);
            Mockito.when(vm.getServiceOfferingId()).thenReturn(10L);
            Mockito.when(spyWorker.userVmDao.findById(id)).thenReturn(vm);
        }
        ServiceOffering offering = Mockito.mock(ServiceOffering.class);
        Mockito.when(offering.getId()).thenReturn(11L);
        Mockito.doNothing().when(spyWorker).syncNodeGroupEntry(Mockito.any());
        ReflectionTestUtils.setField(spyWorker, "scaleTimeoutTime", Long.MAX_VALUE);
        Mockito.when(spyWorker.userVmManager.upgradeVirtualMachine(Mockito.eq(101L), Mockito.eq(11L), Mockito.any())).thenReturn(true);
        Mockito.when(spyWorker.userVmManager.upgradeVirtualMachine(Mockito.eq(102L), Mockito.eq(11L), Mockito.any())).thenReturn(false, true);

        Assert.assertThrows(CloudRuntimeException.class, () -> spyWorker.scaleNodeGroupOffering(offering));
        // The node group keeps its service offering, so the operation can be retried
        Mockito.verify(spyWorker).syncNodeGroupEntry(null);

        spyWorker.scaleNodeGroupOffering(offering);
        Mockito.verify(spyWorker).syncNodeGroupEntry(offering);
    }
}
