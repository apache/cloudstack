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
package com.cloud.agent;

import com.cloud.exception.CloudException;
import com.cloud.agent.properties.AgentProperties;
import com.cloud.utils.nio.Link;
import org.apache.logging.log4j.Logger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import javax.naming.ConfigurationException;

import static org.mockito.Mockito.mock;

@RunWith(MockitoJUnitRunner.class)
public class HostConnectProcessTest {

    private Agent agent;
    private Logger logger;
    private Link link;
    private ServerAttache attache;
    private HostConnectProcess hostConnectProcess;
    private boolean connectionTransfer;

    @Before
    public void setUp() throws ConfigurationException {
        agent = mock(Agent.class);
        logger = mock(Logger.class);
        link = mock(Link.class);
        attache = mock(ServerAttache.class);
        hostConnectProcess = new HostConnectProcess(agent);
        ReflectionTestUtils.setField(agent, "logger", logger);
    }

    @After
    public void tearDown() {
        hostConnectProcess.stop();
    }

    @Test
    public void testScheduleConnectProcess() throws InterruptedException, CloudException {
        hostConnectProcess.scheduleConnectProcess(link, connectionTransfer);
        Assert.assertTrue(hostConnectProcess.isInProgress());
    }

    @Test
    public void testUpdateHostStatusCheckDelayRefusesNonPositiveValues() {
        long before = hostConnectProcess.getHostStatusCheckDelaySec();
        Assert.assertFalse(hostConnectProcess.updateHostStatusCheckDelay(0));
        Assert.assertFalse(hostConnectProcess.updateHostStatusCheckDelay(-1));
        Assert.assertEquals(before, hostConnectProcess.getHostStatusCheckDelaySec());
        Assert.assertTrue(hostConnectProcess.updateHostStatusCheckDelay(30));
        Assert.assertEquals(30, hostConnectProcess.getHostStatusCheckDelaySec());
    }

    @Test
    public void testSanitizeHostStatusCheckDelayFallsBackToDefault() {
        int defaultDelay = AgentProperties.AGENT_HOST_STATUS_CHECK_DELAY_SEC.getDefaultValue();
        Assert.assertEquals(defaultDelay, HostConnectProcess.sanitizeHostStatusCheckDelay(0));
        Assert.assertEquals(defaultDelay, HostConnectProcess.sanitizeHostStatusCheckDelay(-5));
        Assert.assertEquals(20, HostConnectProcess.sanitizeHostStatusCheckDelay(20));
    }

    @Test
    public void testPositiveOrDefaultFallsBackForNonPositiveTimeouts() {
        int defaultTimeout = AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC.getDefaultValue();
        Assert.assertEquals(defaultTimeout, HostConnectProcess.positiveOrDefault(0, AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC));
        Assert.assertEquals(defaultTimeout, HostConnectProcess.positiveOrDefault(-1, AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC));
        Assert.assertEquals(defaultTimeout, HostConnectProcess.positiveOrDefault(null, AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC));
        Assert.assertEquals(42, HostConnectProcess.positiveOrDefault(42, AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC));
    }
}
