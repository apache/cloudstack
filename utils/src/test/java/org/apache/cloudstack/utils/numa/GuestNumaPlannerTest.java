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

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

public class GuestNumaPlannerTest {

    private static final long GIB_IN_KIB = 1024L * 1024L;

    private static final NumaSettings STRICT_AUTO = new NumaSettings(NumaSettings.Policy.STRICT, 0, NumaSettings.Pin.NODE);
    private static final NumaSettings PREFERRED_AUTO = new NumaSettings(NumaSettings.Policy.PREFERRED, 0, NumaSettings.Pin.NODE);

    private HostNumaTopology twoNodeHost(long availableOnNode0Kib, long availableOnNode1Kib) {
        return new HostNumaTopology(Arrays.asList(
                new HostNumaNode(0, CpuList.parse("0-9,20-29"), 96 * GIB_IN_KIB, availableOnNode0Kib),
                new HostNumaNode(1, CpuList.parse("10-19,30-39"), 96 * GIB_IN_KIB, availableOnNode1Kib)));
    }

    private HostNumaTopology twoNodeHost() {
        return twoNodeHost(HostNumaNode.UNKNOWN, HostNumaNode.UNKNOWN);
    }

    @Test
    public void planPutsASmallInstanceOnOneNode() {
        GuestNumaPlan plan = GuestNumaPlanner.plan(STRICT_AUTO, 8, 32 * GIB_IN_KIB, twoNodeHost());

        Assert.assertEquals(1, plan.getCells().size());
        GuestNumaPlan.Cell cell = plan.getCells().get(0);
        Assert.assertEquals(0, cell.getId());
        Assert.assertEquals("0-7", cell.getVcpus());
        Assert.assertEquals(32 * GIB_IN_KIB, cell.getMemoryKib());
        Assert.assertEquals(0, cell.getHostNode().getId());
        Assert.assertEquals("0-9,20-29", cell.getHostCpus());
        Assert.assertEquals(8, plan.getVcpusPerCell());
    }

    @Test
    public void planPrefersTheNodeWithTheMostAvailableMemory() {
        GuestNumaPlan plan = GuestNumaPlanner.plan(STRICT_AUTO, 8, 32 * GIB_IN_KIB, twoNodeHost(40 * GIB_IN_KIB, 80 * GIB_IN_KIB));

        Assert.assertEquals(1, plan.getCells().size());
        Assert.assertEquals(1, plan.getCells().get(0).getHostNode().getId());
    }

    @Test
    public void planSplitsAnInstanceThatDoesNotFitOneNode() {
        GuestNumaPlan plan = GuestNumaPlanner.plan(STRICT_AUTO, 32, 128 * GIB_IN_KIB, twoNodeHost());

        Assert.assertEquals(2, plan.getCells().size());
        Assert.assertEquals("0-15", plan.getCells().get(0).getVcpus());
        Assert.assertEquals("16-31", plan.getCells().get(1).getVcpus());
        Assert.assertEquals(64 * GIB_IN_KIB, plan.getCells().get(0).getMemoryKib());
        Assert.assertEquals(64 * GIB_IN_KIB, plan.getCells().get(1).getMemoryKib());
        Assert.assertEquals(0, plan.getCells().get(0).getHostNode().getId());
        Assert.assertEquals(1, plan.getCells().get(1).getHostNode().getId());
    }

    @Test
    public void planUsesTheRequestedNumberOfNodes() {
        NumaSettings twoNodes = new NumaSettings(NumaSettings.Policy.STRICT, 2, NumaSettings.Pin.NODE);

        GuestNumaPlan plan = GuestNumaPlanner.plan(twoNodes, 8, 32 * GIB_IN_KIB, twoNodeHost());

        Assert.assertEquals(2, plan.getCells().size());
        Assert.assertEquals("0-3", plan.getCells().get(0).getVcpus());
        Assert.assertEquals("4-7", plan.getCells().get(1).getVcpus());
    }

    @Test
    public void planGivesASingleVcpuCellAPlainVcpuNumber() {
        NumaSettings twoNodes = new NumaSettings(NumaSettings.Policy.STRICT, 2, NumaSettings.Pin.NODE);

        GuestNumaPlan plan = GuestNumaPlanner.plan(twoNodes, 2, 4 * GIB_IN_KIB, twoNodeHost());

        Assert.assertEquals("0", plan.getCells().get(0).getVcpus());
        Assert.assertEquals("1", plan.getCells().get(1).getVcpus());
    }

    @Test
    public void planRefusesAnUnevenVcpuSplit() {
        NumaSettings twoNodes = new NumaSettings(NumaSettings.Policy.STRICT, 2, NumaSettings.Pin.NODE);

        NumaPlacementException e = Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(twoNodes, 7, 32 * GIB_IN_KIB, twoNodeHost()));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("7 vCPU(s) cannot be split evenly over 2 NUMA node(s)"));
    }

    @Test
    public void planRefusesAnUnevenMemorySplit() {
        NumaSettings twoNodes = new NumaSettings(NumaSettings.Policy.STRICT, 2, NumaSettings.Pin.NODE);

        NumaPlacementException e = Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(twoNodes, 8, 1025, twoNodeHost()));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("1025 KiB of memory cannot be split evenly over 2 NUMA node(s)"));
    }

    @Test
    public void planRefusesMoreNodesThanTheHostHas() {
        NumaSettings fourNodes = new NumaSettings(NumaSettings.Policy.STRICT, 4, NumaSettings.Pin.NODE);

        NumaPlacementException e = Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(fourNodes, 8, 32 * GIB_IN_KIB, twoNodeHost()));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("does not have 4 NUMA node(s)"));
    }

    @Test
    public void planRefusesAnInstanceLargerThanTheHostNodes() {
        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(STRICT_AUTO, 64, 128 * GIB_IN_KIB, twoNodeHost()));
        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(STRICT_AUTO, 32, 256 * GIB_IN_KIB, twoNodeHost()));
    }

    @Test
    public void strictPlanNeedsTheMemoryToBeAvailableNow() {
        HostNumaTopology busyHost = twoNodeHost(16 * GIB_IN_KIB, 16 * GIB_IN_KIB);

        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(STRICT_AUTO, 8, 64 * GIB_IN_KIB, busyHost));
    }

    @Test
    public void strictPlanSplitsWhenNoSingleNodeHasTheMemoryAvailable() {
        HostNumaTopology busyHost = twoNodeHost(40 * GIB_IN_KIB, 40 * GIB_IN_KIB);

        GuestNumaPlan plan = GuestNumaPlanner.plan(STRICT_AUTO, 8, 64 * GIB_IN_KIB, busyHost);

        Assert.assertEquals(2, plan.getCells().size());
    }

    @Test
    public void preferredPlanOnlyNeedsTheNodeToBeLargeEnough() {
        HostNumaTopology busyHost = twoNodeHost(16 * GIB_IN_KIB, 24 * GIB_IN_KIB);

        GuestNumaPlan plan = GuestNumaPlanner.plan(PREFERRED_AUTO, 8, 64 * GIB_IN_KIB, busyHost);

        Assert.assertEquals(1, plan.getCells().size());
        Assert.assertEquals(1, plan.getCells().get(0).getHostNode().getId());
    }

    @Test
    public void planRefusesAHostWithoutANumaLayout() {
        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(STRICT_AUTO, 8, 32 * GIB_IN_KIB, null));
        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(STRICT_AUTO, 8, 32 * GIB_IN_KIB, new HostNumaTopology(Collections.emptyList())));
    }

    @Test
    public void planRefusesAnInstanceThatIsNotNumaAware() {
        NumaSettings none = NumaSettings.fromDetails(null);

        Assert.assertThrows(NumaPlacementException.class, () -> GuestNumaPlanner.plan(none, 8, 32 * GIB_IN_KIB, twoNodeHost()));
    }

    @Test
    public void planLeavesOutNodesWithTooFewCpus() {
        List<HostNumaNode> nodes = Arrays.asList(
                new HostNumaNode(0, CpuList.parse("0-3"), 96 * GIB_IN_KIB),
                new HostNumaNode(1, CpuList.parse("4-19"), 96 * GIB_IN_KIB));

        GuestNumaPlan plan = GuestNumaPlanner.plan(STRICT_AUTO, 8, 32 * GIB_IN_KIB, new HostNumaTopology(nodes));

        Assert.assertEquals(1, plan.getCells().size());
        Assert.assertEquals(1, plan.getCells().get(0).getHostNode().getId());
    }
}
