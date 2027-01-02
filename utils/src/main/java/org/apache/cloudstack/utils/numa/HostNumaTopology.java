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
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;

/**
 * The NUMA layout of a hypervisor host. The KVM agent reports it as host details and the management server reads it
 * back from them.
 */
public class HostNumaTopology {

    /** Host detail listing the ids of the host's NUMA nodes, such as "0,1". */
    public static final String HOST_NUMA_NODES = "host.numa.nodes";
    /** Prefix of the host detail of one NUMA node. Its value is the number of CPUs guests may use on the node and its memory in KiB, such as "20;65536000". */
    public static final String HOST_NUMA_NODE_PREFIX = "host.numa.node.";

    protected static final int MAX_DETAIL_LENGTH = 255;

    private final List<HostNumaNode> nodes;

    public HostNumaTopology(List<HostNumaNode> nodes) {
        List<HostNumaNode> sorted = new ArrayList<>(nodes);
        sorted.sort(Comparator.comparingInt(HostNumaNode::getId));
        this.nodes = Collections.unmodifiableList(sorted);
    }

    public List<HostNumaNode> getNodes() {
        return nodes;
    }

    /**
     * @return the host details describing this layout; empty when there is nothing to report or a value would not fit
     */
    public Map<String, String> toDetails() {
        Map<String, String> details = new LinkedHashMap<>();
        if (nodes.isEmpty()) {
            return details;
        }
        details.put(HOST_NUMA_NODES, nodes.stream().map(node -> String.valueOf(node.getId())).collect(Collectors.joining(",")));
        for (HostNumaNode node : nodes) {
            details.put(HOST_NUMA_NODE_PREFIX + node.getId(), node.getCpuCount() + ";" + node.getMemoryKib());
        }
        for (String value : details.values()) {
            if (value.length() > MAX_DETAIL_LENGTH) {
                return new LinkedHashMap<>();
            }
        }
        return details;
    }

    /**
     * @return the layout the host reported, or null when the host details hold none or it cannot be read
     */
    public static HostNumaTopology fromDetails(Map<String, String> details) {
        if (details == null || StringUtils.isBlank(details.get(HOST_NUMA_NODES))) {
            return null;
        }
        List<HostNumaNode> nodes = new ArrayList<>();
        try {
            for (String id : details.get(HOST_NUMA_NODES).split(",")) {
                int nodeId = Integer.parseInt(id.trim());
                String value = details.get(HOST_NUMA_NODE_PREFIX + nodeId);
                if (value == null) {
                    return null;
                }
                String[] parts = value.split(";", -1);
                if (parts.length != 2) {
                    return null;
                }
                int cpuCount = Integer.parseInt(parts[0].trim());
                if (cpuCount < 0) {
                    return null;
                }
                nodes.add(new HostNumaNode(nodeId, cpuCount, Long.parseLong(parts[1].trim())));
            }
        } catch (IllegalArgumentException e) {
            return null;
        }
        return new HostNumaTopology(nodes);
    }

    @Override
    public String toString() {
        return "HostNumaTopology" + nodes;
    }
}
