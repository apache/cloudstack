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
package com.cloud.agent.manager;

import com.cloud.agent.Listener;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.PingCommand;
import com.cloud.agent.api.ReadyAnswer;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.agent.transport.Request;
import com.cloud.exception.ConnectionException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.utils.Pair;
import com.cloud.utils.nio.Link;
import com.cloud.utils.nio.Task;
import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class AgentManagerImplTest {

    private HostDao hostDao;
    private HostDetailsDao hostDetailsDao;
    private Listener storagePoolMonitor;
    private AgentAttache attache;
    private AgentManagerImpl mgr = Mockito.spy(new AgentManagerImpl());
    private HostVO host;
    private StartupCommand[] cmds;

    @Before
    public void setUp() throws Exception {
        host = Mockito.spy(new HostVO("some-Uuid"));
        Mockito.when(host.getId()).thenReturn(1L);
        host.setDataCenterId(1L);
        cmds = new StartupCommand[]{new StartupRoutingCommand()};
        attache = new ConnectedAgentAttache(null, 1L, "uuid", "kvm-attache", Hypervisor.HypervisorType.KVM, null, false);

        hostDao = Mockito.mock(HostDao.class);
        hostDetailsDao = Mockito.mock(HostDetailsDao.class);
        storagePoolMonitor = Mockito.mock(Listener.class);

        mgr._hostDao = hostDao;
        mgr._hostDetailsDao = hostDetailsDao;
        mgr._hostMonitors = new ArrayList<>();
        mgr._hostMonitors.add(new Pair<>(0, storagePoolMonitor));
    }

    @After
    public void tearDown() {
        ThreadContext.clearMap();
    }

    private void processAgentRequestWithLogId(String logId) {
        PingCommand ping = new PingCommand(Host.Type.Routing, 1L);
        ping.setContextParam("logid", logId);
        Link link = Mockito.mock(Link.class); // no attachment: the request is thrown away
        mgr.new AgentHandler(Task.Type.DATA, link, new byte[0])
                .processRequest(link, new Request(1L, 1L, new Command[] {ping}, true, false));
    }

    @Test
    public void testProcessRequestDoesNotLeaveTheRequestLogIdOnTheThread() {
        processAgentRequestWithLogId("agent-logid");

        Assert.assertNull(ThreadContext.get("logcontextid"));
    }

    @Test
    public void testProcessRequestRestoresThePreviousLogId() {
        ThreadContext.put("logcontextid", "handler-logid");

        processAgentRequestWithLogId("agent-logid");

        Assert.assertEquals("handler-logid", ThreadContext.get("logcontextid"));
    }

    @Test
    public void testTagCommandCarriesTheLogIdAndTraceIdToTheAgent() {
        ThreadContext.put("logcontextid", "api-logid");
        ThreadContext.put("traceid", "api-traceid");
        PingCommand cmd = new PingCommand(Host.Type.Routing, 1L);

        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);

        Assert.assertEquals("api-logid", cmd.getContextParam("logid"));
        Assert.assertEquals("api-traceid", cmd.getContextParam("traceid"));
    }

    @Test
    public void testTagCommandWithoutTraceId() {
        PingCommand cmd = new PingCommand(Host.Type.Routing, 1L);

        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);

        Assert.assertNull(cmd.getContextParam("traceid"));
    }

    @Test
    public void testTagCommandDropsTheTraceIdOfAnEarlierSend() {
        ThreadContext.put("traceid", "first-traceid");
        PingCommand cmd = new PingCommand(Host.Type.Routing, 1L);
        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);
        ThreadContext.remove("traceid");

        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);

        Assert.assertNull(cmd.getContextParam("traceid"));
    }

    @Test
    public void testTagCommandReplacesTheTraceIdOfAnEarlierSend() {
        ThreadContext.put("traceid", "first-traceid");
        PingCommand cmd = new PingCommand(Host.Type.Routing, 1L);
        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);
        ThreadContext.put("traceid", "second-traceid");

        ReflectionTestUtils.invokeMethod(AgentManagerImpl.class, "tagCommand", cmd);

        Assert.assertEquals("second-traceid", cmd.getContextParam("traceid"));
    }

    @Test
    public void testNotifyMonitorsOfConnectionNormal() throws ConnectionException {
        Mockito.when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doNothing().when(storagePoolMonitor).processConnect(Mockito.eq(host), Mockito.eq(cmds[0]), Mockito.eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.doReturn(Mockito.mock(Answer.class)).when(mgr).easySend(Mockito.anyLong(), Mockito.any(ReadyCommand.class));
        Mockito.doReturn(true).when(mgr).agentStatusTransitTo(Mockito.eq(host), Mockito.eq(Status.Event.Ready), Mockito.anyLong());

        final AgentAttache agentAttache = mgr.notifyMonitorsOfConnection(attache, cmds, false);
        Assert.assertTrue(agentAttache.isReady()); // Agent is in UP state
    }

    @Test
    public void testNotifyMonitorsOfConnectionWhenStoragePoolConnectionHostFailure() throws ConnectionException {
        ConnectionException connectionException = new ConnectionException(true, "storage pool could not be connected on host");
        Mockito.when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doThrow(connectionException).when(storagePoolMonitor).processConnect(Mockito.eq(host), Mockito.eq(cmds[0]), Mockito.eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        try {
            mgr.notifyMonitorsOfConnection(attache, cmds, false);
            Assert.fail("Connection Exception was expected");
        } catch (ConnectionException e) {
            Assert.assertEquals(e.getMessage(), connectionException.getMessage());
        }
        Mockito.verify(mgr, Mockito.times(1)).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.eq(Status.Event.AgentDisconnected), Mockito.eq(true), Mockito.eq(true));
    }

    @Test
    public void testNotifyMonitorsOfConnectionClearsStaleNvramCapabilityOnReconnect() throws ConnectionException {
        DetailVO staleNvramCapability = Mockito.mock(DetailVO.class);
        ReadyAnswer readyAnswer = Mockito.mock(ReadyAnswer.class);
        host.setDetails(new HashMap<>(Map.of(Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString(),
                Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, Boolean.TRUE.toString())));

        Mockito.when(staleNvramCapability.getId()).thenReturn(11L);
        Mockito.when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doNothing().when(hostDao).loadDetails(host);
        Mockito.when(hostDetailsDao.findDetail(host.getId(), Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM)).thenReturn(staleNvramCapability);
        Mockito.doNothing().when(storagePoolMonitor).processConnect(Mockito.eq(host), Mockito.eq(cmds[0]), Mockito.eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.when(readyAnswer.getResult()).thenReturn(true);
        Mockito.when(readyAnswer.getDetailsMap()).thenReturn(Map.of(Host.HOST_UEFI_ENABLE, Boolean.TRUE.toString()));
        Mockito.doReturn(readyAnswer).when(mgr).easySend(Mockito.anyLong(), Mockito.any(ReadyCommand.class));
        Mockito.doReturn(true).when(mgr).agentStatusTransitTo(Mockito.eq(host), Mockito.eq(Status.Event.Ready), Mockito.anyLong());

        final AgentAttache agentAttache = mgr.notifyMonitorsOfConnection(attache, cmds, false);

        Assert.assertTrue(agentAttache.isReady());
        Assert.assertFalse(host.getDetails().containsKey(Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM));
        Mockito.verify(hostDetailsDao).remove(11L);
        Mockito.verify(hostDao).saveDetails(host);
    }

    @Test
    public void testGetTimeoutWithPositiveTimeout() {
        Commands commands = Mockito.mock(Commands.class);
        int timeout = 30;
        int result = mgr.getTimeout(commands, timeout);

        Assert.assertEquals(30, result);
    }

    @Test
    public void testGetTimeoutWithGranularTimeout() {
        Commands commands = Mockito.mock(Commands.class);
        Mockito.doReturn(50).when(mgr).getTimeoutFromGranularWaitTime(commands);

        int timeout = 0;
        int result = mgr.getTimeout(commands, timeout);

        Assert.assertEquals(50, result);
    }

    @Test
    public void testGetHostSshPortWithHostNull() {
        int hostSshPort = mgr.getHostSshPort(null);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithNonKVMHost() {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.XenServer);
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithKVMHostDefaultPort() {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(host.getClusterId()).thenReturn(1L);
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithKVMHostCustomPort() {
        HostVO host = Mockito.mock(HostVO.class);
        Mockito.when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        Mockito.when(host.getDetail(Host.HOST_SSH_PORT)).thenReturn(String.valueOf(3922));
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(3922, hostSshPort);
    }
}
