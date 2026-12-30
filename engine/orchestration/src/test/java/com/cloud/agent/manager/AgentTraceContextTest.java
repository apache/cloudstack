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

import java.util.Collections;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import com.cloud.agent.Listener;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.GetVmStatsCommand;
import com.cloud.agent.api.MaintainCommand;
import com.cloud.agent.transport.Request;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;

public class AgentTraceContextTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";
    private static final String CURRENT = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";
    private static final String STALE = "00-11111111111111111111111111111111-2222222222222222-01";

    private final AgentManagerImpl mgr = Mockito.spy(new AgentManagerImpl());
    private final ClusteredAgentAttache forwardingAttache = Mockito.mock(ClusteredAgentAttache.class);
    private final Listener listener = Mockito.mock(Listener.class);

    @Before
    public void setUp() throws Exception {
        Mockito.doReturn(forwardingAttache).when(mgr).getAttache(1L);
        Mockito.when(forwardingAttache.getName()).thenReturn("kvm-on-the-peer");
        Mockito.when(forwardingAttache.getNextSequence()).thenReturn(5L);
    }

    @SuppressWarnings("MustBeClosedChecker") // every caller closes it with try-with-resources
    private static Scope inSampledTrace() {
        return Span.wrap(SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault())).makeCurrent();
    }

    /** What the peer management server and the agent receive: the request as serialized by the attache. */
    private Command sentAsync(Command cmd) throws Exception {
        mgr.send(1L, new Commands(cmd), listener);
        ArgumentCaptor<Request> sent = ArgumentCaptor.forClass(Request.class);
        Mockito.verify(forwardingAttache).send(sent.capture(), Mockito.eq(listener));
        return Request.parse(sent.getValue().getBytes()).getCommands()[0];
    }

    @Test
    public void asyncSendForwardedToThePeerCarriesTheCallersTrace() throws Exception {
        Command received;
        try (Scope ignored = inSampledTrace()) {
            received = sentAsync(new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1"));
        }
        Assert.assertEquals(CURRENT, received.getContextParam("traceparent"));
    }

    @Test
    public void reusedCommandSentAsyncOutsideATraceDropsItsStaleContext() throws Exception {
        Command cmd = new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1");
        cmd.setContextParam("traceparent", STALE);
        cmd.setContextParam("tracestate", "k=v");
        Command received = sentAsync(cmd);
        Assert.assertNull(received.getContextParam("traceparent"));
        Assert.assertNull(received.getContextParam("tracestate"));
    }

    @Test
    public void reusedCommandSentAsyncInAnotherTraceCarriesTheNewTrace() throws Exception {
        Command cmd = new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1");
        cmd.setContextParam("traceparent", STALE);
        Command received;
        try (Scope ignored = inSampledTrace()) {
            received = sentAsync(cmd);
        }
        Assert.assertEquals(CURRENT, received.getContextParam("traceparent"));
    }

    @Test
    public void notSampledTraceIsNotCarried() throws Exception {
        Command received;
        try (Scope ignored = Span.wrap(SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault())).makeCurrent()) {
            received = sentAsync(new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1"));
        }
        Assert.assertNull(received.getContextParam("traceparent"));
    }

    @Test
    public void setTraceContextCoversEveryCommandOfTheRequest() {
        Command first = new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1");
        Command second = new MaintainCommand();
        second.setContextParam("traceparent", STALE);
        try (Scope ignored = inSampledTrace()) {
            AgentAttache.setTraceContext(new Command[] {first, null, second});
        }
        Assert.assertEquals(CURRENT, first.getContextParam("traceparent"));
        Assert.assertEquals(CURRENT, second.getContextParam("traceparent"));
        AgentAttache.setTraceContext(null);
    }

    @Test
    public void setTraceContextOutsideATraceClearsAndAddsNothing() {
        Command cmd = new GetVmStatsCommand(Collections.singletonList("i-2-3-VM"), "guid", "kvm1");
        cmd.setContextParam("traceparent", STALE);
        cmd.setContextParam("logid", "abc");
        AgentAttache.setTraceContext(new Command[] {cmd});
        Assert.assertNull(cmd.getContextParam("traceparent"));
        Assert.assertEquals("abc", cmd.getContextParam("logid"));
    }
}
