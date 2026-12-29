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
package com.cloud.vm;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.framework.messagebus.MessageBus;
import org.apache.cloudstack.framework.messagebus.PublishScope;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.HostVmStateReportEntry;
import com.cloud.alert.AlertManager;
import com.cloud.configuration.ManagementServiceConfiguration;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.class)
public class VirtualMachinePowerStateSyncImplTest {
    @Mock
    MessageBus messageBus;
    @Mock
    VMInstanceDao instanceDao;
    @Mock
    HostDao hostDao;
    @Mock
    ManagementServiceConfiguration mgmtServiceConf;
    @Mock
    AlertManager alertManager;

    @InjectMocks
    VirtualMachinePowerStateSyncImpl virtualMachinePowerStateSync = new VirtualMachinePowerStateSyncImpl();

    @Before
    public void setup() {
        Mockito.lenient().when(instanceDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(VMInstanceVO.class));
        Mockito.lenient().when(hostDao.findById(Mockito.anyLong())).thenReturn(Mockito.mock(HostVO.class));
    }

    @Test
    public void test_updateAndPublishVmPowerStates_emptyStates() {
        virtualMachinePowerStateSync.updateAndPublishVmPowerStates(1L, new HashMap<>(), new Date());
        Mockito.verify(instanceDao, Mockito.never()).updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class));
    }

    @Test
    public void test_updateAndPublishVmPowerStates_moreNotUpdated() {
        Map<Long, VirtualMachine.PowerState> powerStates = new HashMap<>();
        powerStates.put(1L, VirtualMachine.PowerState.PowerOff);
        Map<Long, VirtualMachine.PowerState> notUpdated = new HashMap<>(powerStates);
        notUpdated.put(2L, VirtualMachine.PowerState.PowerOn);
        Mockito.when(instanceDao.updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class))).thenReturn(notUpdated);
        virtualMachinePowerStateSync.updateAndPublishVmPowerStates(1L, powerStates, new Date());
        Mockito.verify(messageBus, Mockito.never()).publish(Mockito.nullable(String.class), Mockito.anyString(),
                Mockito.any(PublishScope.class), Mockito.anyLong());
    }

    @Test
    public void test_updateAndPublishVmPowerStates_allUpdated() {
        Map<Long, VirtualMachine.PowerState> powerStates = new HashMap<>();
        powerStates.put(1L, VirtualMachine.PowerState.PowerOff);
        Mockito.when(instanceDao.updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class))).thenReturn(new HashMap<>());
        virtualMachinePowerStateSync.updateAndPublishVmPowerStates(1L, powerStates, new Date());
        Mockito.verify(messageBus, Mockito.times(1)).publish(null,
                VirtualMachineManager.Topics.VM_POWER_STATE,
                PublishScope.GLOBAL,
                1L);
    }

    @Test
    public void test_updateAndPublishVmPowerStates_partialUpdated() {
        Map<Long, VirtualMachine.PowerState> powerStates = new HashMap<>();
        powerStates.put(1L, VirtualMachine.PowerState.PowerOn);
        powerStates.put(2L, VirtualMachine.PowerState.PowerOff);
        Map<Long, VirtualMachine.PowerState> notUpdated = new HashMap<>();
        notUpdated.put(2L, VirtualMachine.PowerState.PowerOff);
        Mockito.when(instanceDao.updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class))).thenReturn(notUpdated);
        virtualMachinePowerStateSync.updateAndPublishVmPowerStates(1L, powerStates, new Date());
        Mockito.verify(messageBus, Mockito.times(1)).publish(null,
                VirtualMachineManager.Topics.VM_POWER_STATE,
                PublishScope.GLOBAL,
                1L);
        Mockito.verify(messageBus, Mockito.never()).publish(null,
                VirtualMachineManager.Topics.VM_POWER_STATE,
                PublishScope.GLOBAL,
                2L);
    }

    private VMInstanceVO instanceWithUpdateTime(Date updateTime) {
        VMInstanceVO instance = Mockito.mock(VMInstanceVO.class);
        Mockito.when(instance.getUpdateTime()).thenReturn(updateTime);
        return instance;
    }

    @Test
    public void test_hasRecentStateChange_withinGracefulPeriod() {
        Date now = new Date();
        VMInstanceVO instance = instanceWithUpdateTime(new Date(now.getTime() - 1000L));
        Assert.assertTrue(virtualMachinePowerStateSync.hasRecentStateChange(instance, now, 120000L));
    }

    @Test
    public void test_hasRecentStateChange_outsideGracefulPeriod() {
        Date now = new Date();
        VMInstanceVO instance = instanceWithUpdateTime(new Date(now.getTime() - 300000L));
        Assert.assertFalse(virtualMachinePowerStateSync.hasRecentStateChange(instance, now, 120000L));
    }

    @Test
    public void test_hasRecentStateChange_nullUpdateTime() {
        VMInstanceVO instance = instanceWithUpdateTime(null);
        Assert.assertFalse(virtualMachinePowerStateSync.hasRecentStateChange(instance, new Date(), 120000L));
    }

    @Test
    public void test_convertVmStateReport_mapsKnownAndSkipsUnknown() {
        Map<String, HostVmStateReportEntry> report = new HashMap<>();
        report.put("i-2-1-VM", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        report.put("i-2-2-VM", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        Map<String, Long> nameIdMap = new HashMap<>();
        nameIdMap.put("i-2-1-VM", 1L);
        Mockito.when(instanceDao.getNameIdMapForVmInstanceNames(Mockito.anyCollection())).thenReturn(nameIdMap);

        Map<Long, VirtualMachine.PowerState> result = virtualMachinePowerStateSync.convertVmStateReport(1L, report);

        Assert.assertEquals(1, result.size());
        Assert.assertEquals(VirtualMachine.PowerState.PowerOn, result.get(1L));
    }

    @Test
    public void test_convertVmStateReport_emptyReport() {
        Map<Long, VirtualMachine.PowerState> result =
                virtualMachinePowerStateSync.convertVmStateReport(1L, new HashMap<>());
        Assert.assertTrue(result.isEmpty());
        Mockito.verify(instanceDao, Mockito.never()).getNameIdMapForVmInstanceNames(Mockito.anyCollection());
    }

    @Test
    public void test_reportUnknownInstances_onlyReportsChanges() {
        Set<String> unknown = new HashSet<>();
        unknown.add("i-2-3-VM");
        // first sighting is reported, an identical set afterwards is not
        Assert.assertTrue(virtualMachinePowerStateSync.reportUnknownInstances(1L, unknown));
        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L, new HashSet<>(unknown)));

        // a new name in the set is a change and is reported again
        Set<String> grown = new HashSet<>(unknown);
        grown.add("i-2-4-VM");
        Assert.assertTrue(virtualMachinePowerStateSync.reportUnknownInstances(1L, grown));

        // clearing is reported once, then stays quiet
        Assert.assertTrue(virtualMachinePowerStateSync.reportUnknownInstances(1L, new HashSet<>()));
        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L, new HashSet<>()));
    }

    @Test
    public void test_reportUnknownInstances_noneEverSeen() {
        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(2L, new HashSet<>()));
    }

    private VMInstanceVO missingInstance(long id, Date updateTime) {
        VMInstanceVO instance = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(instance.getId()).thenReturn(id);
        Mockito.lenient().when(instance.getUuid()).thenReturn("uuid-" + id);
        Mockito.lenient().when(instance.getPowerStateUpdateTime()).thenReturn(null);
        Mockito.lenient().when(instance.getUpdateTime()).thenReturn(updateTime);
        return instance;
    }

    /**
     * The instance changed state a moment ago, so an in-flight report that does not mention it proves nothing.
     * This must hold even for a forced report, which is the bug being fixed: it fails if the
     * hasRecentStateChange() call in processMissingVmReport() is removed.
     */
    @Test
    public void test_processMissingVmReport_forcedReportDoesNotOverrideRecentStateChange() {
        VMInstanceVO instance = missingInstance(1L, new Date(System.currentTimeMillis() - 5000L));
        Mockito.when(mgmtServiceConf.getPingInterval()).thenReturn(60);
        Mockito.when(instanceDao.findByHostInStatesExcluding(Mockito.anyLong(), Mockito.anyCollection(),
                Mockito.eq(VirtualMachine.State.Running), Mockito.eq(VirtualMachine.State.Stopping),
                Mockito.eq(VirtualMachine.State.Starting))).thenReturn(Collections.singletonList(instance));

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), true, Collections.emptyList());

        Mockito.verify(instanceDao, Mockito.never()).updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class));
    }

    /**
     * Same forced report, but the instance has been in its current state for longer than the graceful period.
     * It is genuinely missing and must still be reported, so out-of-band stop detection keeps working.
     */
    @Test
    public void test_processMissingVmReport_forcedReportStillReportsSettledInstance() {
        VMInstanceVO instance = missingInstance(1L, new Date(System.currentTimeMillis() - 600000L));
        Mockito.when(mgmtServiceConf.getPingInterval()).thenReturn(60);
        Mockito.when(instanceDao.findByHostInStatesExcluding(Mockito.anyLong(), Mockito.anyCollection(),
                Mockito.eq(VirtualMachine.State.Running), Mockito.eq(VirtualMachine.State.Stopping),
                Mockito.eq(VirtualMachine.State.Starting))).thenReturn(Collections.singletonList(instance));
        Mockito.when(instanceDao.updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class))).thenReturn(new HashMap<>());

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), true, Collections.emptyList());

        Mockito.verify(instanceDao, Mockito.times(1)).updatePowerState(
                Mockito.argThat(states -> VirtualMachine.PowerState.PowerReportMissing.equals(states.get(1L))),
                Mockito.eq(1L), Mockito.any(Date.class));
    }

    /**
     * An unforced report must keep honouring the graceful period for a settled instance that is only briefly absent.
     */
    @Test
    public void test_processMissingVmReport_unforcedReportHonoursGracefulPeriod() {
        Mockito.when(mgmtServiceConf.getPingInterval()).thenReturn(60);
        VMInstanceVO instance = missingInstance(1L, new Date(System.currentTimeMillis() - 5000L));
        Mockito.when(instanceDao.findByHostInStatesExcluding(Mockito.anyLong(), Mockito.anyCollection(),
                Mockito.eq(VirtualMachine.State.Running), Mockito.eq(VirtualMachine.State.Stopping),
                Mockito.eq(VirtualMachine.State.Starting))).thenReturn(Collections.singletonList(instance));
        Mockito.lenient().when(instanceDao.isPowerStateUpToDate(instance)).thenReturn(true);

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), false, Collections.emptyList());

        Mockito.verify(instanceDao, Mockito.never()).updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class));
    }

    /**
     * An unknown name in a report must be recorded, so a second sighting of the same set says nothing new.
     */
    @Test
    public void test_convertVmStateReport_recordsUnknownInstances() {
        Map<String, HostVmStateReportEntry> report = new HashMap<>();
        report.put("i-2-2-VM", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        Mockito.when(instanceDao.getNameIdMapForVmInstanceNames(Mockito.anyCollection()))
                .thenReturn(new HashMap<>());

        virtualMachinePowerStateSync.convertVmStateReport(1L, report);

        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L,
                new HashSet<>(Arrays.asList("i-2-2-VM"))));
    }

    /**
     * A VMware host report lists every VM on the host, in any power state. Worker VMs CloudStack creates for volume
     * operations, VMs it never created, and powered-off leftovers must not be raised as unknown instances, or every
     * worker VM coming and going would produce an alert.
     */
    @Test
    public void test_convertVmStateReport_ignoresWorkerAndForeignVms() {
        Map<String, HostVmStateReportEntry> report = new HashMap<>();
        report.put("5f1b0c6e2d9a4e7f8b3c1a2d4e6f8a0b", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        report.put("cloud.uuid-5f1b0c6e2d9a4e7f8b3c1a2d4e6f8a0b", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        report.put("VMware vCenter Server", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        report.put("vCLS-12345678-abcd-4ef0-9876-0123456789ab", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        report.put("i-2-5-VM", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOff, "host"));
        Mockito.when(instanceDao.getNameIdMapForVmInstanceNames(Mockito.anyCollection())).thenReturn(new HashMap<>());

        Map<Long, VirtualMachine.PowerState> result = virtualMachinePowerStateSync.convertVmStateReport(1L, report);

        Assert.assertTrue(result.isEmpty());
        // nothing was recorded, so an empty set is not a change
        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L, new HashSet<>()));
        Mockito.verify(alertManager, Mockito.never()).sendAlert(Mockito.any(), Mockito.anyLong(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString());
    }

    /**
     * Worker VMs appearing and disappearing next to a standing unknown instance must not change the reported set.
     */
    @Test
    public void test_convertVmStateReport_workerVmsDoNotChangeTheReportedSet() {
        Mockito.when(instanceDao.getNameIdMapForVmInstanceNames(Mockito.anyCollection())).thenReturn(new HashMap<>());
        Map<String, HostVmStateReportEntry> report = new HashMap<>();
        report.put("i-2-2-VM", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        virtualMachinePowerStateSync.convertVmStateReport(1L, report);

        report.put("5f1b0c6e2d9a4e7f8b3c1a2d4e6f8a0b", new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        virtualMachinePowerStateSync.convertVmStateReport(1L, report);

        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L,
                new HashSet<>(Arrays.asList("i-2-2-VM"))));
    }

    @Test
    public void test_isRunningCloudStackInstance_cloudStackNames() {
        HostVmStateReportEntry on = new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host");
        for (String name : Arrays.asList("i-2-3-VM", "i-2-3-web-01", "r-4-VM", "s-1-VM", "v-2-VM", "b-5-VM", "l-6-VM",
                "NS-7-Vpx")) {
            Assert.assertTrue(name, VirtualMachinePowerStateSyncImpl.isRunningCloudStackInstance(name, on));
        }
    }

    @Test
    public void test_isRunningCloudStackInstance_otherNames() {
        HostVmStateReportEntry on = new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host");
        for (String name : Arrays.asList("5f1b0c6e2d9a4e7f8b3c1a2d4e6f8a0b", "cloud.uuid-5f1b0c6e2d9a4e7f8b3c1a2d4e6f8a0b",
                "vCLS-12345678-abcd-4ef0-9876-0123456789ab", "VMware vCenter Server", "i-2-VM", "i-x-3-VM", "r-4", "web-01")) {
            Assert.assertFalse(name, VirtualMachinePowerStateSyncImpl.isRunningCloudStackInstance(name, on));
        }
        Assert.assertFalse(VirtualMachinePowerStateSyncImpl.isRunningCloudStackInstance("i-2-3-VM",
                new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOff, "host")));
        Assert.assertFalse(VirtualMachinePowerStateSyncImpl.isRunningCloudStackInstance(null, on));
    }

    private Map<String, HostVmStateReportEntry> reportOfRunning(String... instanceNames) {
        Map<String, HostVmStateReportEntry> report = new HashMap<>();
        for (String instanceName : instanceNames) {
            report.put(instanceName, new HostVmStateReportEntry(VirtualMachine.PowerState.PowerOn, "host"));
        }
        return report;
    }

    private void mockInstanceIds(Map<String, Long> knownInstances) {
        Mockito.lenient().when(instanceDao.getNameIdMapForVmInstanceNames(Mockito.anyCollection())).thenAnswer(invocation -> {
            Collection<String> names = invocation.getArgument(0);
            Map<String, Long> nameIdMap = new HashMap<>(knownInstances);
            nameIdMap.keySet().retainAll(names);
            return nameIdMap;
        });
    }

    @SuppressWarnings("unchecked")
    private Collection<Long> idsExcludedFromTheMissingReport() {
        ArgumentCaptor<Collection<Long>> excludedIds = ArgumentCaptor.forClass(Collection.class);
        Mockito.verify(instanceDao).findByHostInStatesExcluding(Mockito.eq(1L), excludedIds.capture(),
                Mockito.eq(VirtualMachine.State.Running), Mockito.eq(VirtualMachine.State.Stopping),
                Mockito.eq(VirtualMachine.State.Starting));
        return excludedIds.getValue();
    }

    @SuppressWarnings("unchecked")
    private Map<Long, VirtualMachine.PowerState> updatedPowerStates() {
        ArgumentCaptor<Map<Long, VirtualMachine.PowerState>> powerStates = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(instanceDao).updatePowerState(powerStates.capture(), Mockito.eq(1L), Mockito.any(Date.class));
        return powerStates.getValue();
    }

    @Test
    public void uncheckedInstanceIsNotReportedMissing() {
        mockInstanceIds(Collections.singletonMap("i-2-2-VM", 2L));

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), true,
                Collections.singletonList("i-2-2-VM"));

        Assert.assertTrue(idsExcludedFromTheMissingReport().contains(2L));
    }

    @Test
    public void uncheckedInstanceIsNotUpdatedEvenWhenItIsInTheReport() {
        Map<String, Long> knownInstances = new HashMap<>();
        knownInstances.put("i-2-1-VM", 1L);
        knownInstances.put("i-2-2-VM", 2L);
        mockInstanceIds(knownInstances);

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, reportOfRunning("i-2-1-VM", "i-2-2-VM"), false,
                Collections.singletonList("i-2-2-VM"));

        Assert.assertEquals(Collections.singletonMap(1L, VirtualMachine.PowerState.PowerOn), updatedPowerStates());
        Assert.assertTrue(idsExcludedFromTheMissingReport().contains(2L));
    }

    @Test
    public void unknownUncheckedNameIsIgnored() {
        mockInstanceIds(Collections.singletonMap("i-2-1-VM", 1L));

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, reportOfRunning("i-2-1-VM", "i-2-9-VM"), false,
                Collections.singletonList("i-2-9-VM"));

        Assert.assertEquals(Collections.singletonMap(1L, VirtualMachine.PowerState.PowerOn), updatedPowerStates());
        Assert.assertEquals(Collections.singleton(1L), new HashSet<>(idsExcludedFromTheMissingReport()));
        // the running instance that CloudStack has no record of is still recorded, so seeing it again is not a change
        Assert.assertFalse(virtualMachinePowerStateSync.reportUnknownInstances(1L,
                new HashSet<>(Collections.singletonList("i-2-9-VM"))));
    }

    /**
     * The destination of a live migration holds the guest paused while the database has the instance in Migrating.
     * The ping carries it in the report, for older servers, and in the list, which must win.
     */
    @Test
    public void pausedInstanceOnTheDestinationIsNotRecordedAsRunning() {
        mockInstanceIds(Collections.singletonMap("i-2-1-VM", 1L));

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, reportOfRunning("i-2-1-VM"), false,
                Collections.singletonList("i-2-1-VM"));

        Mockito.verify(instanceDao, Mockito.never()).updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class));
        Mockito.verify(messageBus, Mockito.never()).publish(Mockito.nullable(String.class), Mockito.anyString(),
                Mockito.any(PublishScope.class), Mockito.any());
    }

    private void mockInstanceLastReportedLongAgo(long instanceId, long hostId) {
        VMInstanceVO instance = Mockito.mock(VMInstanceVO.class);
        Date longAgo = new Date(System.currentTimeMillis() - 600_000L);
        AtomicReference<Date> powerStateUpdateTime = new AtomicReference<>(longAgo);
        Mockito.lenient().when(instance.getId()).thenReturn(instanceId);
        Mockito.lenient().when(instance.getUpdateTime()).thenReturn(longAgo);
        Mockito.lenient().when(instance.getPowerStateUpdateTime()).thenAnswer(invocation -> powerStateUpdateTime.get());
        Mockito.lenient().when(instanceDao.isPowerStateUpToDate(instance)).thenReturn(true);
        Mockito.lenient().when(instanceDao.findByHostInStates(hostId, VirtualMachine.State.Running))
                .thenReturn(Collections.singletonList(instance));
        Mockito.lenient().when(instanceDao.findByHostInStatesExcluding(Mockito.eq(hostId), Mockito.anyCollection(),
                Mockito.any(VirtualMachine.State[].class))).thenAnswer(invocation ->
                invocation.<Collection<Long>>getArgument(1).contains(instanceId) ? Collections.emptyList() : Collections.singletonList(instance));
        Mockito.lenient().doAnswer(invocation -> {
            if (invocation.<List<Long>>getArgument(0).contains(instanceId)) {
                powerStateUpdateTime.set(new Date());
            }
            return null;
        }).when(instanceDao).resetVmPowerStateTracking(Mockito.<List<Long>>any());
        Mockito.lenient().when(mgmtServiceConf.getPingInterval()).thenReturn(60);
    }

    @Test
    public void uncheckedInstanceGetsANewGracefulPeriod() {
        mockInstanceIds(Collections.singletonMap("i-2-2-VM", 2L));
        mockInstanceLastReportedLongAgo(2L, 1L);

        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), false,
                Collections.singletonList("i-2-2-VM"));
        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), false, Collections.emptyList());

        Mockito.verify(instanceDao, Mockito.never()).updatePowerState(Mockito.anyMap(), Mockito.anyLong(),
                Mockito.any(Date.class));
    }

    @Test
    public void uncheckedInstanceOfAnotherHostKeepsItsGracefulPeriod() {
        mockInstanceIds(Collections.singletonMap("i-2-2-VM", 2L));
        mockInstanceLastReportedLongAgo(2L, 1L);

        virtualMachinePowerStateSync.processHostVmStatePingReport(3L, new HashMap<>(), false,
                Collections.singletonList("i-2-2-VM"));
        virtualMachinePowerStateSync.processHostVmStatePingReport(1L, new HashMap<>(), false, Collections.emptyList());

        Assert.assertEquals(Collections.singletonMap(2L, VirtualMachine.PowerState.PowerReportMissing), updatedPowerStates());
    }
}
