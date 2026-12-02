/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.cloudstack.cluster;

import com.cloud.dc.ClusterVO;
import com.cloud.host.Host;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.utils.Ternary;
import com.cloud.vm.VirtualMachine;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.junit.MockitoJUnitRunner;

import javax.naming.ConfigurationException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getClusterDrsMetric;
import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getClusterImbalance;
import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getMetricValue;
import static org.apache.cloudstack.cluster.ClusterDrsService.ClusterDrsImbalanceThreshold;
import static org.apache.cloudstack.cluster.ClusterDrsService.ClusterDrsMetric;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(MockitoJUnitRunner.class)
public class CondensedTest {

    @InjectMocks
    Condensed condensed;

    VirtualMachine vm1, vm2, vm3;

    Host destHost;

    ServiceOfferingVO serviceOffering;

    ClusterVO cluster;

    long clusterId = 1L;

    Map<Long, List<VirtualMachine>> hostVmMap;

    Map<Long, Ternary<Long, Long, Long>> hostCpuFreeMap, hostMemoryFreeMap;


    private AutoCloseable closeable;

    @Before
    public void setUp() throws NoSuchFieldException, IllegalAccessException {
        closeable = MockitoAnnotations.openMocks(this);

        cluster = Mockito.mock(ClusterVO.class);

        vm1 = Mockito.mock(VirtualMachine.class);
        vm2 = Mockito.mock(VirtualMachine.class);
        vm3 = Mockito.mock(VirtualMachine.class); // vm to migrate

        destHost = Mockito.mock(Host.class);
        hostVmMap = new HashMap<>();
        hostVmMap.put(1L, Collections.singletonList(vm1));
        hostVmMap.put(2L, Arrays.asList(vm2, vm3));

        serviceOffering = Mockito.mock(ServiceOfferingVO.class);

        Mockito.when(cluster.getId()).thenReturn(clusterId);
        Mockito.when(vm3.getHostId()).thenReturn(2L);
        Mockito.when(destHost.getId()).thenReturn(1L);
        Mockito.when(serviceOffering.getCpu()).thenReturn(1);
        Mockito.when(serviceOffering.getSpeed()).thenReturn(1000);
        Mockito.when(serviceOffering.getRamSize()).thenReturn(512);

        overrideDefaultConfigValue(ClusterDrsImbalanceThreshold, "_defaultValue", "0.5");

        hostCpuFreeMap = new HashMap<>();
        hostCpuFreeMap.put(1L, new Ternary<>(1000L, 0L, 10000L));
        hostCpuFreeMap.put(2L, new Ternary<>(2000L, 0L, 10000L));

        hostMemoryFreeMap = new HashMap<>();
        hostMemoryFreeMap.put(1L, new Ternary<>(512L * 1024L * 1024L, 0L, 8192L * 1024L * 1024L));
        hostMemoryFreeMap.put(2L, new Ternary<>(2048L * 1024L * 1024L, 0L, 8192L * 1024L * 1024L));
    }

    @Test
    public void combineBothMetricsTakesTheLower() {
        // condensed reads a higher imbalance as more packed, so "both" must keep the lower of cpu and memory
        assertEquals(0.2, condensed.combineBothMetrics(0.2, 0.7), 0.0);
        assertEquals(0.3, condensed.combineBothMetrics(0.9, 0.3), 0.0);
    }

    private void overrideDefaultConfigValue(final ConfigKey configKey,
            final String name,
            final Object o) throws IllegalAccessException, NoSuchFieldException {
        Field f = ConfigKey.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(configKey, o);
    }

    @After
    public void tearDown() throws Exception {
        closeable.close();
    }

    /**
     * Helper method to prepare metrics data for getMetrics calls with optimized signature.
     * Calculates pre-imbalance and builds baseMetricsArray and hostIdToIndexMap.
     *
     * @return a Ternary containing preImbalance, baseMetricsArray, and hostIdToIndexMap
     */
    private Ternary<Double, double[], Map<Long, Integer>> prepareMetricsData() throws ConfigurationException {
        // Calculate pre-imbalance
        Double preImbalance = getClusterImbalance(clusterId, new ArrayList<>(hostCpuFreeMap.values()),
                new ArrayList<>(hostMemoryFreeMap.values()), null);

        // Build baseMetricsArray and hostIdToIndexMap
        String metricType = getClusterDrsMetric(clusterId);
        Map<Long, Ternary<Long, Long, Long>> baseMetricsMap = "cpu".equals(metricType) ? hostCpuFreeMap : hostMemoryFreeMap;
        double[] baseMetricsArray = new double[baseMetricsMap.size()];
        Map<Long, Integer> hostIdToIndexMap = new HashMap<>();

        int index = 0;
        for (Map.Entry<Long, Ternary<Long, Long, Long>> entry : baseMetricsMap.entrySet()) {
            Long hostId = entry.getKey();
            Ternary<Long, Long, Long> metrics = entry.getValue();
            long used = metrics.first();
            long actualTotal = metrics.third() - metrics.second();
            long free = actualTotal - metrics.first();
            Double metricValue = getMetricValue(clusterId, used, free, actualTotal, null);
            if (metricValue != null) {
                baseMetricsArray[index] = metricValue;
                hostIdToIndexMap.put(hostId, index);
                index++;
            }
        }

        // Trim array if some values were null
        if (index < baseMetricsArray.length) {
            double[] trimmed = new double[index];
            System.arraycopy(baseMetricsArray, 0, trimmed, 0, index);
            baseMetricsArray = trimmed;
        }

        return new Ternary<>(preImbalance, baseMetricsArray, hostIdToIndexMap);
    }

    /**
     * <p>needsDrs tests
     * <p>Scenarios to test for needsDrs
     * <p>1. cluster with cpu metric
     * <p>2. cluster with memory metric
     * <p>3. cluster with "unknown" metric
     * <p>
     * <p>CPU imbalance = 0.333
     * <p>Memory imbalance = 0.6
     */

    /*
     1. cluster with cpu metric
     0.3333 < 0.5 -> True
    */
    @Test
    public void needsDrsWithCpu() throws ConfigurationException, NoSuchFieldException, IllegalAccessException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "cpu");
        assertTrue(condensed.needsDrs(cluster, new ArrayList<>(hostCpuFreeMap.values()), new ArrayList<>(hostMemoryFreeMap.values())));
    }

    /*
     2. cluster with memory metric
     0.6 < 0.5 -> False
    */
    @Test
    public void needsDrsWithMemory() throws ConfigurationException, NoSuchFieldException, IllegalAccessException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "memory");
        assertFalse(condensed.needsDrs(cluster, new ArrayList<>(hostCpuFreeMap.values()), new ArrayList<>(hostMemoryFreeMap.values())));
    }

    /* 3. cluster with "unknown" metric */
    @Test
    public void needsDrsWithUnknown() throws NoSuchFieldException, IllegalAccessException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "unknown");
        assertThrows(ConfigurationException.class, () -> condensed.needsDrs(cluster, new ArrayList<>(hostCpuFreeMap.values()), new ArrayList<>(hostMemoryFreeMap.values())));
    }

    /**
     * getMetrics tests
     * <p>Scenarios to test for getMetrics
     * <p>1. cluster with cpu metric
     * <p>2. cluster with memory metric
     * <p>3. cluster with default metric
     * <p>
     * <p>Pre
     * <p>CPU imbalance = 0.333333
     * <p>Memory imbalance = 0.6
     * <p>
     * <p>Post
     * <p>CPU imbalance = 0.3333
     * <p>Memory imbalance = 0.2
     * <p>
     * <p>Cost 512.0
     * <p>Benefit  (0.2-0.6) * 8192 = -3276.8
     */

    /*
     1. cluster with cpu metric
     improvement = 0.3333 - 0.3333 = 0.0
    */
    @Test
    public void getMetricsWithCpu() throws NoSuchFieldException, IllegalAccessException, ConfigurationException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "cpu");

        Ternary<Double, double[], Map<Long, Integer>> metricsData = prepareMetricsData();
        Double preImbalance = metricsData.first();
        double[] baseMetricsArray = metricsData.second();
        Map<Long, Integer> hostIdToIndexMap = metricsData.third();

        Ternary<Double, Double, Double> result = condensed.getMetrics(cluster, vm3, serviceOffering, destHost,
                hostCpuFreeMap, hostMemoryFreeMap, false, preImbalance, baseMetricsArray, hostIdToIndexMap);
        assertEquals(0.0, result.first(), 0.0);
        assertEquals(0, result.second(), 0.0);
        assertEquals(1, result.third(), 0.0);
    }

    /*
     2. cluster with memory metric
     improvement = 0.2 - 0.6 = -0.4
    */
    @Test
    public void getMetricsWithMemory() throws NoSuchFieldException, IllegalAccessException, ConfigurationException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "memory");

        Ternary<Double, double[], Map<Long, Integer>> metricsData = prepareMetricsData();
        Double preImbalance = metricsData.first();
        double[] baseMetricsArray = metricsData.second();
        Map<Long, Integer> hostIdToIndexMap = metricsData.third();

        Ternary<Double, Double, Double> result = condensed.getMetrics(cluster, vm3, serviceOffering, destHost,
                hostCpuFreeMap, hostMemoryFreeMap, false, preImbalance, baseMetricsArray, hostIdToIndexMap);
        assertEquals(-0.4, result.first(), 0.01);
        assertEquals(0, result.second(), 0.0);
        assertEquals(1, result.third(), 0.0);
    }

    @Test
    public void getMetricsComputesThePreImbalanceWhenNoneIsGiven() throws NoSuchFieldException, IllegalAccessException, ConfigurationException {
        overrideDefaultConfigValue(ClusterDrsMetric, "_defaultValue", "memory");
        Ternary<Double, double[], Map<Long, Integer>> metricsData = prepareMetricsData();

        Ternary<Double, Double, Double> result = condensed.getMetrics(cluster, vm3, serviceOffering, destHost,
                hostCpuFreeMap, hostMemoryFreeMap, false, null, metricsData.second(), metricsData.third());

        assertEquals(-0.4, result.first(), 0.01);
    }
}
