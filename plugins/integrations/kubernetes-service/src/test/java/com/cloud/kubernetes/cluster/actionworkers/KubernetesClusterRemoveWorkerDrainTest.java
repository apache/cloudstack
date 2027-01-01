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

import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.resourcedetail.dao.FirewallRuleDetailsDao;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.event.ActionEventUtils;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.network.IpAddress;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.Ip;
import com.cloud.utils.ssh.SshHelper;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.UserVmDao;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterRemoveWorkerDrainTest {

    private static final String SSH_IP = "203.0.113.10";
    private static final String LOOKUP = "sudo /opt/bin/kubectl get node node-ext --ignore-not-found -o name";

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private NetworkDao networkDao;
    @Mock
    private UserVmDao userVmDao;
    @Mock
    private KubernetesClusterDao kubernetesClusterDao;

    private KubernetesClusterRemoveWorker worker;
    private UserVmVO vm;

    @Before
    public void setUp() {
        worker = Mockito.spy(new KubernetesClusterRemoveWorker(kubernetesCluster, clusterManager));
        worker.publicIpAddress = SSH_IP;
        worker.sshPort = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        worker.firewallRuleDetailsDao = Mockito.mock(FirewallRuleDetailsDao.class);
        vm = Mockito.mock(UserVmVO.class);
        Mockito.when(vm.getHostName()).thenReturn("node-ext");
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Running);
    }

    private void mockLookup(Pair<Boolean, String> result) throws Exception {
        Mockito.doReturn(result).when(worker).executeSshCommand(SSH_IP, 2222, LOOKUP, 10000, 10000, 30000);
    }

    @Test
    public void testDrainNodeToRemoveDrainsKnownNode() throws Exception {
        mockLookup(new Pair<>(true, "node/node-ext\n"));
        Mockito.doReturn(false).when(worker).isNodeCordoned(vm);
        Mockito.doReturn(new Pair<>(true, "drained")).when(worker).drainKubernetesClusterNode(Mockito.eq(SSH_IP), Mockito.eq(2222),
                Mockito.eq(vm), Mockito.eq(3), Mockito.anyLong(), Mockito.anyLong());
        worker.drainNodeToRemove(vm);
        Mockito.verify(worker).drainKubernetesClusterNode(Mockito.eq(SSH_IP), Mockito.eq(2222), Mockito.eq(vm), Mockito.eq(3),
                Mockito.anyLong(), Mockito.anyLong());
        Mockito.verify(worker, Mockito.never()).uncordonNodes(Mockito.anyList());
    }

    @Test
    public void testDrainNodeToRemoveFailedDrainUncordonsAndFailsWithReason() throws Exception {
        mockLookup(new Pair<>(true, "node/node-ext"));
        Mockito.doReturn(false).when(worker).isNodeCordoned(vm);
        Mockito.doReturn(new Pair<>(false, "Cannot evict pod as it would violate the pod's disruption budget.")).when(worker)
                .drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.eq(vm), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Mockito.doNothing().when(worker).uncordonNodes(Mockito.anyList());
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.drainNodeToRemove(vm));
        Assert.assertTrue(e.getMessage().contains("node-ext"));
        Assert.assertTrue(e.getMessage().contains("disruption budget"));
        Mockito.verify(worker).uncordonNodes(List.of(vm));
    }

    @Test
    public void testDrainNodeToRemoveFailedDrainKeepsNodeCordonedBySomeoneElse() throws Exception {
        mockLookup(new Pair<>(true, "node/node-ext"));
        Mockito.doReturn(true).when(worker).isNodeCordoned(vm);
        Mockito.doReturn(new Pair<>(false, "timed out")).when(worker)
                .drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.eq(vm), Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
        Assert.assertThrows(CloudRuntimeException.class, () -> worker.drainNodeToRemove(vm));
        Mockito.verify(worker, Mockito.never()).uncordonNodes(Mockito.anyList());
    }

    @Test
    public void testDrainNodeToRemoveSkipsNodeKubernetesDoesNotKnow() throws Exception {
        mockLookup(new Pair<>(true, "sudo: unable to resolve host node-ext\n"));
        worker.drainNodeToRemove(vm);
        Mockito.verify(worker, Mockito.never()).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any(),
                Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
    }

    @Test
    public void testDrainNodeToRemoveSkipsStoppedVm() throws Exception {
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        worker.drainNodeToRemove(vm);
        Mockito.verify(worker, Mockito.never()).executeSshCommand(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void testDrainNodeToRemoveFailsWhenNodeLookupFails() throws Exception {
        mockLookup(new Pair<>(false, "The connection to the server was refused"));
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.drainNodeToRemove(vm));
        Assert.assertTrue(e.getMessage().contains("connection to the server was refused"));
        Mockito.verify(worker, Mockito.never()).drainKubernetesClusterNode(Mockito.anyString(), Mockito.anyInt(), Mockito.any(),
                Mockito.anyInt(), Mockito.anyLong(), Mockito.anyLong());
    }

    private NetworkVO mockRemoveNodesFromCluster() throws Exception {
        worker.networkDao = networkDao;
        worker.userVmDao = userVmDao;
        worker.kubernetesClusterDao = kubernetesClusterDao;
        Mockito.when(kubernetesCluster.getId()).thenReturn(1L);
        Mockito.when(kubernetesCluster.getNetworkId()).thenReturn(2L);
        NetworkVO network = Mockito.mock(NetworkVO.class);
        Mockito.when(networkDao.findById(2L)).thenReturn(network);
        IpAddress publicIp = Mockito.mock(IpAddress.class);
        Mockito.when(publicIp.getAddress()).thenReturn(new Ip(SSH_IP));
        Mockito.doNothing().when(worker).init();
        Mockito.doReturn(publicIp).when(worker).getPublicIp(network);
        Mockito.doReturn(true).when(worker).transitToOperationState(KubernetesCluster.Event.RemoveNodeRequested);
        Mockito.doReturn(true).when(worker).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.when(userVmDao.findById(10L)).thenReturn(vm);
        Mockito.when(vm.getUuid()).thenReturn("vm-uuid");
        Mockito.when(kubernetesClusterDao.findById(1L)).thenReturn(Mockito.mock(KubernetesClusterVO.class));
        return network;
    }

    @Test
    public void testRemoveNodesFromClusterFailedRuleRemovalRecordsNoSuccessEvent() throws Exception {
        NetworkVO network = mockRemoveNodesFromCluster();
        worker.portForwardingRulesDao = Mockito.mock(PortForwardingRulesDao.class);
        worker.serviceOfferingDao = Mockito.mock(ServiceOfferingDao.class);
        worker.kubernetesClusterVmMapDao = Mockito.mock(KubernetesClusterVmMapDao.class);
        Mockito.when(vm.getDisplayName()).thenReturn("node-ext");
        Mockito.when(worker.serviceOfferingDao.findById(Mockito.anyLong(), Mockito.anyLong())).thenReturn(Mockito.mock(ServiceOfferingVO.class));
        Mockito.doNothing().when(worker).drainNodeToRemove(vm);
        Mockito.doReturn(null).when(worker).retrieveScriptFile(Mockito.anyString());
        Mockito.doNothing().when(worker).copyScriptFile(Mockito.anyString(), Mockito.anyInt(), Mockito.any(), Mockito.anyString());
        Mockito.doReturn(null).when(worker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn(false).when(worker).removeNodePortForwardingRules(Mockito.eq(10L), Mockito.eq(network), Mockito.any(), Mockito.eq(vm));

        try (MockedStatic<CallContext> callContext = Mockito.mockStatic(CallContext.class);
             MockedStatic<ActionEventUtils> actionEvents = Mockito.mockStatic(ActionEventUtils.class)) {
            callContext.when(CallContext::current).thenReturn(Mockito.mock(CallContext.class));

            Assert.assertFalse(worker.removeNodesFromCluster(List.of(10L)));

            actionEvents.verify(() -> ActionEventUtils.onCompletedActionEvent(Mockito.any(), Mockito.any(), Mockito.anyString(),
                    Mockito.anyString(), Mockito.anyString(), Mockito.eq(1L), Mockito.eq(ApiCommandResourceType.KubernetesCluster.toString()),
                    Mockito.anyLong()), Mockito.never());
        }
        Mockito.verify(worker).stateTransitTo(1L, KubernetesCluster.Event.OperationFailed);
        Mockito.verify(worker, Mockito.never()).stateTransitTo(1L, KubernetesCluster.Event.OperationSucceeded);
    }

    @Test
    public void testRemoveNodesFromClusterFailsWithDrainReason() throws Exception {
        mockRemoveNodesFromCluster();
        Mockito.doThrow(new CloudRuntimeException("unable to drain Kubernetes node node-ext: Cannot evict pod")).when(worker).drainNodeToRemove(vm);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.removeNodesFromCluster(List.of(10L)));

        Assert.assertTrue(e.getMessage().contains("unable to drain Kubernetes node node-ext: Cannot evict pod"));
        Mockito.verify(worker).stateTransitTo(1L, KubernetesCluster.Event.OperationFailed);
        Mockito.verify(worker, Mockito.never()).stateTransitTo(1L, KubernetesCluster.Event.OperationSucceeded);
    }

    private PortForwardingRulesDao mockNodeSshRule(int port) throws Exception {
        PortForwardingRulesDao portForwardingRulesDao = Mockito.mock(PortForwardingRulesDao.class);
        worker.portForwardingRulesDao = portForwardingRulesDao;
        PortForwardingRuleVO rule = Mockito.mock(PortForwardingRuleVO.class);
        Mockito.when(rule.getDestinationPortStart()).thenReturn(22);
        Mockito.when(rule.getVirtualMachineId()).thenReturn(10L);
        Mockito.when(rule.getSourcePortStart()).thenReturn(port);
        Mockito.when(portForwardingRulesDao.listByVm(10L)).thenReturn(List.of(rule));
        Mockito.when(vm.getId()).thenReturn(10L);
        Mockito.doReturn(null).when(worker).retrieveScriptFile(Mockito.anyString());
        Mockito.doNothing().when(worker).copyScriptFile(Mockito.anyString(), Mockito.anyInt(), Mockito.any(), Mockito.anyString());
        Mockito.doReturn(null).when(worker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn("cloud").when(worker).getControlNodeLoginUser();
        return portForwardingRulesDao;
    }

    @Test
    public void testRemoveNodeVmFromClusterStoppedVmIsOnlyDeletedFromKubernetes() throws Exception {
        mockNodeSshRule(2225);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(new Pair<>(true, ""));

            worker.removeNodeVmFromCluster(vm, "node-ext", SSH_IP);

            ssh.verify(() -> SshHelper.sshExecute(Mockito.eq(SSH_IP), Mockito.eq(2222), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.eq("/opt/bin/remove-node-from-cluster node-ext control delete"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()));
            ssh.verify(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.eq(2225), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()), Mockito.never());
        }
        Mockito.verify(worker, Mockito.never()).copyScriptFile(Mockito.anyString(), Mockito.eq(2225), Mockito.any(), Mockito.anyString());
    }

    @Test
    public void testRemoveNodeVmFromClusterRunningVmIsResetThenDeleted() throws Exception {
        mockNodeSshRule(2225);
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(new Pair<>(true, ""));

            worker.removeNodeVmFromCluster(vm, "node-ext", SSH_IP);

            ssh.verify(() -> SshHelper.sshExecute(Mockito.eq(SSH_IP), Mockito.eq(2225), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.eq("sudo /opt/bin/remove-node-from-cluster node-ext worker remove"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()));
            ssh.verify(() -> SshHelper.sshExecute(Mockito.eq(SSH_IP), Mockito.eq(2222), Mockito.anyString(), Mockito.any(), Mockito.any(),
                    Mockito.eq("/opt/bin/remove-node-from-cluster node-ext control delete"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()));
        }
        Mockito.verify(worker).copyScriptFile(Mockito.eq(SSH_IP), Mockito.eq(2225), Mockito.any(), Mockito.anyString());
    }
}
