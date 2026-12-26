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
package com.cloud.hypervisor.kvm.resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.cloudstack.utils.numa.CpuList;
import org.apache.cloudstack.utils.numa.HostNumaNode;
import org.apache.cloudstack.utils.numa.HostNumaTopology;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reads the NUMA layout of a KVM host from sysfs: the CPUs and memory of each node, leaving out isolated CPUs.
 */
public class KVMHostNumaTopologyReader {

    private static final Logger LOGGER = LogManager.getLogger(KVMHostNumaTopologyReader.class);

    private static final Pattern NODE_DIRECTORY = Pattern.compile("^node(\\d+)$");
    private static final Pattern MEMINFO_LINE = Pattern.compile("^Node\\s+\\d+\\s+(\\S+):\\s+(\\d+)\\s*kB\\s*$");
    private static final String[] RECLAIMABLE = {"MemFree", "Active(file)", "Inactive(file)", "SReclaimable"};

    private final Path systemDevices;

    public KVMHostNumaTopologyReader() {
        this(Paths.get("/sys/devices/system"));
    }

    protected KVMHostNumaTopologyReader(Path systemDevices) {
        this.systemDevices = systemDevices;
    }

    /**
     * @return the NUMA nodes of this host that have CPUs and memory; with no nodes when the layout cannot be read
     */
    public HostNumaTopology read() {
        List<HostNumaNode> nodes = new ArrayList<>();
        Path nodeRoot = systemDevices.resolve("node");
        if (!Files.isDirectory(nodeRoot)) {
            LOGGER.debug("No NUMA information at [{}].", nodeRoot);
            return new HostNumaTopology(nodes);
        }
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(nodeRoot, "node*")) {
            List<Integer> isolated = readIsolatedCpus();
            for (Path directory : directories) {
                Matcher matcher = NODE_DIRECTORY.matcher(directory.getFileName().toString());
                if (!matcher.matches()) {
                    continue;
                }
                HostNumaNode node = readNode(Integer.parseInt(matcher.group(1)), directory, isolated);
                if (node != null) {
                    nodes.add(node);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Unable to read the NUMA layout of this host from [{}]: {}", nodeRoot, e.getMessage());
            return new HostNumaTopology(new ArrayList<>());
        }
        return new HostNumaTopology(nodes);
    }

    private HostNumaNode readNode(int id, Path directory, List<Integer> isolated) throws IOException {
        List<Integer> cpus = CpuList.parse(readFirstLine(directory.resolve("cpulist")));
        cpus.removeAll(isolated);
        Map<String, Long> meminfo = readMeminfo(directory.resolve("meminfo"));
        Long total = meminfo.get("MemTotal");
        if (cpus.isEmpty() || total == null || total == 0) {
            LOGGER.debug("Leaving NUMA node [{}] out: it has no usable CPUs or no memory.", id);
            return null;
        }
        long available = HostNumaNode.UNKNOWN;
        if (meminfo.containsKey("MemFree")) {
            available = 0;
            for (String key : RECLAIMABLE) {
                available += meminfo.getOrDefault(key, 0L);
            }
        }
        return new HostNumaNode(id, cpus, total, available);
    }

    private List<Integer> readIsolatedCpus() throws IOException {
        Path isolated = systemDevices.resolve("cpu").resolve("isolated");
        if (!Files.isReadable(isolated)) {
            return new ArrayList<>();
        }
        return CpuList.parse(readFirstLine(isolated));
    }

    private Map<String, Long> readMeminfo(Path meminfo) throws IOException {
        Map<String, Long> values = new HashMap<>();
        for (String line : Files.readAllLines(meminfo, StandardCharsets.UTF_8)) {
            Matcher matcher = MEMINFO_LINE.matcher(line);
            if (matcher.matches()) {
                values.put(matcher.group(1), Long.parseLong(matcher.group(2)));
            }
        }
        return values;
    }

    private String readFirstLine(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        return lines.isEmpty() ? "" : lines.get(0);
    }
}
