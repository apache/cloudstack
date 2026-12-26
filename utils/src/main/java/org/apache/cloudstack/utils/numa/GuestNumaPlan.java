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

import java.util.Collections;
import java.util.List;

/**
 * How an instance is laid out over the NUMA nodes of a host: its guest NUMA cells and the host node behind each one.
 */
public class GuestNumaPlan {

    public static class Cell {
        private final int id;
        private final int firstVcpu;
        private final int lastVcpu;
        private final long memoryKib;
        private final HostNumaNode hostNode;

        public Cell(int id, int firstVcpu, int lastVcpu, long memoryKib, HostNumaNode hostNode) {
            this.id = id;
            this.firstVcpu = firstVcpu;
            this.lastVcpu = lastVcpu;
            this.memoryKib = memoryKib;
            this.hostNode = hostNode;
        }

        public int getId() {
            return id;
        }

        public int getFirstVcpu() {
            return firstVcpu;
        }

        public int getLastVcpu() {
            return lastVcpu;
        }

        public long getMemoryKib() {
            return memoryKib;
        }

        public HostNumaNode getHostNode() {
            return hostNode;
        }

        /**
         * @return the vCPUs of this cell as libvirt writes them, such as "0-7"
         */
        public String getVcpus() {
            return firstVcpu == lastVcpu ? String.valueOf(firstVcpu) : firstVcpu + "-" + lastVcpu;
        }

        /**
         * @return the CPUs of the host node behind this cell, such as "0-9,20-29"
         */
        public String getHostCpus() {
            return CpuList.format(hostNode.getCpus());
        }
    }

    private final NumaSettings settings;
    private final List<Cell> cells;

    public GuestNumaPlan(NumaSettings settings, List<Cell> cells) {
        this.settings = settings;
        this.cells = Collections.unmodifiableList(cells);
    }

    public NumaSettings getSettings() {
        return settings;
    }

    public List<Cell> getCells() {
        return cells;
    }

    public int getVcpusPerCell() {
        Cell first = cells.get(0);
        return first.getLastVcpu() - first.getFirstVcpu() + 1;
    }
}
