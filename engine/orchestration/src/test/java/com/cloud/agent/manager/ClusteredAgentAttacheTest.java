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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.command.ReconcileCommandService;
import org.apache.logging.log4j.Logger;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CancelCommand;
import com.cloud.agent.api.MaintainCommand;
import com.cloud.agent.transport.Request;
import com.cloud.cluster.agentlb.dao.HostTransferMapDao;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.Status;
import com.cloud.host.Status.Event;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.nio.Link;
import com.cloud.utils.nio.Task;

@RunWith(MockitoJUnitRunner.class)
public class ClusteredAgentAttacheTest {

    private static final long HOST_ID = 1L;
    private static final long THIS_SERVER = 10L;
    private static final long OTHER_SERVER = 20L;
    private static final long NEW_OWNER = 30L;

    @Mock
    private HostTransferMapDao hostTransferDao;

    @Mock
    private ReconcileCommandService reconcileCommandService;

    @Spy
    @InjectMocks
    private ClusteredAgentManagerImpl manager;

    @Before
    public void setUp() {
        manager._nodeId = THIS_SERVER;
        ClusteredAgentAttache.initialize(manager);
    }

    @After
    public void tearDown() {
        ClusteredAgentAttache.initialize(null);
    }

    private ClusteredAgentAttache attacheInTransferMode() {
        ClusteredAgentAttache attache = new ClusteredAgentAttache(manager, HOST_ID, "uuid", "host", HypervisorType.VMware);
        attache.setTransferMode(true);
        return attache;
    }

    private ClusteredAgentAttache attacheWhoseTransferCanFinish() {
        ClusteredAgentAttache attache = attacheInTransferMode();
        Mockito.doReturn(attache).when(manager).findAttache(HOST_ID);
        return attache;
    }

    private static Request request(long managementServerId, long seq) {
        Request request = new Request(HOST_ID, managementServerId, new MaintainCommand(), true);
        request.setSequence(seq);
        return request;
    }

    private static List<Long> heldSequences(ClusteredAgentAttache attache) {
        List<Long> sequences = new ArrayList<>();
        for (Request held = attache.getRequestToTransfer(); held != null; held = attache.getRequestToTransfer()) {
            sequences.add(held.getSequence());
        }
        return sequences;
    }

    @Test
    public void heldCommandsOfOneServerLeaveInTheOrderItNumberedThem() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        attache.send(request(OTHER_SERVER, 201L), null);
        attache.send(request(THIS_SERVER, 100L), null);
        attache.send(request(OTHER_SERVER, 200L), null);

        Assert.assertEquals(List.of(200L, 201L, 100L), heldSequences(attache));
    }

    @Test
    public void commandOfACancelledJobIsNoLongerHeld() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        SynchronousListener sender = new SynchronousListener(null);
        attache.send(request(THIS_SERVER, 100L), sender);
        attache.send(request(THIS_SERVER, 101L), null);

        Assert.assertNull(attache.checkExecutionIsNotCancellable(100L));
        Assert.assertTrue(attache.cancelExecution(100L, "Job cancelled"));

        Assert.assertTrue(sender.isDisconnected());
        Assert.assertEquals(List.of(101L), heldSequences(attache));
        Mockito.verify(manager, Mockito.never()).send(Mockito.eq(HOST_ID), Mockito.any(CancelCommand.class));
    }

    @Test
    public void hostIsStillAskedAboutACommandThatIsNotHeld() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        Mockito.doReturn(new Answer(null, false, "nothing to stop")).when(manager).send(Mockito.eq(HOST_ID), Mockito.any(CancelCommand.class));

        Assert.assertEquals("nothing to stop", attache.checkExecutionIsNotCancellable(100L));
        Assert.assertFalse(attache.cancelExecution(100L, "Job cancelled"));
    }

    @Test
    public void commandCancelledByTheServerThatForwardedItIsNoLongerHeld() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        Mockito.doReturn(null).when(manager).findPeer(HOST_ID);
        attache.send(request(OTHER_SERVER, 200L), null);
        attache.send(request(THIS_SERVER, 100L), null);

        Request cancel = new Request(HOST_ID, OTHER_SERVER, new CancelCommand(200L, "Timed Out"), true);
        cancel.setControl(true);
        manager.new ClusteredAgentHandler(Task.Type.DATA, Mockito.mock(Link.class), cancel.getBytes()).call();

        Assert.assertEquals(List.of(100L), heldSequences(attache));
    }

    @Test
    public void noHeldCommandIsLostWhenOthersAreAddedMeanwhile() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        Request request = request(THIS_SERVER, 100L);
        int commands = 200000;
        CompletableFuture<Void> adding = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < commands; i++) {
                attache.addRequestToTransfer(request);
            }
        });

        int taken = 0;
        while (!adding.isDone()) {
            taken += attache.getRequestToTransfer() != null ? 1 : 0;
        }
        adding.get();
        taken += heldSequences(attache).size();

        Assert.assertEquals(commands, taken);
    }

    @Test
    public void heldCommandsCanBeTakenWhileTheHostDisconnects() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        Request request = request(THIS_SERVER, 100L);
        CompletableFuture<Void> disconnecting = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 100000; i++) {
                attache.addRequestToTransfer(request);
                attache.disconnect(Status.Disconnected);
            }
        });

        while (!disconnecting.isDone()) {
            attache.getRequestToTransfer();
        }
        disconnecting.get();

        Assert.assertNull(attache.getRequestToTransfer());
    }

    @Test
    public void waitingCommandsCanBeCancelledWhileTheHostDisconnects() throws Exception {
        ClusteredAgentAttache attache = new ClusteredAgentAttache(manager, HOST_ID, "uuid", "host", HypervisorType.VMware);
        CompletableFuture<Void> cancelling = CompletableFuture.runAsync(() -> {
            for (long seq = 0; seq < 200000; seq += 2) {
                attache.addRequest(request(THIS_SERVER, seq));
                attache.addRequest(request(THIS_SERVER, seq + 1));
                attache.cancel(seq + 1);
            }
        });

        while (!cancelling.isDone()) {
            attache.disconnect(Status.Disconnected);
        }
        cancelling.get();

        attache.disconnect(Status.Disconnected);
        Assert.assertEquals(0, attache.getQueueSize());
    }

    @Test
    public void commandForwardedDuringATransferReachesTheNewOwnerBeforeALaterOne() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Long> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            routed.add(Request.getSequence(invocation.getArgument(1)));
            return true;
        }).when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());

        Task forwarded = manager.new ClusteredAgentHandler(Task.Type.DATA, Mockito.mock(Link.class), request(OTHER_SERVER, 200L).getBytes());
        forwarded.call();
        attache.send(request(THIS_SERVER, 100L), null);
        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        Assert.assertEquals(List.of(200L, 100L), routed);
    }

    @Test
    public void commandSentWhileHeldOnesAreForwardedLeavesAfterThem() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Long> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            long seq = Request.getSequence(invocation.getArgument(1));
            if (seq == 100L) {
                attache.send(request(THIS_SERVER, 102L), null);
            }
            return routed.add(seq);
        }).when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        attache.send(request(THIS_SERVER, 100L), null);
        attache.send(request(THIS_SERVER, 101L), null);

        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        Assert.assertEquals(List.of(100L, 101L, 102L), routed);
        Assert.assertFalse(attache.getTransferMode());
    }

    @Test
    public void commandIsNotLeftBehindWhenTheTransferFinishesMeanwhile() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Long> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> routed.add(Request.getSequence(invocation.getArgument(1))))
                .when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        AtomicReference<CompletableFuture<Void>> finishing = new AtomicReference<>();
        Logger logger = Mockito.mock(Logger.class);
        Mockito.doAnswer(invocation -> {
            // finish the transfer just before the command is held, if the lock allows it
            if (finishing.get() == null && invocation.getArgument(2).toString().startsWith("Holding request")) {
                finishing.set(CompletableFuture.runAsync(() -> manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted)));
                try {
                    finishing.get().get(1, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    // it waits for the lock
                }
            }
            return null;
        }).when(logger).debug(Mockito.any(String.class), Mockito.any(Object.class), Mockito.any(Object.class));
        attache.logger = logger;

        attache.send(request(THIS_SERVER, 100L), null);
        finishing.get().get();

        Assert.assertEquals(List.of(100L), routed);
        Assert.assertEquals(List.of(), heldSequences(attache));
    }

    @Test
    public void transferFinishesWhenACommandCannotBeForwarded() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Long> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            long seq = Request.getSequence(invocation.getArgument(1));
            if (seq == 100L) {
                throw new CloudRuntimeException("Unable to resolve");
            }
            return routed.add(seq);
        }).when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        attache.send(request(THIS_SERVER, 100L), null);
        attache.send(request(THIS_SERVER, 101L), null);

        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        Assert.assertEquals(List.of(101L), routed);
        Assert.assertFalse(attache.getTransferMode());
        Mockito.verify(hostTransferDao).completeAgentTransfer(HOST_ID);
    }

    @Test
    public void commandSentWhileTheListenersAreToldOfADisconnectIsRefused() throws Exception {
        ClusteredAgentAttache attache = attacheInTransferMode();
        List<Exception> refusals = new ArrayList<>();
        attache.send(request(THIS_SERVER, 100L), new SynchronousListener(null) {
            @Override
            public boolean processDisconnect(long agentId, Status state) {
                try {
                    attache.send(request(THIS_SERVER, 101L), new SynchronousListener(null));
                } catch (AgentUnavailableException e) {
                    refusals.add(e);
                }
                return true;
            }
        });

        attache.disconnect(Status.Disconnected);

        Assert.assertEquals(1, refusals.size());
        Assert.assertNull(attache.getListener(101L));
        Assert.assertThrows(AgentUnavailableException.class, () -> attache.send(request(THIS_SERVER, 102L), null));
        Assert.assertEquals(List.of(), heldSequences(attache));
    }

    @Test(timeout = 20000)
    public void senderOfACommandThatCannotBeForwardedDoesNotWaitForTheTimeout() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        Mockito.doReturn(new Answer(null, false, "nothing to stop")).when(manager).send(Mockito.eq(HOST_ID), Mockito.any(CancelCommand.class));
        Mockito.doThrow(new CloudRuntimeException("Unable to resolve")).when(manager).routeToPeer(Mockito.any(), Mockito.any());
        CompletableFuture<Void> sender = CompletableFuture.runAsync(() ->
                Assert.assertThrows(OperationTimedoutException.class, () -> attache.send(request(THIS_SERVER, 100L), 60)));
        while (attache._transferRequests.isEmpty()) {
            Thread.sleep(10);
        }

        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        sender.get(10, TimeUnit.SECONDS);
        Mockito.verify(manager, Mockito.times(1)).routeToPeer(Mockito.any(), Mockito.any());
    }

    @Test
    public void otherServerIsToldWhenItsCommandCannotBeForwarded() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Request> told = new ArrayList<>();
        List<Long> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> told.add(Request.parse(invocation.getArgument(1))))
                .when(manager).routeToPeer(Mockito.eq(Long.toString(OTHER_SERVER)), Mockito.any());
        Mockito.doAnswer(invocation -> {
            long seq = Request.getSequence(invocation.getArgument(1));
            return seq != 200L && routed.add(seq);
        }).when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        attache.send(request(OTHER_SERVER, 200L), null);
        attache.send(request(THIS_SERVER, 100L), null);

        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        Assert.assertEquals(1, told.size());
        Assert.assertTrue(told.get(0).isControl());
        Assert.assertEquals(200L, ((CancelCommand)told.get(0).getCommands()[0]).getSequence());
        Assert.assertEquals(List.of(100L), routed);
    }

    @Test
    public void newOwnerIsToldWhenTheSenderOfAForwardedCommandGivesUp() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Request> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> routed.add(Request.parse(invocation.getArgument(1))))
                .when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        attache.send(request(THIS_SERVER, 100L), new SynchronousListener(null));
        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);

        attache.cancel(100L);

        Assert.assertEquals(2, routed.size());
        Assert.assertEquals(100L, routed.get(0).getSequence());
        Assert.assertTrue(routed.get(1).isControl());
        Assert.assertEquals(100L, ((CancelCommand)routed.get(1).getCommands()[0]).getSequence());
    }

    @Test
    public void newOwnerIsToldWhenAnotherServerGivesUpOnAForwardedCommand() throws Exception {
        ClusteredAgentAttache attache = attacheWhoseTransferCanFinish();
        List<Request> routed = new ArrayList<>();
        Mockito.doAnswer(invocation -> routed.add(Request.parse(invocation.getArgument(1))))
                .when(manager).routeToPeer(Mockito.eq(Long.toString(NEW_OWNER)), Mockito.any());
        attache.send(request(OTHER_SERVER, 200L), null);
        manager.finishRebalance(HOST_ID, NEW_OWNER, Event.RebalanceCompleted);
        Mockito.doReturn(Long.toString(NEW_OWNER)).when(manager).findPeer(HOST_ID);

        Request cancel = new Request(HOST_ID, OTHER_SERVER, new CancelCommand(200L, "Timed Out"), true);
        cancel.setControl(true);
        manager.new ClusteredAgentHandler(Task.Type.DATA, Mockito.mock(Link.class), cancel.getBytes()).call();

        Assert.assertEquals(2, routed.size());
        Assert.assertEquals(200L, routed.get(0).getSequence());
        Assert.assertTrue(routed.get(1).isControl());
        Assert.assertEquals(200L, ((CancelCommand)routed.get(1).getCommands()[0]).getSequence());
    }
}
