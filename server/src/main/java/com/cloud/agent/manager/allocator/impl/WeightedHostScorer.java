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
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import javax.inject.Inject;

import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;

import com.cloud.capacity.Capacity;
import com.cloud.capacity.CapacityManager;
import com.cloud.capacity.CapacityVO;
import com.cloud.capacity.dao.CapacityDao;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.ClusterDetailsVO;
import com.cloud.host.Host;
import com.cloud.host.HostScoringWeights;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.Ternary;
import com.cloud.utils.component.AdapterBase;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.VMInstanceDao;

/**
 * Ranks hosts on a blend of what has been allocated on them and what they are actually doing.
 *
 * Ordering purely by allocated capacity misreads a heavily overprovisioned cluster: allocation is
 * measured against a total that has been multiplied by the overprovisioning factor, so hosts under
 * real strain can still look close to empty and keep attracting new VMs. This blends allocation
 * with measured utilisation, VM count, and how many VMs started on the host recently, since a VM
 * that has just started is usually working harder than its long run average.
 *
 * Scores run from 0 (idle) upwards and lower is better. Hosts are then chosen from among the best
 * rather than strictly in order - see {@link #applySelectionSpread}.
 */
public class WeightedHostScorer extends AdapterBase implements Configurable, HostScoringWeights {

    private static final String ALLOCATOR_WEIGHT_DESCRIPTION_SUFFIX =
            " Relative weight, only meaningful compared with the other host.weighted.* weights. Zero disables the term.";

    public static final ConfigKey<Double> VmCountWeight = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Double.class, "host.weighted.vm.count.weight", "1.0",
            "How much the number of VMs already on a host counts against it, regardless of how busy they are."
                    + ALLOCATOR_WEIGHT_DESCRIPTION_SUFFIX,
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Double> RecentStartWeight = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Double.class, "host.weighted.recent.start.weight", "2.0",
            "How much VMs started recently on a host count against it. Guards against sending a burst of new "
                    + "VMs to one host, since neither allocation nor utilisation has caught up with them yet."
                    + ALLOCATOR_WEIGHT_DESCRIPTION_SUFFIX,
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Double> DominantResourceWeight = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Double.class, "host.weighted.dominant.resource.weight", "1.0",
            "How much a host's single most stressed resource counts against it, on top of the average across "
                    + "resources. Keeps a host that is fine on average but nearly out of one resource from ranking well."
                    + ALLOCATOR_WEIGHT_DESCRIPTION_SUFFIX,
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Integer> RecentStartWindow = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Integer.class, "host.weighted.recent.start.window", "300",
            "Seconds for which a newly started VM counts as recently started.",
            true, ConfigKey.Scope.Global);

    public static final ConfigKey<Integer> ExpectedVmsPerHost = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Integer.class, "host.weighted.expected.vms.per.host", "50",
            "Roughly how many VMs a host is expected to carry. Used only to bring VM counts onto the same "
                    + "0 to 1 scale as the other terms; it is not a limit and is never enforced.",
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Double> CpuUtilisationThreshold = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Double.class, "host.weighted.cpu.utilisation.threshold", "0.85",
            "Hosts whose measured CPU utilisation is above this fraction are held back from new VMs. "
                    + "Ignored if it would leave nowhere to deploy. Set to 1 to disable.",
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Double> MemoryUtilisationThreshold = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Double.class, "host.weighted.memory.utilisation.threshold", "0.90",
            "Hosts whose memory in use is above this fraction of their real memory are held back from new VMs. "
                    + "Memory in use is the measured average plus VMs still arriving and the VM being placed. "
                    + "Ignored if it would leave nowhere to deploy. Set to 1 to disable.",
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Integer> SelectionSpread = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Integer.class, "host.weighted.selection.spread", "3",
            "How many of the best scoring hosts to choose between at random. Ranking strictly by score sends "
                    + "concurrent deployments to the same host, because they all read the same figures before any "
                    + "of them is accounted for. 1 restores strict ordering.",
            true, ConfigKey.Scope.Cluster);

    public static final ConfigKey<Integer> StartingVmsThreshold = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            Integer.class, "host.weighted.starting.vms.threshold", "10",
            "Hosts with at least this many VMs still in the Starting state are held back from new VMs, so "
                    + "that a burst of deployments does not queue up behind itself on one host. Unlike the "
                    + "utilisation thresholds this reacts within a single deployment rather than waiting for a "
                    + "load sample. Ignored if it would leave nowhere to deploy. Set to 0 to disable.",
            true, ConfigKey.Scope.Cluster);

    private static final Ternary<Long, Long, Long> NO_VMS = new Ternary<>(0L, 0L, 0L);

    /**
     * How many half lives of the load average an arriving VM's memory is looked for. After five,
     * less than 4% of it is still missing from the average.
     */
    private static final int ARRIVAL_HALF_LIVES = 5;

    @Inject
    private CapacityDao capacityDao;

    @Inject
    private ClusterDetailsDao clusterDetailsDao;

    @Inject
    private VMInstanceDao vmInstanceDao;

    @Inject
    private HostLoadTracker hostLoadTracker;

    @Inject
    private ServiceOfferingDao serviceOfferingDao;

    protected Random random = new Random();

    /**
     * Orders hosts best first. Hosts absent from the capacity tables keep their original relative
     * order at the end of the list rather than being dropped.
     */
    public List<Host> rank(long zoneId, Long podId, Long clusterId, List<? extends Host> hosts) {
        return rank(zoneId, podId, clusterId, hosts, 0);
    }

    /**
     * As {@link #rank(long, Long, Long, List)}, for a VM of the given memory size. A host that the
     * VM would take over the memory utilisation threshold is held back like one already over it.
     */
    public List<Host> rank(long zoneId, Long podId, Long clusterId, List<? extends Host> hosts, long vmMemoryMb) {
        List<Host> candidates = distinctHosts(hosts);
        if (candidates.size() <= 1) {
            return candidates;
        }

        Map<Long, Ternary<Long, Long, Long>> vmCounts = countVmsByHost(zoneId, podId, clusterId);
        Map<Long, HostLoad> loads = loads(candidates);
        List<CapacityVO> capacities = listCapacities(zoneId, clusterId);
        Map<Long, Double> memoryInUse = memoryInUse(candidates, capacities, loads, System.currentTimeMillis());
        Map<Long, Double> scores = score(clusterId, candidates, capacities, vmCounts, loads, memoryInUse);

        List<Host> unscored = new ArrayList<>();
        List<Host> measured = new ArrayList<>();
        List<Host> unmeasured = new ArrayList<>();
        for (Host host : candidates) {
            if (!scores.containsKey(host.getId())) {
                unscored.add(host);
            } else if (loads.get(host.getId()).isUsable()) {
                measured.add(host);
            } else {
                unmeasured.add(host);
            }
        }

        Comparator<Host> byScore = Comparator.comparingDouble(h -> scores.get(h.getId()));
        measured.sort(byScore);
        unmeasured.sort(byScore);

        List<Host> healthy = new ArrayList<>();
        List<Host> tooBusy = new ArrayList<>();
        partitionByUtilisation(clusterId, measured, loads,
                withPlacedVm(memoryInUse, realMemory(capacities), vmMemoryMb), healthy, tooBusy);

        // held back for having too many VMs still starting. Taken out of healthy, so a host that is
        // fine on resources but already working through a queue of starts stops attracting more.
        List<Host> backedUp = new ArrayList<>();
        partitionByStartingVms(clusterId, healthy, vmCounts, backedUp);

        // Tiers, best first. Nothing is ever dropped: a tier is only reached when every better tier
        // is empty, so holding a host back can never turn a deployment that would have succeeded
        // into an InsufficientServerCapacity failure.
        //
        //   healthy    - no known problem
        //   backedUp   - fine on resources, momentarily queueing starts; clears on its own
        //   unmeasured - unknown, and not assumed to be idle
        //   tooBusy    - measurably over a resource threshold
        List<List<Host>> tiers = List.of(healthy, backedUp, unmeasured, tooBusy);
        List<Host> result = new ArrayList<>();
        for (List<Host> tier : tiers) {
            // the spread belongs on whichever tier deployments will actually draw from, which is
            // the first non-empty one. Applying it only to healthy left concurrent deployments in
            // strict score order - and so agreeing on one host - whenever healthy was empty.
            if (result.isEmpty()) {
                applySelectionSpread(clusterId, tier);
            }
            result.addAll(tier);
        }

        // only when a held-back host actually has to be used. Hosts merely being unmeasured, as
        // they all are on a freshly started management server, is not a capacity problem.
        if (healthy.isEmpty() && unmeasured.isEmpty() && !(backedUp.isEmpty() && tooBusy.isEmpty())) {
            logger.warn("No candidate host is within its utilisation thresholds and clear of the starting VM "
                    + "threshold, so they are being ignored for this deployment. The cluster is short of capacity.");
        }
        if (!tooBusy.isEmpty()) {
            logger.debug("Holding back {} host(s) above their utilisation threshold: {}", tooBusy.size(), tooBusy);
        }
        if (!backedUp.isEmpty()) {
            logger.debug("Holding back {} host(s) with too many VMs still starting: {}", backedUp.size(), backedUp);
        }
        if (!unmeasured.isEmpty()) {
            logger.debug("Holding back {} host(s) with no recent load sample: {}", unmeasured.size(), unmeasured);
        }
        logger.debug("Weighted host ranking: {}", () -> result.stream()
                .filter(h -> scores.containsKey(h.getId()))
                .map(h -> String.format("%s=%.4f", h.getName(), scores.get(h.getId())))
                .collect(Collectors.joining(", ")));

        result.addAll(unscored);
        return result;
    }

    /**
     * The candidate list can hold the same host twice. listAllUpAndEnabledNonHAHosts joins host_tags
     * without collapsing the rows, so a host carrying two tags arrives once per tag, and that path is
     * taken whenever a VM has no host tag to filter on - system VMs, most commonly. Ranking is a set
     * operation: a repeat is harmless to the score, which is keyed by host, but it costs a slot in
     * the selection spread and would bias the shuffle towards whichever host happens to be repeated.
     */
    protected List<Host> distinctHosts(List<? extends Host> hosts) {
        if (hosts == null) {
            return new ArrayList<>();
        }
        Map<Long, Host> distinct = new LinkedHashMap<>();
        for (Host host : hosts) {
            distinct.putIfAbsent(host.getId(), host);
        }
        return new ArrayList<>(distinct.values());
    }

    protected Map<Long, Ternary<Long, Long, Long>> countVmsByHost(long zoneId, Long podId, Long clusterId) {
        return vmInstanceDao.countVmsByHost(zoneId, podId, clusterId,
                new Date(System.currentTimeMillis() - RecentStartWindow.value() * 1000L));
    }

    protected Map<Long, Double> score(long zoneId, Long podId, Long clusterId, List<? extends Host> hosts) {
        Map<Long, HostLoad> loads = loads(hosts);
        List<CapacityVO> capacities = listCapacities(zoneId, clusterId);
        return score(clusterId, hosts, capacities, countVmsByHost(zoneId, podId, clusterId), loads,
                memoryInUse(hosts, capacities, loads, System.currentTimeMillis()));
    }

    protected Map<Long, Double> score(Long clusterId, List<? extends Host> hosts, List<CapacityVO> capacities,
            Map<Long, Ternary<Long, Long, Long>> vmCounts, Map<Long, HostLoad> loads, Map<Long, Double> memoryInUse) {
        Map<Long, Double[]> allocated = allocatedFractions(capacities);

        Weights weights = new Weights(clusterId);
        Map<Long, Double> scores = new HashMap<>();
        for (Host host : hosts) {
            Double[] alloc = allocated.get(host.getId());
            if (alloc == null) {
                continue;
            }
            Ternary<Long, Long, Long> counts = vmCounts.getOrDefault(host.getId(), NO_VMS);
            scores.put(host.getId(), scoreHost(weights, alloc[0], alloc[1], loads.get(host.getId()),
                    memoryInUse.getOrDefault(host.getId(), 0.0), counts.first(), counts.second()));
        }
        return scores;
    }

    /**
     * Each host's load read once, so every step of a ranking sees the same figures.
     */
    protected Map<Long, HostLoad> loads(List<? extends Host> hosts) {
        Map<Long, HostLoad> loads = new HashMap<>();
        for (Host host : hosts) {
            loads.put(host.getId(), hostLoadTracker.getLoad(host.getId()));
        }
        return loads;
    }

    protected List<CapacityVO> listCapacities(long zoneId, Long clusterId) {
        return capacityDao.listHostCapacityByCapacityTypes(zoneId, clusterId,
                List.of(Capacity.CAPACITY_TYPE_CPU, Capacity.CAPACITY_TYPE_MEMORY));
    }

    /**
     * Each host's memory in use as a fraction of its real memory: the measured average plus the
     * memory of VMs arriving on it that the average does not show yet.
     *
     * The average is sampled once a minute and smoothed over minutes, so on its own it sees almost
     * none of a burst of migrations or starts. Allocation sees them at once but is measured against
     * the overprovisioned total, so a large VM barely moves it. Counting arriving VMs here at their
     * real size makes each placement visible to the next one.
     *
     * A host without usable load figures gets the arriving memory alone.
     */
    protected Map<Long, Double> memoryInUse(List<? extends Host> hosts, List<CapacityVO> capacities,
            Map<Long, HostLoad> loads, long now) {
        Map<Long, Long> realMemory = realMemory(capacities);
        Map<Long, Double> arrivingBytes = new HashMap<>();
        List<Long> hostIds = hosts.stream().map(Host::getId).filter(realMemory::containsKey).collect(Collectors.toList());
        Map<Long, Integer> offeringMemory = new HashMap<>();
        for (VMInstanceVO vm : vmInstanceDao.listArrivingOnHosts(hostIds, new Date(now - arrivalWindowMillis()))) {
            HostLoad load = loads.get(vm.getHostId());
            Integer memoryMb = vmMemoryMb(vm, offeringMemory);
            if (load == null || memoryMb == null) {
                continue;
            }
            arrivingBytes.merge(vm.getHostId(), memoryMb * 1024.0 * 1024.0 * unseenFraction(vm, load), Double::sum);
        }

        Map<Long, Double> inUse = new HashMap<>();
        for (Long hostId : hostIds) {
            HostLoad load = loads.get(hostId);
            double measured = load != null && load.isUsable() ? load.getMemoryUtilisation() : 0;
            inUse.put(hostId, clamp(measured + arrivingBytes.getOrDefault(hostId, 0.0) / realMemory.get(hostId)));
        }
        return inUse;
    }

    /**
     * Each host's memory in bytes as op_host_capacity holds it, before overprovisioning.
     */
    protected Map<Long, Long> realMemory(List<CapacityVO> capacities) {
        Map<Long, Long> realMemory = new HashMap<>();
        for (CapacityVO capacity : capacities) {
            if (capacity.getCapacityType() == Capacity.CAPACITY_TYPE_MEMORY && capacity.getTotalCapacity() > 0) {
                realMemory.put(capacity.getHostOrPoolId(), capacity.getTotalCapacity());
            }
        }
        return realMemory;
    }

    /**
     * Memory in use on each host once a VM of the given size is placed there.
     */
    protected Map<Long, Double> withPlacedVm(Map<Long, Double> memoryInUse, Map<Long, Long> realMemory,
            long vmMemoryMb) {
        Map<Long, Double> after = new HashMap<>();
        memoryInUse.forEach((hostId, inUse) ->
                after.put(hostId, clamp(inUse + vmMemoryMb * 1024.0 * 1024.0 / realMemory.get(hostId))));
        return after;
    }

    /**
     * How far back a VM that became Running can still be partly missing from a host's average: the
     * average may be up to host.load.stale.after old, its newest reading up to a sample interval
     * older still, and it then takes a few half lives to catch up.
     */
    private long arrivalWindowMillis() {
        long seconds = Math.max(1, HostLoadTracker.HostLoadStaleAfter.value())
                + Math.max(1, HostLoadTracker.HostLoadSampleInterval.value())
                + (long) ARRIVAL_HALF_LIVES * Math.max(0, HostLoadTracker.HostLoadHalfLife.value());
        return seconds * 1000L;
    }

    /**
     * The memory of the VM's offering in MiB, or null if it has none. A custom offering keeps each VM's size in the
     * VM's details, so only fixed sizes are cached in {@code offeringMemory}.
     */
    private Integer vmMemoryMb(VMInstanceVO vm, Map<Long, Integer> offeringMemory) {
        Integer cached = offeringMemory.get(vm.getServiceOfferingId());
        if (cached != null) {
            return cached;
        }
        ServiceOfferingVO offering = serviceOfferingDao.findByIdIncludingRemoved(vm.getId(), vm.getServiceOfferingId());
        if (offering == null || offering.getRamSize() == null) {
            return null;
        }
        if (!offering.isDynamic()) {
            offeringMemory.put(vm.getServiceOfferingId(), offering.getRamSize());
        }
        return offering.getRamSize();
    }

    /**
     * The share of an arriving VM's memory that the host's average does not show yet.
     *
     * A VM still Starting or Migrating in counts in full. Once Running, readings taken after the
     * change carry its memory, and the average absorbs a step change by half every half life, so
     * the missing share halves each half life from there. The newest reading can be up to a sample
     * interval older than the time it was folded, so that much is not counted as catching up. A half life of 0 means
     * no smoothing: the newest reading is taken as it is, so nothing is missing.
     */
    protected double unseenFraction(VMInstanceVO vm, HostLoad load) {
        if (vm.getState() != VirtualMachine.State.Running || vm.getUpdateTime() == null || !load.isUsable()) {
            return 1;
        }
        double caughtUpSeconds = (load.getMeasuredAt() - vm.getUpdateTime().getTime()) / 1000.0
                - Math.max(1, HostLoadTracker.HostLoadSampleInterval.value());
        if (caughtUpSeconds <= 0) {
            return 1;
        }
        int halfLife = HostLoadTracker.HostLoadHalfLife.value();
        if (halfLife <= 0) {
            return 0;
        }
        return Math.pow(0.5, caughtUpSeconds / halfLife);
    }

    /**
     * Allocated CPU and memory as a fraction of what a host can hand out.
     *
     * op_host_capacity stores totals raw; overprovisioning is applied when they are read, so the
     * cluster's ratio has to be applied here too. Without it the fraction reaches 1 at the host's
     * physical size and every host on an overcommitted cluster clamps to 1, which is where this
     * algorithm is most needed.
     *
     * Only hosts with both a CPU and a memory row are returned. A host missing one would otherwise
     * score as if that resource were untouched, making it the most attractive host in the cluster.
     */
    protected Map<Long, Double[]> allocatedFractions(List<CapacityVO> capacities) {
        Map<Long, Double[]> fractions = new HashMap<>();
        Map<Long, Integer> seen = new HashMap<>();
        for (CapacityVO capacity : capacities) {
            long total = capacity.getTotalCapacity();
            if (total <= 0) {
                continue;
            }
            boolean isCpu = capacity.getCapacityType() == Capacity.CAPACITY_TYPE_CPU;
            float overcommit = overcommitRatio(capacity.getClusterId(), isCpu);
            double allocatable = total * overcommit;
            double used = (double) (capacity.getUsedCapacity() + capacity.getReservedCapacity()) / allocatable;

            Double[] entry = fractions.computeIfAbsent(capacity.getHostOrPoolId(), id -> new Double[] {0.0, 0.0});
            entry[isCpu ? 0 : 1] = clamp(used);
            seen.merge(capacity.getHostOrPoolId(), isCpu ? 1 : 2, Integer::sum);
        }
        fractions.keySet().removeIf(hostId -> seen.getOrDefault(hostId, 0) != 3);
        return fractions;
    }

    /**
     * The cluster's overprovisioning factor, defaulting to none if it cannot be read.
     */
    protected float overcommitRatio(Long clusterId, boolean forCpu) {
        if (clusterId == null) {
            return 1f;
        }
        String key = forCpu ? VmDetailConstants.CPU_OVER_COMMIT_RATIO : VmDetailConstants.MEMORY_OVER_COMMIT_RATIO;
        ClusterDetailsVO detail = clusterDetailsDao.findDetail(clusterId, key);
        if (detail == null || detail.getValue() == null) {
            return 1f;
        }
        try {
            float ratio = Float.parseFloat(detail.getValue());
            return ratio > 0 ? ratio : 1f;
        } catch (NumberFormatException e) {
            logger.warn("Cluster {} has an unreadable {} of [{}], treating it as 1.", clusterId, key, detail.getValue());
            return 1f;
        }
    }

    /**
     * The blend. Every term is a fraction of the host's capacity for that resource so the weights
     * are directly comparable, and the dominant resource term is added on top of the weighted mean
     * so that being nearly out of any one resource is penalised even when the average looks fine.
     */
    protected double scoreHostIn(Long clusterId, double cpuAllocated, double memoryAllocated, HostLoad load,
            long vmCount, long recentStarts) {
        return scoreHostIn(clusterId, cpuAllocated, memoryAllocated, load,
                load.isUsable() ? load.getMemoryUtilisation() : 0, vmCount, recentStarts);
    }

    protected double scoreHostIn(Long clusterId, double cpuAllocated, double memoryAllocated, HostLoad load,
            double memoryInUse, long vmCount, long recentStarts) {
        return scoreHost(new Weights(clusterId), cpuAllocated, memoryAllocated, load, memoryInUse, vmCount,
                recentStarts);
    }

    /**
     * A host with no usable load figures is ranked on allocation and arriving memory alone, and is placed behind every
     * measured host by the caller rather than being assumed idle.
     *
     * @param memoryInUse measured memory plus memory still arriving, as a fraction of real memory;
     *        see {@link #memoryInUse}
     */
    protected double scoreHost(Weights weights, double cpuAllocated, double memoryAllocated, HostLoad load,
            double memoryInUse, long vmCount, long recentStarts) {
        double cpuUsedWeight = load.isUsable() ? weights.cpuUsed : 0;
        double memoryUsedWeight = load.isUsable() ? weights.memoryUsed : 0;

        double vmCountTerm = clamp(vmCount / weights.vmScale);
        double recentStartTerm = clamp(recentStarts / weights.vmScale);

        double weightSum = weights.cpuAllocated + cpuUsedWeight + weights.memoryAllocated + memoryUsedWeight
                + weights.vmCount + weights.recentStart;

        double mean = 0;
        if (weightSum > 0) {
            mean = (weights.cpuAllocated * cpuAllocated
                    + cpuUsedWeight * load.getCpuUtilisation()
                    + weights.memoryAllocated * memoryAllocated
                    + memoryUsedWeight * memoryInUse
                    + weights.vmCount * vmCountTerm
                    + weights.recentStart * recentStartTerm) / weightSum;
        }

        if (weights.dominant <= 0) {
            return mean;
        }
        return (mean + weights.dominant * dominantResource(cpuAllocated, memoryAllocated, load, memoryInUse))
                / (1 + weights.dominant);
    }

    /**
     * The most stressed resource on the host. Allocation and utilisation are both considered for
     * each resource and the larger is taken, because memory that has been reclaimed from idle
     * guests can be taken back as soon as those guests get busy.
     */
    protected double dominantResource(double cpuAllocated, double memoryAllocated, HostLoad load,
            double memoryInUse) {
        double cpu = load.isUsable() ? Math.max(cpuAllocated, load.getCpuUtilisation()) : cpuAllocated;
        return Math.max(cpu, Math.max(memoryAllocated, memoryInUse));
    }

    /**
     * Splits measurably busy hosts out from the rest. Only hosts with load samples can be held
     * back; a host that cannot be measured is dealt with by the caller.
     */
    protected void partitionByUtilisation(Long clusterId, List<Host> measured, Map<Long, HostLoad> loads,
            Map<Long, Double> memoryInUse, List<Host> healthy, List<Host> tooBusy) {
        double cpuThreshold = valueIn(CpuUtilisationThreshold, clusterId);
        double memoryThreshold = valueIn(MemoryUtilisationThreshold, clusterId);

        for (Host host : measured) {
            HostLoad load = loads.get(host.getId());
            double memory = memoryInUse.getOrDefault(host.getId(), load.getMemoryUtilisation());
            if (load.getCpuUtilisation() > cpuThreshold || memory > memoryThreshold) {
                tooBusy.add(host);
            } else {
                healthy.add(host);
            }
        }
    }

    /**
     * Moves hosts with too many VMs still in Starting out of {@code healthy} and into
     * {@code backedUp}, least backed up first.
     *
     * This is the one signal in the algorithm that reacts inside a single deployment. Allocation is
     * not charged until a VM reaches Starting, and a utilisation average is a sample interval and a
     * half life behind, so neither notices a burst of deployments until it is over. The count of
     * VMs in Starting is read fresh on every ranking, and a host that is struggling holds that count
     * up for as long as it struggles - which is the point, since a host whose VMs take minutes
     * rather than seconds to start is precisely the one that should stop being chosen.
     *
     * The fallback order within the held-back group is by starting count rather than by score: if
     * every host ends up here, the least backed up one is the least bad place to add another.
     */
    protected void partitionByStartingVms(Long clusterId, List<Host> healthy,
            Map<Long, Ternary<Long, Long, Long>> vmCounts, List<Host> backedUp) {
        int threshold = startingVmsThreshold(clusterId);
        if (threshold <= 0) {
            return;
        }
        healthy.removeIf(host -> {
            if (startingVms(vmCounts, host) >= threshold) {
                backedUp.add(host);
                return true;
            }
            return false;
        });
        backedUp.sort(Comparator.comparingLong(h -> startingVms(vmCounts, h)));
    }

    protected int startingVmsThreshold(Long clusterId) {
        return (int) valueIn(StartingVmsThreshold, clusterId);
    }

    private static long startingVms(Map<Long, Ternary<Long, Long, Long>> vmCounts, Host host) {
        return vmCounts.getOrDefault(host.getId(), NO_VMS).third();
    }

    /**
     * Shuffles the best few hosts so that deployments made at the same moment do not all pick the
     * same one. Capacity is only charged once a VM starts, so until then every concurrent decision
     * sees the same figures and strict ordering makes them agree.
     */
    protected void applySelectionSpread(Long clusterId, List<Host> ranked) {
        int spread = Math.min((int) valueIn(SelectionSpread, clusterId), ranked.size());
        if (spread > 1) {
            Collections.shuffle(ranked.subList(0, spread), random);
        }
    }

    /**
     * The weights for one ranking, read once rather than per host. Every host in a ranking is then
     * scored with the same values even if a setting changes part way through, and a bad value is
     * reported once per ranking rather than once per host.
     *
     * A negative weight would invert the ranking and make the most loaded host the best, so they
     * are floored at zero and the bad value is reported.
     */
    protected final class Weights {
        private final double cpuAllocated;
        private final double cpuUsed;
        private final double memoryAllocated;
        private final double memoryUsed;
        private final double vmCount;
        private final double recentStart;
        private final double dominant;
        private final double vmScale;

        protected Weights(Long clusterId) {
            cpuAllocated = nonNegative(CpuAllocatedWeight, clusterId);
            cpuUsed = nonNegative(CpuUsedWeight, clusterId);
            memoryAllocated = nonNegative(MemoryAllocatedWeight, clusterId);
            memoryUsed = nonNegative(MemoryUsedWeight, clusterId);
            vmCount = nonNegative(VmCountWeight, clusterId);
            recentStart = nonNegative(RecentStartWeight, clusterId);
            dominant = nonNegative(DominantResourceWeight, clusterId);
            vmScale = Math.max(1, valueIn(ExpectedVmsPerHost, clusterId));
        }

        private double nonNegative(ConfigKey<Double> key, Long clusterId) {
            double value = valueIn(key, clusterId);
            if (value < 0) {
                logger.warn("{} is set to {}, which would rank the most loaded host first. Treating it as 0.",
                        key.key(), value);
                return 0;
            }
            return value;
        }
    }

    private <T extends Number> double valueIn(ConfigKey<T> key, Long clusterId) {
        T value = clusterId == null ? key.value() : key.valueIn(clusterId);
        return value == null ? 0 : value.doubleValue();
    }

    private static double clamp(double value) {
        if (Double.isNaN(value) || value < 0) {
            return 0;
        }
        return Math.min(value, 1);
    }

    @Override
    public String getConfigComponentName() {
        return CapacityManager.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {
                CpuAllocatedWeight,
                CpuUsedWeight,
                MemoryAllocatedWeight,
                MemoryUsedWeight,
                VmCountWeight,
                RecentStartWeight,
                DominantResourceWeight,
                RecentStartWindow,
                ExpectedVmsPerHost,
                CpuUtilisationThreshold,
                MemoryUtilisationThreshold,
                SelectionSpread,
                StartingVmsThreshold
        };
    }
}
