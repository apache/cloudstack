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
import org.apache.cloudstack.config.ApiServiceConfiguration;
import java.util.List;
import java.lang.reflect.Field;
import org.apache.cloudstack.agent.lb.IndirectAgentLB;
import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff;
import com.cloud.utils.backoff.impl.ConstantTimeBackoff;
import com.cloud.exception.InvalidParameterValueException;
import org.apache.cloudstack.framework.config.ValidatedConfigKey;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.ReadyAnswer;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.agent.transport.Request;
import com.cloud.configuration.ManagementServiceConfiguration;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.ConnectionException;
import com.cloud.exception.OperationCancelledException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.utils.Pair;
import com.cloud.utils.nio.Link;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

public class AgentManagerImplTest {

    private static final Long HOST_ID = 1L;
    private static final String HOST_UUID = UUID.randomUUID().toString();
    private static final String HOST_NAME = "test-host-name";
    private static final Link LINK = new Link(null, null);
    private static final Status.Event EVENT = Status.Event.AgentDisconnected;

    private HostDao hostDao;
    private HostDetailsDao hostDetailsDao;
    private Listener storagePoolMonitor;
    private AgentAttache attache;
    private AgentManagerImpl mgr = Mockito.spy(new AgentManagerImpl());
    private HostVO host;
    private StartupCommand[] cmds;

    @Before
    public void setUp() throws Exception {
        host = new HostVO("some-Uuid");
        FieldUtils.writeField(host, "id", HOST_ID, true);
        host.setDataCenterId(1L);
        cmds = new StartupCommand[]{new StartupRoutingCommand()};
        attache = createClusterAttache(false);

        hostDao = Mockito.mock(HostDao.class);
        hostDetailsDao = Mockito.mock(HostDetailsDao.class);
        storagePoolMonitor = Mockito.mock(Listener.class);

        mgr._hostDao = hostDao;
        mgr._hostDetailsDao = hostDetailsDao;
        mgr._hostMonitors = new ArrayList<>();
        mgr._hostMonitors.add(new Pair<>(0, storagePoolMonitor));
        // the ready command now always carries the avoid list and check interval
        FieldUtils.writeField(mgr, "_mshostDao", Mockito.mock(ManagementServerHostDao.class), true);
        mgr.indirectAgentLB = Mockito.mock(IndirectAgentLB.class);
    }

    private AgentAttache createClusterAttache(boolean forForward) {
        Link link = forForward ? null : LINK;
        return new ClusteredAgentAttache(mgr, HOST_ID, HOST_UUID, HOST_NAME, Hypervisor.HypervisorType.KVM, link, false);
    }

    @Test
    public void testNotifyMonitorsOfConnectionNormal() throws ConnectionException {
        when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doNothing().when(storagePoolMonitor).processConnect(eq(host), eq(cmds[0]), eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        Answer readyAnswer = Mockito.mock(Answer.class);
        when(readyAnswer.getResult()).thenReturn(true);
        Mockito.doReturn(readyAnswer).when(mgr).easySend(Mockito.anyLong(), Mockito.any(ReadyCommand.class));
        Mockito.doReturn(true).when(mgr).agentStatusTransitTo(eq(host), eq(Status.Event.Ready), Mockito.anyLong());

        final AgentAttache agentAttache = mgr.notifyMonitorsOfConnection(attache, cmds, false);
        Assert.assertTrue(agentAttache.isReady()); // Agent is in UP state
    }

    @Test
    public void testNotifyMonitorsOfConnectionFailedReadyDoesNotMarkReady() throws ConnectionException {
        when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doNothing().when(storagePoolMonitor).processConnect(eq(host), eq(cmds[0]), eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.doReturn(null).when(mgr).easySend(Mockito.anyLong(), Mockito.any(ReadyCommand.class));

        final AgentAttache agentAttache = mgr.notifyMonitorsOfConnection(attache, cmds, false);

        Assert.assertFalse("a failed Ready exchange must not mark the attache ready", agentAttache.isReady());
        Mockito.verify(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), eq(Status.Event.AgentDisconnected), eq(true), eq(true));
        Mockito.verify(mgr, Mockito.never()).agentStatusTransitTo(eq(host), eq(Status.Event.Ready), Mockito.anyLong());
    }

    @Test
    public void testNotifyMonitorsOfConnectionWhenStoragePoolConnectionHostFailure() throws ConnectionException {
        ConnectionException connectionException = new ConnectionException(true, "storage pool could not be connected on host");
        when(hostDao.findById(Mockito.anyLong())).thenReturn(host);
        Mockito.doThrow(connectionException).when(storagePoolMonitor).processConnect(eq(host), eq(cmds[0]), eq(false));
        Mockito.doReturn(true).when(mgr).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), Mockito.any(Status.Event.class), Mockito.anyBoolean(), Mockito.anyBoolean());
        try {
            mgr.notifyMonitorsOfConnection(attache, cmds, false);
            Assert.fail("Connection Exception was expected");
        } catch (ConnectionException e) {
            Assert.assertEquals(e.getMessage(), connectionException.getMessage());
        }
        Mockito.verify(mgr, Mockito.times(1)).handleDisconnectWithoutInvestigation(Mockito.any(attache.getClass()), eq(Status.Event.AgentDisconnected), eq(true), eq(true));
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
    public void testAliveHostStatusesConfigKey() {
        ConfigKey<String> configKey = mgr.AliveHostStatuses;
        Assert.assertNotNull("Config key should not be null", configKey);
        Assert.assertEquals("Config key should have correct key name", "alive.host.statuses", configKey.key());
        Assert.assertEquals("Config key should have correct default value", "Up,Creating,Connecting,Rebalancing", configKey.defaultValue());
        Assert.assertEquals("Config key should have correct category", "Advanced", configKey.category());
    }

    @Test
    public void testGetConfigKeysIncludesAliveHostStatuses() {
        AgentManagerImpl agentManager = new AgentManagerImpl();
        ConfigKey<?>[] configKeys = agentManager.getConfigKeys();
        boolean found = false;
        for (ConfigKey<?> configKey : configKeys) {
            if ("alive.host.statuses".equals(configKey.key())) {
                found = true;
                break;
            }
        }
        Assert.assertTrue("AliveHostStatuses should be included in getConfigKeys()", found);
    }

    @Test(expected = AgentUnavailableException.class)
    public void testHandleDeregisterAttacheInAlertState() throws Exception {
        FieldUtils.writeField(host, "status", Status.Alert, true);
        attache = createClusterAttache(true);
        when(hostDao.findById(eq(HOST_ID))).thenReturn(host);

        boolean result = mgr.handleDeregisterAttache(attache, EVENT);
        Assert.assertTrue(result);

        mgr.getAttache(HOST_ID);
    }

    @Test
    public void testHandleDeregisterAttacheInAlertStateAnotherAttacheIsPresent() throws Exception {
        FieldUtils.writeField(host, "status", Status.Alert, true);
        attache = createClusterAttache(true);
        when(hostDao.findById(eq(HOST_ID))).thenReturn(host);

        AgentAttache preExistingAttache = mgr.createAttacheForConnect(host, LINK);

        boolean result = mgr.handleDeregisterAttache(attache, EVENT);
        Assert.assertTrue(result);

        // ensure pre-existing attache remains in place
        AgentAttache testAttache = mgr.getAttache(HOST_ID);
        Assert.assertEquals(preExistingAttache, testAttache);
    }

    @Test
    public void testHandleDeregisterAttacheInUpState() throws IllegalAccessException {
        FieldUtils.writeField(host, "status", Status.Up, true);
        attache = createClusterAttache(true);
        when(hostDao.findById(eq(HOST_ID))).thenReturn(host);

        boolean result = mgr.handleDeregisterAttache(attache, EVENT);
        Assert.assertTrue(result);
    }

    @Test
    public void testHandleDeregisterAttacheHostDoesNotExist() {
        attache = createClusterAttache(true);
        when(hostDao.findById(eq(HOST_ID))).thenReturn(null);

        boolean result = mgr.handleDeregisterAttache(attache, EVENT);
        Assert.assertTrue(result);
    }

    @Test
    public void testHandleDeregisterAttacheNotForward() {
        attache = createClusterAttache(false);
        boolean result = mgr.handleDeregisterAttache(attache, EVENT);
        Assert.assertFalse(result);
    }

    @Test
    public void testGetAliveHostStatusesDefaultConfiguration() throws Exception {
        ConfigKey<String> mockAliveHostStatuses = Mockito.mock(ConfigKey.class);
        when(mockAliveHostStatuses.value()).thenReturn("Up");

        FieldUtils.writeField(mgr, "AliveHostStatuses", mockAliveHostStatuses, true);

        Method initializeMethod = AgentManagerImpl.class.getDeclaredMethod("initializeAliveHostStatuses");
        initializeMethod.setAccessible(true);
        initializeMethod.invoke(mgr);

        Method getAliveHostStatusesMethod = AgentManagerImpl.class.getDeclaredMethod("getAliveHostStatuses");
        getAliveHostStatusesMethod.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<Status> result = (Set<Status>) getAliveHostStatusesMethod.invoke(mgr);

        Assert.assertEquals(1, result.size());
        Assert.assertTrue(result.contains(Status.Up));
    }

    @Test
    public void testGetAliveHostStatusesExpandedConfiguration() throws Exception {
        ConfigKey<String> mockAliveHostStatuses = Mockito.mock(ConfigKey.class);
        when(mockAliveHostStatuses.value()).thenReturn("Up,Alert,Connecting,Creating,Rebalancing");
        FieldUtils.writeField(mgr, "AliveHostStatuses", mockAliveHostStatuses, true);

        Method initializeMethod = AgentManagerImpl.class.getDeclaredMethod("initializeAliveHostStatuses");
        initializeMethod.setAccessible(true);
        initializeMethod.invoke(mgr);

        Method getAliveHostStatusesMethod = AgentManagerImpl.class.getDeclaredMethod("getAliveHostStatuses");
        getAliveHostStatusesMethod.setAccessible(true);

        @SuppressWarnings("unchecked")
        Set<Status> result = (Set<Status>) getAliveHostStatusesMethod.invoke(mgr);

        Assert.assertEquals(5, result.size());
        Assert.assertTrue(result.contains(Status.Up));
        Assert.assertTrue(result.contains(Status.Alert));
        Assert.assertTrue(result.contains(Status.Connecting));
        Assert.assertTrue(result.contains(Status.Creating));
        Assert.assertTrue(result.contains(Status.Rebalancing));
    }

    @Test
    public void testGetHostSshPortWithHostNull() {
        int hostSshPort = mgr.getHostSshPort(null);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithNonKVMHost() {
        HostVO host = Mockito.mock(HostVO.class);
        when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.XenServer);
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithKVMHostDefaultPort() {
        HostVO host = Mockito.mock(HostVO.class);
        when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        when(host.getClusterId()).thenReturn(1L);
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(22, hostSshPort);
    }

    @Test
    public void testGetHostSshPortWithKVMHostCustomPort() {
        HostVO host = Mockito.mock(HostVO.class);
        when(host.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        when(host.getDetail(Host.HOST_SSH_PORT)).thenReturn(String.valueOf(3922));
        int hostSshPort = mgr.getHostSshPort(host);
        Assert.assertEquals(3922, hostSshPort);
    }

    private AsyncJobManager cancelledJobOnThisServer(final long jobId) {
        final AsyncJobManager asyncJobManager = Mockito.mock(AsyncJobManager.class);
        mgr.asyncJobManager = asyncJobManager;
        final AsyncJobVO job = new AsyncJobVO();
        job.setId(jobId);
        Mockito.when(asyncJobManager.listCancelRequestedJobsExecutingOn(mgr._nodeId)).thenReturn(Collections.singletonList(job));
        return asyncJobManager;
    }

    @Test
    public void testCancelledJobWithoutInFlightCommandsIsFinalisedAtOnce() {
        final AsyncJobManager asyncJobManager = cancelledJobOnThisServer(42L);

        mgr.new CancelledJobsCheckTask().runInContext();

        Mockito.verify(asyncJobManager).finalizeCancelledJob(42L);
        Assert.assertTrue(mgr.isJobCancelled(42L));
    }

    @Test
    public void testCancelledJobStaysAssignedUntilItsCommandCanBeStopped() throws Exception {
        final AsyncJobManager asyncJobManager = cancelledJobOnThisServer(42L);
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn("vCenter reports task PowerOffVM_Task(task-1) as not cancelable");
        mgr.new CancelledJobsCheckTask().runInContext();
        Mockito.verify(asyncJobManager, Mockito.never()).finalizeCancelledJob(Mockito.anyLong());
        Mockito.verify(attache, Mockito.never()).cancelExecution(Mockito.anyLong(), Mockito.anyString());

        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        // the refusal is retried once its interval has passed
        mgr._cancelledJobs.get(42L).retryAfter = 0;
        mgr.new CancelledJobsCheckTask().runInContext();
        Mockito.verify(asyncJobManager).finalizeCancelledJob(42L);
    }

    @Test
    public void testCommandsInFlightHereForAJobCancelledElsewhereAreStopped() throws Exception {
        final AsyncJobManager asyncJobManager = Mockito.mock(AsyncJobManager.class);
        mgr.asyncJobManager = asyncJobManager;
        Mockito.when(asyncJobManager.listCancelRequestedJobsExecutingOn(mgr._nodeId)).thenReturn(Collections.emptyList());
        final AsyncJobVO cancelled = new AsyncJobVO();
        cancelled.setId(42L);
        cancelled.setStatus(JobInfo.Status.IN_PROGRESS);
        cancelled.setCancelRequested(true);
        Mockito.when(asyncJobManager.getAsyncJob(42L)).thenReturn(cancelled);
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        mgr.new CancelledJobsCheckTask().runInContext();

        Mockito.verify(attache).cancelExecution(Mockito.eq(11L), Mockito.anyString());
        Mockito.verify(asyncJobManager, Mockito.never()).finalizeCancelledJob(Mockito.anyLong());
    }

    @Test
    public void testEasySendHandsTheCancellationToTheCallerInsteadOfANullAnswer() throws Exception {
        final HostVO up = Mockito.mock(HostVO.class);
        Mockito.when(up.getStatus()).thenReturn(Status.Up);
        Mockito.when(hostDao.findById(1L)).thenReturn(up);
        final Command cmd = new ReadyCommand();
        final OperationCancelledException cancelled = new OperationCancelledException(new Command[] {cmd}, 1L, 11L, 5L, true, "Cancelled by admin via mgmt1");
        Mockito.doThrow(cancelled).when(mgr).send(1L, cmd);

        try {
            mgr.easySend(1L, cmd);
            Assert.fail("The cancellation was swallowed");
        } catch (final OperationCancelledException e) {
            Assert.assertSame(cancelled, e);
        }
    }

    @Test
    public void testRefusalCarriesWhatTheHypervisorReportedAndTheHost() throws Exception {
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.getName()).thenReturn("esxi-1");
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn("no vCenter task is running for StopCommand");
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        Assert.assertEquals("no vCenter task is running for StopCommand (host esxi-1)", mgr.checkJobCannotBeCancelled(42L));
        Assert.assertNull(mgr.checkJobCannotBeCancelled(7L));
    }

    private AsyncJobManager deliveryNotYetClaimed() {
        final AsyncJobManager asyncJobManager = Mockito.mock(AsyncJobManager.class);
        mgr.asyncJobManager = asyncJobManager;
        Mockito.when(asyncJobManager.claimJobCancelDelivery(Mockito.anyLong())).thenReturn(true);
        return asyncJobManager;
    }

    @Test
    public void testCancelWithNothingInFlightRefusesTheNextCommandOnly() {
        final AsyncJobManager asyncJobManager = deliveryNotYetClaimed();
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        Assert.assertTrue(mgr.isJobCancelled(42L));
        Assert.assertTrue(mgr.refusesCommandsOf(42L));
        Mockito.verify(asyncJobManager).claimJobCancelDelivery(42L);
        // the worker is now unwinding: its rollback commands go through
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
        Assert.assertFalse(mgr.refusesCommandsOf(7L));
        Assert.assertFalse(mgr.refusesCommandsOf(null));
    }

    @Test
    public void testRefusalIsSkippedWhenTheCancelReachedTheWorkerOnAnotherServer() {
        final AsyncJobManager asyncJobManager = deliveryNotYetClaimed();
        // the work child on the other server was already refused or stopped
        Mockito.when(asyncJobManager.claimJobCancelDelivery(42L)).thenReturn(false);
        Mockito.when(asyncJobManager.getCancellationReason(42L)).thenReturn("Cancelled by admin via mgmt2");
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        // the API thread's cleanup command passes, here and on every later call
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
        Mockito.verify(asyncJobManager, Mockito.times(1)).claimJobCancelDelivery(42L);
        Assert.assertTrue(mgr.isJobCancelled(42L));
    }

    @Test
    public void testCleanupCommandsOfAWorkerThatKnowsAreLeftAlone() throws Exception {
        final AsyncJobManager asyncJobManager = deliveryNotYetClaimed();
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        // the worker is unwinding with a new command in flight: a later pass must not stop it
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 12L))));
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));
        Mockito.verify(attache, Mockito.never()).checkExecutionIsNotCancellable(12L);
        Mockito.verify(attache, Mockito.never()).cancelExecution(Mockito.eq(12L), Mockito.anyString());

        // the same when the delivery happened on the other server
        mgr._cancelledJobs.clear();
        Mockito.when(asyncJobManager.isJobCancelDelivered(42L)).thenReturn(true);
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));
        Mockito.verify(attache, Mockito.never()).checkExecutionIsNotCancellable(12L);
    }

    @Test
    public void testAnAnsweredRequestStillInTheMapDoesNotBlockTheCancel() throws Exception {
        deliveryNotYetClaimed();
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        // the destination's PrepareForMigration has answered, the source's MigrateCommand is running
        Mockito.when(attache.isExecutionFinished(10L)).thenReturn(true);
        Mockito.when(attache.isExecutionFinished(11L)).thenReturn(false);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Arrays.asList(new Pair<>(1L, 10L), new Pair<>(1L, 11L))));

        Assert.assertNull(mgr.checkJobCannotBeCancelled(42L));
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        Mockito.verify(attache, Mockito.never()).checkExecutionIsNotCancellable(10L);
        Mockito.verify(attache, Mockito.never()).cancelExecution(Mockito.eq(10L), Mockito.anyString());
        Mockito.verify(attache).cancelExecution(Mockito.eq(11L), Mockito.anyString());
    }

    @Test
    public void testARefusedCancelIsRetriedAfterTheIntervalNotOnEveryCheck() throws Exception {
        final AsyncJobManager asyncJobManager = cancelledJobOnThisServer(42L);
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn("vCenter reports task RelocateVM_Task(task-1) as not cancelable");
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        mgr.new CancelledJobsCheckTask().runInContext();
        mgr.new CancelledJobsCheckTask().runInContext();
        mgr.new CancelledJobsCheckTask().runInContext();

        Mockito.verify(attache, Mockito.times(1)).checkExecutionIsNotCancellable(11L);
        Mockito.verify(asyncJobManager, Mockito.never()).finalizeCancelledJob(Mockito.anyLong());

        mgr._cancelledJobs.get(42L).retryAfter = 0;
        mgr.new CancelledJobsCheckTask().runInContext();
        Mockito.verify(attache, Mockito.times(2)).checkExecutionIsNotCancellable(11L);
    }

    @Test
    public void testTheCheckDoesNotCancelWhileTheApiThreadIsAlreadyAtIt() throws Exception {
        final AsyncJobManager asyncJobManager = cancelledJobOnThisServer(42L);
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));
        mgr._cancelledJobs.computeIfAbsent(42L, id -> new AgentManagerImpl.CancelledJob()).attempting.set(true);

        mgr.new CancelledJobsCheckTask().runInContext();

        Mockito.verify(attache, Mockito.never()).checkExecutionIsNotCancellable(Mockito.anyLong());
        Mockito.verify(asyncJobManager, Mockito.never()).finalizeCancelledJob(Mockito.anyLong());
    }

    @Test
    public void testWithdrawnCancelIsForgotten() {
        final AsyncJobManager asyncJobManager = deliveryNotYetClaimed();
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        mgr.jobCancelWithdrawn(42L);
        Assert.assertFalse(mgr.isJobCancelled(42L));
        Assert.assertFalse(mgr.refusesCommandsOf(42L));

        // the row says the cancel is gone although the entry is still here: the job runs on
        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));
        Mockito.when(asyncJobManager.claimJobCancelDelivery(42L)).thenReturn(false);
        Mockito.when(asyncJobManager.getCancellationReason(42L)).thenReturn(null);
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
        Assert.assertFalse(mgr.isJobCancelled(42L));
    }

    @Test
    public void testWorkJobOfACancelledParentIsStoppedUnderItsParentsKey() throws Exception {
        final AsyncJobManager asyncJobManager = Mockito.mock(AsyncJobManager.class);
        mgr.asyncJobManager = asyncJobManager;
        final AsyncJobVO work = new AsyncJobVO();
        work.setId(43L);
        work.setRelated("42");
        Mockito.when(asyncJobManager.listCancelRequestedJobsExecutingOn(mgr._nodeId)).thenReturn(Collections.singletonList(work));
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        mgr.new CancelledJobsCheckTask().runInContext();

        Mockito.verify(attache).cancelExecution(Mockito.eq(11L), Mockito.anyString());
        Mockito.verify(asyncJobManager).claimJobCancelDelivery(42L);
        Assert.assertTrue(mgr.isJobCancelled(42L));
        // the API job is finalised by the server executing it, not by the one running its work
        Mockito.verify(asyncJobManager, Mockito.never()).finalizeCancelledJob(Mockito.anyLong());
    }

    @Test
    public void testStoppedCommandHandsTheCancelToTheWorkerSoItsRollbackPasses() throws Exception {
        final AsyncJobManager asyncJobManager = deliveryNotYetClaimed();
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn(null);
        Mockito.when(attache.cancelExecution(Mockito.eq(11L), Mockito.anyString())).thenReturn(true);
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        Assert.assertTrue(mgr.cancelJobExecution(42L, "Job was cancelled"));

        Assert.assertTrue(mgr.isJobCancelled(42L));
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
        // the other server's workers learn through the row that the cancel has been delivered
        Mockito.verify(asyncJobManager).claimJobCancelDelivery(42L);
    }

    @Test
    public void testCommandThatCannotBeStoppedLeavesTheRefusalForTheNextOne() throws Exception {
        deliveryNotYetClaimed();
        final AgentAttache attache = Mockito.mock(AgentAttache.class);
        Mockito.doReturn(attache).when(mgr).getAttache(1L);
        Mockito.when(attache.checkExecutionIsNotCancellable(11L)).thenReturn("vCenter reports task PowerOffVM_Task(task-1) as not cancelable");
        mgr._jobToHostIdAndReqSequenceMap.put(42L, new HashSet<>(Collections.singleton(new Pair<>(1L, 11L))));

        Assert.assertFalse(mgr.cancelJobExecution(42L, "Job was cancelled"));

        Mockito.verify(attache, Mockito.never()).cancelExecution(Mockito.anyLong(), Mockito.anyString());
        Assert.assertTrue(mgr.refusesCommandsOf(42L));
        Assert.assertFalse(mgr.refusesCommandsOf(42L));
    }

    private ThreadPoolExecutor setupConnectAgentMocks() throws Exception {
        ManagementServiceConfiguration mgmtServiceConf = Mockito.mock(ManagementServiceConfiguration.class);
        Mockito.when(mgmtServiceConf.getPingInterval()).thenReturn(60);
        mgr.mgmtServiceConf = mgmtServiceConf;

        ConfigKey<String> backoffConfig = Mockito.mock(ConfigKey.class);
        Mockito.when(backoffConfig.value()).thenReturn("");
        FieldUtils.writeField(mgr, "BackoffConfiguration", backoffConfig, true);

        ConfigKey<Integer> healthCheckDelay = Mockito.mock(ConfigKey.class);
        Mockito.when(healthCheckDelay.value()).thenReturn(15);
        FieldUtils.writeField(mgr, "AgentHostStatusCheckDelay", healthCheckDelay, true);

        ThreadPoolExecutor executor = Mockito.mock(ThreadPoolExecutor.class);
        FieldUtils.writeField(mgr, "_connectExecutor", executor, true);
        return executor;
    }

    private Request buildRequest() {
        return new Request(-1L, -1L, new Command[0], false, false);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConnectAgentNewGuidRegistersGuidAndSubmitsTask() throws Exception {
        ThreadPoolExecutor executor = setupConnectAgentMocks();
        String guid = "test-guid-new-ISCloudComputingResource";
        StartupRoutingCommand cmd = new StartupRoutingCommand();
        cmd.setGuid(guid);
        Link link = Mockito.mock(Link.class);

        mgr.connectAgent(link, new Command[]{cmd}, buildRequest());

        ConcurrentHashMap<String, Boolean> processingGuids = (ConcurrentHashMap<String, Boolean>)
                FieldUtils.readField(mgr, "_processingAgentGuids", true);
        Assert.assertTrue("GUID should be registered for new connection", processingGuids.containsKey(guid));
        Mockito.verify(executor).execute(Mockito.any(AgentManagerImpl.HandleAgentConnectTask.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConnectAgentDuplicateGuidRejectsAndDoesNotSubmitTask() throws Exception {
        ThreadPoolExecutor executor = setupConnectAgentMocks();
        String guid = "test-guid-dup-ISCloudComputingResource";
        StartupRoutingCommand cmd = new StartupRoutingCommand();
        cmd.setGuid(guid);
        Link link = Mockito.mock(Link.class);
        // Reject path now unregisters the new connection, which reads the socket address.
        Mockito.when(link.getSocketAddress()).thenReturn(new java.net.InetSocketAddress("localhost", 8250));

        // Pre-register GUID to simulate in-flight connection
        ConcurrentHashMap<String, Boolean> processingGuids = (ConcurrentHashMap<String, Boolean>)
                FieldUtils.readField(mgr, "_processingAgentGuids", true);
        processingGuids.put(guid, Boolean.TRUE);

        mgr.connectAgent(link, new Command[]{cmd}, buildRequest());

        Mockito.verify(executor, Mockito.never()).execute(Mockito.any());
        Assert.assertTrue("GUID should still be in map after duplicate rejection", processingGuids.containsKey(guid));
        Mockito.verify(link).send(Mockito.any(java.nio.ByteBuffer[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testHandleAgentConnectTaskRemovesGuidAfterCompletion() throws Exception {
        String guid = "test-guid-task-ISCloudComputingResource";
        StartupRoutingCommand startupCmd = new StartupRoutingCommand();
        startupCmd.setGuid(guid);
        Link link = Mockito.mock(Link.class);
        Mockito.when(link.getSocketAddress()).thenReturn(new java.net.InetSocketAddress("localhost", 8250));

        // Pre-register GUID
        ConcurrentHashMap<String, Boolean> processingGuids = (ConcurrentHashMap<String, Boolean>)
                FieldUtils.readField(mgr, "_processingAgentGuids", true);
        processingGuids.put(guid, Boolean.TRUE);

        // handleConnectedAgent will throw internally (deps not wired) but finally block must still remove GUID
        AgentManagerImpl.HandleAgentConnectTask task =
                mgr.new HandleAgentConnectTask(link, new Command[]{startupCmd}, buildRequest());
        task.runInContext();

        Assert.assertFalse("GUID should be removed from map after task completes", processingGuids.containsKey(guid));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testHandleAgentConnectTaskSkipsProcessingAndRemovesGuidWhenLinkTerminated() throws Exception {
        String guid = "test-guid-terminated-ISCloudComputingResource";
        StartupRoutingCommand startupCmd = new StartupRoutingCommand();
        startupCmd.setGuid(guid);

        Link link = Mockito.mock(Link.class);
        Mockito.when(link.getSocketAddress()).thenReturn(new java.net.InetSocketAddress("localhost", 8250));
        Mockito.when(link.isTerminated()).thenReturn(true);

        ConcurrentHashMap<String, Boolean> processingGuids = (ConcurrentHashMap<String, Boolean>)
                FieldUtils.readField(mgr, "_processingAgentGuids", true);
        processingGuids.put(guid, Boolean.TRUE);

        AgentManagerImpl.HandleAgentConnectTask task =
                mgr.new HandleAgentConnectTask(link, new Command[]{startupCmd}, buildRequest());
        task.runInContext();

        Assert.assertFalse("GUID should be removed even when link is terminated", processingGuids.containsKey(guid));
        // notifyMonitorsOfConnection should never be called since we exit early on terminated link
        Mockito.verify(mgr, Mockito.never()).notifyMonitorsOfConnection(Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    private void assertConfigValueRejected(ConfigKey<?> key, String value) {
        try {
            ((ValidatedConfigKey<?>) key).validateValue(value);
            Assert.fail(key.key() + " should reject '" + value + "'");
        } catch (InvalidParameterValueException expected) {
            Assert.assertTrue(key.key() + " rejected '" + value + "' without a reason", expected.getMessage() != null && !expected.getMessage().isEmpty());
        }
    }

    @Test
    public void testAgentHostStatusCheckDelayRejectsNonPositiveValues() {
        for (String value : new String[] {"0", "-1", "abc", "", null}) {
            assertConfigValueRejected(mgr.AgentHostStatusCheckDelay, value);
        }
        ((ValidatedConfigKey<?>) mgr.AgentHostStatusCheckDelay).validateValue("15");
    }

    @Test
    public void testBackoffConfigurationRejectsInvalidValues() {
        String exponential = ExponentialWithJitterBackoff.class.getName();
        String[] invalid = {
                "abc",
                "",
                "backoff.implementation=",
                "backoff.implementation=com.cloud.NoSuchBackoff",
                "backoff.implementation=java.lang.String",
                "backoff.implementation=" + exponential + ";backoff.min_delay_ms=20000;backoff.max_delay_ms=1000",
                "backoff.implementation=" + exponential + ";backoff.min_delay_ms=0",
                "backoff.seconds=-5",
                "backoff.seconds=abc",
                "backoff.secondss=5",
                "backoff.seconds=5;backoff.seconds=6",
        };
        for (String value : invalid) {
            assertConfigValueRejected(mgr.BackoffConfiguration, value);
        }
        ((ValidatedConfigKey<?>) mgr.BackoffConfiguration).validateValue(mgr.BackoffConfiguration.defaultValue());
        ((ValidatedConfigKey<?>) mgr.BackoffConfiguration).validateValue("backoff.implementation=" + ConstantTimeBackoff.class.getName() + "; backoff.seconds = 20");
    }

    @Test
    public void testAliveHostStatusesRejectsInvalidValues() {
        for (String value : new String[] {"", " ", "Up,Typo", "Up,,Alert", null}) {
            assertConfigValueRejected(mgr.AliveHostStatuses, value);
        }
        ((ValidatedConfigKey<?>) mgr.AliveHostStatuses).validateValue("up, Alert");
        Assert.assertEquals(Set.of(Status.Up, Status.Alert), AgentManagerImpl.parseAliveHostStatuses("up, Alert"));
    }

    private void setManagementServerAddresses(String value) throws Exception {
        Field defaultValue = ConfigKey.class.getDeclaredField("_defaultValue");
        defaultValue.setAccessible(true);
        defaultValue.set(ApiServiceConfiguration.ManagementServerAddresses, value);
    }

    @Test
    public void testAvoidMsListCoversMixedHostList() throws Exception {
        String original = ApiServiceConfiguration.ManagementServerAddresses.defaultValue();
        ManagementServerHostDao msHostDao = Mockito.mock(ManagementServerHostDao.class);
        Mockito.when(msHostDao.listNonUpStateMsIPs()).thenReturn(List.of("192.168.1.1"));
        Mockito.when(msHostDao.listNonUpStateMsHostnames()).thenReturn(List.of("ms1.example.com"));
        FieldUtils.writeField(mgr, "_mshostDao", msHostDao, true);
        try {
            setManagementServerAddresses("ms1.example.com,192.168.1.2");
            Assert.assertEquals(List.of("192.168.1.1", "ms1.example.com"), mgr.getAvoidMsList());

            setManagementServerAddresses("192.168.1.1,192.168.1.2");
            Assert.assertEquals(List.of("192.168.1.1"), mgr.getAvoidMsList());

            setManagementServerAddresses("ms1.example.com,ms2.example.com");
            Assert.assertEquals(List.of("ms1.example.com"), mgr.getAvoidMsList());
        } finally {
            setManagementServerAddresses(original);
        }
    }
}
