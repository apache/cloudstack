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
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * One NUMA node of a hypervisor host: the CPUs guests may use and its memory.
 */
public class HostNumaNode {

    public static final long UNKNOWN = -1;

    private final int id;
    private final List<Integer> cpus;
    private final int cpuCount;
    private final long memoryKib;
    private final long availableKib;

    public HostNumaNode(int id, Collection<Integer> cpus, long memoryKib) {
        this(id, cpus, memoryKib, UNKNOWN);
    }

    /**
     * @param availableKib memory that can be given to a guest now, or {@link #UNKNOWN}
     */
    public HostNumaNode(int id, Collection<Integer> cpus, long memoryKib, long availableKib) {
        this.id = id;
        this.cpus = Collections.unmodifiableList(new ArrayList<>(new TreeSet<>(cpus)));
        this.cpuCount = this.cpus.size();
        this.memoryKib = memoryKib;
        this.availableKib = availableKib;
    }

    /**
     * A node known only by its size, which is how the management server reads it from the host details.
     */
    public HostNumaNode(int id, int cpuCount, long memoryKib) {
        this.id = id;
        this.cpus = Collections.emptyList();
        this.cpuCount = cpuCount;
        this.memoryKib = memoryKib;
        this.availableKib = UNKNOWN;
    }

    public int getId() {
        return id;
    }

    /**
     * @return the CPUs guests may use; empty when only their number is known
     */
    public List<Integer> getCpus() {
        return cpus;
    }

    public int getCpuCount() {
        return cpuCount;
    }

    public long getMemoryKib() {
        return memoryKib;
    }

    public long getAvailableKib() {
        return availableKib;
    }

    /**
     * @return the memory to rank this node by: what is available now when known, otherwise its total
     */
    public long getRankingMemoryKib() {
        return availableKib == UNKNOWN ? memoryKib : availableKib;
    }

    @Override
    public String toString() {
        return String.format("HostNumaNode{id=%d, cpus=%d, memoryKib=%d, availableKib=%d}", id, cpuCount, memoryKib, availableKib);
    }
}
