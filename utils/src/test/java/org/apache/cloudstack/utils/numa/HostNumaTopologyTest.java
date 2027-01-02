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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

public class HostNumaTopologyTest {

    @Test
    public void cpuListParsesAndFormatsRanges() {
        Assert.assertEquals(Arrays.asList(0, 1, 2, 3, 8, 10, 11), CpuList.parse(" 0-3, 8,10-11 "));
        Assert.assertEquals(Arrays.asList(1, 2, 3), CpuList.parse("3,1-2,2"));
        Assert.assertTrue(CpuList.parse("").isEmpty());
        Assert.assertTrue(CpuList.parse(null).isEmpty());

        Assert.assertEquals("0-3,8,10-11", CpuList.format(Arrays.asList(11, 10, 8, 3, 2, 1, 0)));
        Assert.assertEquals("5", CpuList.format(Collections.singletonList(5)));
        Assert.assertEquals("", CpuList.format(Collections.emptyList()));
    }

    @Test
    public void cpuListRefusesInvalidLists() {
        for (String list : Arrays.asList("a", "3-1", "0-", "-1", "0,,1")) {
            Assert.assertThrows(list, IllegalArgumentException.class, () -> CpuList.parse(list));
        }
    }

    @Test
    public void detailsRoundTrip() {
        HostNumaTopology topology = new HostNumaTopology(Arrays.asList(
                new HostNumaNode(1, CpuList.parse("10-19,30-39"), 98765432L),
                new HostNumaNode(0, CpuList.parse("0-9,20-29"), 98765000L)));

        Map<String, String> details = topology.toDetails();

        Assert.assertEquals(3, details.size());
        Assert.assertEquals("0,1", details.get(HostNumaTopology.HOST_NUMA_NODES));
        Assert.assertEquals("20;98765000", details.get(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "0"));
        Assert.assertEquals("20;98765432", details.get(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "1"));

        HostNumaTopology read = HostNumaTopology.fromDetails(details);

        Assert.assertEquals(2, read.getNodes().size());
        Assert.assertEquals(0, read.getNodes().get(0).getId());
        Assert.assertEquals(20, read.getNodes().get(0).getCpuCount());
        Assert.assertTrue(read.getNodes().get(0).getCpus().isEmpty());
        Assert.assertEquals(98765000L, read.getNodes().get(0).getMemoryKib());
        Assert.assertEquals(HostNumaNode.UNKNOWN, read.getNodes().get(0).getAvailableKib());
        Assert.assertEquals(98765000L, read.getNodes().get(0).getRankingMemoryKib());
        Assert.assertEquals(1, read.getNodes().get(1).getId());
    }

    @Test
    public void toDetailsReportsNothingForAHostWithoutNodes() {
        Assert.assertTrue(new HostNumaTopology(Collections.emptyList()).toDetails().isEmpty());
    }

    @Test
    public void toDetailsReportsNothingWhenAValueWouldNotFit() {
        List<HostNumaNode> manyNodes = new ArrayList<>();
        for (int id = 0; id < 100; id++) {
            manyNodes.add(new HostNumaNode(id, 4, 1024L));
        }
        HostNumaTopology topology = new HostNumaTopology(manyNodes);

        Assert.assertTrue(topology.toDetails().isEmpty());
    }

    @Test
    public void fromDetailsReturnsNullWhenTheHostReportedNoLayout() {
        Assert.assertNull(HostNumaTopology.fromDetails(null));
        Assert.assertNull(HostNumaTopology.fromDetails(new HashMap<>()));
    }

    @Test
    public void fromDetailsReturnsNullForALayoutItCannotRead() {
        Map<String, String> missingNode = new HashMap<>();
        missingNode.put(HostNumaTopology.HOST_NUMA_NODES, "0,1");
        missingNode.put(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "0", "20;1024");
        Assert.assertNull(HostNumaTopology.fromDetails(missingNode));

        for (String value : Arrays.asList("20", "20;", "20;abc", "x;1024", "0-9;1024", "-1;1024", "20;1024;1")) {
            Map<String, String> details = new HashMap<>();
            details.put(HostNumaTopology.HOST_NUMA_NODES, "0");
            details.put(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "0", value);
            Assert.assertNull(value, HostNumaTopology.fromDetails(details));
        }

        Map<String, String> badIds = new HashMap<>();
        badIds.put(HostNumaTopology.HOST_NUMA_NODES, "zero");
        Assert.assertNull(HostNumaTopology.fromDetails(badIds));
    }

    @Test
    public void availableMemoryRanksANodeWhenKnown() {
        HostNumaNode node = new HostNumaNode(0, CpuList.parse("0-3"), 1000L, 400L);

        Assert.assertEquals(400L, node.getRankingMemoryKib());
        Assert.assertEquals(1000L, node.getMemoryKib());
    }
}
