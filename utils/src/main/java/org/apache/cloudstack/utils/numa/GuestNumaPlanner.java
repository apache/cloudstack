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
package org.apache.cloudstack.utils.numa;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Lays a NUMA-aware instance out over the NUMA nodes of a host. The management server uses it to tell whether a
 * host can take the instance, and the KVM agent uses it to build the instance's domain XML.
 */
public final class GuestNumaPlanner {

    private GuestNumaPlanner() {
    }

    /**
     * Splits the instance evenly over guest NUMA cells and picks a host node for each cell.
     * With an automatic node count, the instance gets the fewest cells it fits in.
     *
     * @param vcpus the vCPUs of the instance
     * @param memoryKib the memory of the instance
     * @param topology the NUMA layout of the host
     * @return the plan, never null
     * @throws NumaPlacementException when the instance cannot be laid out on the host
     */
    public static GuestNumaPlan plan(NumaSettings settings, int vcpus, long memoryKib, HostNumaTopology topology) {
        if (!settings.isEnabled()) {
            throw new NumaPlacementException("The instance is not NUMA-aware.");
        }
        if (topology == null || topology.getNodes().isEmpty()) {
            throw new NumaPlacementException("The host has not reported a NUMA layout.");
        }

        if (settings.getNodes() > 0) {
            String problem = checkEvenSplit(settings.getNodes(), vcpus, memoryKib);
            if (problem != null) {
                throw new NumaPlacementException(problem);
            }
            List<HostNumaNode> hostNodes = chooseHostNodes(settings, settings.getNodes(), vcpus, memoryKib, topology);
            if (hostNodes == null) {
                throw new NumaPlacementException(String.format("The host does not have %d NUMA node(s) with %d CPU(s) and %d KiB of %s memory each.",
                        settings.getNodes(), vcpus / settings.getNodes(), memoryKib / settings.getNodes(), settings.isStrict() ? "available" : "total"));
            }
            return buildPlan(settings, vcpus, memoryKib, hostNodes);
        }

        for (int cells = 1; cells <= topology.getNodes().size(); cells++) {
            if (checkEvenSplit(cells, vcpus, memoryKib) != null) {
                continue;
            }
            List<HostNumaNode> hostNodes = chooseHostNodes(settings, cells, vcpus, memoryKib, topology);
            if (hostNodes != null) {
                return buildPlan(settings, vcpus, memoryKib, hostNodes);
            }
        }
        throw new NumaPlacementException(String.format("The instance (%d vCPU(s), %d KiB) cannot be split evenly over the host's NUMA node(s) with enough CPUs and %s memory on each.",
                vcpus, memoryKib, settings.isStrict() ? "available" : "total"));
    }

    /**
     * @return null when the instance splits evenly over that many cells, otherwise the reason it does not
     */
    protected static String checkEvenSplit(int cells, int vcpus, long memoryKib) {
        if (vcpus % cells != 0) {
            return String.format("%d vCPU(s) cannot be split evenly over %d NUMA node(s).", vcpus, cells);
        }
        if (memoryKib % cells != 0) {
            return String.format("%d KiB of memory cannot be split evenly over %d NUMA node(s).", memoryKib, cells);
        }
        return null;
    }

    /**
     * Picks the host nodes with the most memory to offer among those that can hold one cell.
     * A strict instance needs the memory to be available now, when the host says how much is.
     *
     * @return the chosen host nodes in id order, or null when too few can hold a cell
     */
    protected static List<HostNumaNode> chooseHostNodes(NumaSettings settings, int cells, int vcpus, long memoryKib, HostNumaTopology topology) {
        int cellVcpus = vcpus / cells;
        long cellMemoryKib = memoryKib / cells;
        List<HostNumaNode> candidates = new ArrayList<>();
        for (HostNumaNode node : topology.getNodes()) {
            long memory = settings.isStrict() ? node.getRankingMemoryKib() : node.getMemoryKib();
            if (node.getCpuCount() >= cellVcpus && memory >= cellMemoryKib) {
                candidates.add(node);
            }
        }
        if (candidates.size() < cells) {
            return null;
        }
        candidates.sort(Comparator.comparingLong(HostNumaNode::getRankingMemoryKib).reversed().thenComparingInt(HostNumaNode::getId));
        List<HostNumaNode> chosen = new ArrayList<>(candidates.subList(0, cells));
        chosen.sort(Comparator.comparingInt(HostNumaNode::getId));
        return chosen;
    }

    private static GuestNumaPlan buildPlan(NumaSettings settings, int vcpus, long memoryKib, List<HostNumaNode> hostNodes) {
        int cellVcpus = vcpus / hostNodes.size();
        long cellMemoryKib = memoryKib / hostNodes.size();
        List<GuestNumaPlan.Cell> cells = new ArrayList<>();
        for (int id = 0; id < hostNodes.size(); id++) {
            cells.add(new GuestNumaPlan.Cell(id, id * cellVcpus, (id + 1) * cellVcpus - 1, cellMemoryKib, hostNodes.get(id)));
        }
        return new GuestNumaPlan(settings, cells);
    }
}
