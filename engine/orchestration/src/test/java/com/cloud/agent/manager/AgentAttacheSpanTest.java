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

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import com.cloud.agent.api.Command;
import com.cloud.agent.api.GetVmStatsCommand;
import com.cloud.agent.transport.Request;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;

public class AgentAttacheSpanTest {

    private final Tracer tracer = Mockito.mock(Tracer.class);
    private final SpanBuilder builder = Mockito.mock(SpanBuilder.class, Mockito.RETURNS_SELF);
    private final Span started = Mockito.mock(Span.class);

    private Request request() {
        Request req = Mockito.mock(Request.class);
        Mockito.when(req.getCommands()).thenReturn(new Command[] {Mockito.mock(GetVmStatsCommand.class)});
        return req;
    }

    @Test
    public void agentCallOutsideATraceGetsNoSpan() {
        Assert.assertNull(AgentAttache.startSpan(tracer, request(), 7L));
        Mockito.verifyNoInteractions(tracer);
    }

    @Test
    public void agentCallInsideATraceGetsAClientSpan() {
        Mockito.when(tracer.spanBuilder(Mockito.anyString())).thenReturn(builder);
        Mockito.when(builder.startSpan()).thenReturn(started);
        SpanContext parent = SpanContext.create("0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331",
                TraceFlags.getSampled(), TraceState.getDefault());
        try (Scope ignored = Span.wrap(parent).makeCurrent()) {
            Assert.assertSame(started, AgentAttache.startSpan(tracer, request(), 7L));
        }
        Mockito.verify(tracer).spanBuilder(Mockito.startsWith("agent.out."));
        Mockito.verify(builder).setSpanKind(SpanKind.CLIENT);
        Mockito.verify(builder).setAttribute("cloudstack.host.id", 7L);
    }
}
