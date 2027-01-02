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
package com.cloud.hypervisor.xenserver.resource.wrapper.xenbase;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.SecurityGroupRulesCmd;
import com.cloud.agent.api.SecurityGroupRulesCmd.IpPortAndProto;
import com.cloud.hypervisor.xenserver.resource.CitrixResourceBase;
import com.cloud.hypervisor.xenserver.resource.XsHost;
import com.xensource.xenapi.Connection;

@RunWith(MockitoJUnitRunner.class)
public class CitrixSecurityGroupRulesCommandWrapperTest {

    @Mock
    private CitrixResourceBase citrixResourceBase;
    @Mock
    private Connection connection;

    private final Map<String, String> pluginParams = new HashMap<>();

    @Before
    public void setUp() {
        Mockito.when(citrixResourceBase.getConnection()).thenReturn(connection);
        Mockito.lenient().when(citrixResourceBase.getHost()).thenReturn(Mockito.mock(XsHost.class));
        Mockito.when(citrixResourceBase.canBridgeFirewall()).thenReturn(true);
        Mockito.when(citrixResourceBase.callHostPlugin(Mockito.eq(connection), Mockito.eq("vmops"), Mockito.eq("network_rules"), Mockito.any(String[].class)))
                .thenAnswer(invocation -> {
                    Object[] arguments = invocation.getArguments();
                    for (int i = 3; i < arguments.length; i += 2) {
                        pluginParams.put((String) arguments[i], (String) arguments[i + 1]);
                    }
                    return "true";
                });
    }

    private void executeCommand(List<String> additionalIpRanges, List<String> additionalIpRangesWithArp) {
        SecurityGroupRulesCmd command = new SecurityGroupRulesCmd("10.1.1.5", null, "02:00:00:00:00:05", "i-2-10-VM", 10L, "signature", 3L,
                new IpPortAndProto[0], new IpPortAndProto[0], Collections.singletonList("10.1.1.6"));
        command.setAdditionalIpRanges(additionalIpRanges);
        command.setAdditionalIpRangesWithArp(additionalIpRangesWithArp);

        Assert.assertTrue(new CitrixSecurityGroupRulesCommandWrapper().execute(command, citrixResourceBase).getResult());
        Assert.assertEquals("i-2-10-VM", pluginParams.get("vmName"));
        Assert.assertEquals("10.1.1.6;", pluginParams.get("secIps"));
    }

    @Test
    public void executeTestPassesOnlyIpv4RangesToTheHost() {
        executeCommand(Arrays.asList("192.0.2.0/24", "198.51.100.7/32", "2001:db8::/64"), Collections.singletonList("192.0.2.0/24"));

        Assert.assertEquals("192.0.2.0/24;198.51.100.7/32;", pluginParams.get("additionalIpRanges"));
        Assert.assertEquals("192.0.2.0/24;", pluginParams.get("additionalIpRangesWithArp"));
    }

    @Test
    public void executeTestPassesEmptyListsToRemoveTheRanges() {
        executeCommand(Collections.emptyList(), Collections.emptyList());

        Assert.assertEquals("", pluginParams.get("additionalIpRanges"));
        Assert.assertEquals("", pluginParams.get("additionalIpRangesWithArp"));
    }

    @Test
    public void executeTestLeavesOutMissingListsToKeepTheRanges() {
        executeCommand(null, null);

        Assert.assertFalse(pluginParams.containsKey("additionalIpRanges"));
        Assert.assertFalse(pluginParams.containsKey("additionalIpRangesWithArp"));
    }
}
