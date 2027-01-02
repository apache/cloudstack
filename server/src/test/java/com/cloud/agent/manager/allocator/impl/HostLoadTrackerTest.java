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
package com.cloud.agent.manager.allocator.impl;

import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.GetHostStatsAnswer;
import com.cloud.agent.api.GetHostStatsCommand;
import com.cloud.host.Host;
import com.cloud.host.HostStats;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.resource.ResourceState;
import com.cloud.server.StatsCollector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(MockitoJUnitRunner.class)
public class HostLoadTrackerTest {

    private static final long HOST_ID = 1L;
    private static final long HALF_LIFE_MS = 300 * 1000L;

    @Mock
    private HostDao hostDao;

    @Mock
    private StatsCollector statsCollector;

    @Mock
    private AgentManager agentManager;

    @InjectMocks
    private HostLoadTracker tracker = new HostLoadTracker() {
        @Override
        protected boolean isInUse() {
            return true;
        }
    };

    private long now;

    @Before
    public void setUp() {
        tracker.clear();
        now = 1_000_000L;
    }

    private HostStats stats(double cpuPercent, double usedMemoryFraction) {
        HostStats stats = Mockito.mock(HostStats.class);
        Mockito.lenient().when(stats.getCpuUtilization()).thenReturn(cpuPercent);
        Mockito.lenient().when(stats.getTotalMemoryKBs()).thenReturn(1000.0);
        Mockito.lenient().when(stats.getFreeMemoryKBs()).thenReturn(1000.0 * (1 - usedMemoryFraction));
        return stats;
    }

    private void sample(double cpuPercent, double usedMemoryFraction, long advanceMs) {
        now += advanceMs;
        tracker.record(HOST_ID, stats(cpuPercent, usedMemoryFraction), now);
    }

    private HostLoad load() {
        return tracker.getLoad(HOST_ID, now);
    }

    @Test
    public void testUnknownHostIsNotUsable() {
        assertFalse(tracker.getLoad(999L, now).isUsable());
    }

    @Test
    public void testFirstSampleIsTakenAsIs() {
        sample(40, 0.6, 0);

        HostLoad load = load();
        assertTrue(load.isUsable());
        assertEquals(0.40, load.getCpuUtilisation(), 1e-6);
        assertEquals(0.60, load.getMemoryUtilisation(), 1e-6);
    }

    @Test
    public void testSingleSpikeDoesNotDominateTheAverage() {
        sample(10, 0.1, 0);
        sample(100, 0.1, 60 * 1000L);

        // one sample a fifth of a half life in should move the average part of the way, not all of it
        double cpu = load().getCpuUtilisation();
        assertTrue("a single spike must not take over the average: " + cpu, cpu < 0.30);
        assertTrue("but it must move it: " + cpu, cpu > 0.10);
    }

    @Test
    public void testSustainedLoadConvergesOnTheNewValue() {
        sample(10, 0.1, 0);
        for (int i = 0; i < 40; i++) {
            sample(90, 0.9, 60 * 1000L);
        }

        HostLoad load = load();
        assertEquals(0.90, load.getCpuUtilisation(), 0.01);
        assertEquals(0.90, load.getMemoryUtilisation(), 0.01);
    }

    @Test
    public void testHalfLifeMovesAverageHalfWay() {
        sample(0, 0, 0);
        sample(100, 1.0, HALF_LIFE_MS);

        assertEquals(0.5, load().getCpuUtilisation(), 0.01);
    }

    @Test
    public void testMissedSamplesDecayByElapsedTimeNotSampleCount() {
        sample(0, 0, 0);
        sample(100, 1.0, 4 * HALF_LIFE_MS);

        // four half lives of catching up in one sample, so almost all the way there
        assertTrue(load().getCpuUtilisation() > 0.9);
    }

    @Test
    public void testNullStatsAreIgnored() {
        tracker.record(HOST_ID, null, now);
        assertFalse(load().isUsable());
    }

    @Test
    public void testHostReportingNoMemoryIsIgnored() {
        HostStats broken = Mockito.mock(HostStats.class);
        Mockito.lenient().when(broken.getTotalMemoryKBs()).thenReturn(0.0);

        tracker.record(HOST_ID, broken, now);

        assertFalse(load().isUsable());
    }

    @Test
    public void testUnchangedReadingIsNotFoldedAgain() {
        // StatsCollector keeps the previous entry when a poll fails, so the same object comes back
        HostStats reading = stats(10, 0.1);
        tracker.record(HOST_ID, reading, now);
        // stay inside the staleness window so this tests folding, not expiry
        for (int i = 0; i < 5; i++) {
            now += 60 * 1000L;
            tracker.record(HOST_ID, reading, now);
        }

        assertEquals("re-reading one measurement must not count as six", 1, load().getSamples());
    }

    @Test
    public void testAHostThatStopsReportingBecomesUnusable() {
        HostStats reading = stats(10, 0.1);
        tracker.record(HOST_ID, reading, now);
        assertTrue(load().isUsable());

        // the agent stops updating; StatsCollector keeps handing back the same stale entry
        for (int i = 0; i < 20; i++) {
            now += 60 * 1000L;
            tracker.record(HOST_ID, reading, now);
        }

        assertFalse("a host that stopped reporting must not keep vouching for itself", load().isUsable());
    }

    @Test
    public void testFreshReadingsKeepAHostUsable() {
        for (int i = 0; i < 20; i++) {
            sample(10 + i, 0.1, 60 * 1000L);
        }
        assertTrue(load().isUsable());
    }

    @Test
    public void testOutOfRangeValuesAreClamped() {
        sample(250, 2.0, 0);

        HostLoad load = load();
        assertEquals(1.0, load.getCpuUtilisation(), 1e-6);
        assertEquals(1.0, load.getMemoryUtilisation(), 1e-6);
    }

    private void answerDirectly(HostStats stats) {
        GetHostStatsAnswer answer = Mockito.mock(GetHostStatsAnswer.class);
        Mockito.when(answer.getResult()).thenReturn(true);
        Mockito.when(answer.getHostStats()).thenReturn(stats);
        Mockito.when(agentManager.easySend(Mockito.eq(HOST_ID), Mockito.any(GetHostStatsCommand.class))).thenReturn(answer);
    }

    private HostVO routingHost(ResourceState state) {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.lenient().when(host.getId()).thenReturn(HOST_ID);
        Mockito.lenient().when(host.getStatus()).thenReturn(Status.Up);
        Mockito.lenient().when(host.getResourceState()).thenReturn(state);
        Mockito.lenient().when(hostDao.listByType(Host.Type.Routing)).thenReturn(List.of(host));
        return host;
    }

    /**
     * StatsCollector skips hosts in maintenance and keeps handing back its last reading, so the tracker asks the agent
     * directly.
     */
    @Test
    public void testHostInMaintenanceIsAskedDirectly() {
        routingHost(ResourceState.Maintenance);
        HostStats beforeMaintenance = stats(50, 0.8);
        Mockito.lenient().when(statsCollector.getHostStats(HOST_ID)).thenReturn(beforeMaintenance);
        answerDirectly(stats(1, 0.05));

        tracker.sampleAllHosts();

        HostLoad load = tracker.getLoad(HOST_ID);
        assertTrue(load.isUsable());
        assertEquals(0.05, load.getMemoryUtilisation(), 1e-6);
        ArgumentCaptor<GetHostStatsCommand> sent = ArgumentCaptor.forClass(GetHostStatsCommand.class);
        Mockito.verify(agentManager).easySend(Mockito.eq(HOST_ID), sent.capture());
        assertTrue("the agent connection refuses it in maintenance otherwise", sent.getValue().isBypassHostMaintenance());
    }

    /**
     * The last reading before maintenance was folded longer ago than host.load.stale.after. Back from maintenance,
     * StatsCollector has not polled yet and still holds its old reading, which is not folded in again; once it polls
     * again, its new reading is folded as usual.
     */
    @Test
    public void testHostBackAfterStaleAfterIsMeasuredStraightAway() {
        long staleAfter = HostLoadTracker.HostLoadStaleAfter.value() * 1000L;
        HostVO host = routingHost(ResourceState.Maintenance);
        HostStats beforeMaintenance = stats(50, 0.8);
        Mockito.lenient().when(statsCollector.getHostStats(HOST_ID)).thenReturn(beforeMaintenance);
        tracker.record(HOST_ID, beforeMaintenance, System.currentTimeMillis() - staleAfter - 60_000L);
        assertFalse("precondition: the old average has gone stale", tracker.getLoad(HOST_ID).isUsable());

        answerDirectly(stats(1, 0.05));
        tracker.sampleAllHosts();

        Mockito.when(host.getResourceState()).thenReturn(ResourceState.Enabled);
        tracker.sampleAllHosts();

        HostLoad load = tracker.getLoad(HOST_ID);
        assertTrue("a host back from maintenance must not wait for a new sample", load.isUsable());
        assertEquals("the reading from before maintenance must not be folded in again", 2, load.getSamples());

        HostStats polledAgain = stats(2, 0.06);
        Mockito.when(statsCollector.getHostStats(HOST_ID)).thenReturn(polledAgain);
        tracker.sampleAllHosts();
        assertEquals(3, tracker.getLoad(HOST_ID).getSamples());
    }

    @Test
    public void testHostOutOfMaintenanceIsNotAskedDirectly() {
        routingHost(ResourceState.Enabled);
        HostStats polled = stats(10, 0.3);
        Mockito.when(statsCollector.getHostStats(HOST_ID)).thenReturn(polled);

        tracker.sampleAllHosts();

        assertEquals(0.30, tracker.getLoad(HOST_ID).getMemoryUtilisation(), 1e-6);
        Mockito.verifyNoInteractions(agentManager);
    }

    /**
     * Its agent is busy migrating VMs away, so a stats request would wait behind the migrations.
     */
    @Test
    public void testHostPreparingForMaintenanceIsNotAskedDirectly() {
        routingHost(ResourceState.PrepareForMaintenance);
        HostStats polled = stats(10, 0.3);
        Mockito.when(statsCollector.getHostStats(HOST_ID)).thenReturn(polled);

        tracker.sampleAllHosts();

        Mockito.verifyNoInteractions(agentManager);
    }
}
