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

package com.cloud.hypervisor.kvm.resource.wrapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckNetworkAnswer;
import com.cloud.agent.api.CheckNetworkCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.network.PhysicalNetworkSetupInfo;

// Covers reporting vlan_filtering/STP per Guest physical network, not once for the whole host - a host can
// have filtering enabled on one physical network's bridge and not another.
@RunWith(MockitoJUnitRunner.class)
public class LibvirtCheckNetworkCommandWrapperTest {

    @Mock
    private LibvirtComputingResource libvirtComputingResource;

    private final LibvirtCheckNetworkCommandWrapper wrapper = new LibvirtCheckNetworkCommandWrapper();

    private PhysicalNetworkSetupInfo physicalNetworkInfo(Long physicalNetworkId, String guestLabel) {
        PhysicalNetworkSetupInfo info = new PhysicalNetworkSetupInfo();
        info.setPhysicalNetworkId(physicalNetworkId);
        info.setGuestNetworkName(guestLabel);
        return info;
    }

    @Test
    public void reportsVlanFilteringAndStpPerPhysicalNetwork() {
        when(libvirtComputingResource.checkNetwork(any(), any())).thenReturn(true);
        when(libvirtComputingResource.isBridgeVlanFilteringEnabled("cloudbr1")).thenReturn(false);
        when(libvirtComputingResource.isBridgeVlanFilteringEnabled("cloudbr2")).thenReturn(true);
        when(libvirtComputingResource.isBridgeStpEnabled("cloudbr1")).thenReturn(true);
        when(libvirtComputingResource.isBridgeStpEnabled("cloudbr2")).thenReturn(false);
        List<PhysicalNetworkSetupInfo> phyNics = Arrays.asList(physicalNetworkInfo(201L, "cloudbr1"), physicalNetworkInfo(205L, "cloudbr2"));
        CheckNetworkCommand command = new CheckNetworkCommand(phyNics);

        Answer answer = wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        CheckNetworkAnswer checkNetworkAnswer = (CheckNetworkAnswer) answer;
        Map<Long, Boolean> vlanFiltering = checkNetworkAnswer.getVlanFilteringEnabledByPhysicalNetwork();
        assertEquals(false, vlanFiltering.get(201L));
        assertEquals(true, vlanFiltering.get(205L));
        Map<Long, Boolean> stp = checkNetworkAnswer.getStpEnabledByPhysicalNetwork();
        assertEquals(true, stp.get(201L));
        assertEquals(false, stp.get(205L));
    }

    @Test
    public void skipsPhysicalNetworksWithNoGuestLabelOrNoPhysicalNetworkId() {
        when(libvirtComputingResource.checkNetwork(any(), any())).thenReturn(true);
        List<PhysicalNetworkSetupInfo> phyNics = Arrays.asList(physicalNetworkInfo(null, "cloudbr1"), physicalNetworkInfo(205L, null));
        CheckNetworkCommand command = new CheckNetworkCommand(phyNics);

        Answer answer = wrapper.execute(command, libvirtComputingResource);

        CheckNetworkAnswer checkNetworkAnswer = (CheckNetworkAnswer) answer;
        assertTrue(checkNetworkAnswer.getVlanFilteringEnabledByPhysicalNetwork().isEmpty());
        assertTrue(checkNetworkAnswer.getStpEnabledByPhysicalNetwork().isEmpty());
    }

    @Test
    public void doesNotReportCapabilitiesWhenANetworkIsMissing() {
        when(libvirtComputingResource.checkNetwork(any(), any())).thenReturn(false);
        CheckNetworkCommand command = new CheckNetworkCommand(Collections.singletonList(physicalNetworkInfo(201L, "cloudbr1")));

        Answer answer = wrapper.execute(command, libvirtComputingResource);

        assertFalse(answer.getResult());
    }
}
