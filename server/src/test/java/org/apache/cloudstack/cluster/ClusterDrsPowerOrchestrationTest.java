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
package org.apache.cloudstack.cluster;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.impl.ConfigDepotImpl;
import org.apache.cloudstack.outofbandmanagement.OutOfBandManagement;
import org.apache.cloudstack.outofbandmanagement.OutOfBandManagementService;
import org.apache.cloudstack.cluster.dao.ClusterDrsPlanDao;
import com.cloud.agent.AgentManager;
import com.cloud.api.query.dao.HostJoinDao;
import com.cloud.api.query.vo.HostJoinVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.event.ActionEventUtils;
import com.cloud.host.Host;
import com.cloud.org.Grouping;
import com.cloud.utils.Ternary;
import com.cloud.host.Status;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.host.DetailVO;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.dc.ClusterVO;
import com.cloud.resource.ResourceState;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.class)
public class ClusterDrsPowerOrchestrationTest {

    @Mock
    private VMInstanceDao vmInstanceDao;
    @Mock
    private ServiceOfferingDao serviceOfferingDao;
    @Mock
    private OutOfBandManagementService outOfBandManagementService;
    @Mock
    private HostDao hostDao;
    @Mock
    private HostDetailsDao hostDetailsDao;
    @Mock
    private ClusterDrsPlanDao drsPlanDao;
    @Mock
    private AgentManager agentManager;
    @Mock
    private ClusterDao clusterDao;
    @Mock
    private HostJoinDao hostJoinDao;

    @InjectMocks
    private ClusterDrsServiceImpl drs = new ClusterDrsServiceImpl();

    private final Map<String, String> config = new HashMap<>();

    @Before
    public void setUp() {
        ConfigDepotImpl configDepot = Mockito.mock(ConfigDepotImpl.class);
        Mockito.lenient().when(configDepot.getConfigStringValue(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> config.get(invocation.getArgument(0, String.class)));
        ConfigKey.init(configDepot);
    }

    @After
    public void tearDown() {
        ConfigKey.init(null);
    }

    private void enablePowerManagement() {
        config.put(ClusterDrsService.ClusterDrsEnabled.key(), "true");
        config.put(ClusterDrsService.ClusterDrsPowerManagementEnabled.key(), "true");
    }

    private ClusterVO cluster(long id) {
        ClusterVO cluster = Mockito.mock(ClusterVO.class);
        Mockito.lenient().when(cluster.getId()).thenReturn(id);
        Mockito.lenient().when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Enabled);
        return cluster;
    }

    private HostVO host(long id, Status status, ResourceState resourceState) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.lenient().when(host.getId()).thenReturn(id);
        Mockito.lenient().when(host.getStatus()).thenReturn(status);
        Mockito.lenient().when(host.getResourceState()).thenReturn(resourceState);
        return host;
    }

    private void mark(long hostId, String state) {
        Mockito.when(hostDetailsDao.findDetail(hostId, ClusterDrsServiceImpl.DRS_POWER_STATE_DETAIL))
                .thenReturn(new DetailVO(hostId, ClusterDrsServiceImpl.DRS_POWER_STATE_DETAIL, state));
    }

    private HostJoinVO memoryCapacity(long hostId, long used, long total) {
        HostJoinVO join = Mockito.mock(HostJoinVO.class);
        Mockito.lenient().when(join.getId()).thenReturn(hostId);
        Mockito.lenient().when(join.getMemUsedCapacity()).thenReturn(used);
        Mockito.lenient().when(join.getMemReservedCapacity()).thenReturn(0L);
        Mockito.lenient().when(join.getTotalMemory()).thenReturn(total);
        return join;
    }

    private HostJoinVO cpuCapacity(long hostId, long used, Integer cpus, Long speed) {
        HostJoinVO join = Mockito.mock(HostJoinVO.class);
        Mockito.lenient().when(join.getId()).thenReturn(hostId);
        Mockito.lenient().when(join.getCpuUsedCapacity()).thenReturn(used);
        Mockito.lenient().when(join.getCpuReservedCapacity()).thenReturn(0L);
        Mockito.lenient().when(join.getCpus()).thenReturn(cpus);
        Mockito.lenient().when(join.getSpeed()).thenReturn(speed);
        return join;
    }

    private VMInstanceVO runningUserVm(long id) {
        return vm(id, VirtualMachine.Type.User, VirtualMachine.State.Running);
    }

    private void vmsOn(long hostId, VMInstanceVO... vms) {
        Mockito.when(vmInstanceDao.listByHostId(hostId)).thenReturn(Arrays.asList(vms));
    }

    private void stubCapacity(List<HostJoinVO> joins, Long... hostIds) {
        Mockito.when(hostJoinDao.searchByIds(hostIds)).thenReturn(joins);
    }

    private ServiceOfferingVO cpuOffering(int cpus, int speed) {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.lenient().when(offering.getCpu()).thenReturn(cpus);
        Mockito.lenient().when(offering.getSpeed()).thenReturn(speed);
        return offering;
    }

    private MockedStatic<ActionEventUtils> mockStartEvent(long eventId) {
        MockedStatic<ActionEventUtils> events = Mockito.mockStatic(ActionEventUtils.class);
        events.when(() -> ActionEventUtils.onStartedActionEvent(Mockito.anyLong(), Mockito.anyLong(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyLong(), Mockito.anyString(), Mockito.anyBoolean(), Mockito.anyLong())).thenReturn(eventId);
        return events;
    }

    private VMInstanceVO vm(long id, VirtualMachine.Type type, VirtualMachine.State state) {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vm.getId()).thenReturn(id);
        Mockito.lenient().when(vm.getType()).thenReturn(type);
        Mockito.lenient().when(vm.getState()).thenReturn(state);
        return vm;
    }

    private HostVO host(long id) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.lenient().when(host.getId()).thenReturn(id);
        Mockito.lenient().when(host.getResourceState()).thenReturn(ResourceState.Enabled);
        return host;
    }

    @Test
    public void hostEvacuatableTrueForRunningUserVmsOnly() {
        VMInstanceVO a = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        VMInstanceVO b = vm(2L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.listByHostId(10L)).thenReturn(Arrays.asList(a, b));
        Assert.assertTrue(drs.hostEvacuatable(host(10L)));
    }

    @Test
    public void hostEvacuatableFalseWhenASystemVmIsPresent() {
        VMInstanceVO user = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        VMInstanceVO router = vm(3L, VirtualMachine.Type.DomainRouter, VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.listByHostId(11L)).thenReturn(Arrays.asList(user, router));
        Assert.assertFalse(drs.hostEvacuatable(host(11L)));
    }

    @Test
    public void hostEvacuatableFalseWhenAVmIsNotRunning() {
        VMInstanceVO stopping = vm(4L, VirtualMachine.Type.User, VirtualMachine.State.Stopping);
        Mockito.when(vmInstanceDao.listByHostId(12L)).thenReturn(Collections.singletonList(stopping));
        Assert.assertFalse(drs.hostEvacuatable(host(12L)));
    }

    @Test
    public void hostEvacuatableFalseWhenEmpty() {
        Mockito.when(vmInstanceDao.listByHostId(13L)).thenReturn(Collections.emptyList());
        Assert.assertFalse(drs.hostEvacuatable(host(13L)));
    }

    @Test
    public void vmResourceNeedZeroWhenOfferingMissing() {
        VMInstanceVO vm = vm(5L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.eq(5L), Mockito.anyLong())).thenReturn(null);
        Assert.assertEquals(0d, drs.vmResourceNeed(vm, true), 0.0001d);
    }

    @Test
    public void vmResourceNeedComputesCpuAndMemory() {
        VMInstanceVO vm = vm(6L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        Mockito.when(vm.getServiceOfferingId()).thenReturn(99L);
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(offering.getCpu()).thenReturn(4);
        Mockito.when(offering.getSpeed()).thenReturn(2000);
        Mockito.when(offering.getRamSize()).thenReturn(2048);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(6L, 99L)).thenReturn(offering);

        Assert.assertEquals(8000d, drs.vmResourceNeed(vm, true), 0.0001d);
        Assert.assertEquals(2048d * 1024L * 1024L, drs.vmResourceNeed(vm, false), 0.0001d);
    }

    @Test
    public void isPowerManageableReflectsOobmEnabled() {
        HostVO h = host(20L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(h)).thenReturn(true);
        Assert.assertTrue(drs.isPowerManageable(h));
    }

    @Test
    public void isPowerManageableFalseWhenOobmLookupThrows() {
        HostVO h = host(21L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(h)).thenThrow(new RuntimeException("boom"));
        Assert.assertFalse(drs.isPowerManageable(h));
    }

    @Test
    public void powerOffPersistsWakeMarkerBeforeThePowerOff() {
        HostVO h = host(30L);
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, h)).thenReturn(true);

        drs.powerOffHost(h, cluster(1L));

        // the durable wake marker must be written BEFORE the irreversible power-off, so a crash in between
        // still leaves a host that can be recognised and powered back on; and the agent is detached without
        // investigation before the power is cut so the link drop is not reported as a host-down failure.
        InOrder inOrder = Mockito.inOrder(hostDao, hostDetailsDao, agentManager, outOfBandManagementService);
        inOrder.verify(hostDao).updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, h);
        inOrder.verify(hostDetailsDao).persist(Mockito.any(DetailVO.class));
        inOrder.verify(agentManager).disconnectWithoutInvestigation(30L, Status.Event.ShutdownRequested);
        inOrder.verify(outOfBandManagementService).executePowerOperation(Mockito.eq(h), Mockito.eq(OutOfBandManagement.PowerOperation.OFF), Mockito.any());
    }

    @Test
    public void powerOffAbortsWhenTheHostCannotBeDisabled() {
        HostVO h = host(31L);
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, h)).thenReturn(false);

        drs.powerOffHost(h, cluster(1L));

        // a host that could not be disabled must never be powered off, and must not be marked.
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(hostDetailsDao, Mockito.never()).persist(Mockito.any(DetailVO.class));
    }

    @Test
    public void powerOffLeavesHostDisabledAndMarkedWhenThePowerOffFails() {
        HostVO h = host(32L);
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, h)).thenReturn(true);
        Mockito.doThrow(new RuntimeException("oobm down")).when(outOfBandManagementService)
                .executePowerOperation(Mockito.eq(h), Mockito.eq(OutOfBandManagement.PowerOperation.OFF), Mockito.any());

        drs.powerOffHost(h, cluster(1L));

        // a failed power-off must not roll back: the host stays disabled and marked so the next poll reconciles it,
        // because the failure does not prove the chassis is still on. No marker removal, no re-enable.
        Mockito.verify(hostDetailsDao, Mockito.never()).remove(Mockito.anyLong());
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, h);
    }

    @Test
    public void powerOnKeepsTheMarkerAndDoesNotEnableUntilTheHostIsUp() {
        HostVO h = host(33L);

        drs.powerOnHost(h, cluster(1L));

        // the power-on is issued, but the marker is kept and the host is not re-enabled: an unconfirmed power-on
        // must not look done, or a host that never actually boots is stranded out of the wake set.
        Mockito.verify(outOfBandManagementService).executePowerOperation(Mockito.eq(h), Mockito.eq(OutOfBandManagement.PowerOperation.ON), Mockito.any());
        Mockito.verify(hostDetailsDao, Mockito.never()).remove(Mockito.anyLong());
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void hasInFlightDrsPlanTrueWhenAPlanIsInProgress() {
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(5L, ClusterDrsPlan.Status.UNDER_REVIEW)).thenReturn(Collections.emptyList());
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(5L, ClusterDrsPlan.Status.READY)).thenReturn(Collections.emptyList());
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(5L, ClusterDrsPlan.Status.IN_PROGRESS))
                .thenReturn(Collections.singletonList(Mockito.mock(ClusterDrsPlanVO.class)));
        Assert.assertTrue(drs.hasInFlightDrsPlan(5L));
    }

    @Test
    public void hasInFlightDrsPlanFalseWhenNoPlansArePending() {
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(Mockito.eq(5L), Mockito.any())).thenReturn(Collections.emptyList());
        Assert.assertFalse(drs.hasInFlightDrsPlan(5L));
    }

    @Test
    public void hasMigratingVmDetectsAnInFlightMigration() {
        VMInstanceVO running = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        VMInstanceVO migrating = vm(2L, VirtualMachine.Type.User, VirtualMachine.State.Migrating);
        Mockito.when(vmInstanceDao.listByHostId(40L)).thenReturn(Arrays.asList(running, migrating));
        Assert.assertTrue(drs.hasMigratingVm(40L));
    }

    @Test
    public void hasMigratingVmFalseWhenNothingIsMigrating() {
        VMInstanceVO running = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.listByHostId(40L)).thenReturn(Collections.singletonList(running));
        Assert.assertFalse(drs.hasMigratingVm(40L));
    }

    @Test
    public void isDrainingByDrsTrueOnlyForTheDrainingMarker() {
        HostVO h = host(41L);
        Mockito.when(hostDetailsDao.findDetail(41L, "drs.power.state"))
                .thenReturn(new DetailVO(41L, "drs.power.state", "draining"));
        Assert.assertTrue(drs.isDrainingByDrs(h));
    }

    @Test
    public void drainBatchWaitsWhileAMigrationIsInFlight() {
        HostVO candidate = host(42L);
        VMInstanceVO migrating = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Migrating);
        Mockito.when(vmInstanceDao.listByHostId(42L)).thenReturn(Collections.singletonList(migrating));
        drs.drainingVmCountByHost.put(42L, 3);

        drs.drainHostBatch(cluster(1L), candidate, Collections.emptyList(), Collections.emptyMap(), 0d, 100d, 0.30f, 0.75f, true);

        // a batch is still running: do not touch the marker or the recorded progress, just wait.
        Mockito.verify(hostDetailsDao, Mockito.never()).remove(Mockito.anyLong());
        Assert.assertEquals(Integer.valueOf(3), drs.drainingVmCountByHost.get(42L));
    }

    @Test
    public void drainBatchAbandonsWhenNoProgressSinceLastBatch() {
        HostVO candidate = host(43L);
        VMInstanceVO a = vm(1L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        VMInstanceVO b = vm(2L, VirtualMachine.Type.User, VirtualMachine.State.Running);
        Mockito.when(vmInstanceDao.listByHostId(43L)).thenReturn(Arrays.asList(a, b));
        Mockito.when(hostDetailsDao.findDetail(43L, "drs.power.state"))
                .thenReturn(new DetailVO(43L, "drs.power.state", "draining"));
        drs.drainingVmCountByHost.put(43L, 2); // same count as now: the last batch moved nothing

        drs.drainHostBatch(cluster(1L), candidate, Collections.emptyList(), Collections.emptyMap(), 0d, 100d, 0.30f, 0.75f, true);

        // no progress: the drain is abandoned (marker cleared, progress forgotten) instead of re-submitted forever.
        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(43L));
    }

    @Test
    public void drainBatchPowersOffAnEmptiedDrainingHostWhenStillReleasable() {
        HostVO candidate = host(44L);
        HostVO other = host(45L);
        // a drained host is already disabled, so powerOffHost must proceed without re-disabling it.
        Mockito.when(candidate.getResourceState()).thenReturn(ResourceState.Disabled);
        Mockito.when(vmInstanceDao.listByHostId(44L)).thenReturn(Collections.emptyList());
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(candidate)).thenReturn(true);
        java.util.Map<Long, Ternary<Long, Long, Long>> capacityMap = new java.util.HashMap<>();
        capacityMap.put(44L, new Ternary<>(0L, 0L, 100L));
        capacityMap.put(45L, new Ternary<>(10L, 0L, 100L));
        drs.drainingVmCountByHost.put(44L, 1);

        // cluster at 10/200 = 5% (below low 0.30), remaining after release 10/100 = 10% (below high 0.75): releasable.
        drs.drainHostBatch(cluster(1L), candidate, Collections.singletonList(other), capacityMap, 10d, 200d, 0.30f, 0.75f, true);

        // the emptied host is powered off (the empty-host loop never sees it because it is disabled) and its
        // progress entry is cleared.
        Mockito.verify(outOfBandManagementService).executePowerOperation(Mockito.eq(candidate), Mockito.eq(OutOfBandManagement.PowerOperation.OFF), Mockito.any());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(44L));
    }

    @Test
    public void drainBatchReturnsAnEmptiedHostToServiceWhenNoLongerPowerManageable() {
        HostVO candidate = host(46L);
        HostVO other = host(47L);
        Mockito.when(candidate.getResourceState()).thenReturn(ResourceState.Disabled);
        Mockito.when(vmInstanceDao.listByHostId(46L)).thenReturn(Collections.emptyList());
        // out-of-band management is no longer available for the drained host.
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(candidate)).thenReturn(false);
        Mockito.when(hostDetailsDao.findDetail(46L, "drs.power.state"))
                .thenReturn(new DetailVO(46L, "drs.power.state", "draining"));
        java.util.Map<Long, Ternary<Long, Long, Long>> capacityMap = new java.util.HashMap<>();
        capacityMap.put(46L, new Ternary<>(0L, 0L, 100L));
        capacityMap.put(47L, new Ternary<>(10L, 0L, 100L));
        drs.drainingVmCountByHost.put(46L, 1);

        drs.drainHostBatch(cluster(1L), candidate, Collections.singletonList(other), capacityMap, 10d, 200d, 0.30f, 0.75f, true);

        // it is not powered off; instead it is re-enabled and unmarked so it goes back into the scheduling pool.
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, candidate);
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(46L));
    }

    @Test
    public void managePowerForAllClustersContinuesPastAFailingCluster() {
        ClusterVO failing = cluster(1L);
        ClusterVO healthy = cluster(2L);
        Mockito.when(clusterDao.listAll()).thenReturn(Arrays.asList(failing, healthy));
        ClusterDrsServiceImpl spy = Mockito.spy(drs);
        Mockito.doThrow(new RuntimeException("boom")).when(spy).managePowerForCluster(failing);
        Mockito.doNothing().when(spy).managePowerForCluster(healthy);

        spy.managePowerForAllClusters();

        Mockito.verify(spy).managePowerForCluster(healthy);
    }

    @Test
    public void powerManagementSkipsADisabledCluster() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        Mockito.when(cluster.getAllocationState()).thenReturn(Grouping.AllocationState.Disabled);

        drs.managePowerForCluster(cluster);

        Mockito.verifyNoInteractions(hostDao, drsPlanDao);
    }

    @Test
    public void powerManagementSkipsAClusterWithoutAutomaticDrs() {
        config.put(ClusterDrsService.ClusterDrsPowerManagementEnabled.key(), "true");

        drs.managePowerForCluster(cluster(1L));

        Mockito.verifyNoInteractions(hostDao, drsPlanDao);
    }

    @Test
    public void powerManagementSkipsAClusterWithPowerManagementOff() {
        config.put(ClusterDrsService.ClusterDrsEnabled.key(), "true");

        drs.managePowerForCluster(cluster(1L));

        Mockito.verifyNoInteractions(hostDao, drsPlanDao);
    }

    @Test
    public void powerManagementSkipsAClusterWithAnInFlightDrsPlan() {
        enablePowerManagement();
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(1L, ClusterDrsPlan.Status.READY))
                .thenReturn(Collections.singletonList(Mockito.mock(ClusterDrsPlanVO.class)));

        drs.managePowerForCluster(cluster(1L));

        Mockito.verifyNoInteractions(hostDao, outOfBandManagementService);
    }

    @Test
    public void powerManagementPowersOffAnEmptyManageableHostWhenTheClusterIsUnderUtilized() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO noCapacity = host(10L, Status.Up, ResourceState.Enabled);
        HostVO busy = host(11L, Status.Up, ResourceState.Enabled);
        HostVO emptyWithoutOobm = host(12L, Status.Up, ResourceState.Enabled);
        HostVO empty = host(13L, Status.Up, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(noCapacity, busy, emptyWithoutOobm, empty));
        stubCapacity(Arrays.asList(memoryCapacity(11L, 10L, 100L), memoryCapacity(12L, 10L, 100L), memoryCapacity(13L, 10L, 100L)),
                10L, 11L, 12L, 13L);
        vmsOn(11L, runningUserVm(1L));
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(empty)).thenReturn(true);
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, empty)).thenReturn(true);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService).executePowerOperation(empty, OutOfBandManagement.PowerOperation.OFF, null);
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.eq(busy), Mockito.any(), Mockito.any());
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.eq(noCapacity), Mockito.any(), Mockito.any());
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.eq(emptyWithoutOobm), Mockito.any(), Mockito.any());
    }

    @Test
    public void powerManagementDoesNotPowerOffAHostThatStillCarriesTheOffMarker() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO busy = host(10L, Status.Up, ResourceState.Enabled);
        HostVO stillMarked = host(11L, Status.Up, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(busy, stillMarked));
        mark(11L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        stubCapacity(Arrays.asList(memoryCapacity(10L, 10L, 100L), memoryCapacity(11L, 0L, 100L)), 10L, 11L);
        vmsOn(10L, runningUserVm(1L));
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(stillMarked)).thenReturn(true);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, stillMarked);
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void powerManagementReclaimsAnEnabledMarkedHostWithoutReEnablingIt() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO reclaimed = host(10L, Status.Up, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Collections.singletonList(reclaimed));
        mark(10L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Mockito.verify(hostJoinDao).searchByIds(10L);
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void powerManagementDoesNotWakeWhenNoPoweredOffHostIsManageable() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO up = host(10L, Status.Up, ResourceState.Enabled);
        HostVO off = host(11L, Status.Down, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(up, off));
        mark(11L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        stubCapacity(Collections.singletonList(memoryCapacity(10L, 90L, 100L)), 10L);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService).isOutOfBandManagementEnabled(off);
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void powerManagementCountsTheLoadOfADrainingHostWhenDecidingToWake() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO draining = host(10L, Status.Up, ResourceState.Disabled);
        HostVO off = host(11L, Status.Down, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(draining, off));
        mark(10L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        mark(11L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        stubCapacity(Collections.singletonList(memoryCapacity(10L, 90L, 100L)), 10L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(off)).thenReturn(true);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService).executePowerOperation(off, OutOfBandManagement.PowerOperation.ON, null);
        Mockito.verifyNoInteractions(vmInstanceDao);
    }

    @Test
    public void powerManagementAbandonsADrainWhenNoOtherHostIsLeftToTakeTheVms() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO draining = host(10L, Status.Up, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Collections.singletonList(draining));
        mark(10L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        vmsOn(10L, runningUserVm(1L), runningUserVm(2L));
        stubCapacity(Collections.singletonList(memoryCapacity(10L, 20L, 100L)), 10L);
        drs.drainingVmCountByHost.put(10L, 3);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, draining);
        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(10L));
    }

    @Test
    public void powerManagementWakesAManageableDrsPoweredOffHostWhenTheClusterIsHot() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO up = host(10L, Status.Up, ResourceState.Enabled);
        HostVO unmanageable = host(11L, Status.Down, ResourceState.Disabled);
        HostVO manageable = host(12L, Status.Down, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(up, unmanageable, manageable));
        mark(11L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        mark(12L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        stubCapacity(Collections.singletonList(memoryCapacity(10L, 90L, 100L)), 10L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(manageable)).thenReturn(true);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService).executePowerOperation(manageable, OutOfBandManagement.PowerOperation.ON, null);
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.eq(unmanageable), Mockito.any(), Mockito.any());
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.eq(up), Mockito.any(), Mockito.any());
    }

    @Test
    public void powerManagementReclaimsAnUpHostItHadPoweredOffAndLeavesOtherHostsAlone() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO reclaimed = host(10L, Status.Up, ResourceState.Disabled);
        HostVO disabledByOperator = host(11L, Status.Up, ResourceState.Disabled);
        HostVO downUnmarked = host(12L, Status.Down, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(reclaimed, disabledByOperator, downUnmarked));
        mark(10L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, reclaimed);
        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Mockito.verify(hostJoinDao).searchByIds(10L);
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.eq(disabledByOperator));
        Mockito.verifyNoInteractions(outOfBandManagementService);
    }

    @Test
    public void powerManagementAbandonsTheDrainOfAHostThatWentDown() {
        enablePowerManagement();
        ClusterVO cluster = cluster(1L);
        HostVO draining = host(10L, Status.Down, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Collections.singletonList(draining));
        mark(10L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        drs.drainingVmCountByHost.put(10L, 2);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, draining);
        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(10L));
        Mockito.verifyNoInteractions(hostJoinDao, outOfBandManagementService);
    }

    @Test
    public void powerManagementContinuesADrainInProgressEvenWithEvacuationOff() {
        enablePowerManagement();
        config.put(ClusterDrsService.ClusterDrsMetric.key(), "cpu");
        ClusterVO cluster = cluster(1L);
        HostVO busy = host(10L, Status.Up, ResourceState.Enabled);
        HostVO draining = host(11L, Status.Up, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(busy, draining));
        mark(11L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        VMInstanceVO a = runningUserVm(2L);
        VMInstanceVO b = runningUserVm(3L);
        vmsOn(10L, runningUserVm(1L));
        Mockito.when(vmInstanceDao.listByHostId(11L)).thenReturn(Arrays.asList(a, b));
        Mockito.when(vmInstanceDao.findById(2L)).thenReturn(a);
        Mockito.when(vmInstanceDao.findById(3L)).thenReturn(b);
        Mockito.when(hostDao.findById(10L)).thenReturn(busy);
        stubCapacity(Arrays.asList(cpuCapacity(10L, 1000L, 4, 1000L), cpuCapacity(11L, 1000L, 4, 1000L)), 10L, 11L);
        ServiceOfferingVO offering = cpuOffering(1, 500);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(offering);
        drs.drainingVmCountByHost.put(11L, 3);
        ClusterDrsServiceImpl spy = Mockito.spy(drs);
        Mockito.doReturn(1L).when(spy).createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());

        try (MockedStatic<ActionEventUtils> ignored = mockStartEvent(77L)) {
            spy.managePowerForCluster(cluster);
        }

        Mockito.verify(spy).createMigrateVMAsyncJob(a, busy, 77L);
        Mockito.verify(spy).createMigrateVMAsyncJob(b, busy, 77L);
        Mockito.verify(hostDetailsDao, Mockito.never()).persist(Mockito.any(DetailVO.class));
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.eq(draining));
        Assert.assertEquals(Integer.valueOf(2), spy.drainingVmCountByHost.get(11L));
    }

    @Test
    public void powerManagementStartsDrainingTheLeastLoadedHostWhenEvacuationIsOn() {
        enablePowerManagement();
        config.put(ClusterDrsService.ClusterDrsMetric.key(), "cpu");
        config.put(ClusterDrsService.ClusterDrsPowerManagementEvacuate.key(), "true");
        ClusterVO cluster = cluster(1L);
        HostVO heavy = host(10L, Status.Up, ResourceState.Enabled);
        HostVO light = host(11L, Status.Up, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(heavy, light));
        VMInstanceVO toMove = runningUserVm(3L);
        vmsOn(10L, runningUserVm(1L), runningUserVm(2L));
        Mockito.when(vmInstanceDao.listByHostId(11L)).thenReturn(Collections.singletonList(toMove));
        Mockito.when(vmInstanceDao.findById(3L)).thenReturn(toMove);
        Mockito.when(hostDao.findById(10L)).thenReturn(heavy);
        stubCapacity(Arrays.asList(cpuCapacity(10L, 1000L, 4, 1000L), cpuCapacity(11L, 500L, 4, 1000L)), 10L, 11L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(heavy)).thenReturn(true);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(light)).thenReturn(true);
        ServiceOfferingVO offering = cpuOffering(1, 500);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(offering);
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, light)).thenReturn(true);
        ClusterDrsServiceImpl spy = Mockito.spy(drs);
        Mockito.doReturn(1L).when(spy).createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());

        try (MockedStatic<ActionEventUtils> ignored = mockStartEvent(77L)) {
            spy.managePowerForCluster(cluster);
        }

        ArgumentCaptor<DetailVO> marker = ArgumentCaptor.forClass(DetailVO.class);
        InOrder inOrder = Mockito.inOrder(hostDetailsDao, hostDao, spy);
        inOrder.verify(hostDetailsDao).persist(marker.capture());
        inOrder.verify(hostDao).updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, light);
        inOrder.verify(spy).createMigrateVMAsyncJob(toMove, heavy, 77L);
        Assert.assertEquals(11L, marker.getValue().getHostId());
        Assert.assertEquals(ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING, marker.getValue().getValue());
        Assert.assertEquals(Integer.valueOf(1), spy.drainingVmCountByHost.get(11L));
    }

    @Test
    public void powerManagementDoesNotStartADrainWhenNoHostCanBePowerManaged() {
        enablePowerManagement();
        config.put(ClusterDrsService.ClusterDrsPowerManagementEvacuate.key(), "true");
        ClusterVO cluster = cluster(1L);
        HostVO first = host(10L, Status.Up, ResourceState.Enabled);
        HostVO second = host(11L, Status.Up, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(1L, Host.Type.Routing)).thenReturn(Arrays.asList(first, second));
        vmsOn(10L, runningUserVm(1L));
        vmsOn(11L, runningUserVm(2L));
        stubCapacity(Arrays.asList(memoryCapacity(10L, 10L, 100L), memoryCapacity(11L, 10L, 100L)), 10L, 11L);

        drs.managePowerForCluster(cluster);

        Mockito.verify(hostDetailsDao, Mockito.never()).persist(Mockito.any(DetailVO.class));
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    public void predictiveDrsWakesAHostOnARisingTrendBeforeTheHighThresholdIsCrossed() {
        enablePowerManagement();
        config.put(ClusterDrsService.ClusterDrsPredictiveEnabled.key(), "true");
        config.put(ClusterDrsService.ClusterDrsPredictiveWindow.key(), "3");
        ClusterVO cluster = cluster(2L);
        HostVO up = host(20L, Status.Up, ResourceState.Enabled);
        HostVO off = host(21L, Status.Down, ResourceState.Disabled);
        Mockito.when(hostDao.findByClusterId(2L, Host.Type.Routing)).thenReturn(Arrays.asList(up, off));
        mark(21L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        stubCapacity(Collections.singletonList(memoryCapacity(20L, 70L, 100L)), 20L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(off)).thenReturn(true);
        drs.recordAndGetUtilizationHistory(2L, 0.50d, 3);
        drs.recordAndGetUtilizationHistory(2L, 0.60d, 3);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService).executePowerOperation(off, OutOfBandManagement.PowerOperation.ON, null);
    }

    @Test
    public void predictiveDrsHoldsOffAPowerOffOnARisingTrend() {
        enablePowerManagement();
        config.put(ClusterDrsService.ClusterDrsPredictiveEnabled.key(), "true");
        config.put(ClusterDrsService.ClusterDrsPredictiveWindow.key(), "3");
        ClusterVO cluster = cluster(3L);
        HostVO busy = host(30L, Status.Up, ResourceState.Enabled);
        HostVO empty = host(31L, Status.Up, ResourceState.Enabled);
        Mockito.when(hostDao.findByClusterId(3L, Host.Type.Routing)).thenReturn(Arrays.asList(busy, empty));
        vmsOn(30L, runningUserVm(1L));
        stubCapacity(Arrays.asList(memoryCapacity(30L, 50L, 100L), memoryCapacity(31L, 0L, 100L)), 30L, 31L);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(empty)).thenReturn(true);
        drs.recordAndGetUtilizationHistory(3L, 0.05d, 3);
        drs.recordAndGetUtilizationHistory(3L, 0.15d, 3);

        drs.managePowerForCluster(cluster);

        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
        Assert.assertEquals(Arrays.asList(0.05d, 0.15d, 0.25d), drs.clusterUtilizationHistory.get(3L));
    }

    @Test
    public void drainCandidateIsTheLeastLoadedEvacuatableHost() {
        HostVO noCapacity = host(70L);
        HostVO empty = host(71L);
        HostVO light = host(72L);
        HostVO heavy = host(73L);
        HostVO withRouter = host(76L);
        vmsOn(72L, runningUserVm(1L));
        vmsOn(73L, runningUserVm(2L));
        vmsOn(76L, vm(3L, VirtualMachine.Type.DomainRouter, VirtualMachine.State.Running));
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(light)).thenReturn(true);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(heavy)).thenReturn(true);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(withRouter)).thenReturn(true);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(71L, new Ternary<>(0L, 0L, 100L));
        capacityMap.put(72L, new Ternary<>(10L, 0L, 100L));
        capacityMap.put(73L, new Ternary<>(30L, 0L, 100L));
        capacityMap.put(76L, new Ternary<>(5L, 0L, 100L));

        HostVO chosen = drs.selectDrainCandidate(Arrays.asList(noCapacity, empty, withRouter, light, heavy), capacityMap, 45d, 400d, 0.30f, 0.75f);

        Assert.assertSame(light, chosen);
    }

    @Test
    public void drainCandidateIsNullWhenTheClusterIsNotUnderUtilized() {
        HostVO first = host(74L);
        HostVO second = host(75L);
        vmsOn(74L, runningUserVm(1L));
        vmsOn(75L, runningUserVm(2L));
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(first)).thenReturn(true);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(second)).thenReturn(true);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(74L, new Ternary<>(60L, 0L, 100L));
        capacityMap.put(75L, new Ternary<>(60L, 0L, 100L));

        Assert.assertNull(drs.selectDrainCandidate(Arrays.asList(first, second), capacityMap, 120d, 200d, 0.30f, 0.75f));
    }

    @Test
    public void drainBatchAbandonsADrainWhoseRemainingVmsNoLongerFit() {
        HostVO candidate = host(50L, Status.Up, ResourceState.Disabled);
        HostVO noCapacity = host(51L, Status.Up, ResourceState.Enabled);
        vmsOn(50L, runningUserVm(1L), runningUserVm(2L));
        mark(50L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(50L, new Ternary<>(10L, 0L, 100L));
        drs.drainingVmCountByHost.put(50L, 3);

        drs.drainHostBatch(cluster(1L), candidate, Arrays.asList(candidate, noCapacity), capacityMap, 10d, 200d, 0.30f, 0.75f, true);

        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, candidate);
        Mockito.verify(hostDetailsDao).remove(Mockito.anyLong());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(50L));
    }

    @Test
    public void drainBatchDoesNotStartWhenTheVmsDoNotFitBelowTheHighThreshold() {
        HostVO candidate = host(52L, Status.Up, ResourceState.Enabled);
        HostVO full = host(53L, Status.Up, ResourceState.Enabled);
        vmsOn(52L, runningUserVm(1L));
        ServiceOfferingVO offering = cpuOffering(2, 1000);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenReturn(offering);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(53L, new Ternary<>(3500L, 0L, 4000L));

        drs.drainHostBatch(cluster(1L), candidate, Arrays.asList(candidate, full), capacityMap, 3500d, 8000d, 0.30f, 0.75f, true);

        Mockito.verifyNoInteractions(hostDetailsDao);
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(52L));
    }

    @Test
    public void drainBatchRemovesTheDrainingMarkerWhenTheHostCannotBeDisabled() {
        HostVO candidate = host(60L, Status.Up, ResourceState.Enabled);
        HostVO other = host(61L, Status.Up, ResourceState.Enabled);
        VMInstanceVO toMove = runningUserVm(1L);
        Mockito.when(vmInstanceDao.listByHostId(60L)).thenReturn(Collections.singletonList(toMove));
        Mockito.when(vmInstanceDao.findById(1L)).thenReturn(toMove);
        Mockito.when(hostDao.findById(61L)).thenReturn(other);
        Mockito.when(hostDetailsDao.findDetail(60L, ClusterDrsServiceImpl.DRS_POWER_STATE_DETAIL)).thenReturn(null,
                new DetailVO(60L, ClusterDrsServiceImpl.DRS_POWER_STATE_DETAIL, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING));
        Mockito.when(hostDao.updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, candidate)).thenReturn(false);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(61L, new Ternary<>(0L, 0L, 100L));
        ClusterDrsServiceImpl spy = Mockito.spy(drs);

        try (MockedStatic<ActionEventUtils> events = Mockito.mockStatic(ActionEventUtils.class)) {
            spy.drainHostBatch(cluster(1L), candidate, Arrays.asList(candidate, other), capacityMap, 0d, 200d, 0.30f, 0.75f, true);
            events.verifyNoInteractions();
        }

        InOrder inOrder = Mockito.inOrder(hostDetailsDao, hostDao);
        inOrder.verify(hostDetailsDao).persist(Mockito.any(DetailVO.class));
        inOrder.verify(hostDao).updateResourceState(ResourceState.Enabled, ResourceState.Event.Disable, ResourceState.Disabled, candidate);
        inOrder.verify(hostDetailsDao).remove(Mockito.anyLong());
        Mockito.verify(spy, Mockito.never()).createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());
        Assert.assertFalse(spy.drainingVmCountByHost.containsKey(60L));
    }

    @Test
    public void drainBatchSubmitsNoMoreThanTheMaxMigrationsPerPoll() {
        config.put(ClusterDrsService.ClusterDrsMaxMigrations.key(), "1");
        HostVO candidate = host(62L, Status.Up, ResourceState.Disabled);
        HostVO other = host(63L, Status.Up, ResourceState.Enabled);
        List<VMInstanceVO> vms = Arrays.asList(runningUserVm(1L), runningUserVm(2L), runningUserVm(3L));
        Mockito.when(vmInstanceDao.listByHostId(62L)).thenReturn(vms);
        Mockito.when(vmInstanceDao.findById(Mockito.anyLong()))
                .thenAnswer(invocation -> vms.get(invocation.getArgument(0, Long.class).intValue() - 1));
        Mockito.when(hostDao.findById(63L)).thenReturn(other);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(63L, new Ternary<>(0L, 0L, 100L));
        drs.drainingVmCountByHost.put(62L, 5);
        ClusterDrsServiceImpl spy = Mockito.spy(drs);
        Mockito.doReturn(1L).when(spy).createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());

        try (MockedStatic<ActionEventUtils> ignored = mockStartEvent(77L)) {
            spy.drainHostBatch(cluster(1L), candidate, Arrays.asList(candidate, other), capacityMap, 0d, 200d, 0.30f, 0.75f, true);
        }

        Mockito.verify(spy, Mockito.times(1)).createMigrateVMAsyncJob(Mockito.any(), Mockito.eq(other), Mockito.eq(77L));
        Mockito.verify(hostDetailsDao, Mockito.never()).persist(Mockito.any(DetailVO.class));
        Assert.assertEquals(Integer.valueOf(3), spy.drainingVmCountByHost.get(62L));
    }

    @Test
    public void drainBatchDoesNotStartWhenThePlannedVmsOrDestinationsAreGone() {
        HostVO candidate = host(64L, Status.Up, ResourceState.Enabled);
        HostVO other = host(65L, Status.Up, ResourceState.Enabled);
        VMInstanceVO stillThere = runningUserVm(2L);
        vmsOn(64L, runningUserVm(1L), stillThere);
        Mockito.when(vmInstanceDao.findById(2L)).thenReturn(stillThere);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(65L, new Ternary<>(0L, 0L, 100L));

        try (MockedStatic<ActionEventUtils> events = Mockito.mockStatic(ActionEventUtils.class)) {
            drs.drainHostBatch(cluster(1L), candidate, Arrays.asList(candidate, other), capacityMap, 0d, 200d, 0.30f, 0.75f, true);
            events.verifyNoInteractions();
        }

        Mockito.verifyNoInteractions(hostDetailsDao);
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(64L));
    }

    @Test
    public void drainBatchResumesADrainAfterARestartWithoutDisablingTheHostAgain() {
        HostVO candidate = host(69L, Status.Up, ResourceState.Disabled);
        HostVO other = host(70L, Status.Up, ResourceState.Enabled);
        VMInstanceVO toMove = runningUserVm(1L);
        vmsOn(69L, toMove);
        Mockito.when(vmInstanceDao.findById(1L)).thenReturn(toMove);
        Mockito.when(hostDao.findById(70L)).thenReturn(other);
        mark(69L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(70L, new Ternary<>(0L, 0L, 100L));
        ClusterDrsServiceImpl spy = Mockito.spy(drs);
        Mockito.doReturn(1L).when(spy).createMigrateVMAsyncJob(Mockito.any(), Mockito.any(), Mockito.anyLong());

        try (MockedStatic<ActionEventUtils> ignored = mockStartEvent(77L)) {
            spy.drainHostBatch(cluster(1L), candidate, Collections.singletonList(other), capacityMap, 0d, 200d, 0.30f, 0.75f, true);
        }

        Mockito.verify(hostDetailsDao).persist(Mockito.any(DetailVO.class));
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(spy).createMigrateVMAsyncJob(toMove, other, 77L);
        Assert.assertEquals(Integer.valueOf(1), spy.drainingVmCountByHost.get(69L));
    }

    @Test
    public void drainBatchReturnsADrainedHostToServiceWhenTheClusterIsNoLongerUnderUtilized() {
        HostVO candidate = host(66L, Status.Up, ResourceState.Disabled);
        HostVO other = host(67L, Status.Up, ResourceState.Enabled);
        Mockito.when(vmInstanceDao.listByHostId(66L)).thenReturn(Collections.emptyList());
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(candidate)).thenReturn(true);
        Map<Long, Ternary<Long, Long, Long>> capacityMap = new HashMap<>();
        capacityMap.put(66L, new Ternary<>(0L, 0L, 100L));
        capacityMap.put(67L, new Ternary<>(80L, 0L, 100L));
        drs.drainingVmCountByHost.put(66L, 1);

        drs.drainHostBatch(cluster(1L), candidate, Collections.singletonList(other), capacityMap, 80d, 200d, 0.30f, 0.75f, true);

        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, candidate);
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(66L));
    }

    @Test
    public void drainBatchReturnsADrainedHostWithoutCapacityDataToService() {
        HostVO candidate = host(68L, Status.Up, ResourceState.Disabled);
        Mockito.when(vmInstanceDao.listByHostId(68L)).thenReturn(null);
        Mockito.when(outOfBandManagementService.isOutOfBandManagementEnabled(candidate)).thenReturn(true);

        drs.drainHostBatch(cluster(1L), candidate, Collections.emptyList(), Collections.emptyMap(), 0d, 100d, 0.30f, 0.75f, true);

        Mockito.verify(outOfBandManagementService, Mockito.never()).executePowerOperation(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(hostDao).updateResourceState(ResourceState.Disabled, ResourceState.Event.Enable, ResourceState.Enabled, candidate);
    }

    @Test
    public void setPowerMarkerReplacesAnExistingMarker() {
        mark(80L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);

        drs.setPowerMarker(80L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);

        ArgumentCaptor<DetailVO> marker = ArgumentCaptor.forClass(DetailVO.class);
        InOrder inOrder = Mockito.inOrder(hostDetailsDao);
        inOrder.verify(hostDetailsDao).remove(Mockito.anyLong());
        inOrder.verify(hostDetailsDao).persist(marker.capture());
        Assert.assertEquals(ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING, marker.getValue().getValue());
    }

    @Test
    public void powerOffReplacesTheDrainingMarkerOfAnAlreadyDisabledHost() {
        HostVO h = host(34L, Status.Up, ResourceState.Disabled);
        mark(34L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        drs.drainingVmCountByHost.put(34L, 1);

        drs.powerOffHost(h, cluster(1L));

        ArgumentCaptor<DetailVO> marker = ArgumentCaptor.forClass(DetailVO.class);
        InOrder inOrder = Mockito.inOrder(hostDetailsDao, outOfBandManagementService);
        inOrder.verify(hostDetailsDao).remove(Mockito.anyLong());
        inOrder.verify(hostDetailsDao).persist(marker.capture());
        inOrder.verify(outOfBandManagementService).executePowerOperation(h, OutOfBandManagement.PowerOperation.OFF, null);
        Assert.assertEquals(ClusterDrsServiceImpl.DRS_POWER_STATE_OFF, marker.getValue().getValue());
        Mockito.verify(hostDao, Mockito.never()).updateResourceState(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Assert.assertFalse(drs.drainingVmCountByHost.containsKey(34L));
    }

    @Test
    public void hostCapacityMapUsesCoresTimesSpeedAndZeroWhenEitherIsUnknown() {
        stubCapacity(Arrays.asList(cpuCapacity(10L, 100L, 4, 1000L), cpuCapacity(11L, 0L, null, 1000L), cpuCapacity(12L, 0L, 4, null)),
                10L, 11L, 12L);

        Map<Long, Ternary<Long, Long, Long>> capacity = drs.getHostCapacityMap(Arrays.asList(host(10L), host(11L), host(12L)), true);

        Assert.assertEquals(new Ternary<>(100L, 0L, 4000L), capacity.get(10L));
        Assert.assertEquals(Long.valueOf(0L), capacity.get(11L).third());
        Assert.assertEquals(Long.valueOf(0L), capacity.get(12L).third());
    }

    @Test
    public void hostCapacityMapUsesMemoryWhenTheMetricIsNotCpu() {
        HostJoinVO join = memoryCapacity(10L, 512L, 2048L);
        Mockito.when(join.getMemReservedCapacity()).thenReturn(256L);
        Mockito.when(hostJoinDao.searchByIds(10L)).thenReturn(Collections.singletonList(join));

        Map<Long, Ternary<Long, Long, Long>> capacity = drs.getHostCapacityMap(Collections.singletonList(host(10L)), false);

        Assert.assertEquals(new Ternary<>(512L, 256L, 2048L), capacity.get(10L));
    }

    @Test
    public void hostHasNoRunningVmsTreatsAMissingVmListAsEmpty() {
        Mockito.when(vmInstanceDao.listByHostId(90L)).thenReturn(null);
        Assert.assertTrue(drs.hostHasNoRunningVms(host(90L)));
    }

    @Test
    public void hostEvacuatableFalseWhenTheVmListIsMissing() {
        Mockito.when(vmInstanceDao.listByHostId(91L)).thenReturn(null);
        Assert.assertFalse(drs.hostEvacuatable(host(91L)));
    }

    @Test
    public void hasMigratingVmFalseWhenTheVmListIsMissing() {
        Mockito.when(vmInstanceDao.listByHostId(92L)).thenReturn(null);
        Assert.assertFalse(drs.hasMigratingVm(92L));
    }

    @Test
    public void isDrainingByDrsFalseWithoutTheDrainingMarker() {
        mark(93L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        Assert.assertFalse(drs.isDrainingByDrs(host(93L)));
        Assert.assertFalse(drs.isDrainingByDrs(host(94L)));
    }

    @Test
    public void isPoweredOffByDrsTrueOnlyForTheOffMarker() {
        mark(95L, ClusterDrsServiceImpl.DRS_POWER_STATE_OFF);
        mark(96L, ClusterDrsServiceImpl.DRS_POWER_STATE_DRAINING);
        Assert.assertTrue(drs.isPoweredOffByDrs(host(95L)));
        Assert.assertFalse(drs.isPoweredOffByDrs(host(96L)));
        Assert.assertFalse(drs.isPoweredOffByDrs(host(97L)));
    }

    @Test
    public void hasInFlightDrsPlanTrueWhenAPlanIsUnderReview() {
        Mockito.when(drsPlanDao.listByClusterIdAndStatus(5L, ClusterDrsPlan.Status.UNDER_REVIEW))
                .thenReturn(Collections.singletonList(Mockito.mock(ClusterDrsPlanVO.class)));
        Assert.assertTrue(drs.hasInFlightDrsPlan(5L));
        Mockito.verify(drsPlanDao, Mockito.never()).listByClusterIdAndStatus(5L, ClusterDrsPlan.Status.READY);
    }
}
