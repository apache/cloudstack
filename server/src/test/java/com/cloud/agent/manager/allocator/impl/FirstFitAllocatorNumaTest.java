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
package com.cloud.agent.manager.allocator.impl;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.utils.numa.HostNumaTopology;
import org.apache.cloudstack.utils.numa.NumaSettings;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.deploy.DeploymentPlanner.ExcludeList;
import com.cloud.host.Host;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.offering.ServiceOffering;
import com.cloud.service.dao.ServiceOfferingDetailsDao;

@RunWith(MockitoJUnitRunner.class)
public class FirstFitAllocatorNumaTest {

    private static final long HOST_ID = 7L;
    private static final long OFFERING_ID = 11L;
    private static final long NODE_MEMORY_KIB = 96L * 1024L * 1024L;

    @Mock
    private HostDetailsDao hostDetailsDaoMock;
    @Mock
    private ServiceOfferingDetailsDao serviceOfferingDetailsDaoMock;
    @Mock
    private Host hostMock;
    @Mock
    private ServiceOffering offeringMock;

    @InjectMocks
    private FirstFitAllocator firstFitAllocator = new FirstFitAllocator();

    private final NumaSettings strict = new NumaSettings(NumaSettings.Policy.STRICT, 0, NumaSettings.Pin.NODE);
    private ExcludeList avoid;

    @Before
    public void setUp() {
        avoid = new ExcludeList();
        Mockito.lenient().when(hostMock.getId()).thenReturn(HOST_ID);
        Mockito.lenient().when(hostMock.getHypervisorType()).thenReturn(HypervisorType.KVM);
        Mockito.lenient().when(offeringMock.getId()).thenReturn(OFFERING_ID);
        Mockito.lenient().when(offeringMock.getCpu()).thenReturn(8);
        Mockito.lenient().when(offeringMock.getRamSize()).thenReturn(32 * 1024);
    }

    private Map<String, String> twoNodeHostDetails() {
        Map<String, String> details = new HashMap<>();
        details.put("host.cpu.max.speed.mhz", "3000");
        details.put(HostNumaTopology.HOST_NUMA_NODES, "0,1");
        details.put(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "0", "20;" + NODE_MEMORY_KIB);
        details.put(HostNumaTopology.HOST_NUMA_NODE_PREFIX + "1", "20;" + NODE_MEMORY_KIB);
        return details;
    }

    @Test
    public void getNumaSettingsReadsTheOfferingDetails() {
        Mockito.when(serviceOfferingDetailsDaoMock.listDetailsKeyPairs(OFFERING_ID, NumaSettings.KEYS)).thenReturn(Collections.singletonMap(NumaSettings.POLICY, "strict"));

        NumaSettings settings = firstFitAllocator.getNumaSettings(offeringMock);

        Assert.assertTrue(settings.isEnabled());
        Assert.assertTrue(settings.isStrict());
    }

    @Test
    public void getNumaSettingsTreatsMissingOrInvalidSettingsAsNotNumaAware() {
        Mockito.when(serviceOfferingDetailsDaoMock.listDetailsKeyPairs(OFFERING_ID, NumaSettings.KEYS)).thenReturn(null);
        Assert.assertFalse(firstFitAllocator.getNumaSettings(offeringMock).isEnabled());

        Mockito.when(serviceOfferingDetailsDaoMock.listDetailsKeyPairs(OFFERING_ID, NumaSettings.KEYS)).thenReturn(Collections.singletonMap(NumaSettings.POLICY, "sometimes"));
        Assert.assertFalse(firstFitAllocator.getNumaSettings(offeringMock).isEnabled());
    }

    @Test
    public void anOfferingThatIsNotNumaAwareIsNotChecked() {
        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(NumaSettings.fromDetails(null), offeringMock, avoid, hostMock);

        Assert.assertFalse(result);
        Mockito.verifyNoInteractions(hostDetailsDaoMock);
        Assert.assertFalse(avoid.shouldAvoid(hostMock));
    }

    @Test
    public void aHostThatIsNotKvmIsNotChecked() {
        Mockito.when(hostMock.getHypervisorType()).thenReturn(HypervisorType.VMware);

        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(strict, offeringMock, avoid, hostMock);

        Assert.assertFalse(result);
        Mockito.verifyNoInteractions(hostDetailsDaoMock);
    }

    @Test
    public void aHostWhoseNodesCanTakeTheInstanceIsKept() {
        Mockito.when(hostDetailsDaoMock.findDetails(HOST_ID)).thenReturn(twoNodeHostDetails());

        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(strict, offeringMock, avoid, hostMock);

        Assert.assertFalse(result);
        Assert.assertFalse(avoid.shouldAvoid(hostMock));
    }

    @Test
    public void aHostThatReportedNoNumaLayoutIsAvoided() {
        Mockito.when(hostDetailsDaoMock.findDetails(HOST_ID)).thenReturn(Collections.singletonMap("host.cpu.max.speed.mhz", "3000"));

        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(strict, offeringMock, avoid, hostMock);

        Assert.assertTrue(result);
        Assert.assertTrue(avoid.shouldAvoid(hostMock));
    }

    @Test
    public void aHostWhoseNodesAreTooSmallIsAvoided() {
        Mockito.when(hostDetailsDaoMock.findDetails(HOST_ID)).thenReturn(twoNodeHostDetails());
        Mockito.when(offeringMock.getCpu()).thenReturn(64);

        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(strict, offeringMock, avoid, hostMock);

        Assert.assertTrue(result);
        Assert.assertTrue(avoid.shouldAvoid(hostMock));
    }

    @Test
    public void anInstanceThatCannotBeSplitEvenlyOverTheRequestedNodesIsAvoided() {
        Mockito.when(hostDetailsDaoMock.findDetails(HOST_ID)).thenReturn(twoNodeHostDetails());
        Mockito.when(offeringMock.getCpu()).thenReturn(7);
        NumaSettings twoNodes = new NumaSettings(NumaSettings.Policy.STRICT, 2, NumaSettings.Pin.NODE);

        boolean result = firstFitAllocator.offeringIsNumaAwareAndHostNumaNodesCannotTakeIt(twoNodes, offeringMock, avoid, hostMock);

        Assert.assertTrue(result);
        Assert.assertTrue(avoid.shouldAvoid(hostMock));
    }
}
