/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package com.cloud.kubernetes.cluster;

import com.cloud.api.query.dao.TemplateJoinDao;
import com.cloud.api.query.vo.TemplateJoinVO;
import com.cloud.cpu.CPU;
import com.cloud.dc.DataCenter;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterActionWorker;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterAffinityGroupMapDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterNodeGroupDao;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterNodeGroupUtil;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.network.Network;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.FirewallRuleVO;
import com.cloud.network.vpc.NetworkACL;
import com.cloud.offering.ServiceOffering;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import com.cloud.utils.Pair;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.vm.NicVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import org.apache.cloudstack.affinity.AffinityGroupService;
import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.AffinityProcessorBase;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.AddVirtualMachinesToKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.RemoveVirtualMachinesFromKubernetesClusterCmd;
import org.apache.cloudstack.api.response.KubernetesClusterResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.commons.collections.MapUtils;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.CONTROL;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.DEFAULT;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.ETCD;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterManagerImplTest {

    @Mock
    FirewallRulesDao firewallRulesDao;

    @Mock
    VMTemplateDao templateDao;

    @Mock
    TemplateJoinDao templateJoinDao;

    @Mock
    KubernetesClusterDao kubernetesClusterDao;

    @Mock
    KubernetesClusterVmMapDao kubernetesClusterVmMapDao;

    @Mock
    VMInstanceDao vmInstanceDao;

    @Mock
    private AccountManager accountManager;

    @Mock
    private ServiceOfferingDao serviceOfferingDao;

    @Mock
    private KubernetesClusterAffinityGroupMapDao kubernetesClusterAffinityGroupMapDao;

    @Mock
    private AffinityGroupDao affinityGroupDao;

    @Mock
    private HostDao hostDao;

    @Mock
    private KubernetesClusterNodeGroupDao kubernetesClusterNodeGroupDao;

    @Mock
    private AffinityGroupService affinityGroupService;

    @Mock
    private AffinityGroupVMMapDao affinityGroupVMMapDao;

    @Mock
    private NicDao nicDao;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl kubernetesClusterManager;

    @Test
    public void testValidateVpcTierAllocated() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getState()).thenReturn(Network.State.Allocated);
        kubernetesClusterManager.validateVpcTier(network);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateVpcTierDefaultDenyRule() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getState()).thenReturn(Network.State.Implemented);
        Mockito.when(network.getNetworkACLId()).thenReturn(NetworkACL.DEFAULT_DENY);
        kubernetesClusterManager.validateVpcTier(network);
    }

    @Test
    public void testValidateVpcTierValid() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getState()).thenReturn(Network.State.Implemented);
        Mockito.when(network.getNetworkACLId()).thenReturn(NetworkACL.DEFAULT_ALLOW);
        kubernetesClusterManager.validateVpcTier(network);
    }

    @Test
    public void validateIsolatedNetworkIpRulesNoRules() {
        long ipId = 1L;
        FirewallRule.Purpose purpose = FirewallRule.Purpose.Firewall;
        Network network = Mockito.mock(Network.class);
        Mockito.when(firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO)).thenReturn(new ArrayList<>());
        kubernetesClusterManager.validateIsolatedNetworkIpRules(ipId, FirewallRule.Purpose.Firewall, network, 3);
    }

    private FirewallRuleVO createRule(int startPort, int endPort) {
        FirewallRuleVO rule = new FirewallRuleVO(null, null, startPort, endPort, "tcp", 1L, 1, 1, FirewallRule.Purpose.Firewall, List.of("0.0.0.0/0"), null, null, null, FirewallRule.TrafficType.Ingress);
        return rule;
    }

    @Test
    public void validateIsolatedNetworkIpRulesNoConflictingRules() {
        long ipId = 1L;
        FirewallRule.Purpose purpose = FirewallRule.Purpose.Firewall;
        Network network = Mockito.mock(Network.class);
        Mockito.when(firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO)).thenReturn(List.of(createRule(80, 80), createRule(443, 443)));
        kubernetesClusterManager.validateIsolatedNetworkIpRules(ipId, FirewallRule.Purpose.Firewall, network, 3);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateIsolatedNetworkIpRulesApiConflictingRules() {
        long ipId = 1L;
        FirewallRule.Purpose purpose = FirewallRule.Purpose.Firewall;
        Network network = Mockito.mock(Network.class);
        Mockito.when(firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO)).thenReturn(List.of(createRule(6440, 6445), createRule(443, 443)));
        kubernetesClusterManager.validateIsolatedNetworkIpRules(ipId, FirewallRule.Purpose.Firewall, network, 3);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void validateIsolatedNetworkIpRulesSshConflictingRules() {
        long ipId = 1L;
        FirewallRule.Purpose purpose = FirewallRule.Purpose.Firewall;
        Network network = Mockito.mock(Network.class);
        Mockito.when(firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO)).thenReturn(List.of(createRule(2200, KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT), createRule(443, 443)));
        kubernetesClusterManager.validateIsolatedNetworkIpRules(ipId, FirewallRule.Purpose.Firewall, network, 3);
    }

    @Test
    public void validateIsolatedNetworkIpRulesNearConflictingRules() {
        long ipId = 1L;
        FirewallRule.Purpose purpose = FirewallRule.Purpose.Firewall;
        Network network = Mockito.mock(Network.class);
        Mockito.when(firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO)).thenReturn(List.of(createRule(2220, 2221), createRule(2225, 2227), createRule(6440, 6442), createRule(6444, 6446)));
        kubernetesClusterManager.validateIsolatedNetworkIpRules(ipId, FirewallRule.Purpose.Firewall, network, 3);
    }

    @Test
    public void testValidateKubernetesClusterScaleSizeNullNewSizeNoError() {
        kubernetesClusterManager.validateKubernetesClusterScaleSize(Mockito.mock(KubernetesClusterVO.class), null, 100, Mockito.mock(DataCenter.class));
    }

    @Test
    public void testValidateKubernetesClusterScaleSizeSameNewSizeNoError() {
        Long size = 2L;
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(size);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, size, 100, Mockito.mock(DataCenter.class));
    }

    @Test(expected = PermissionDeniedException.class)
    public void testValidateKubernetesClusterScaleSizeStoppedCluster() {
        Long size = 2L;
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(size);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Stopped);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 3L, 100, Mockito.mock(DataCenter.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateKubernetesClusterScaleSizeZeroNewSize() {
        Long size = 2L;
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(size);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 0L, 100, Mockito.mock(DataCenter.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateKubernetesClusterScaleSizeOverMaxSize() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getControlNodeCount()).thenReturn(1L);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 4L, 4, Mockito.mock(DataCenter.class));
    }

    @Test
    public void testValidateKubernetesClusterScaleSizeDownscaleNoError() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getControlNodeCount()).thenReturn(1L);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(4L);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 2L, 10, Mockito.mock(DataCenter.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateKubernetesClusterScaleSizeUpscaleDeletedTemplate() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getControlNodeCount()).thenReturn(1L);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(2L);
        Mockito.when(templateDao.findById(Mockito.anyLong())).thenReturn(null);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 4L, 10, Mockito.mock(DataCenter.class));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateKubernetesClusterScaleSizeUpscaleNotInZoneTemplate() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getControlNodeCount()).thenReturn(1L);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(2L);
        Mockito.when(templateDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(VMTemplateVO.class));
        Mockito.when(templateJoinDao.newTemplateView(Mockito.any(VMTemplateVO.class), Mockito.anyLong(), Mockito.anyBoolean())).thenReturn(null);
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 4L, 10, Mockito.mock(DataCenter.class));
    }

    @Test
    public void testValidateKubernetesClusterScaleSizeUpscaleNoError() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(clusterVO.getControlNodeCount()).thenReturn(1L);
        Mockito.when(clusterVO.getNodeCount()).thenReturn(2L);
        Mockito.when(templateDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(VMTemplateVO.class));
        Mockito.when(templateJoinDao.newTemplateView(Mockito.any(VMTemplateVO.class), Mockito.anyLong(), Mockito.anyBoolean())).thenReturn(List.of(Mockito.mock(TemplateJoinVO.class)));
        kubernetesClusterManager.validateKubernetesClusterScaleSize(clusterVO, 4L, 10, Mockito.mock(DataCenter.class));

    }

    @Before
    public void setUp() throws Exception {
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        overrideDefaultConfigValue(KubernetesClusterService.KubernetesServiceEnabled, "_defaultValue", "true");
        Mockito.doNothing().when(accountManager).checkAccess(
                Mockito.any(Account.class), Mockito.any(), Mockito.anyBoolean(), Mockito.any());
    }

    @After
    public void tearDown() throws Exception {
        CallContext.unregister();
    }

    private void overrideDefaultConfigValue(final ConfigKey configKey, final String name, final Object o) throws IllegalAccessException, NoSuchFieldException {
        Field f = ConfigKey.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(configKey, o);
    }

    @Test
    public void addVmsToCluster() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        AddVirtualMachinesToKubernetesClusterCmd cmd = Mockito.mock(AddVirtualMachinesToKubernetesClusterCmd.class);
        List<Long> vmIds = Arrays.asList(1L, 2L, 3L);

        Mockito.when(cmd.getId()).thenReturn(1L);
        Mockito.when(cmd.getVmIds()).thenReturn(vmIds);
        Mockito.when(cmd.getActualCommandName()).thenReturn(BaseCmd.getCommandNameByClass(RemoveVirtualMachinesFromKubernetesClusterCmd.class));
        Mockito.when(cluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.ExternalManaged);
        Mockito.when(vmInstanceDao.findById(Mockito.anyLong())).thenReturn(vm);
        Mockito.when(kubernetesClusterDao.findById(Mockito.anyLong())).thenReturn(cluster);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmIdsIn(1L, vmIds)).thenReturn(Collections.emptyList());
        Assert.assertTrue(kubernetesClusterManager.addVmsToCluster(cmd));
    }

    private void mockNodeForAdd(long vmId, long networkId) {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        NicVO nic = Mockito.mock(NicVO.class);
        Mockito.when(vm.getTemplateId()).thenReturn(10L);
        Mockito.when(template.isForCks()).thenReturn(true);
        Mockito.when(nic.getNetworkId()).thenReturn(networkId);
        Mockito.when(vmInstanceDao.findById(vmId)).thenReturn(vm);
        Mockito.when(templateDao.findById(10L)).thenReturn(template);
        Mockito.when(nicDao.findDefaultNicForVM(vmId)).thenReturn(nic);
    }

    @Test
    public void validateNodesAcceptsNodeNotInAnyCluster() {
        mockNodeForAdd(1L, 5L);
        Mockito.when(kubernetesClusterVmMapDao.listByVmId(1L)).thenReturn(Collections.emptyList());
        Assert.assertEquals(List.of(1L), kubernetesClusterManager.validateNodes(List.of(1L), 5L, "net", false));
    }

    @Test
    public void validateNodesRejectsNodeInAnotherCluster() {
        mockNodeForAdd(1L, 5L);
        KubernetesClusterVmMapVO map = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(map.getClusterId()).thenReturn(7L);
        Mockito.when(kubernetesClusterVmMapDao.listByVmId(1L)).thenReturn(List.of(map));
        Mockito.when(kubernetesClusterDao.findById(7L)).thenReturn(Mockito.mock(KubernetesClusterVO.class));
        Assert.assertTrue(kubernetesClusterManager.validateNodes(List.of(1L), 5L, "net", false).isEmpty());
    }

    @Test
    public void validateNodesAcceptsNodeMappedToRemovedCluster() {
        mockNodeForAdd(1L, 5L);
        KubernetesClusterVmMapVO map = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(map.getClusterId()).thenReturn(7L);
        Mockito.when(kubernetesClusterVmMapDao.listByVmId(1L)).thenReturn(List.of(map));
        Mockito.when(kubernetesClusterDao.findById(7L)).thenReturn(null);
        Assert.assertEquals(List.of(1L), kubernetesClusterManager.validateNodes(List.of(1L), 5L, "net", false));
    }

    @Test
    public void validateNodesRejectsNodeWithLiveMappingBehindStaleOne() {
        mockNodeForAdd(1L, 5L);
        KubernetesClusterVmMapVO stale = Mockito.mock(KubernetesClusterVmMapVO.class);
        KubernetesClusterVmMapVO live = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(stale.getClusterId()).thenReturn(7L);
        Mockito.when(live.getClusterId()).thenReturn(8L);
        Mockito.when(kubernetesClusterVmMapDao.listByVmId(1L)).thenReturn(List.of(stale, live));
        Mockito.when(kubernetesClusterDao.findById(7L)).thenReturn(null);
        Mockito.when(kubernetesClusterDao.findById(8L)).thenReturn(Mockito.mock(KubernetesClusterVO.class));
        Assert.assertTrue(kubernetesClusterManager.validateNodes(List.of(1L), 5L, "net", false).isEmpty());
    }

    @Test
    public void validateNodesDropsDuplicateIds() {
        mockNodeForAdd(1L, 5L);
        Mockito.when(kubernetesClusterVmMapDao.listByVmId(1L)).thenReturn(Collections.emptyList());
        Assert.assertEquals(List.of(1L), kubernetesClusterManager.validateNodes(Arrays.asList(1L, 1L), 5L, "net", false));
    }

    @Test
    public void removeVmsFromCluster() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        RemoveVirtualMachinesFromKubernetesClusterCmd cmd = Mockito.mock(RemoveVirtualMachinesFromKubernetesClusterCmd.class);
        List<Long> vmIds = Arrays.asList(1L, 2L, 3L);

        Mockito.when(cmd.getId()).thenReturn(1L);
        Mockito.when(cmd.getVmIds()).thenReturn(vmIds);
        Mockito.when(cmd.getActualCommandName()).thenReturn(BaseCmd.getCommandNameByClass(RemoveVirtualMachinesFromKubernetesClusterCmd.class));
        Mockito.when(cluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.ExternalManaged);
        Mockito.when(kubernetesClusterDao.findById(Mockito.anyLong())).thenReturn(cluster);
        Assert.assertTrue(kubernetesClusterManager.removeVmsFromCluster(cmd).size() > 0);
    }

    @Test
    public void testValidateServiceOfferingNodeType() {
        Map<String, Long> map = new HashMap<>();
        map.put(WORKER.name(), 1L);
        map.put(CONTROL.name(), 2L);
        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(1L)).thenReturn(serviceOffering);
        Mockito.when(serviceOffering.isDynamic()).thenReturn(false);
        Mockito.when(serviceOffering.getCpu()).thenReturn(2);
        Mockito.when(serviceOffering.getRamSize()).thenReturn(2048);
        KubernetesSupportedVersion version = Mockito.mock(KubernetesSupportedVersion.class);
        Mockito.when(version.getMinimumCpu()).thenReturn(2);
        Mockito.when(version.getMinimumRamSize()).thenReturn(2048);
        kubernetesClusterManager.validateServiceOfferingForNode(map, 1L, WORKER.name(), null, version);
        Mockito.verify(kubernetesClusterManager).validateServiceOffering(serviceOffering, version);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateServiceOfferingNodeTypeInvalidOffering() {
        Map<String, Long> map = new HashMap<>();
        map.put(WORKER.name(), 1L);
        map.put(CONTROL.name(), 2L);
        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(1L)).thenReturn(serviceOffering);
        Mockito.when(serviceOffering.isDynamic()).thenReturn(true);
        kubernetesClusterManager.validateServiceOfferingForNode(map, 1L, WORKER.name(), null, null);
    }

    @Test
    public void testClusterCapacity() {
        long workerOfferingId = 1L;
        long controlOfferingId = 2L;
        long workerCount = 2L;
        long controlCount = 2L;

        int workerOfferingCpus = 4;
        int workerOfferingMemory = 4096;
        int controlOfferingCpus = 2;
        int controlOfferingMemory = 2048;

        Map<String, Long> map = Map.of(WORKER.name(), workerOfferingId, CONTROL.name(), controlOfferingId);
        Map<String, Long> nodeCount = Map.of(WORKER.name(), workerCount, CONTROL.name(), controlCount);

        ServiceOfferingVO workerOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(workerOfferingId)).thenReturn(workerOffering);
        ServiceOfferingVO controlOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(controlOfferingId)).thenReturn(controlOffering);
        Mockito.when(workerOffering.getCpu()).thenReturn(workerOfferingCpus);
        Mockito.when(workerOffering.getRamSize()).thenReturn(workerOfferingMemory);
        Mockito.when(controlOffering.getCpu()).thenReturn(controlOfferingCpus);
        Mockito.when(controlOffering.getRamSize()).thenReturn(controlOfferingMemory);

        Pair<Long, Long> pair = kubernetesClusterManager.calculateClusterCapacity(map, nodeCount, 1L);
        Long expectedCpu = (workerOfferingCpus * workerCount) + (controlOfferingCpus * controlCount);
        Long expectedMemory = (workerOfferingMemory * workerCount) + (controlOfferingMemory * controlCount);
        Assert.assertEquals(expectedCpu, pair.first());
        Assert.assertEquals(expectedMemory, pair.second());
    }

    @Test
    public void testIsAnyNodeOfferingEmptyNullMap() {
        Assert.assertTrue(kubernetesClusterManager.isAnyNodeOfferingEmpty(null));
    }

    @Test
    public void testIsAnyNodeOfferingEmptyNullValue() {
        Map<String, Long> map = new HashMap<>();
        map.put(WORKER.name(), 1L);
        map.put(CONTROL.name(), null);
        map.put(ETCD.name(), 2L);
        Assert.assertTrue(kubernetesClusterManager.isAnyNodeOfferingEmpty(map));
    }

    @Test
    public void testIsAnyNodeOfferingEmpty() {
        Map<String, Long> map = new HashMap<>();
        map.put(WORKER.name(), 1L);
        map.put(CONTROL.name(), 2L);
        Assert.assertFalse(kubernetesClusterManager.isAnyNodeOfferingEmpty(map));
    }

    @Test
    public void testCreateNodeTypeToServiceOfferingMapNullMap() {
        KubernetesClusterVO clusterVO = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(clusterVO.getServiceOfferingId()).thenReturn(1L);
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(1L)).thenReturn(offering);
        Map<String, ServiceOffering> mapping = kubernetesClusterManager.createNodeTypeToServiceOfferingMap(new HashMap<>(), null, clusterVO);
        Assert.assertFalse(MapUtils.isEmpty(mapping));
        Assert.assertTrue(mapping.containsKey(DEFAULT.name()));
        Assert.assertEquals(offering, mapping.get(DEFAULT.name()));
    }

    @Test
    public void testCreateNodeTypeToServiceOfferingMap() {
        Map<String, Long> idsMap = new HashMap<>();
        long workerOfferingId = 1L;
        long controlOfferingId = 2L;
        idsMap.put(WORKER.name(), workerOfferingId);
        idsMap.put(CONTROL.name(), controlOfferingId);

        ServiceOfferingVO workerOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(workerOfferingId)).thenReturn(workerOffering);
        ServiceOfferingVO controlOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOfferingDao.findById(controlOfferingId)).thenReturn(controlOffering);

        Map<String, ServiceOffering> mapping = kubernetesClusterManager.createNodeTypeToServiceOfferingMap(idsMap, null, null);
        Assert.assertEquals(2, mapping.size());
        Assert.assertTrue(mapping.containsKey(WORKER.name()) && mapping.containsKey(CONTROL.name()));
        Assert.assertEquals(workerOffering, mapping.get(WORKER.name()));
        Assert.assertEquals(controlOffering, mapping.get(CONTROL.name()));
    }

    @Test
    public void testGetCksClusterPreferredArchDifferentArchsPreferCKSIsoArch() {
        String systemVMArch = "x86_64";
        VMTemplateVO cksIso = Mockito.mock(VMTemplateVO.class);
        Mockito.when(cksIso.getArch()).thenReturn(CPU.CPUArch.arm64);
        String cksClusterPreferredArch = kubernetesClusterManager.getCksClusterPreferredArch(systemVMArch, cksIso);
        Assert.assertEquals(CPU.CPUArch.arm64.getType(), cksClusterPreferredArch);
    }

    @Test
    public void testGetCksClusterPreferredArchSameArch() {
        String systemVMArch = "x86_64";
        VMTemplateVO cksIso = Mockito.mock(VMTemplateVO.class);
        Mockito.when(cksIso.getArch()).thenReturn(CPU.CPUArch.amd64);
        String cksClusterPreferredArch = kubernetesClusterManager.getCksClusterPreferredArch(systemVMArch, cksIso);
        Assert.assertEquals(CPU.CPUArch.amd64.getType(), cksClusterPreferredArch);
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeControl() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        AffinityGroupVO ag1 = Mockito.mock(AffinityGroupVO.class);
        AffinityGroupVO ag2 = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(ag1.getUuid()).thenReturn("uuid-1");
        Mockito.when(ag1.getName()).thenReturn("affinity-group-1");
        Mockito.when(ag2.getUuid()).thenReturn("uuid-2");
        Mockito.when(ag2.getName()).thenReturn("affinity-group-2");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, CONTROL.name()))
            .thenReturn(Arrays.asList(1L, 2L));
        Mockito.when(affinityGroupDao.findById(1L)).thenReturn(ag1);
        Mockito.when(affinityGroupDao.findById(2L)).thenReturn(ag2);

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, CONTROL.name());

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, CONTROL.name());
        Mockito.verify(affinityGroupDao).findById(1L);
        Mockito.verify(affinityGroupDao).findById(2L);
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeWorker() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        AffinityGroupVO ag = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(ag.getUuid()).thenReturn("worker-uuid");
        Mockito.when(ag.getName()).thenReturn("worker-affinity");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(ag);

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, WORKER.name());

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, WORKER.name());
        Mockito.verify(affinityGroupDao).findById(10L);
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeEtcd() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        AffinityGroupVO ag = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(ag.getUuid()).thenReturn("etcd-uuid");
        Mockito.when(ag.getName()).thenReturn("etcd-affinity");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, ETCD.name()))
            .thenReturn(Arrays.asList(20L));
        Mockito.when(affinityGroupDao.findById(20L)).thenReturn(ag);

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, ETCD.name());

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, ETCD.name());
        Mockito.verify(affinityGroupDao).findById(20L);
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeEmptyList() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, CONTROL.name()))
            .thenReturn(Collections.emptyList());

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, CONTROL.name());

        Mockito.verify(affinityGroupDao, Mockito.never()).findById(Mockito.anyLong());
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeNullList() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, ETCD.name()))
            .thenReturn(null);

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, ETCD.name());

        Mockito.verify(affinityGroupDao, Mockito.never()).findById(Mockito.anyLong());
    }

    @Test
    public void testSetAffinityGroupResponseForNodeTypeNullAffinityGroup() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        AffinityGroupVO ag1 = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(ag1.getUuid()).thenReturn("uuid-1");
        Mockito.when(ag1.getName()).thenReturn("affinity-group-1");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, CONTROL.name()))
            .thenReturn(Arrays.asList(1L, 2L));
        Mockito.when(affinityGroupDao.findById(1L)).thenReturn(ag1);
        Mockito.when(affinityGroupDao.findById(2L)).thenReturn(null);

        kubernetesClusterManager.setAffinityGroupResponseForNodeType(response, clusterId, CONTROL.name());

        Mockito.verify(affinityGroupDao).findById(1L);
        Mockito.verify(affinityGroupDao).findById(2L);
    }

    @Test
    public void testSetNodeTypeAffinityGroupResponse() {
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        long clusterId = 1L;

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(Mockito.eq(clusterId), Mockito.anyString()))
            .thenReturn(Collections.emptyList());

        kubernetesClusterManager.setNodeTypeAffinityGroupResponse(response, clusterId);

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, CONTROL.name());
        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, WORKER.name());
        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(clusterId, ETCD.name());
    }

    @Test
    public void testValidateNodeAffinityGroupsNoAffinityGroups() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        List<Long> nodeIds = Arrays.asList(100L, 101L);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Collections.emptyList());

        kubernetesClusterManager.validateNodeAffinityGroups(nodeIds, cluster);

        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).listByClusterIdAndVmType(Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testValidateNodeAffinityGroupsNullAffinityGroups() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        List<Long> nodeIds = Arrays.asList(100L, 101L);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(null);

        kubernetesClusterManager.validateNodeAffinityGroups(nodeIds, cluster);

        Mockito.verify(kubernetesClusterVmMapDao, Mockito.never()).listByClusterIdAndVmType(Mockito.anyLong(), Mockito.any());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeAffinityGroupsAntiAffinityNewNodeOnExistingHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;
        Long existingWorkerVmId = 200L;
        Long sharedHostId = 1000L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(sharedHostId);
        Mockito.when(newNode.getInstanceName()).thenReturn("new-node-vm");

        VMInstanceVO existingWorkerVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(existingWorkerVm.getHostId()).thenReturn(sharedHostId);

        KubernetesClusterVmMapVO workerVmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(workerVmMap.getVmId()).thenReturn(existingWorkerVmId);

        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getName()).thenReturn("host-1");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Arrays.asList(workerVmMap));
        Mockito.when(vmInstanceDao.findById(existingWorkerVmId)).thenReturn(existingWorkerVm);
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);
        Mockito.when(hostDao.findById(sharedHostId)).thenReturn(host);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);
    }

    @Test
    public void testValidateNodeAffinityGroupsAntiAffinityNewNodeOnDifferentHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;
        Long existingWorkerVmId = 200L;
        Long existingHostId = 1000L;
        Long newNodeHostId = 1001L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(newNodeHostId);

        VMInstanceVO existingWorkerVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(existingWorkerVm.getHostId()).thenReturn(existingHostId);

        KubernetesClusterVmMapVO workerVmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(workerVmMap.getVmId()).thenReturn(existingWorkerVmId);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Arrays.asList(workerVmMap));
        Mockito.when(vmInstanceDao.findById(existingWorkerVmId)).thenReturn(existingWorkerVm);
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name());
    }

    @Test
    public void testValidateNodeAffinityGroupsAffinityNewNodeOnSameHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;
        Long existingWorkerVmId = 200L;
        Long sharedHostId = 1000L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(affinityGroup.getType()).thenReturn("host affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(sharedHostId);

        VMInstanceVO existingWorkerVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(existingWorkerVm.getHostId()).thenReturn(sharedHostId);

        KubernetesClusterVmMapVO workerVmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(workerVmMap.getVmId()).thenReturn(existingWorkerVmId);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Arrays.asList(workerVmMap));
        Mockito.when(vmInstanceDao.findById(existingWorkerVmId)).thenReturn(existingWorkerVm);
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeAffinityGroupsAffinityNewNodeOnDifferentHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;
        Long existingWorkerVmId = 200L;
        Long existingHostId = 1000L;
        Long newNodeHostId = 1001L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(affinityGroup.getType()).thenReturn("host affinity");
        Mockito.when(affinityGroup.getName()).thenReturn("affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(newNodeHostId);
        Mockito.when(newNode.getInstanceName()).thenReturn("new-node-vm");

        VMInstanceVO existingWorkerVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(existingWorkerVm.getHostId()).thenReturn(existingHostId);

        KubernetesClusterVmMapVO workerVmMap = Mockito.mock(KubernetesClusterVmMapVO.class);
        Mockito.when(workerVmMap.getVmId()).thenReturn(existingWorkerVmId);

        HostVO newHost = Mockito.mock(HostVO.class);
        Mockito.when(newHost.getName()).thenReturn("host-2");

        HostVO existingHost = Mockito.mock(HostVO.class);
        Mockito.when(existingHost.getName()).thenReturn("host-1");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Arrays.asList(workerVmMap));
        Mockito.when(vmInstanceDao.findById(existingWorkerVmId)).thenReturn(existingWorkerVm);
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);
        Mockito.when(hostDao.findById(newNodeHostId)).thenReturn(newHost);
        Mockito.when(hostDao.findById(existingHostId)).thenReturn(existingHost);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeAffinityGroupsAntiAffinityMultipleNewNodesOnSameHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId1 = 100L;
        Long newNodeId2 = 101L;
        Long sharedHostId = 1000L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.lenient().when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        VMInstanceVO newNode1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode1.getHostId()).thenReturn(sharedHostId);
        Mockito.lenient().when(newNode1.getInstanceName()).thenReturn("new-node-vm-1");

        VMInstanceVO newNode2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode2.getHostId()).thenReturn(sharedHostId);
        Mockito.when(newNode2.getInstanceName()).thenReturn("new-node-vm-2");

        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getName()).thenReturn("host-1");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Collections.emptyList());
        Mockito.when(vmInstanceDao.findById(newNodeId1)).thenReturn(newNode1);
        Mockito.when(vmInstanceDao.findById(newNodeId2)).thenReturn(newNode2);
        Mockito.when(hostDao.findById(sharedHostId)).thenReturn(host);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId1, newNodeId2), cluster);
    }

    @Test
    public void testValidateNodeAffinityGroupsAntiAffinityMultipleNewNodesOnDifferentHosts() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId1 = 100L;
        Long newNodeId2 = 101L;
        Long hostId1 = 1000L;
        Long hostId2 = 1001L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.lenient().when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        VMInstanceVO newNode1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode1.getHostId()).thenReturn(hostId1);

        VMInstanceVO newNode2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode2.getHostId()).thenReturn(hostId2);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Collections.emptyList());
        Mockito.when(vmInstanceDao.findById(newNodeId1)).thenReturn(newNode1);
        Mockito.when(vmInstanceDao.findById(newNodeId2)).thenReturn(newNode2);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId1, newNodeId2), cluster);

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name());
    }

    @Test
    public void testValidateNodeAffinityGroupsNodeWithNullHost() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.lenient().when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(null);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Collections.emptyList());
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);

        Mockito.verify(vmInstanceDao, Mockito.atLeastOnce()).findById(newNodeId);
    }

    @Test
    public void testValidateNodeAffinityGroupsNullNode() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.lenient().when(affinityGroup.getType()).thenReturn("host anti-affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("anti-affinity-group");

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Collections.emptyList());
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(null);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);

        Mockito.verify(vmInstanceDao, Mockito.atLeastOnce()).findById(newNodeId);
    }

    @Test
    public void testValidateNodeAffinityGroupsAffinityNoExistingWorkers() {
        KubernetesCluster cluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getName()).thenReturn("test-cluster");

        Long newNodeId = 100L;
        Long newNodeHostId = 1000L;

        AffinityGroupVO affinityGroup = Mockito.mock(AffinityGroupVO.class);
        Mockito.lenient().when(affinityGroup.getType()).thenReturn("host affinity");
        Mockito.lenient().when(affinityGroup.getName()).thenReturn("affinity-group");

        VMInstanceVO newNode = Mockito.mock(VMInstanceVO.class);
        Mockito.when(newNode.getHostId()).thenReturn(newNodeHostId);

        Mockito.when(kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name()))
            .thenReturn(Arrays.asList(10L));
        Mockito.when(affinityGroupDao.findById(10L)).thenReturn(affinityGroup);
        Mockito.when(kubernetesClusterVmMapDao.listByClusterIdAndVmType(1L, WORKER))
            .thenReturn(Collections.emptyList());
        Mockito.when(vmInstanceDao.findById(newNodeId)).thenReturn(newNode);

        kubernetesClusterManager.validateNodeAffinityGroups(Arrays.asList(newNodeId), cluster);

        Mockito.verify(kubernetesClusterAffinityGroupMapDao).listAffinityGroupIdsByClusterIdAndNodeType(1L, WORKER.name());
    }

    private VMTemplateVO mockNodeGroupTemplate(long id, boolean forCks, Hypervisor.HypervisorType hypervisorType, CPU.CPUArch arch) {
        VMTemplateVO template = Mockito.mock(VMTemplateVO.class);
        Mockito.lenient().when(template.getId()).thenReturn(id);
        Mockito.lenient().when(template.getName()).thenReturn("template-" + id);
        Mockito.lenient().when(template.isForCks()).thenReturn(forCks);
        Mockito.lenient().when(template.getHypervisorType()).thenReturn(hypervisorType);
        Mockito.lenient().when(template.getArch()).thenReturn(arch);
        Mockito.lenient().when(templateDao.findById(id)).thenReturn(template);
        return template;
    }

    private KubernetesClusterVO mockNodeGroupCluster() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.lenient().when(cluster.getName()).thenReturn("cluster");
        Mockito.lenient().when(cluster.getTemplateId()).thenReturn(1L);
        Mockito.lenient().when(cluster.getWorkerNodeTemplateId()).thenReturn(2L);
        Mockito.lenient().when(cluster.getZoneId()).thenReturn(5L);
        mockNodeGroupTemplate(1L, false, Hypervisor.HypervisorType.KVM, CPU.CPUArch.amd64);
        return cluster;
    }

    @Test
    public void testValidateNodeGroupTemplateDefaultsToWorkerTemplate() {
        KubernetesClusterVO cluster = mockNodeGroupCluster();
        VMTemplateVO workerTemplate = mockNodeGroupTemplate(2L, true, Hypervisor.HypervisorType.KVM, CPU.CPUArch.amd64);
        Mockito.when(templateJoinDao.newTemplateView(workerTemplate, 5L, true)).thenReturn(List.of(Mockito.mock(TemplateJoinVO.class)));
        Assert.assertSame(workerTemplate, kubernetesClusterManager.validateNodeGroupTemplate(null, cluster));
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupTemplateNotForCks() {
        KubernetesClusterVO cluster = mockNodeGroupCluster();
        mockNodeGroupTemplate(3L, false, Hypervisor.HypervisorType.KVM, CPU.CPUArch.amd64);
        kubernetesClusterManager.validateNodeGroupTemplate(3L, cluster);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupTemplateDifferentArch() {
        KubernetesClusterVO cluster = mockNodeGroupCluster();
        mockNodeGroupTemplate(3L, true, Hypervisor.HypervisorType.KVM, CPU.CPUArch.arm64);
        kubernetesClusterManager.validateNodeGroupTemplate(3L, cluster);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupTemplateNotReady() {
        KubernetesClusterVO cluster = mockNodeGroupCluster();
        VMTemplateVO template = mockNodeGroupTemplate(3L, true, Hypervisor.HypervisorType.KVM, CPU.CPUArch.amd64);
        Mockito.when(templateJoinDao.newTemplateView(template, 5L, true)).thenReturn(Collections.emptyList());
        kubernetesClusterManager.validateNodeGroupTemplate(3L, cluster);
    }
    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupSizeDefaultNodeGroupEmpty() {
        kubernetesClusterManager.validateNodeGroupSize(true, false, null, null, 0);
    }

    @Test
    public void testValidateNodeGroupSizeEmptyNodeGroup() {
        kubernetesClusterManager.validateNodeGroupSize(false, false, null, null, 0);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupSizeAboveAutoscalingMaxSize() {
        kubernetesClusterManager.validateNodeGroupSize(false, true, 1L, 3L, 4);
    }

    @Test
    public void testValidateNodeGroupSizeWithinAutoscalingRange() {
        kubernetesClusterManager.validateNodeGroupSize(false, true, 0L, 3L, 3);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testValidateNodeGroupTaintsDefaultNodeGroupNoSchedule() {
        kubernetesClusterManager.validateNodeGroupTaints(true, List.of(new KubernetesClusterNodeGroupUtil.Taint("gpu", "true", "NoSchedule")));
    }

    @Test
    public void testValidateNodeGroupTaintsDefaultNodeGroupPreferNoSchedule() {
        kubernetesClusterManager.validateNodeGroupTaints(true, List.of(new KubernetesClusterNodeGroupUtil.Taint("gpu", "true", "PreferNoSchedule")));
        kubernetesClusterManager.validateNodeGroupTaints(false, List.of(new KubernetesClusterNodeGroupUtil.Taint("gpu", "true", "NoExecute")));
    }

    private void mockKubernetesClusterLock() {
        Mockito.doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(2)).get())
                .when(kubernetesClusterManager).executeWithKubernetesClusterLock(Mockito.anyLong(), Mockito.anyString(), Mockito.any());
    }

    private KubernetesClusterNodeGroupVO mockNodeGroup(long id, KubernetesClusterNodeGroup.State state) {
        KubernetesClusterNodeGroupVO nodeGroup = Mockito.mock(KubernetesClusterNodeGroupVO.class);
        Mockito.lenient().when(nodeGroup.getId()).thenReturn(id);
        Mockito.lenient().when(nodeGroup.getName()).thenReturn("group-" + id);
        Mockito.lenient().when(nodeGroup.getState()).thenReturn(state);
        Mockito.lenient().when(kubernetesClusterNodeGroupDao.findById(id)).thenReturn(nodeGroup);
        return nodeGroup;
    }

    private KubernetesClusterVO mockClusterInState(KubernetesCluster.State state) {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.lenient().when(cluster.getName()).thenReturn("cluster");
        Mockito.lenient().when(cluster.getState()).thenReturn(state);
        Mockito.when(kubernetesClusterDao.findById(1L)).thenReturn(cluster);
        return cluster;
    }

    @Test
    public void testStartNodeGroupOperationOnRunningCluster() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Running);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Ready);
        Mockito.doReturn(true).when(kubernetesClusterManager).stateTransitTo(1L, KubernetesCluster.Event.ScaleUpRequested);

        kubernetesClusterManager.startNodeGroupOperation(1L, nodeGroup, KubernetesClusterNodeGroup.State.Scaling, false, (cluster, group) -> null);

        Mockito.verify(nodeGroup).setState(KubernetesClusterNodeGroup.State.Scaling);
        Mockito.verify(kubernetesClusterNodeGroupDao).update(2L, nodeGroup);
    }

    @Test
    public void testStartNodeGroupOperationWhileOtherNodeGroupScaling() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Scaling);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Ready);
        KubernetesClusterNodeGroupVO otherNodeGroup = mockNodeGroup(3L, KubernetesClusterNodeGroup.State.Scaling);
        Mockito.when(kubernetesClusterNodeGroupDao.listByClusterId(1L)).thenReturn(List.of(nodeGroup, otherNodeGroup));

        kubernetesClusterManager.startNodeGroupOperation(1L, nodeGroup, KubernetesClusterNodeGroup.State.Updating, false, (cluster, group) -> null);

        Mockito.verify(kubernetesClusterManager, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.verify(nodeGroup).setState(KubernetesClusterNodeGroup.State.Updating);
    }

    @Test(expected = PermissionDeniedException.class)
    public void testStartNodeGroupOperationWhileClusterScaling() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Scaling);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Ready);
        Mockito.when(kubernetesClusterNodeGroupDao.listByClusterId(1L)).thenReturn(List.of(nodeGroup));

        kubernetesClusterManager.startNodeGroupOperation(1L, nodeGroup, KubernetesClusterNodeGroup.State.Scaling, false, (cluster, group) -> null);
    }

    @Test(expected = PermissionDeniedException.class)
    public void testStartNodeGroupOperationOnBusyNodeGroup() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Scaling);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Deleting);

        kubernetesClusterManager.startNodeGroupOperation(1L, nodeGroup, KubernetesClusterNodeGroup.State.Scaling, false, (cluster, group) -> null);
    }

    @Test
    public void testFinishLastNodeGroupOperation() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Scaling);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Ready);
        Mockito.when(kubernetesClusterNodeGroupDao.listByClusterId(1L)).thenReturn(List.of(nodeGroup));
        Mockito.doReturn(true).when(kubernetesClusterManager).stateTransitTo(1L, KubernetesCluster.Event.OperationSucceeded);

        kubernetesClusterManager.finishNodeGroupOperation(1L, 2L, false);

        Mockito.verify(nodeGroup).setState(KubernetesClusterNodeGroup.State.Error);
        Mockito.verify(kubernetesClusterManager).stateTransitTo(1L, KubernetesCluster.Event.OperationSucceeded);
    }

    @Test
    public void testFinishNodeGroupOperationWhileOtherNodeGroupScaling() {
        mockKubernetesClusterLock();
        mockClusterInState(KubernetesCluster.State.Scaling);
        KubernetesClusterNodeGroupVO nodeGroup = mockNodeGroup(2L, KubernetesClusterNodeGroup.State.Ready);
        KubernetesClusterNodeGroupVO otherNodeGroup = mockNodeGroup(3L, KubernetesClusterNodeGroup.State.Scaling);
        Mockito.when(kubernetesClusterNodeGroupDao.listByClusterId(1L)).thenReturn(List.of(nodeGroup, otherNodeGroup));

        kubernetesClusterManager.finishNodeGroupOperation(1L, 2L, true);

        Mockito.verify(nodeGroup).setState(KubernetesClusterNodeGroup.State.Ready);
        Mockito.verify(kubernetesClusterManager, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
    }

    private KubernetesClusterVO mockClusterForDefaultAntiAffinity() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(cluster.getUuid()).thenReturn("abc");
        return cluster;
    }

    private Account mockOwnerForDefaultAntiAffinity() {
        Account owner = Mockito.mock(Account.class);
        Mockito.when(owner.getId()).thenReturn(5L);
        return owner;
    }

    private void mockPersistedAffinityGroups() {
        Mockito.when(affinityGroupService.isAffinityGroupProcessorAvailable(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI)).thenReturn(true);
        Mockito.when(affinityGroupDao.persist(Mockito.any(AffinityGroupVO.class))).thenAnswer(invocation -> {
            AffinityGroupVO group = Mockito.spy((AffinityGroupVO) invocation.getArgument(0));
            Mockito.doReturn(group.getName().endsWith("-control") ? 10L : 20L).when(group).getId();
            return group;
        });
    }

    @Test
    public void addDefaultAntiAffinityGroupsCreatesNonStrictGroupPerNodeType() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Account owner = mockOwnerForDefaultAntiAffinity();
        mockPersistedAffinityGroups();

        Map<String, List<Long>> result = kubernetesClusterManager.addDefaultAntiAffinityGroups(cluster, owner,
                Map.of(CONTROL.name(), 3L, WORKER.name(), 2L, ETCD.name(), 0L), new HashMap<>());

        Assert.assertEquals(List.of(10L), result.get(CONTROL.name()));
        Assert.assertEquals(List.of(20L), result.get(WORKER.name()));
        Assert.assertFalse(result.containsKey(ETCD.name()));
        Mockito.verify(affinityGroupDao).persist(Mockito.argThat((AffinityGroupVO g) ->
                "cks-abc-control".equals(g.getName()) && AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI.equals(g.getType()) && g.getAccountId() == 5L));
        Mockito.verify(affinityGroupDao).persist(Mockito.argThat((AffinityGroupVO g) -> "cks-abc-worker".equals(g.getName())));
    }

    @Test
    public void addDefaultAntiAffinityGroupsKeepsUserGroups() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Account owner = mockOwnerForDefaultAntiAffinity();
        mockPersistedAffinityGroups();
        Map<String, List<Long>> userMap = new HashMap<>();
        userMap.put(WORKER.name(), List.of(99L));

        Map<String, List<Long>> result = kubernetesClusterManager.addDefaultAntiAffinityGroups(cluster, owner,
                Map.of(CONTROL.name(), 3L, WORKER.name(), 2L, ETCD.name(), 0L), userMap);

        Assert.assertEquals(List.of(99L), result.get(WORKER.name()));
        Assert.assertEquals(List.of(10L), result.get(CONTROL.name()));
        Mockito.verify(affinityGroupDao, Mockito.times(1)).persist(Mockito.any(AffinityGroupVO.class));
    }

    @Test
    public void addDefaultAntiAffinityGroupsSkipsSingleControlAndEtcdNode() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Account owner = mockOwnerForDefaultAntiAffinity();
        mockPersistedAffinityGroups();

        Map<String, List<Long>> result = kubernetesClusterManager.addDefaultAntiAffinityGroups(cluster, owner,
                Map.of(CONTROL.name(), 1L, WORKER.name(), 1L, ETCD.name(), 1L), null);

        Assert.assertEquals(Map.of(WORKER.name(), List.of(20L)), result);
    }

    @Test
    public void addDefaultAntiAffinityGroupsSkippedWhenProcessorUnavailable() {
        KubernetesClusterVO cluster = Mockito.mock(KubernetesClusterVO.class);
        Account owner = Mockito.mock(Account.class);
        Mockito.when(affinityGroupService.isAffinityGroupProcessorAvailable(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI)).thenReturn(false);

        Map<String, List<Long>> result = kubernetesClusterManager.addDefaultAntiAffinityGroups(cluster, owner,
                Map.of(CONTROL.name(), 1L, WORKER.name(), 1L, ETCD.name(), 0L), null);

        Assert.assertTrue(result.isEmpty());
        Mockito.verify(affinityGroupDao, Mockito.never()).persist(Mockito.any(AffinityGroupVO.class));
    }

    @Test
    public void addDefaultAntiAffinityGroupsSkippedWhenDisabled() throws Exception {
        overrideDefaultConfigValue(KubernetesClusterService.KubernetesClusterDefaultAntiAffinityEnabled, "_defaultValue", "false");
        overrideDefaultConfigValue(KubernetesClusterService.KubernetesClusterDefaultAntiAffinityEnabled, "_value", null);
        try {
            Map<String, List<Long>> result = kubernetesClusterManager.addDefaultAntiAffinityGroups(
                    Mockito.mock(KubernetesClusterVO.class), Mockito.mock(Account.class),
                    Map.of(CONTROL.name(), 1L, WORKER.name(), 1L, ETCD.name(), 0L), null);
            Assert.assertTrue(result.isEmpty());
            Mockito.verifyNoInteractions(affinityGroupService);
        } finally {
            overrideDefaultConfigValue(KubernetesClusterService.KubernetesClusterDefaultAntiAffinityEnabled, "_defaultValue", "true");
            overrideDefaultConfigValue(KubernetesClusterService.KubernetesClusterDefaultAntiAffinityEnabled, "_value", null);
        }
    }

    @Test
    public void deleteDefaultAntiAffinityGroupsDeletesOnlyCksGroups() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Mockito.when(cluster.getAccountId()).thenReturn(5L);
        AffinityGroupVO control = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(control.getId()).thenReturn(10L);
        Mockito.when(control.getType()).thenReturn(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI);
        AffinityGroupVO worker = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(worker.getType()).thenReturn("host affinity");
        Mockito.when(affinityGroupDao.findByAccountAndNames(5L, "cks-abc-worker", "cks-abc-control", "cks-abc-etcd"))
                .thenReturn(List.of(control, worker));
        Mockito.when(affinityGroupVMMapDao.listVmIdsByAffinityGroup(10L)).thenReturn(List.of(7L, 8L));
        VMInstanceVO destroyedVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(destroyedVm.getState()).thenReturn(VirtualMachine.State.Destroyed);
        Mockito.when(vmInstanceDao.findById(8L)).thenReturn(destroyedVm);

        kubernetesClusterManager.deleteDefaultAntiAffinityGroups(cluster);

        Mockito.verify(affinityGroupService).deleteAffinityGroup(10L, null, null, null, null);
        Mockito.verifyNoMoreInteractions(affinityGroupService);
    }

    @Test
    public void deleteDefaultAntiAffinityGroupsKeepsGroupWithLiveVms() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Mockito.when(cluster.getAccountId()).thenReturn(5L);
        AffinityGroupVO control = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(control.getId()).thenReturn(10L);
        Mockito.when(control.getType()).thenReturn(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI);
        Mockito.when(affinityGroupDao.findByAccountAndNames(5L, "cks-abc-worker", "cks-abc-control", "cks-abc-etcd"))
                .thenReturn(List.of(control));
        Mockito.when(affinityGroupVMMapDao.listVmIdsByAffinityGroup(10L)).thenReturn(List.of(7L));
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Stopped);
        Mockito.when(vmInstanceDao.findById(7L)).thenReturn(vm);

        kubernetesClusterManager.deleteDefaultAntiAffinityGroups(cluster);

        Mockito.verifyNoInteractions(affinityGroupService);
    }

    @Test
    public void deleteDefaultAntiAffinityGroupsKeepsGroupUsedByAnotherCluster() {
        KubernetesClusterVO cluster = mockClusterForDefaultAntiAffinity();
        Mockito.when(cluster.getAccountId()).thenReturn(5L);
        AffinityGroupVO worker = Mockito.mock(AffinityGroupVO.class);
        Mockito.when(worker.getId()).thenReturn(20L);
        Mockito.when(worker.getType()).thenReturn(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI);
        Mockito.when(affinityGroupDao.findByAccountAndNames(5L, "cks-abc-worker", "cks-abc-control", "cks-abc-etcd"))
                .thenReturn(List.of(worker));
        Mockito.when(kubernetesClusterAffinityGroupMapDao.listByAffinityGroupId(20L))
                .thenReturn(List.of(new KubernetesClusterAffinityGroupMapVO(2L, WORKER.name(), 20L)));

        kubernetesClusterManager.deleteDefaultAntiAffinityGroups(cluster);

        Mockito.verifyNoInteractions(affinityGroupService);
    }

    @Test
    public void testCheckIfVmsAssociatedWithBackupOfferingSkipsMissingVms() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getBackupOfferingId()).thenReturn(null);
        Assert.assertFalse(KubernetesClusterManagerImpl.checkIfVmsAssociatedWithBackupOffering(Arrays.asList(null, vm)));
        Mockito.when(vm.getBackupOfferingId()).thenReturn(1L);
        Assert.assertTrue(KubernetesClusterManagerImpl.checkIfVmsAssociatedWithBackupOffering(Arrays.asList(null, vm)));
    }
}
