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

package org.apache.cloudstack.cluster;

import com.cloud.api.query.dao.HostJoinDao;
import com.cloud.api.query.vo.HostJoinVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventVO;
import com.cloud.event.dao.EventDao;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.deploy.DeploymentPlanner.ExcludeList;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.deploy.DataCenterDeployment;
import com.cloud.host.dao.HostDao;
import com.cloud.offering.ServiceOffering;
import com.cloud.org.Cluster;
import com.cloud.org.Grouping;
import com.cloud.server.ManagementServer;
import com.cloud.service.ServiceOfferingVO;
import org.apache.cloudstack.affinity.AffinityGroupVMMapVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.apache.cloudstack.api.command.admin.cluster.GenerateClusterDrsPlanCmd;
import org.apache.cloudstack.api.response.ClusterDrsPlanMigrationResponse;
import org.apache.cloudstack.api.response.ClusterDrsPlanResponse;
import org.apache.cloudstack.cluster.dao.ClusterDrsPlanDao;
import org.apache.cloudstack.cluster.dao.ClusterDrsPlanMigrationDao;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.messagebus.MessageBus;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.ArgumentCaptor;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import javax.naming.ConfigurationException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;

@RunWith(MockitoJUnitRunner.class)
public class ClusterDrsServiceImplTest {

    @Mock
    ClusterDrsAlgorithm condensedAlgorithm;

    @Mock
    ManagementServer managementServer;

    @Mock
    ClusterDrsAlgorithm balancedAlgorithm;

    @Mock
    GenerateClusterDrsPlanCmd cmd;

    AutoCloseable closeable;

    @Mock
    private ClusterDao clusterDao;

    @Mock
    private ClusterDrsPlanDao drsPlanDao;

    @Mock
    private ClusterDrsPlanMigrationDao drsPlanMigrationDao;

    @Mock
    private EventDao eventDao;

    @Mock
    private HostDao hostDao;

    @Mock
    private HostJoinDao hostJoinDao;

    @Mock
    private ServiceOfferingDao serviceOfferingDao;

    @Mock
    private VMInstanceDao vmInstanceDao;

    @Mock
    private AffinityGroupVMMapDao affinityGroupVMMapDao;

    @Mock
    private AsyncJobManager asyncJobManager;

    @Mock
    private VMInstanceDetailsDao vmInstanceDetailsDao;

    @Mock
    private MessageBus messageBus;

    @Spy
    @InjectMocks
    private ClusterDrsServiceImpl clusterDrsService = new ClusterDrsServiceImpl();

    private MockedStatic<GlobalLock> globalLockMocked;

    @Before
    public void setUp() throws NoSuchFieldException, IllegalAccessException {
        closeable = MockitoAnnotations.openMocks(this);

        HashMap<String, ClusterDrsAlgorithm> drsAlgorithmMap = new HashMap<>();
        drsAlgorithmMap.put("balanced", balancedAlgorithm);
        drsAlgorithmMap.put("condensed", condensedAlgorithm);

        clusterDrsService.setDrsAlgorithms(List.of(new ClusterDrsAlgorithm[]{balancedAlgorithm, condensedAlgorithm}));
        ReflectionTestUtils.setField(clusterDrsService, "drsAlgorithmMap", drsAlgorithmMap);
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(clusterDrsService.ClusterDrsAlgorithm, "balanced");
        Mockito.when(cmd.getId()).thenReturn(1L);

        globalLockMocked = Mockito.mockStatic(GlobalLock.class);
        GlobalLock lock = Mockito.mock(GlobalLock.class);
        Mockito.when(GlobalLock.getInternLock("cluster.drs.1")).thenReturn(lock);
    }

    @After
    public void tearDown() throws Exception {
        globalLockMocked.close();
        closeable.close();
    }

    @Test
    public void testGetCommands() {
        assertFalse(clusterDrsService.getCommands().isEmpty());
    }

    @Test
    public void testGetDrsPlan() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        HostVO host2 = Mockito.mock(HostVO.class);
        Mockito.when(host2.getId()).thenReturn(2L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        VMInstanceVO vm2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm2.getHostId()).thenReturn(2L);
        Mockito.when(vm2.getId()).thenReturn(2L);
        Mockito.when(vm2.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm2.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);
        hostList.add(host2);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);

        HostJoinVO hostJoin2 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin2.getId()).thenReturn(2L);
        Mockito.when(hostJoin2.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin2.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin2.getMemUsedCapacity()).thenReturn(1024L);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);
        vmList.add(vm2);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOffering.getCpu()).thenReturn(1);
        Mockito.when(serviceOffering.getRamSize()).thenReturn(1024);
        Mockito.when(serviceOffering.getSpeed()).thenReturn(1000);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(
                true, false);

        Mockito.doReturn(new Pair<>(vm1, host2)).when(clusterDrsService).getBestMigration(
                Mockito.any(Cluster.class), Mockito.any(ClusterDrsAlgorithm.class),
                Mockito.anyList(), Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap(),
                Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap());
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(
                serviceOffering);
        Mockito.when(hostJoinDao.searchByIds(host1.getId(), host2.getId())).thenReturn(List.of(hostJoin1, hostJoin2));

        List<Ternary<VirtualMachine, Host, Host>> iterations = clusterDrsService.getDrsPlan(cluster, 5);

        Mockito.verify(hostDao, Mockito.times(1)).findByClusterId(1L);
        Mockito.verify(vmInstanceDao, Mockito.times(1)).listByClusterId(1L);
        Mockito.verify(balancedAlgorithm, Mockito.times(2)).needsDrs(Mockito.any(), Mockito.anyList(),
                Mockito.anyList());

        assertEquals(1, iterations.size());
    }

    @Test
    public void testGetDrsPlanWithDisabledCluster() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Disabled);

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
    }

    @Test
    public void testGetDrsPlanWithZeroMaxIterations() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 0);
        assertEquals(0, result.size());
    }

    @Test
    public void testGetDrsPlanWithNegativeMaxIterations() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, -1);
        assertEquals(0, result.size());
    }

    @Test
    public void testGetDrsPlanWithSystemVMs() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO systemVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(systemVm.getId()).thenReturn(1L);
        Mockito.when(systemVm.getHostId()).thenReturn(1L);
        Mockito.when(systemVm.getType()).thenReturn(VirtualMachine.Type.SecondaryStorageVm);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(systemVm);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        Mockito.verify(managementServer, Mockito.never()).listHostsForMigrationOfVM(
                Mockito.eq(systemVm), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithNonRunningVMs() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO stoppedVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(stoppedVm.getId()).thenReturn(1L);
        Mockito.when(stoppedVm.getHostId()).thenReturn(1L);
        Mockito.when(stoppedVm.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(stoppedVm.getState()).thenReturn(VirtualMachine.State.Stopped);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(stoppedVm);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        Mockito.verify(managementServer, Mockito.never()).listHostsForMigrationOfVM(
                Mockito.eq(stoppedVm), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithSkipDrsFlag() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO skippedVm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(skippedVm.getId()).thenReturn(1L);
        Mockito.when(skippedVm.getHostId()).thenReturn(1L);
        Mockito.when(skippedVm.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(skippedVm.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(skippedVm);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        // Return the SKIP_DRS detail for skippedVm so the flag is actually honoured
        VMInstanceDetailVO skipDrsDetail = new VMInstanceDetailVO(1L, VmDetailConstants.SKIP_DRS, "true", true);
        Mockito.when(vmInstanceDetailsDao.listDetailsForResourceIdsAndKey(Mockito.anyList(),
                Mockito.eq(VmDetailConstants.SKIP_DRS))).thenReturn(List.of(skipDrsDetail));

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        // Verify the VM was skipped before any host-compatibility lookup was attempted
        Mockito.verify(managementServer, Mockito.never()).listHostsForMigrationOfVM(
                Mockito.eq(skippedVm), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithNoCompatibleHosts() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(serviceOffering);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));
        // Return a Ternary with an empty suitable-hosts list to exercise the "no compatible hosts" path
        Mockito.when(managementServer.listHostsForMigrationOfVM(Mockito.eq(vm1), Mockito.anyLong(),
                Mockito.anyLong(), Mockito.any(), Mockito.anyList()))
                .thenReturn(new Ternary<>(new Pair<>(Collections.emptyList(), 0), Collections.emptyList(), Collections.emptyMap()));

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        Mockito.verify(managementServer, Mockito.times(1)).listHostsForMigrationOfVM(Mockito.eq(vm1), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithExceptionInCompatibilityCheck() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(serviceOffering);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));
        // Throw an explicit exception so the catch-and-log path is exercised intentionally
        Mockito.when(managementServer.listHostsForMigrationOfVM(Mockito.eq(vm1), Mockito.anyLong(),
                Mockito.anyLong(), Mockito.any(), Mockito.anyList()))
                .thenThrow(new RuntimeException("Simulated host compatibility check failure"));

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        // Exception should be caught and logged, not propagated
        Mockito.verify(managementServer, Mockito.times(1)).listHostsForMigrationOfVM(Mockito.eq(vm1), Mockito.anyLong(), Mockito.anyLong(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithNoBestMigration() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(serviceOffering);
        Mockito.when(hostJoinDao.searchByIds(Mockito.any())).thenReturn(List.of(hostJoin1));

        HostVO compatibleHost = Mockito.mock(HostVO.class);

        // Return null migration (no best migration found)
        Mockito.doReturn(new Pair<>(null, null)).when(clusterDrsService).getBestMigration(
                Mockito.any(Cluster.class), Mockito.any(ClusterDrsAlgorithm.class),
                Mockito.anyList(), Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap(),
                Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap());

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
    }

    @Test
    public void testGetDrsPlanWithMultipleIterations() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        HostVO host2 = Mockito.mock(HostVO.class);
        Mockito.when(host2.getId()).thenReturn(2L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        VMInstanceVO vm2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm2.getId()).thenReturn(2L);
        Mockito.when(vm2.getHostId()).thenReturn(1L);
        Mockito.when(vm2.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm2.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);
        hostList.add(host2);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);
        vmList.add(vm2);

        HostJoinVO hostJoin1 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin1.getId()).thenReturn(1L);
        Mockito.when(hostJoin1.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin1.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getCpus()).thenReturn(4);
        Mockito.when(hostJoin1.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin1.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin1.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin1.getTotalMemory()).thenReturn(8192L);

        HostJoinVO hostJoin2 = Mockito.mock(HostJoinVO.class);
        Mockito.when(hostJoin2.getId()).thenReturn(2L);
        Mockito.when(hostJoin2.getCpuUsedCapacity()).thenReturn(1000L);
        Mockito.when(hostJoin2.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin2.getCpus()).thenReturn(4);
        Mockito.when(hostJoin2.getSpeed()).thenReturn(1000L);
        Mockito.when(hostJoin2.getMemUsedCapacity()).thenReturn(1024L);
        Mockito.when(hostJoin2.getMemReservedCapacity()).thenReturn(0L);
        Mockito.when(hostJoin2.getTotalMemory()).thenReturn(8192L);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(serviceOffering.getCpu()).thenReturn(1);
        Mockito.when(serviceOffering.getRamSize()).thenReturn(1024);
        Mockito.when(serviceOffering.getSpeed()).thenReturn(1000);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(
                true, true, false);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(serviceOffering);
        Mockito.when(hostJoinDao.searchByIds(1L, 2L)).thenReturn(List.of(hostJoin1, hostJoin2));

        // Return migrations for first two iterations, then null
        Mockito.doReturn(new Pair<>(vm1, host2), new Pair<>(vm2, host2), new Pair<>(null, null))
                .when(clusterDrsService).getBestMigration(
                        Mockito.any(Cluster.class), Mockito.any(ClusterDrsAlgorithm.class),
                        Mockito.anyList(), Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap(),
                        Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap());

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(2, result.size());
        Mockito.verify(balancedAlgorithm, Mockito.times(3)).needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList());
    }

    @Test
    public void testGetDrsPlanWithMigrationToOriginalHost() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        HostVO host1 = Mockito.mock(HostVO.class);
        Mockito.when(host1.getId()).thenReturn(1L);

        HostVO host2 = Mockito.mock(HostVO.class);
        Mockito.when(host2.getId()).thenReturn(2L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);
        Mockito.when(vm1.getHostId()).thenReturn(1L);
        Mockito.when(vm1.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vm1.getState()).thenReturn(VirtualMachine.State.Running);

        List<HostVO> hostList = new ArrayList<>();
        hostList.add(host1);
        hostList.add(host2);

        List<VMInstanceVO> vmList = new ArrayList<>();
        vmList.add(vm1);

        ServiceOfferingVO serviceOffering = Mockito.mock(ServiceOfferingVO.class);

        Mockito.when(hostDao.findByClusterId(1L)).thenReturn(hostList);
        Mockito.when(vmInstanceDao.listByClusterId(1L)).thenReturn(vmList);
        Mockito.when(balancedAlgorithm.needsDrs(Mockito.any(), Mockito.anyList(), Mockito.anyList())).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(serviceOffering);

        // Return migration to original host (host1) - should break the loop
        Mockito.doReturn(new Pair<>(vm1, host1)).when(clusterDrsService).getBestMigration(
                Mockito.any(Cluster.class), Mockito.any(ClusterDrsAlgorithm.class),
                Mockito.anyList(), Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap(),
                Mockito.anyMap(), Mockito.anyMap(), Mockito.anyMap());

        List<Ternary<VirtualMachine, Host, Host>> result = clusterDrsService.getDrsPlan(cluster, 5);
        assertEquals(0, result.size());
        // Should break early when VM would migrate to original host
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGenerateDrsPlanClusterNotFound() {
        Mockito.when(clusterDao.findById(1L)).thenReturn(null);
        clusterDrsService.generateDrsPlan(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGenerateDrsPlanClusterDisabled() {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getName()).thenReturn("testCluster");
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Disabled);

        Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);

        clusterDrsService.generateDrsPlan(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGenerateDrsPlanClusterNotCloudManaged() {

        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getName()).thenReturn("testCluster");
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);

        clusterDrsService.generateDrsPlan(cmd);
    }

    @Test(expected = InvalidParameterValueException.class)
    public void testGenerateDrsPlanInvalidIterations() {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getName()).thenReturn("testCluster");
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);
        Mockito.when(cmd.getMaxMigrations()).thenReturn(0);

        clusterDrsService.generateDrsPlan(cmd);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testGenerateDrsPlanConfigurationException() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
        Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);
        Mockito.when(clusterDrsService.getDrsPlan(cluster, 5)).thenThrow(new ConfigurationException("test"));
        Mockito.when(cmd.getMaxMigrations()).thenReturn(5);

        clusterDrsService.generateDrsPlan(cmd);
    }

    @Test
    public void testGenerateDrsPlan() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        VirtualMachine vm = Mockito.mock(VirtualMachine.class);
        Mockito.when(vm.getId()).thenReturn(1L);

        Host srcHost = Mockito.mock(Host.class);
        Mockito.when(srcHost.getId()).thenReturn(1L);

        Host destHost = Mockito.mock(Host.class);
        Mockito.when(destHost.getId()).thenReturn(2L);

        Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);
        Mockito.when(eventDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(EventVO.class));
        Mockito.when(cmd.getMaxMigrations()).thenReturn(2);
        Mockito.doReturn(List.of(new Ternary<>(vm, srcHost,
                destHost))).when(clusterDrsService).getDrsPlan(Mockito.any(Cluster.class), Mockito.anyInt());

        ClusterDrsPlanMigrationResponse migrationResponse = Mockito.mock(ClusterDrsPlanMigrationResponse.class);

        Mockito.when(clusterDrsService.getResponseObjectForMigrations(Mockito.anyList())).thenReturn(
                List.of(migrationResponse));

        try (MockedStatic<ActionEventUtils> ignored = Mockito.mockStatic(ActionEventUtils.class)) {
            Mockito.when(ActionEventUtils.onActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                    Mockito.anyLong(),
                    Mockito.anyString(), Mockito.anyString(),
                    Mockito.anyLong(), Mockito.anyString())).thenReturn(1L);

            ClusterDrsPlanResponse response = clusterDrsService.generateDrsPlan(
                    cmd);

            assertEquals(1L, response.getMigrationPlans().size());
            assertEquals(migrationResponse, response.getMigrationPlans().get(0));
        }
    }

    @Test
    public void testPoll() {
        Mockito.doNothing().when(clusterDrsService).updateOldPlanMigrations();
        Mockito.doNothing().when(clusterDrsService).processPlans();
        Mockito.doNothing().when(clusterDrsService).generateDrsPlanForAllClusters();
        Mockito.doNothing().when(clusterDrsService).cleanUpOldDrsPlans();

        GlobalLock lock = Mockito.mock(GlobalLock.class);
        Mockito.when(lock.lock(Mockito.anyInt())).thenReturn(true);

        Mockito.when(GlobalLock.getInternLock(Mockito.anyString())).thenReturn(lock);

        clusterDrsService.poll(new Date());

        Mockito.verify(clusterDrsService, Mockito.times(1)).updateOldPlanMigrations();
        Mockito.verify(clusterDrsService, Mockito.times(2)).processPlans();
        Mockito.verify(clusterDrsService, Mockito.times(1)).generateDrsPlanForAllClusters();
    }

    @Test
    public void testUpdateOldPlanMigrations() {
        ClusterDrsPlanVO drsPlan1 = Mockito.mock(ClusterDrsPlanVO.class);
        ClusterDrsPlanVO drsPlan2 = Mockito.mock(ClusterDrsPlanVO.class);

        Mockito.when(drsPlanDao.listByStatus(ClusterDrsPlan.Status.IN_PROGRESS)).thenReturn(
                List.of(drsPlan1, drsPlan2));

        Mockito.doNothing().when(clusterDrsService).updateDrsPlanMigrations(drsPlan1);
        Mockito.doNothing().when(clusterDrsService).updateDrsPlanMigrations(drsPlan2);

        clusterDrsService.updateOldPlanMigrations();

        Mockito.verify(clusterDrsService, Mockito.times(2)).updateDrsPlanMigrations(
                Mockito.any(ClusterDrsPlanVO.class));
    }

    @Test
    public void testGetBestMigration() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);

        HostVO destHost = Mockito.mock(HostVO.class);
        Mockito.when(destHost.getClusterId()).thenReturn(1L);

        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getId()).thenReturn(2L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);

        VMInstanceVO vm2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm2.getId()).thenReturn(2L);

        List<VirtualMachine> vmList = new ArrayList<>();
        vmList.add(vm1);
        vmList.add(vm2);

        Map<Long, List<VirtualMachine>> hostVmMap = new HashMap<>();
        hostVmMap.put(host.getId(), new ArrayList<>());
        hostVmMap.get(host.getId()).add(vm1);
        hostVmMap.get(host.getId()).add(vm2);

        Map<Long, ServiceOffering> vmIdServiceOfferingMap = new HashMap<>();

        ServiceOffering serviceOffering = Mockito.mock(ServiceOffering.class);
        for (VirtualMachine vm : vmList) {
            vmIdServiceOfferingMap.put(vm.getId(), serviceOffering);
        }

        // Create caches for the new method signature
        Map<Long, List<? extends Host>> vmToCompatibleHostsCache = new HashMap<>();
        vmToCompatibleHostsCache.put(vm1.getId(), List.of(destHost));
        vmToCompatibleHostsCache.put(vm2.getId(), List.of(destHost));

        Map<Long, Map<Host, Boolean>> vmToStorageMotionCache = new HashMap<>();
        vmToStorageMotionCache.put(vm1.getId(), Map.of(destHost, false));
        vmToStorageMotionCache.put(vm2.getId(), Map.of(destHost, false));

        Map<Long, com.cloud.deploy.DeploymentPlanner.ExcludeList> vmToExcludesMap = new HashMap<>();
        vmToExcludesMap.put(vm1.getId(), Mockito.mock(com.cloud.deploy.DeploymentPlanner.ExcludeList.class));
        vmToExcludesMap.put(vm2.getId(), Mockito.mock(com.cloud.deploy.DeploymentPlanner.ExcludeList.class));

        // Create capacity maps with dummy data for getClusterImbalance (include both source and dest hosts)
        Map<Long, Ternary<Long, Long, Long>> hostCpuCapacityMap = new HashMap<>();
        hostCpuCapacityMap.put(host.getId(), new Ternary<>(2000L, 0L, 3000L)); // Source host
        hostCpuCapacityMap.put(destHost.getId(), new Ternary<>(1000L, 0L, 2000L)); // Dest host
        Map<Long, Ternary<Long, Long, Long>> hostMemoryCapacityMap = new HashMap<>();
        hostMemoryCapacityMap.put(host.getId(), new Ternary<>(2L * 1024L * 1024L * 1024L, 0L, 3L * 1024L * 1024L * 1024L)); // Source host
        hostMemoryCapacityMap.put(destHost.getId(), new Ternary<>(1024L * 1024L * 1024L, 0L, 2L * 1024L * 1024L * 1024L)); // Dest host

        // Mock getMetrics for the optimized 10-parameter version used by getBestMigration
        // Return better improvement for vm1, worse for vm2
        Mockito.doReturn(new Ternary<>(1.0, 0.5, 1.5)).when(balancedAlgorithm).getMetrics(
                Mockito.eq(cluster), Mockito.eq(vm1), Mockito.any(ServiceOffering.class),
                Mockito.eq(destHost), Mockito.eq(hostCpuCapacityMap), Mockito.eq(hostMemoryCapacityMap), Mockito.any(Boolean.class),
                Mockito.any(Double.class), Mockito.any(double[].class), Mockito.any(Map.class));
        Mockito.doReturn(new Ternary<>(0.5, 2.5, 1.5)).when(balancedAlgorithm).getMetrics(
                Mockito.eq(cluster), Mockito.eq(vm2), Mockito.any(ServiceOffering.class),
                Mockito.eq(destHost), Mockito.eq(hostCpuCapacityMap), Mockito.eq(hostMemoryCapacityMap), Mockito.any(Boolean.class),
                Mockito.any(Double.class), Mockito.any(double[].class), Mockito.any(Map.class));

                Pair<VirtualMachine, Host> bestMigration = clusterDrsService.getBestMigration(cluster, balancedAlgorithm,
                vmList, vmIdServiceOfferingMap, hostCpuCapacityMap, hostMemoryCapacityMap,
                vmToCompatibleHostsCache, vmToStorageMotionCache, vmToExcludesMap);

        assertEquals(destHost, bestMigration.second());
        assertEquals(vm1, bestMigration.first());
    }

    @Test
    public void testGetBestMigrationDifferentCluster() throws ConfigurationException {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);

        HostVO destHost = Mockito.mock(HostVO.class);
        Mockito.when(destHost.getClusterId()).thenReturn(2L);

        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getId()).thenReturn(2L);

        VMInstanceVO vm1 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm1.getId()).thenReturn(1L);

        VMInstanceVO vm2 = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm2.getId()).thenReturn(2L);

        List<VirtualMachine> vmList = new ArrayList<>();
        vmList.add(vm1);
        vmList.add(vm2);

        Map<Long, List<VirtualMachine>> hostVmMap = new HashMap<>();
        hostVmMap.put(host.getId(), new ArrayList<>());
        hostVmMap.get(host.getId()).add(vm1);
        hostVmMap.get(host.getId()).add(vm2);

        Map<Long, ServiceOffering> vmIdServiceOfferingMap = new HashMap<>();

        ServiceOffering serviceOffering = Mockito.mock(ServiceOffering.class);
        for (VirtualMachine vm : vmList) {
            vmIdServiceOfferingMap.put(vm.getId(), serviceOffering);
        }

        // Create caches for the new method signature
        Map<Long, List<? extends Host>> vmToCompatibleHostsCache = new HashMap<>();
        vmToCompatibleHostsCache.put(vm1.getId(), List.of(destHost));
        vmToCompatibleHostsCache.put(vm2.getId(), List.of(destHost));

        Map<Long, Map<Host, Boolean>> vmToStorageMotionCache = new HashMap<>();
        vmToStorageMotionCache.put(vm1.getId(), Map.of(destHost, false));
        vmToStorageMotionCache.put(vm2.getId(), Map.of(destHost, false));

        Map<Long, com.cloud.deploy.DeploymentPlanner.ExcludeList> vmToExcludesMap = new HashMap<>();
        vmToExcludesMap.put(vm1.getId(), Mockito.mock(com.cloud.deploy.DeploymentPlanner.ExcludeList.class));
        vmToExcludesMap.put(vm2.getId(), Mockito.mock(com.cloud.deploy.DeploymentPlanner.ExcludeList.class));

        // Create capacity maps with dummy data for getClusterImbalance
        Map<Long, Ternary<Long, Long, Long>> hostCpuCapacityMap = new HashMap<>();
        hostCpuCapacityMap.put(destHost.getId(), new Ternary<>(1000L, 0L, 2000L));
        Map<Long, Ternary<Long, Long, Long>> hostMemoryCapacityMap = new HashMap<>();
        hostMemoryCapacityMap.put(destHost.getId(), new Ternary<>(1024L * 1024L * 1024L, 0L, 2L * 1024L * 1024L * 1024L));

        Pair<VirtualMachine, Host> bestMigration = clusterDrsService.getBestMigration(cluster, balancedAlgorithm,
                vmList, vmIdServiceOfferingMap, hostCpuCapacityMap, hostMemoryCapacityMap,
                vmToCompatibleHostsCache, vmToStorageMotionCache, vmToExcludesMap);

        assertNull(bestMigration.second());
        assertNull(bestMigration.first());
    }

    @Test
    public void testSavePlan() {
        Mockito.when(drsPlanDao.persist(Mockito.any(ClusterDrsPlanVO.class))).thenReturn(
                Mockito.mock(ClusterDrsPlanVO.class));
        Mockito.when(drsPlanMigrationDao.persist(Mockito.any(ClusterDrsPlanMigrationVO.class))).thenReturn(
                Mockito.mock(ClusterDrsPlanMigrationVO.class));

        clusterDrsService.savePlan(1L,
                List.of(new Ternary<>(Mockito.mock(VirtualMachine.class), Mockito.mock(Host.class),
                                Mockito.mock(Host.class)),
                        new Ternary<>(Mockito.mock(VirtualMachine.class), Mockito.mock(Host.class),
                                Mockito.mock(Host.class))), 1L, ClusterDrsPlan.Type.AUTOMATED,
                ClusterDrsPlan.Status.READY);

        Mockito.verify(drsPlanDao, Mockito.times(1)).persist(Mockito.any(ClusterDrsPlanVO.class));
        Mockito.verify(drsPlanMigrationDao, Mockito.times(2)).persist(Mockito.any(ClusterDrsPlanMigrationVO.class));
    }

    @Test
    public void testProcessPlans() {
        Mockito.when(drsPlanDao.listByStatus(ClusterDrsPlan.Status.READY)).thenReturn(
                List.of(Mockito.mock(ClusterDrsPlanVO.class), Mockito.mock(ClusterDrsPlanVO.class)));

        Mockito.doNothing().when(clusterDrsService).executeDrsPlan(Mockito.any(ClusterDrsPlanVO.class));

        clusterDrsService.processPlans();

        Mockito.verify(clusterDrsService, Mockito.times(2)).executeDrsPlan(Mockito.any(ClusterDrsPlanVO.class));
    }

    private VMInstanceVO vmWithAffinityGroup(long id, Long hostId) {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vm.getId()).thenReturn(id);
        Mockito.lenient().when(vm.getHostId()).thenReturn(hostId);
        Mockito.lenient().when(vm.getServiceOfferingId()).thenReturn(5L);
        Mockito.lenient().when(affinityGroupVMMapDao.listByInstanceId(id))
                .thenReturn(Collections.singletonList(Mockito.mock(AffinityGroupVMMapVO.class)));
        Mockito.lenient().when(serviceOfferingDao.findByIdIncludingRemoved(id, 5L))
                .thenReturn(Mockito.mock(ServiceOfferingVO.class));
        return vm;
    }

    private HostVO host(long id) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.lenient().when(host.getId()).thenReturn(id);
        return host;
    }

    private void affinityExcludes(Long... hostIds) {
        ExcludeList excludes = new ExcludeList();
        for (Long hostId : hostIds) {
            excludes.addHost(hostId);
        }
        Mockito.when(managementServer.applyAffinityConstraints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(excludes);
    }

    @Test
    public void testAVmWithNoAffinityGroupsIsStillRechecked() {
        // applyAffinityConstraints also applies DPDK and dedicated-resource exclusions, which do
        // not depend on affinity group membership, so every VM has to go through it
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getId()).thenReturn(1L);
        Mockito.when(vm.getHostId()).thenReturn(10L);
        Mockito.when(vm.getServiceOfferingId()).thenReturn(5L);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(1L, 5L))
                .thenReturn(Mockito.mock(ServiceOfferingVO.class));
        affinityExcludes(21L);

        assertFalse(clusterDrsService.destinationViolatesAffinity(vm, host(20L),
                Collections.emptyList()));
        Mockito.verify(managementServer)
                .applyAffinityConstraints(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testDestinationRefusedWhenAffinityExcludesIt() {
        VMInstanceVO vm = vmWithAffinityGroup(1L, 10L);
        affinityExcludes(20L);

        assertTrue(clusterDrsService.destinationViolatesAffinity(vm, host(20L),
                Collections.emptyList()));
    }

    @Test
    public void testDestinationAllowedWhenAffinityExcludesSomewhereElse() {
        VMInstanceVO vm = vmWithAffinityGroup(1L, 10L);
        affinityExcludes(21L);

        assertFalse(clusterDrsService.destinationViolatesAffinity(vm, host(20L),
                Collections.emptyList()));
    }

    @Test
    public void testDestinationRefusedWhenVmIsNoLongerRunning() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(null);

        assertTrue("a plan for a VM that has since stopped is out of date",
                clusterDrsService.destinationViolatesAffinity(vm, host(20L),
                        Collections.emptyList()));
    }

    private ExcludeList excludeList(Long... hostIds) {
        ExcludeList excludes = new ExcludeList();
        for (Long hostId : hostIds) {
            excludes.addHost(hostId);
        }
        return excludes;
    }

    /**
     * Stubs applyAffinityConstraints separately for the two views the execution-time check takes:
     * queued VMs on their destinations, and the database, which still has them on their sources.
     */
    private void affinityExcludesByView(ExcludeList withQueued, ExcludeList fromDatabase) {
        Mockito.when(managementServer.applyAffinityConstraints(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.argThat(list -> list != null && !list.isEmpty()))).thenReturn(withQueued);
        Mockito.when(managementServer.applyAffinityConstraints(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.argThat(list -> list == null || list.isEmpty()))).thenReturn(fromDatabase);
    }

    @Test
    public void testDestinationRefusedWhileAGroupMemberIsStillLeavingIt() {
        // the swap case: A is queued to leave host10, and A shares a group with B. host10 is not free
        // for B until A has actually gone - and if A's migration fails, A never leaves at all
        VMInstanceVO a = vmWithAffinityGroup(1L, 12L);
        VMInstanceVO b = vmWithAffinityGroup(2L, 11L);
        affinityExcludesByView(excludeList(11L, 12L), excludeList(11L, 10L));

        assertTrue("a host is not free until the group member leaving it has actually gone",
                clusterDrsService.destinationViolatesAffinity(b, host(10L), Collections.singletonList(a)));
    }

    @Test
    public void testDestinationAllowedWhileAnUnrelatedVmIsStillLeavingIt() {
        // A is queued to leave host10, but shares no group with B, so the affinity processors avoid
        // host10 in neither view and B's move onto it must go ahead
        VMInstanceVO a = vmWithAffinityGroup(1L, 12L);
        VMInstanceVO b = vmWithAffinityGroup(2L, 11L);
        affinityExcludesByView(excludeList(11L), excludeList(11L));

        assertFalse("a VM leaving a host only constrains VMs it shares a group with",
                clusterDrsService.destinationViolatesAffinity(b, host(10L), Collections.singletonList(a)));
        Mockito.verify(managementServer, Mockito.times(2))
                .applyAffinityConstraints(Mockito.eq(b), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void testDestinationRefusedWhenAGroupMemberIsHeadingThere() {
        VMInstanceVO a = vmWithAffinityGroup(1L, 10L);
        VMInstanceVO b = vmWithAffinityGroup(2L, 11L);
        affinityExcludesByView(excludeList(11L, 10L), excludeList(11L, 12L));

        assertTrue(clusterDrsService.destinationViolatesAffinity(b, host(10L), Collections.singletonList(a)));
    }

    @Test
    public void testExecuteDrsPlanPassesQueuedMigrationsToLaterChecks() {
        // plan: A host10 -> host12, B host11 -> host10. B's check must know A is queued.
        ClusterDrsPlanVO plan = Mockito.mock(ClusterDrsPlanVO.class);
        Mockito.when(plan.getId()).thenReturn(1L);

        ClusterDrsPlanMigrationVO first = Mockito.mock(ClusterDrsPlanMigrationVO.class);
        Mockito.when(first.getVmId()).thenReturn(1L);
        Mockito.when(first.getDestHostId()).thenReturn(12L);
        ClusterDrsPlanMigrationVO second = Mockito.mock(ClusterDrsPlanMigrationVO.class);
        Mockito.when(second.getId()).thenReturn(8L);
        Mockito.when(second.getVmId()).thenReturn(2L);
        Mockito.when(second.getDestHostId()).thenReturn(10L);
        Mockito.when(drsPlanMigrationDao.listPlanMigrationsToExecute(1L))
                .thenReturn(Arrays.asList(first, second));

        VMInstanceVO a = Mockito.mock(VMInstanceVO.class);
        VMInstanceVO b = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vmInstanceDao.findById(1L)).thenReturn(a);
        Mockito.when(vmInstanceDao.findById(2L)).thenReturn(b);
        HostVO host12 = host(12L);
        HostVO host10 = host(10L);
        Mockito.when(hostDao.findById(12L)).thenReturn(host12);
        Mockito.when(hostDao.findById(10L)).thenReturn(host10);

        Mockito.doReturn(false).when(clusterDrsService).destinationViolatesAffinity(
                Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.doReturn(1L).when(clusterDrsService)
                .createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());
        Mockito.when(asyncJobManager.getAsyncJob(1L)).thenReturn(Mockito.mock(AsyncJobVO.class));

        clusterDrsService.executeDrsPlan(plan);

        ArgumentCaptor<List> queued = ArgumentCaptor.forClass(List.class);
        Mockito.verify(clusterDrsService).destinationViolatesAffinity(
                Mockito.eq(b), Mockito.any(), queued.capture());
        assertTrue("A's queued migration must be carried into the check for B", queued.getValue().contains(a));
        Mockito.verify(a).setHostId(12L);
        Mockito.verify(clusterDrsService, Mockito.times(2))
                .createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());
    }

    @Test
    public void testExecuteDrsPlanSkipsMigrationThatViolatesAffinity() {
        ClusterDrsPlanVO plan = Mockito.mock(ClusterDrsPlanVO.class);
        Mockito.when(plan.getId()).thenReturn(1L);

        ClusterDrsPlanMigrationVO migration = Mockito.mock(ClusterDrsPlanMigrationVO.class);
        Mockito.when(migration.getId()).thenReturn(7L);
        Mockito.when(migration.getVmId()).thenReturn(1L);
        Mockito.when(migration.getDestHostId()).thenReturn(20L);
        Mockito.when(drsPlanMigrationDao.listPlanMigrationsToExecute(1L))
                .thenReturn(Collections.singletonList(migration));

        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        HostVO host20 = host(20L);
        Mockito.when(vmInstanceDao.findById(1L)).thenReturn(vm);
        Mockito.when(hostDao.findById(20L)).thenReturn(host20);

        Mockito.doReturn(true).when(clusterDrsService)
                .destinationViolatesAffinity(Mockito.any(), Mockito.any(), Mockito.any());

        clusterDrsService.executeDrsPlan(plan);

        Mockito.verify(migration).setStatus(JobInfo.Status.CANCELLED);
        Mockito.verify(clusterDrsService, Mockito.never())
                .createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());
    }

    @Test
    public void testNonStrictAntiAffinityIsHonoured() {
        // a non-strict group lowers a host's priority rather than excluding it. rebalancing is
        // never a reason to break it, since not migrating is always available.
        DataCenterDeployment plan = new DataCenterDeployment(1L, 1L, 1L, null, null, null);
        plan.adjustHostPriority(30L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(31L, DeploymentPlan.HostPriorityAdjustment.HIGHER);

        ExcludeList excludes = new ExcludeList();
        clusterDrsService.excludeHostsDispreferredByAffinity(plan, excludes, 10L);

        assertTrue("a dispreferred host must not be a DRS destination",
                excludes.getHostsToAvoid().contains(30L));
        assertFalse("a preferred host must stay available",
                excludes.getHostsToAvoid().contains(31L));
    }

    private static boolean avoids(ExcludeList excludes, long hostId) {
        return excludes.getHostsToAvoid() != null && excludes.getHostsToAvoid().contains(hostId);
    }

    @Test
    public void testNonStrictGroupWithMoreVmsThanHostsDoesNotFreezeItsVms() {
        // 4 VMs in a non-strict anti-affinity group on 3 hosts: A and D on host10, B on host11, C on
        // host12. for A every host holds a group member, so every host is dispreferred. moving A
        // to host11 or host12 is no worse than staying, so DRS must still be allowed to do it.
        DataCenterDeployment plan = new DataCenterDeployment(1L, 1L, 1L, null, null, null);
        plan.adjustHostPriority(10L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(11L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(12L, DeploymentPlan.HostPriorityAdjustment.LOWER);

        ExcludeList excludes = new ExcludeList();
        clusterDrsService.excludeHostsDispreferredByAffinity(plan, excludes, 10L);

        assertFalse(avoids(excludes, 11L));
        assertFalse(avoids(excludes, 12L));
    }

    @Test
    public void testNonStrictGroupStillRefusesAHostWorseThanTheCurrentOne() {
        // A shares host10 with one group member; host11 has two. moving there makes it worse.
        DataCenterDeployment plan = new DataCenterDeployment(1L, 1L, 1L, null, null, null);
        plan.adjustHostPriority(10L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(11L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(11L, DeploymentPlan.HostPriorityAdjustment.LOWER);
        plan.adjustHostPriority(12L, DeploymentPlan.HostPriorityAdjustment.LOWER);

        ExcludeList excludes = new ExcludeList();
        clusterDrsService.excludeHostsDispreferredByAffinity(plan, excludes, 10L);

        assertTrue(avoids(excludes, 11L));
        assertFalse(avoids(excludes, 12L));
    }

    @Test
    public void testNonStrictHostAffinityOnTheCurrentHostDoesNotFreezeTheVm() {
        // a raised priority is a preference, not a penalty: it must not make untouched hosts look
        // dispreferred by comparison
        DataCenterDeployment plan = new DataCenterDeployment(1L, 1L, 1L, null, null, null);
        plan.adjustHostPriority(10L, DeploymentPlan.HostPriorityAdjustment.HIGHER);
        plan.adjustHostPriority(11L, DeploymentPlan.HostPriorityAdjustment.DEFAULT);

        ExcludeList excludes = new ExcludeList();
        clusterDrsService.excludeHostsDispreferredByAffinity(plan, excludes, 10L);

        assertFalse(avoids(excludes, 11L));
    }

    private static String getConfigDefault(ConfigKey<?> key) throws Exception {
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        return (String) f.get(key);
    }

    private static void setConfigDefault(ConfigKey<?> key, String value) throws Exception {
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(key, value);
    }

    @Test
    public void testShouldTriggerEventDrivenDrsDisabledByDefault() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "false");
            assertFalse(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
        }
    }

    @Test
    public void testShouldTriggerEventDrivenDrsRequiresAutomaticDrs() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "false");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "true");
            assertFalse(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
        }
    }

    @Test
    public void testShouldTriggerEventDrivenDrsEnabledThenDebounced() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        String origInt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval, "5");
            assertTrue(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
            assertFalse(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
            assertTrue(clusterDrsService.shouldTriggerEventDrivenDrs(2L));
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval, origInt);
        }
    }

    @Test
    public void testTriggerEventDrivenDrsForVmSchedulesWhenEnabled() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "true");

            VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
            Mockito.when(vm.getHostId()).thenReturn(10L);
            HostVO host = Mockito.mock(HostVO.class);
            Mockito.when(host.getClusterId()).thenReturn(1L);
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
            Mockito.when(hostDao.findById(10L)).thenReturn(host);
            Mockito.when(clusterDao.findById(1L)).thenReturn(cluster);
            Mockito.doNothing().when(clusterDrsService).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());

            clusterDrsService.triggerEventDrivenDrsForVm(100L);

            Mockito.verify(clusterDrsService, Mockito.times(1)).submitEventDrivenDrs(Mockito.eq(cluster), Mockito.anyInt());
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
        }
    }

    @Test
    public void testTriggerEventDrivenDrsForVmDoesNotScheduleWhenDisabled() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(10L);
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getClusterId()).thenReturn(1L);
        Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
        Mockito.when(hostDao.findById(10L)).thenReturn(host);

        clusterDrsService.triggerEventDrivenDrsForVm(100L);

        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testHandleVmPowerStateEventIgnoresNonLongArg() {
        clusterDrsService.handleVmPowerStateEvent("subject", "sender", "not-a-long");
        Mockito.verify(clusterDrsService, Mockito.never()).triggerEventDrivenDrsForVm(Mockito.anyLong());
    }

    @Test
    public void testHandleVmPowerStateEventForwardsTheVmId() {
        Mockito.doNothing().when(clusterDrsService).triggerEventDrivenDrsForVm(100L);
        clusterDrsService.handleVmPowerStateEvent("subject", "sender", 100L);
        Mockito.verify(clusterDrsService, Mockito.times(1)).triggerEventDrivenDrsForVm(100L);
    }

    @Test
    public void testHandleVmPowerStateEventSwallowsErrors() {
        Mockito.doThrow(new RuntimeException("boom")).when(clusterDrsService).triggerEventDrivenDrsForVm(100L);
        clusterDrsService.handleVmPowerStateEvent("subject", "sender", 100L);
        Mockito.verify(clusterDrsService, Mockito.times(1)).triggerEventDrivenDrsForVm(100L);
    }

    @Test
    public void testTriggerEventDrivenDrsForVmNullVmId() {
        clusterDrsService.triggerEventDrivenDrsForVm(null);
        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testTriggerEventDrivenDrsForVmUnknownVm() {
        Mockito.when(vmInstanceDao.findById(100L)).thenReturn(null);
        clusterDrsService.triggerEventDrivenDrsForVm(100L);
        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testTriggerEventDrivenDrsForVmVmHasNoHost() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(null);
        Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
        clusterDrsService.triggerEventDrivenDrsForVm(100L);
        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testTriggerEventDrivenDrsForVmUnknownHost() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(10L);
        Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
        Mockito.when(hostDao.findById(10L)).thenReturn(null);
        clusterDrsService.triggerEventDrivenDrsForVm(100L);
        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testTriggerEventDrivenDrsForVmClusterNotFound() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "true");
            VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
            Mockito.when(vm.getHostId()).thenReturn(10L);
            HostVO host = Mockito.mock(HostVO.class);
            Mockito.when(host.getClusterId()).thenReturn(1L);
            Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
            Mockito.when(hostDao.findById(10L)).thenReturn(host);
            Mockito.when(clusterDao.findById(1L)).thenReturn(null);

            clusterDrsService.triggerEventDrivenDrsForVm(100L);

            Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
        }
    }

    @Test
    public void testSubmitEventDrivenDrsRunsPlanGeneration() {
        ExecutorService direct = Mockito.mock(ExecutorService.class);
        Mockito.when(direct.submit(Mockito.any(Runnable.class))).thenAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        });
        ReflectionTestUtils.setField(clusterDrsService, "eventDrsExecutor", direct);
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.doNothing().when(clusterDrsService).generateDrsPlanForCluster(cluster, 5);

        clusterDrsService.submitEventDrivenDrs(cluster, 5);

        Mockito.verify(clusterDrsService, Mockito.times(1)).generateDrsPlanForCluster(cluster, 5);
    }

    @Test
    public void testSubmitEventDrivenDrsSwallowsPlanErrors() {
        ExecutorService direct = Mockito.mock(ExecutorService.class);
        Mockito.when(direct.submit(Mockito.any(Runnable.class))).thenAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        });
        ReflectionTestUtils.setField(clusterDrsService, "eventDrsExecutor", direct);
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.doThrow(new RuntimeException("plan failed")).when(clusterDrsService).generateDrsPlanForCluster(cluster, 5);

        clusterDrsService.submitEventDrivenDrs(cluster, 5);

        Mockito.verify(clusterDrsService, Mockito.times(1)).generateDrsPlanForCluster(cluster, 5);
    }

    @Test
    public void testGenerateDrsPlanForClusterSkipsWhenClusterDisabled() {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Disabled);

        clusterDrsService.generateDrsPlanForCluster(cluster, 5);

        Mockito.verify(drsPlanDao, Mockito.never()).listLatestPlanForClusterId(Mockito.anyLong());
    }

    @Test
    public void testGenerateDrsPlanForClusterSkipsWhenPlanIsReady() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(1L);
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            ClusterDrsPlanVO lastPlan = Mockito.mock(ClusterDrsPlanVO.class);
            Mockito.when(lastPlan.getStatus()).thenReturn(ClusterDrsPlan.Status.READY);
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(1L)).thenReturn(lastPlan);

            clusterDrsService.generateDrsPlanForCluster(cluster, 5);

            Mockito.verify(clusterDrsService, Mockito.never()).getDrsPlan(Mockito.any(), Mockito.anyInt());
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterGeneratesAndSavesPlan() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(2L);
            Mockito.when(cluster.getUuid()).thenReturn("cluster-uuid");
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(2L)).thenReturn(null);

            GlobalLock lock = Mockito.mock(GlobalLock.class);
            Mockito.when(lock.lock(30)).thenReturn(true);
            Mockito.when(GlobalLock.getInternLock("drs.plan.cluster.2")).thenReturn(lock);

            Mockito.doReturn(Collections.emptyList()).when(clusterDrsService).getDrsPlan(Mockito.eq(cluster), Mockito.anyInt());
            Mockito.doReturn(null).when(clusterDrsService).savePlan(Mockito.anyLong(), Mockito.anyList(), Mockito.anyLong(),
                    Mockito.any(), Mockito.any());

            try (MockedStatic<ActionEventUtils> actionEvents = Mockito.mockStatic(ActionEventUtils.class)) {
                actionEvents.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(),
                        Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(1L);

                clusterDrsService.generateDrsPlanForCluster(cluster, 5);
            }

            Mockito.verify(clusterDrsService, Mockito.times(1)).getDrsPlan(Mockito.eq(cluster), Mockito.anyInt());
            Mockito.verify(clusterDrsService, Mockito.times(1)).savePlan(Mockito.eq(2L), Mockito.anyList(), Mockito.anyLong(),
                    Mockito.any(), Mockito.any());
            Mockito.verify(lock, Mockito.times(1)).unlock();
            Mockito.verify(lock, Mockito.times(1)).releaseRef();
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterSkipsWhenPlanInProgress() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(1L);
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            ClusterDrsPlanVO lastPlan = Mockito.mock(ClusterDrsPlanVO.class);
            Mockito.when(lastPlan.getStatus()).thenReturn(ClusterDrsPlan.Status.IN_PROGRESS);
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(1L)).thenReturn(lastPlan);

            clusterDrsService.generateDrsPlanForCluster(cluster, 5);

            Mockito.verify(clusterDrsService, Mockito.never()).getDrsPlan(Mockito.any(), Mockito.anyInt());
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterSkipsWhenRecentlyCompleted() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(1L);
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            ClusterDrsPlanVO lastPlan = Mockito.mock(ClusterDrsPlanVO.class);
            Mockito.when(lastPlan.getStatus()).thenReturn(ClusterDrsPlan.Status.COMPLETED);
            Mockito.when(lastPlan.getCreated()).thenReturn(new Date());
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(1L)).thenReturn(lastPlan);

            clusterDrsService.generateDrsPlanForCluster(cluster, 5);

            Mockito.verify(clusterDrsService, Mockito.never()).getDrsPlan(Mockito.any(), Mockito.anyInt());
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterHandlesPlanGenerationFailure() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(2L);
            Mockito.when(cluster.getUuid()).thenReturn("cluster-uuid");
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(2L)).thenReturn(null);

            GlobalLock lock = Mockito.mock(GlobalLock.class);
            Mockito.when(lock.lock(30)).thenReturn(true);
            Mockito.when(GlobalLock.getInternLock("drs.plan.cluster.2")).thenReturn(lock);

            Mockito.doThrow(new RuntimeException("planning failed")).when(clusterDrsService).getDrsPlan(Mockito.eq(cluster), Mockito.anyInt());

            try (MockedStatic<ActionEventUtils> actionEvents = Mockito.mockStatic(ActionEventUtils.class)) {
                actionEvents.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(),
                        Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(1L);

                clusterDrsService.generateDrsPlanForCluster(cluster, 5);
            }

            Mockito.verify(clusterDrsService, Mockito.never()).savePlan(Mockito.anyLong(), Mockito.anyList(), Mockito.anyLong(),
                    Mockito.any(), Mockito.any());
            Mockito.verify(lock, Mockito.times(1)).unlock();
            Mockito.verify(lock, Mockito.times(1)).releaseRef();
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testGenerateDrsPlanForAllClustersIteratesEachCluster() {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(clusterDao.listAll()).thenReturn(List.of(cluster));
        Mockito.doNothing().when(clusterDrsService).generateDrsPlanForCluster(Mockito.eq(cluster), Mockito.anyInt());

        clusterDrsService.generateDrsPlanForAllClusters();

        Mockito.verify(clusterDrsService, Mockito.times(1)).generateDrsPlanForCluster(Mockito.eq(cluster), Mockito.anyInt());
    }

    @Test
    public void testStartSubscribesToVmPowerStateEvents() {
        try (MockedConstruction<Timer> timers = Mockito.mockConstruction(Timer.class)) {
            clusterDrsService.start();

            Mockito.verify(messageBus).subscribe(Mockito.eq(VirtualMachineManager.Topics.VM_POWER_STATE), Mockito.any());
            Mockito.verify(timers.constructed().get(0)).schedule(Mockito.any(TimerTask.class), Mockito.eq(5000L), Mockito.eq(60 * 1000L));
        } finally {
            ExecutorService executor = (ExecutorService) ReflectionTestUtils.getField(clusterDrsService, "eventDrsExecutor");
            if (executor != null) {
                executor.shutdownNow();
            }
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterSkipsWhenDrsIsDisabledForTheCluster() {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.when(cluster.getId()).thenReturn(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);

        clusterDrsService.generateDrsPlanForCluster(cluster, 5);

        Mockito.verify(drsPlanDao, Mockito.never()).listLatestPlanForClusterId(Mockito.anyLong());
    }

    @Test
    public void testGenerateDrsPlanForClusterRunsAgainOnceTheDebounceWindowHasPassed() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(3L);
            Mockito.when(cluster.getUuid()).thenReturn("cluster-uuid");
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            ClusterDrsPlanVO lastPlan = Mockito.mock(ClusterDrsPlanVO.class);
            Mockito.when(lastPlan.getStatus()).thenReturn(ClusterDrsPlan.Status.COMPLETED);
            Mockito.when(lastPlan.getCreated()).thenReturn(new Date(System.currentTimeMillis() - 60 * 60 * 1000L));
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(3L)).thenReturn(lastPlan);
            GlobalLock lock = Mockito.mock(GlobalLock.class);
            Mockito.when(lock.lock(30)).thenReturn(false);
            Mockito.when(GlobalLock.getInternLock("drs.plan.cluster.3")).thenReturn(lock);

            try (MockedStatic<ActionEventUtils> actionEvents = Mockito.mockStatic(ActionEventUtils.class)) {
                actionEvents.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(),
                        Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(1L);

                clusterDrsService.generateDrsPlanForCluster(cluster, 5);
            }

            Mockito.verify(lock).lock(30);
            Mockito.verify(clusterDrsService, Mockito.never()).getDrsPlan(Mockito.any(), Mockito.anyInt());
            Mockito.verify(lock).releaseRef();
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }

    @Test
    public void testTriggerEventDrivenDrsForVmHostWithoutCluster() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.when(vm.getHostId()).thenReturn(10L);
        Mockito.when(vmInstanceDao.findById(100L)).thenReturn(vm);
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getClusterId()).thenReturn(null);
        Mockito.when(hostDao.findById(10L)).thenReturn(host);

        clusterDrsService.triggerEventDrivenDrsForVm(100L);

        Mockito.verify(clusterDrsService, Mockito.never()).submitEventDrivenDrs(Mockito.any(ClusterVO.class), Mockito.anyInt());
    }

    @Test
    public void testShouldTriggerEventDrivenDrsAgainOnceTheCooldownHasPassed() throws Exception {
        String origDrs = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        String origEvt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled);
        String origInt = getConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, "true");
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval, "0");

            assertTrue(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
            assertTrue(clusterDrsService.shouldTriggerEventDrivenDrs(1L));
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, origDrs);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenEnabled, origEvt);
            setConfigDefault(clusterDrsService.ClusterDrsEventDrivenInterval, origInt);
        }
    }

    @Test
    public void testGenerateDrsPlanForClusterRunsWhenTheLastPlanIsUnderReview() throws Exception {
        String orig = getConfigDefault(clusterDrsService.ClusterDrsEnabled);
        try {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, "true");
            ClusterVO cluster = Mockito.mock(ClusterVO.class);
            Mockito.when(cluster.getId()).thenReturn(4L);
            Mockito.when(cluster.getUuid()).thenReturn("cluster-uuid");
            Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
            ClusterDrsPlanVO lastPlan = Mockito.mock(ClusterDrsPlanVO.class);
            Mockito.when(lastPlan.getStatus()).thenReturn(ClusterDrsPlan.Status.UNDER_REVIEW);
            Mockito.when(drsPlanDao.listLatestPlanForClusterId(4L)).thenReturn(lastPlan);
            GlobalLock lock = Mockito.mock(GlobalLock.class);
            Mockito.when(lock.lock(30)).thenReturn(false);
            Mockito.when(GlobalLock.getInternLock("drs.plan.cluster.4")).thenReturn(lock);

            try (MockedStatic<ActionEventUtils> actionEvents = Mockito.mockStatic(ActionEventUtils.class)) {
                actionEvents.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(),
                        Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(1L);

                clusterDrsService.generateDrsPlanForCluster(cluster, 5);
            }

            Mockito.verify(lock).lock(30);
        } finally {
            setConfigDefault(clusterDrsService.ClusterDrsEnabled, orig);
        }
    }
}
