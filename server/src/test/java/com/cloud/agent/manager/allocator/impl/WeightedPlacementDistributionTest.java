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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.capacity.Capacity;
import com.cloud.capacity.CapacityVO;
import com.cloud.capacity.dao.CapacityDao;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.ClusterDetailsVO;
import com.cloud.host.Host;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.Ternary;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Simulates placement over a churning, heavily overprovisioned fleet.
 *
 * This is the regression fixture for the failure the weighted scoring exists to prevent. Ranking
 * hosts on allocated capacity alone is blind to what a host is really doing, and under a large
 * overprovisioning factor the gap between the two can be enormous: a host can report a few percent
 * allocated while its cores are saturated. Anything the scheduler is not told about - VMs it has
 * lost track of, guests using far more than their share - is invisible, so the emptiest looking
 * host keeps being chosen no matter how hard it is working.
 *
 * Three things are modelled that a single-shot unit test cannot show:
 *
 *  - deployments arrive in concurrent batches and every decision in a batch reads the same figures,
 *    because capacity is only charged once a VM starts
 *  - real load that allocation cannot account for
 *  - VMs are short lived and their lifetimes vary, so hosts empty unevenly
 *
 * Deterministic: fixed seeds, no wall clock.
 */
public class WeightedPlacementDistributionTest {

    private static final int HOSTS = 9;
    private static final int CORES_PER_HOST = 192;
    private static final int MEMORY_MB_PER_HOST = 1_132_000;
    private static final int CPU_OVERCOMMIT = 10;
    private static final int MEMORY_OVERCOMMIT = 4;

    private static final int VM_CORES = 4;
    private static final int VM_MEMORY_MB = 8_192;

    private static final int BATCHES = 300;
    private static final int VMS_PER_BATCH = 8;
    private static final int SPREAD = 3;

    /** Share of VMs that peg their cores for their whole life, as build runners do. */
    private static final double BUSY_FRACTION = 0.35;

    /**
     * Cores in use on some hosts that allocation knows nothing about. Stands in for anything the
     * scheduler cannot see - VMs it believes are gone, or guests far exceeding their request.
     */
    private static final int UNACCOUNTED_CORES = 60;

    private static final class SimHost {
        final long id;
        final double unaccountedCores;
        int vms;
        int recentStarts;
        double busyCores;
        double memoryMb;

        SimHost(long id, double unaccountedCores) {
            this.id = id;
            this.unaccountedCores = unaccountedCores;
        }

        /** What the capacity tables would report: uniform per VM, against an inflated total. */
        double cpuAllocated() {
            return (double) vms * VM_CORES / (CORES_PER_HOST * CPU_OVERCOMMIT);
        }

        double memoryAllocated() {
            return (double) vms * VM_MEMORY_MB / ((double) MEMORY_MB_PER_HOST * MEMORY_OVERCOMMIT);
        }

        /** What the host is really doing, including what allocation cannot see. */
        double realCores() {
            return busyCores + unaccountedCores;
        }

        HostLoad load() {
            return new HostLoad(Math.min(1, realCores() / CORES_PER_HOST),
                    Math.min(1, memoryMb / MEMORY_MB_PER_HOST), 10);
        }
    }

    /** Frozen figures for one batch, so every decision in the batch sees the same thing. */
    private static final class HostView {
        final SimHost host;
        final double cpuAllocated;
        final double memoryAllocated;
        final HostLoad load;
        final int vms;
        final int recentStarts;

        HostView(SimHost host) {
            this.host = host;
            this.cpuAllocated = host.cpuAllocated();
            this.memoryAllocated = host.memoryAllocated();
            this.load = host.load();
            this.vms = host.vms;
            this.recentStarts = host.recentStarts;
        }
    }

    private interface Placement {
        SimHost choose(List<HostView> snapshot, Random random);
    }

    /** What firstfitleastconsumed does today: strictly the lowest allocated fraction. */
    private static final Placement LEAST_ALLOCATED = (snapshot, random) ->
            snapshot.stream().min(Comparator.comparingDouble(v -> v.cpuAllocated)).orElseThrow().host;

    /**
     * Allocation-only ranking with the same random spread as the weighted arm. Isolates what the
     * scoring contributes from what the spread alone contributes.
     */
    private static final Placement LEAST_ALLOCATED_WITH_SPREAD = (snapshot, random) -> {
        List<HostView> ranked = new ArrayList<>(snapshot);
        ranked.sort(Comparator.comparingDouble(v -> v.cpuAllocated));
        return ranked.get(random.nextInt(Math.min(SPREAD, ranked.size()))).host;
    };

    private Placement weighted() {
        WeightedHostScorer scorer = new WeightedHostScorer();
        return (snapshot, random) -> {
            List<HostView> ranked = new ArrayList<>(snapshot);
            ranked.sort(Comparator.comparingDouble(v ->
                    scorer.scoreHostIn(null, v.cpuAllocated, v.memoryAllocated, v.load, v.vms, v.recentStarts)));
            return ranked.get(random.nextInt(Math.min(SPREAD, ranked.size()))).host;
        };
    }

    private static final class Result {
        final double[] vmCounts;
        final double[] realCores;

        Result(double[] vmCounts, double[] realCores) {
            this.vmCounts = vmCounts;
            this.realCores = realCores;
        }

        double vmSkew() {
            return max(vmCounts) / mean(vmCounts);
        }

        double loadSkew() {
            return max(realCores) / mean(realCores);
        }
    }

    /** The VMs to be placed, fixed before any arm runs so all arms see the same workload. */
    private List<int[]> workload(long seed) {
        Random random = new Random(seed);
        List<int[]> vms = new ArrayList<>();
        for (int i = 0; i < BATCHES * VMS_PER_BATCH; i++) {
            vms.add(new int[] {random.nextDouble() < BUSY_FRACTION ? 1 : 0, 10 + random.nextInt(50)});
        }
        return vms;
    }

    private Result run(Placement placement, long seed) {
        List<int[]> workload = workload(seed);
        // a separate stream for placement decisions, so arms that consult it differently still see
        // the same workload
        Random random = new Random(seed ^ 0x5DEECE66DL);
        int next = 0;
        List<SimHost> hosts = new ArrayList<>();
        for (int i = 0; i < HOSTS; i++) {
            // a third of the fleet carries load the scheduler cannot account for
            hosts.add(new SimHost(i + 1, i % 3 == 0 ? UNACCOUNTED_CORES : 0));
        }
        List<int[]> live = new ArrayList<>();     // {hostIndex, busy, batchesLeft}

        for (int batch = 0; batch < BATCHES; batch++) {
            live.removeIf(vm -> {
                if (--vm[2] > 0) {
                    return false;
                }
                SimHost host = hosts.get(vm[0]);
                host.vms--;
                host.memoryMb -= VM_MEMORY_MB;
                if (vm[1] == 1) {
                    host.busyCores -= VM_CORES;
                }
                return true;
            });

            hosts.forEach(h -> h.recentStarts = 0);

            List<HostView> snapshot = new ArrayList<>();
            for (SimHost host : hosts) {
                snapshot.add(new HostView(host));
            }

            for (int i = 0; i < VMS_PER_BATCH; i++) {
                SimHost chosen = placement.choose(snapshot, random);
                int[] vm = workload.get(next++);
                boolean busy = vm[0] == 1;
                chosen.vms++;
                chosen.recentStarts++;
                chosen.memoryMb += VM_MEMORY_MB;
                if (busy) {
                    chosen.busyCores += VM_CORES;
                }
                // lifetimes vary, so hosts do not empty in the order they filled
                live.add(new int[] {hosts.indexOf(chosen), vm[0], vm[1]});
            }
        }

        return new Result(hosts.stream().mapToDouble(h -> h.vms).toArray(),
                hosts.stream().mapToDouble(SimHost::realCores).toArray());
    }

    private static double max(double[] values) {
        return Arrays.stream(values).max().orElse(0);
    }

    private static double mean(double[] values) {
        return Arrays.stream(values).average().orElse(0);
    }

    @Test
    public void testAllocationOnlyOrderingPilesRealLoadOntoTheBusiestHosts() {
        Result result = run(LEAST_ALLOCATED, 42L);

        assertTrue(String.format("expected allocation-only ranking to be blind to real load, "
                        + "got cores %s (max/mean %.2f)", Arrays.toString(result.realCores), result.loadSkew()),
                result.loadSkew() > 1.4);
    }

    @Test
    public void testWeightedScoringKeepsRealLoadEven() {
        Result result = run(weighted(), 42L);

        // a third of the fleet carries a fixed handicap the scheduler can only stop adding to, not
        // remove, so some residual skew is expected. Measured across seeds: allocation-only ranking
        // lands at 1.84 to 2.01, weighted at 1.27 to 1.40.
        assertTrue(String.format("real load should be spread, got cores %s (max/mean %.2f)",
                        Arrays.toString(result.realCores), result.loadSkew()),
                result.loadSkew() < 1.5);
    }

    @Test
    public void testWeightedScoringBeatsAllocationOnlyOnEverySeed() {
        for (long seed : new long[] {1L, 7L, 42L, 99L, 12345L}) {
            double baseline = run(LEAST_ALLOCATED, seed).loadSkew();
            double improved = run(weighted(), seed).loadSkew();
            assertTrue(String.format("seed %d: weighted %.2f should beat allocation-only %.2f",
                            seed, improved, baseline),
                    improved < baseline);
        }
    }

    @Test
    public void testTheScoringNotJustTheSpreadIsWhatEvensOutRealLoad() {
        // the control: same random spread, ranking still blind to real load. If the spread alone
        // were doing the work, this arm would do as well as the weighted one.
        for (long seed : new long[] {1L, 42L, 12345L}) {
            double spreadOnly = run(LEAST_ALLOCATED_WITH_SPREAD, seed).loadSkew();
            double weighted = run(weighted(), seed).loadSkew();
            assertTrue(String.format("seed %d: weighted %.2f should beat spread-only %.2f",
                            seed, weighted, spreadOnly),
                    weighted < spreadOnly);
        }
    }

    @Test
    public void testWeightedScoringGivesFewerVmsToHostsCarryingHiddenLoad() {
        Result result = run(weighted(), 42L);

        // hosts 0, 3 and 6 carry load that allocation cannot see, so they should get fewer VMs.
        // uneven VM counts are the right answer here - it is real load that should come out even.
        double withHiddenLoad = mean(new double[] {result.vmCounts[0], result.vmCounts[3], result.vmCounts[6]});
        double withoutHiddenLoad = mean(new double[] {result.vmCounts[1], result.vmCounts[2], result.vmCounts[4],
                result.vmCounts[5], result.vmCounts[7], result.vmCounts[8]});

        assertTrue(String.format("hosts with hidden load should take fewer VMs: %.1f vs %.1f (counts %s)",
                        withHiddenLoad, withoutHiddenLoad, Arrays.toString(result.vmCounts)),
                withHiddenLoad < withoutHiddenLoad * 0.75);
        assertTrue("no host should be left completely unused: " + Arrays.toString(result.vmCounts),
                min(result.vmCounts) > 0);
    }

    @Test
    public void testAllocationOnlyOrderingIgnoresHiddenLoadEntirely() {
        Result result = run(LEAST_ALLOCATED, 42L);

        double withHiddenLoad = mean(new double[] {result.vmCounts[0], result.vmCounts[3], result.vmCounts[6]});
        double withoutHiddenLoad = mean(new double[] {result.vmCounts[1], result.vmCounts[2], result.vmCounts[4],
                result.vmCounts[5], result.vmCounts[7], result.vmCounts[8]});

        assertTrue(String.format("allocation-only ranking should treat loaded and idle hosts alike, got %.1f vs %.1f",
                        withHiddenLoad, withoutHiddenLoad),
                withHiddenLoad > withoutHiddenLoad * 0.9);
    }

    private static double min(double[] values) {
        return Arrays.stream(values).min().orElse(0);
    }

    private static final long ZONE = 1L;
    private static final long CLUSTER = 1L;
    private static final long MIB = 1024L * 1024L;
    private static final long DRAIN_HOST_MEMORY = 1132L * 1024L * MIB;
    private static final long DRAIN_HOST_CPU = 192L * 2400L;

    /** Three large VMs among ten smaller ones, 582 GiB in all. */
    private static final int[] DRAINED_VMS_GIB = {16, 128, 32, 24, 126, 16, 32, 16, 125, 24, 16, 11, 16};

    private static final class DrainHost {
        final Host host;
        final HostLoad frozenLoad;
        long memoryAllocated;
        long cpuAllocated;
        long vms;
        long recentStarts;
        long arrivingMb;

        /**
         * A host at 30% of its overprovisioned CPU and 20% of its overprovisioned memory.
         */
        DrainHost(long id, double cpuUsed, double memoryUsed) {
            host = Mockito.mock(Host.class);
            Mockito.lenient().when(host.getId()).thenReturn(id);
            Mockito.lenient().when(host.getName()).thenReturn("h" + id);
            frozenLoad = new HostLoad(cpuUsed, memoryUsed, 10, System.currentTimeMillis());
            cpuAllocated = (long) (DRAIN_HOST_CPU * CPU_OVERCOMMIT * 0.30);
            memoryAllocated = (long) (DRAIN_HOST_MEMORY * MEMORY_OVERCOMMIT * 0.20);
            vms = 30;
        }

        /** Real memory in use once everything on its way has arrived. */
        double memoryInUse() {
            return frozenLoad.getMemoryUtilisation() + arrivingMb * MIB / (double) DRAIN_HOST_MEMORY;
        }
    }

    /**
     * Twelve targets. Three are quiet on CPU but have little memory to spare: they rank best
     * while memory arriving is invisible, and together they cannot hold the drained VMs. The
     * other nine are busier on CPU and have room.
     */
    private List<DrainHost> drainTargets() {
        List<DrainHost> targets = new ArrayList<>();
        for (long id = 1; id <= 12; id++) {
            targets.add(id <= 3 ? new DrainHost(id, 0.10, 0.75) : new DrainHost(id, 0.80, 0.40));
        }
        return targets;
    }

    private WeightedHostScorer drainScorer(List<DrainHost> targets, List<VMInstanceVO> arriving, long seed) {
        Map<Long, DrainHost> byId = targets.stream().collect(Collectors.toMap(t -> t.host.getId(), t -> t));
        CapacityDao capacityDao = Mockito.mock(CapacityDao.class);
        Mockito.when(capacityDao.listHostCapacityByCapacityTypes(Mockito.eq(ZONE), Mockito.eq(CLUSTER), Mockito.any()))
                .thenAnswer(invocation -> {
                    List<CapacityVO> rows = new ArrayList<>();
                    for (DrainHost t : targets) {
                        rows.add(capacityRow(t.host.getId(), Capacity.CAPACITY_TYPE_CPU, t.cpuAllocated, DRAIN_HOST_CPU));
                        rows.add(capacityRow(t.host.getId(), Capacity.CAPACITY_TYPE_MEMORY, t.memoryAllocated,
                                DRAIN_HOST_MEMORY));
                    }
                    return rows;
                });
        ClusterDetailsDao clusterDetailsDao = Mockito.mock(ClusterDetailsDao.class);
        Mockito.when(clusterDetailsDao.findDetail(Mockito.eq(CLUSTER), Mockito.anyString())).thenAnswer(invocation ->
                new ClusterDetailsVO(CLUSTER, invocation.getArgument(1), String.valueOf(
                        invocation.getArgument(1).toString().contains("cpu") ? CPU_OVERCOMMIT : MEMORY_OVERCOMMIT)));
        VMInstanceDao vmInstanceDao = Mockito.mock(VMInstanceDao.class);
        Mockito.when(vmInstanceDao.countVmsByHost(Mockito.eq(ZONE), Mockito.any(), Mockito.eq(CLUSTER), Mockito.any()))
                .thenAnswer(invocation -> {
                    Map<Long, Ternary<Long, Long, Long>> counts = new HashMap<>();
                    targets.forEach(t -> counts.put(t.host.getId(), new Ternary<>(t.vms, t.recentStarts, 0L)));
                    return counts;
                });
        Mockito.when(vmInstanceDao.listArrivingOnHosts(Mockito.any(), Mockito.any())).thenReturn(arriving);
        HostLoadTracker hostLoadTracker = Mockito.mock(HostLoadTracker.class);
        Mockito.when(hostLoadTracker.getLoad(Mockito.anyLong()))
                .thenAnswer(invocation -> byId.get((Long) invocation.getArgument(0)).frozenLoad);
        ServiceOfferingDao serviceOfferingDao = offeringDaoWithSizeAsId();

        WeightedHostScorer scorer = new WeightedHostScorer();
        ReflectionTestUtils.setField(scorer, "capacityDao", capacityDao);
        ReflectionTestUtils.setField(scorer, "clusterDetailsDao", clusterDetailsDao);
        ReflectionTestUtils.setField(scorer, "vmInstanceDao", vmInstanceDao);
        ReflectionTestUtils.setField(scorer, "hostLoadTracker", hostLoadTracker);
        ReflectionTestUtils.setField(scorer, "serviceOfferingDao", serviceOfferingDao);
        scorer.random = new Random(seed);
        return scorer;
    }

    /**
     * An offering DAO whose offering ids are the VM's size in MiB.
     */
    private static ServiceOfferingDao offeringDaoWithSizeAsId() {
        ServiceOfferingDao serviceOfferingDao = Mockito.mock(ServiceOfferingDao.class);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(Mockito.anyLong(), Mockito.anyLong())).thenAnswer(invocation -> {
            ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
            Mockito.when(offering.getRamSize()).thenReturn(((Long) invocation.getArgument(1)).intValue());
            return offering;
        });
        return serviceOfferingDao;
    }

    private static CapacityVO capacityRow(long hostId, short type, long used, long total) {
        CapacityVO capacity = new CapacityVO(hostId, ZONE, 1L, CLUSTER, used, total, type);
        capacity.setReservedCapacity(0L);
        return capacity;
    }

    /**
     * Places the drained VMs one after another, as a maintenance drain does, and returns the targets. Many migrations
     * start within a minute, so every placement after the first sees the earlier ones only as VMs in Migrating. Load
     * samples do not move in that time.
     *
     * @param countArriving false reproduces ranking that cannot see memory on its way: no VMs
     *        are reported arriving and the size of the VM being placed is not given
     */
    private List<DrainHost> drain(long seed, boolean countArriving) {
        List<DrainHost> targets = drainTargets();
        List<VMInstanceVO> arriving = new ArrayList<>();
        WeightedHostScorer scorer = drainScorer(targets, arriving, seed);
        Map<Long, DrainHost> byId = targets.stream().collect(Collectors.toMap(t -> t.host.getId(), t -> t));
        List<Host> hosts = targets.stream().map(t -> t.host).collect(Collectors.toList());

        long nextVmId = 1;
        for (int gib : DRAINED_VMS_GIB) {
            int mb = gib * 1024;
            List<Host> ranked = countArriving
                    ? scorer.rank(ZONE, 1L, CLUSTER, hosts, mb)
                    : scorer.rank(ZONE, 1L, CLUSTER, hosts);
            DrainHost chosen = byId.get(ranked.get(0).getId());

            startMigrationTo(chosen, mb);
            if (countArriving) {
                long hostId = chosen.host.getId();
                VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
                Mockito.when(vm.getId()).thenReturn(nextVmId++);
                Mockito.when(vm.getHostId()).thenReturn(hostId);
                Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Migrating);
                Mockito.when(vm.getServiceOfferingId()).thenReturn((long) mb);
                arriving.add(vm);
            }
        }
        return targets;
    }

    /**
     * What entering Migrating does to the target: allocation is charged and the VM is counted on it, while its load
     * samples stay as they were.
     */
    private static void startMigrationTo(DrainHost target, int mb) {
        target.memoryAllocated += mb * MIB;
        target.cpuAllocated += 8 * 2400L;
        target.vms++;
        target.recentStarts++;
        target.arrivingMb += mb;
    }

    private static String memoryInUse(List<DrainHost> targets) {
        return targets.stream().map(t -> String.format("%s=%.3f", t.host.getName(), t.memoryInUse()))
                .collect(Collectors.joining(", "));
    }

    private static boolean anyOver(List<DrainHost> targets, double limit) {
        return targets.stream().anyMatch(t -> t.memoryInUse() > limit);
    }

    /**
     * The control: the scenario must overfill a host when arriving memory is invisible, or the next test proves
     * nothing.
     */
    @Test
    public void testDrainWithoutArrivingMemoryOverfillsAHost() {
        double limit = WeightedHostScorer.MemoryUtilisationThreshold.value();
        for (long seed : new long[] {1L, 7L, 42L, 99L, 12345L}) {
            List<DrainHost> targets = drain(seed, false);
            assertTrue(String.format("seed %d: expected a host over %.2f, got %s", seed, limit, memoryInUse(targets)),
                    anyOver(targets, limit));
        }
    }

    @Test
    public void testDrainCountingArrivingMemoryKeepsEveryHostUnderItsLimit() {
        double limit = WeightedHostScorer.MemoryUtilisationThreshold.value();
        for (long seed : new long[] {1L, 7L, 42L, 99L, 12345L}) {
            List<DrainHost> targets = drain(seed, true);
            assertFalse(String.format("seed %d: a host went over %.2f of its real memory: %s",
                    seed, limit, memoryInUse(targets)), anyOver(targets, limit));
        }
    }
}
