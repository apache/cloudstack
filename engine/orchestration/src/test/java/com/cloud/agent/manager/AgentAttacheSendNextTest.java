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

import java.util.List;
import java.util.stream.Collectors;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import com.cloud.agent.transport.Request;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.host.Status;
import com.cloud.hypervisor.Hypervisor;

public class AgentAttacheSendNextTest {

    private static final long THIS_SERVER = 10L;
    private static final long OTHER_SERVER = 20L;

    /**
     * Minimal concrete AgentAttache: send() fails for one designated sequence and succeeds otherwise,
     * recording the sequence that was actually dispatched.
     */
    static class TestAgentAttache extends AgentAttache {
        Long sentSeq;
        final long failSeq;

        TestAgentAttache(long failSeq) {
            super(null, 1L, "uuid-1", "host-1", Hypervisor.HypervisorType.KVM, false);
            this.failSeq = failSeq;
        }

        @Override
        public void send(Request req) throws AgentUnavailableException {
            if (req.getSequence() == failSeq) {
                throw new AgentUnavailableException("simulated transient link failure", _id);
            }
            sentSeq = req.getSequence();
        }

        @Override
        public void disconnect(Status state) {
        }

        @Override
        protected boolean isClosed() {
            return false;
        }
    }

    private static Request request(long managementServerId, long seq) {
        Request request = Mockito.mock(Request.class);
        Mockito.when(request.getManagementServerId()).thenReturn(managementServerId);
        Mockito.when(request.getSequence()).thenReturn(seq);
        return request;
    }

    private static List<Long> queuedSequences(Request... requests) {
        TestAgentAttache attache = new TestAgentAttache(-1L);
        for (Request request : requests) {
            attache.addRequest(request);
        }
        return attache._requests.stream().map(Request::getSequence).collect(Collectors.toList());
    }

    @Test
    public void queuedCommandsAreSentInTheOrderTheyCameIn() {
        // sequences of different management servers are unrelated, so the later command can have the lower one
        TestAgentAttache attache = new TestAgentAttache(-1L);
        attache._currentSequence = 1L;
        attache.addRequest(request(OTHER_SERVER, 200L));
        attache.addRequest(request(THIS_SERVER, 100L));

        attache.sendNext(1L);
        Assert.assertEquals("the command that waited longest goes first", Long.valueOf(200L), attache.sentSeq);
        attache.sendNext(200L);
        Assert.assertEquals(Long.valueOf(100L), attache.sentSeq);
    }

    @Test
    public void commandsOfOneServerAreSentInTheOrderItNumberedThem() {
        Assert.assertEquals(List.of(200L, 100L, 201L, 202L), queuedSequences(request(OTHER_SERVER, 200L), request(THIS_SERVER, 100L),
                request(OTHER_SERVER, 202L), request(OTHER_SERVER, 201L)));
    }

    @Test
    public void commandSentAfterARestartDoesNotOvertakeEarlierOnes() {
        long beforeRestart = (700L << 48) + 1;
        long afterRestart = (3L << 48) + 1;

        Assert.assertEquals(List.of(beforeRestart, afterRestart),
                queuedSequences(request(OTHER_SERVER, beforeRestart), request(OTHER_SERVER, afterRestart)));
    }

    @Test
    public void commandsOfTwoServersWithTheSameSequenceBothWait() {
        Assert.assertEquals(List.of(100L, 100L), queuedSequences(request(OTHER_SERVER, 100L), request(THIS_SERVER, 100L)));
    }

    @Test
    public void cancelledCommandIsTakenOutOfTheQueue() {
        TestAgentAttache attache = new TestAgentAttache(-1L);
        attache._currentSequence = 1L;
        attache.addRequest(request(OTHER_SERVER, 200L));
        attache.addRequest(request(THIS_SERVER, 100L));
        attache.addRequest(request(OTHER_SERVER, 300L));

        attache.cancel(100L);

        Assert.assertEquals(2, attache._requests.size());
        attache.sendNext(1L);
        Assert.assertEquals(Long.valueOf(200L), attache.sentSeq);
        attache.sendNext(200L);
        Assert.assertEquals(Long.valueOf(300L), attache.sentSeq);
    }

    @Test
    public void sendNextAdvancesPastAFailedCommandToTheNextQueued() {
        long failSeq = 100L;
        long goodSeq = 200L;

        Request failing = Mockito.mock(Request.class);
        Mockito.when(failing.getSequence()).thenReturn(failSeq);
        Request good = Mockito.mock(Request.class);
        Mockito.when(good.getSequence()).thenReturn(goodSeq);

        TestAgentAttache attache = new TestAgentAttache(failSeq);
        attache._requests.add(failing);
        attache._requests.add(good);

        attache.sendNext(1L);

        // A command whose send() failed (and was cancelled) must NOT become _currentSequence: no answer
        // will ever arrive for it, so every later in-sequence command to this host would queue behind it
        // and time out. sendNext must move on and dispatch the next queued command instead.
        Assert.assertEquals("the next queued command should have been dispatched", Long.valueOf(goodSeq), attache.sentSeq);
        Assert.assertEquals("current sequence must be the successfully sent command, not the failed one",
                Long.valueOf(goodSeq), attache._currentSequence);
        Assert.assertTrue("the request queue should be drained", attache._requests.isEmpty());
    }
}
