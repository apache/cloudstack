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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.apache.cloudstack.utils.numa.CpuList;
import org.apache.cloudstack.utils.numa.HostNumaNode;
import org.apache.cloudstack.utils.numa.HostNumaTopology;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class KVMHostNumaTopologyReaderTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path systemDevices;

    @Before
    public void setUp() throws IOException {
        systemDevices = temporaryFolder.newFolder("system").toPath();
    }

    private void writeNode(int id, String cpulist, long totalKb, long freeKb, long activeFileKb, long inactiveFileKb, long reclaimableSlabKb) throws IOException {
        Path node = Files.createDirectories(systemDevices.resolve("node").resolve("node" + id));
        Files.write(node.resolve("cpulist"), (cpulist + "\n").getBytes(StandardCharsets.UTF_8));
        Files.write(node.resolve("meminfo"), Arrays.asList(
                String.format("Node %d MemTotal:       %d kB", id, totalKb),
                String.format("Node %d MemFree:        %d kB", id, freeKb),
                String.format("Node %d MemUsed:        %d kB", id, totalKb - freeKb),
                String.format("Node %d Active(file):   %d kB", id, activeFileKb),
                String.format("Node %d Inactive(file): %d kB", id, inactiveFileKb),
                String.format("Node %d SReclaimable:   %d kB", id, reclaimableSlabKb),
                String.format("Node %d HugePages_Total:     0", id)), StandardCharsets.UTF_8);
    }

    private void writeIsolatedCpus(String cpulist) throws IOException {
        Path cpu = Files.createDirectories(systemDevices.resolve("cpu"));
        Files.write(cpu.resolve("isolated"), (cpulist + "\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void readFindsTheNodesInIdOrder() throws IOException {
        writeNode(1, "10-19,30-39", 99000000L, 50000000L, 1000000L, 2000000L, 300000L);
        writeNode(0, "0-9,20-29", 98000000L, 40000000L, 0L, 0L, 0L);
        writeIsolatedCpus("");

        HostNumaTopology topology = new KVMHostNumaTopologyReader(systemDevices).read();

        Assert.assertEquals(2, topology.getNodes().size());
        HostNumaNode node0 = topology.getNodes().get(0);
        Assert.assertEquals(0, node0.getId());
        Assert.assertEquals(CpuList.parse("0-9,20-29"), node0.getCpus());
        Assert.assertEquals(98000000L, node0.getMemoryKib());
        Assert.assertEquals(40000000L, node0.getAvailableKib());
        HostNumaNode node1 = topology.getNodes().get(1);
        Assert.assertEquals(1, node1.getId());
        Assert.assertEquals(CpuList.parse("10-19,30-39"), node1.getCpus());
        Assert.assertEquals(99000000L, node1.getMemoryKib());
        Assert.assertEquals(53300000L, node1.getAvailableKib());
    }

    @Test
    public void readLeavesOutIsolatedCpus() throws IOException {
        writeNode(0, "0-9", 98000000L, 40000000L, 0L, 0L, 0L);
        writeNode(1, "10-19", 98000000L, 40000000L, 0L, 0L, 0L);
        writeIsolatedCpus("8-11");

        HostNumaTopology topology = new KVMHostNumaTopologyReader(systemDevices).read();

        Assert.assertEquals(CpuList.parse("0-7"), topology.getNodes().get(0).getCpus());
        Assert.assertEquals(CpuList.parse("12-19"), topology.getNodes().get(1).getCpus());
    }

    @Test
    public void readLeavesOutNodesWithoutCpusOrMemory() throws IOException {
        writeNode(0, "0-9", 98000000L, 40000000L, 0L, 0L, 0L);
        writeNode(1, "", 98000000L, 40000000L, 0L, 0L, 0L);
        writeNode(2, "10-19", 0L, 0L, 0L, 0L, 0L);

        HostNumaTopology topology = new KVMHostNumaTopologyReader(systemDevices).read();

        Assert.assertEquals(1, topology.getNodes().size());
        Assert.assertEquals(0, topology.getNodes().get(0).getId());
    }

    @Test
    public void readWorksWithoutAnIsolatedCpusFile() throws IOException {
        writeNode(0, "0-3", 16000000L, 8000000L, 0L, 0L, 0L);

        HostNumaTopology topology = new KVMHostNumaTopologyReader(systemDevices).read();

        Assert.assertEquals(CpuList.parse("0-3"), topology.getNodes().get(0).getCpus());
    }

    @Test
    public void readReturnsNoNodesWhenTheHostHasNoNumaInformation() {
        Assert.assertTrue(new KVMHostNumaTopologyReader(systemDevices).read().getNodes().isEmpty());
    }

    @Test
    public void readReturnsNoNodesWhenTheLayoutCannotBeRead() throws IOException {
        writeNode(0, "not-a-cpu-list", 16000000L, 8000000L, 0L, 0L, 0L);

        Assert.assertTrue(new KVMHostNumaTopologyReader(systemDevices).read().getNodes().isEmpty());
    }
}
