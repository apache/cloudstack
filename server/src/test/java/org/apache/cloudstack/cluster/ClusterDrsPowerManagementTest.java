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
package org.apache.cloudstack.cluster;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

public class ClusterDrsPowerManagementTest {

    private final ClusterDrsServiceImpl drs = new ClusterDrsServiceImpl();

    @Test
    public void releasesHostWhenUnderUtilizedAndRemainingHostsCanCarryLoad() {
        Assert.assertTrue(drs.clusterCanReleaseHost(90d, 400d, 100d, 4, 0.30f, 0.75f));
    }

    @Test
    public void keepsHostWhenClusterIsNotUnderUtilized() {
        Assert.assertFalse(drs.clusterCanReleaseHost(250d, 400d, 100d, 4, 0.30f, 0.75f));
    }

    @Test
    public void keepsHostWhenRemainingHostsWouldExceedHighThreshold() {
        Assert.assertFalse(drs.clusterCanReleaseHost(40d, 200d, 170d, 2, 0.30f, 0.75f));
    }

    @Test
    public void neverReleasesTheLastHost() {
        Assert.assertFalse(drs.clusterCanReleaseHost(10d, 100d, 100d, 1, 0.30f, 0.75f));
    }

    @Test
    public void neverReleasesAHostFromAClusterWithNoCapacity() {
        Assert.assertFalse(drs.clusterCanReleaseHost(0d, 0d, 0d, 3, 0.30f, 0.75f));
    }

    @Test
    public void neverReleasesAHostThatHoldsAllOfTheClusterCapacity() {
        Assert.assertFalse(drs.clusterCanReleaseHost(10d, 100d, 100d, 2, 0.30f, 0.75f));
    }

    @Test
    public void doesNotWakeWhenTheClusterHasNoCapacity() {
        Assert.assertFalse(drs.clusterNeedsWakeup(10d, 0d, 0.75f, 1));
    }

    @Test
    public void wakesHostWhenOverUtilizedAndOneWasPoweredOff() {
        Assert.assertTrue(drs.clusterNeedsWakeup(320d, 400d, 0.75f, 1));
    }

    @Test
    public void doesNotWakeWhenNoHostWasPoweredOff() {
        Assert.assertFalse(drs.clusterNeedsWakeup(320d, 400d, 0.75f, 0));
    }

    @Test
    public void doesNotWakeWhenBelowHighThreshold() {
        Assert.assertFalse(drs.clusterNeedsWakeup(200d, 400d, 0.75f, 1));
    }

    @Test
    public void forecastProjectsARisingTrendAboveTheLastSample() {
        double forecast = drs.forecastUtilization(Arrays.asList(0.40d, 0.50d, 0.60d, 0.70d));
        Assert.assertTrue("rising trend should forecast above the last sample", forecast > 0.70d);
    }

    @Test
    public void forecastOnFlatSeriesEqualsTheLastSample() {
        Assert.assertEquals(0.50d, drs.forecastUtilization(Arrays.asList(0.50d, 0.50d, 0.50d)), 0.0001d);
    }

    @Test
    public void forecastOnFallingTrendIsBelowTheLastSample() {
        double forecast = drs.forecastUtilization(Arrays.asList(0.80d, 0.70d, 0.60d, 0.50d));
        Assert.assertTrue("falling trend should forecast below the last sample", forecast < 0.50d);
    }

    @Test
    public void forecastClampsToOne() {
        double forecast = drs.forecastUtilization(Arrays.asList(0.70d, 0.85d, 0.99d));
        Assert.assertTrue("forecast must never exceed 1.0", forecast <= 1.0d);
    }

    @Test
    public void forecastOfSingleSampleIsThatSample() {
        Assert.assertEquals(0.42d, drs.forecastUtilization(Collections.singletonList(0.42d)), 0.0001d);
    }

    @Test
    public void forecastOfEmptyHistoryIsZero() {
        Assert.assertEquals(0d, drs.forecastUtilization(Collections.emptyList()), 0.0001d);
    }

    @Test
    public void forecastOfMissingHistoryIsZero() {
        Assert.assertEquals(0d, drs.forecastUtilization(null), 0.0001d);
    }

    @Test
    public void rollingHistoryIsTrimmedToWindowNewestLast() {
        drs.recordAndGetUtilizationHistory(99L, 0.10d, 3);
        drs.recordAndGetUtilizationHistory(99L, 0.20d, 3);
        drs.recordAndGetUtilizationHistory(99L, 0.30d, 3);
        List<Double> history = drs.recordAndGetUtilizationHistory(99L, 0.40d, 3);
        Assert.assertEquals(Arrays.asList(0.20d, 0.30d, 0.40d), history);
    }

    @Test
    public void evacuationPlanPlacesEveryVmWhenTheyFit() {
        Map<Long, Double> vmNeeds = new HashMap<>();
        vmNeeds.put(1L, 30d);
        vmNeeds.put(2L, 20d);
        Map<Long, Double> hostFree = new HashMap<>();
        hostFree.put(10L, 50d);
        hostFree.put(11L, 40d);

        Map<Long, Long> plan = drs.planHostEvacuation(vmNeeds, hostFree);

        Assert.assertEquals(2, plan.size());
        Assert.assertTrue(plan.containsKey(1L) && plan.containsKey(2L));
    }

    @Test
    public void evacuationPlanIsEmptyWhenAVmCannotBePlaced() {
        Map<Long, Double> vmNeeds = new HashMap<>();
        vmNeeds.put(1L, 100d);
        Map<Long, Double> hostFree = new HashMap<>();
        hostFree.put(10L, 50d);

        Assert.assertTrue(drs.planHostEvacuation(vmNeeds, hostFree).isEmpty());
    }

    @Test
    public void evacuationPlanPacksLargestFirst() {
        Map<Long, Double> vmNeeds = new HashMap<>();
        vmNeeds.put(1L, 60d);
        vmNeeds.put(2L, 40d);
        vmNeeds.put(3L, 40d);
        Map<Long, Double> hostFree = new HashMap<>();
        hostFree.put(10L, 60d);
        hostFree.put(11L, 80d);

        Map<Long, Long> plan = drs.planHostEvacuation(vmNeeds, hostFree);

        Assert.assertEquals("all three VMs placed", 3, plan.size());
    }
}
