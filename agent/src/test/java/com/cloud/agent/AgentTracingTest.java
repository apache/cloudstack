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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicReference;

import javax.naming.ConfigurationException;

import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckHealthCommand;
import com.cloud.agent.api.Command;
import com.cloud.agent.transport.Request;
import com.cloud.resource.ServerResource;
import com.cloud.utils.nio.Link;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

@RunWith(MockitoJUnitRunner.class)
public class AgentTracingTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String PARENT_SPAN_ID = "b7ad6b7169203331";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-01";

    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private Agent agent;
    private ServerResource serverResource;

    @Before
    public void setUp() throws ConfigurationException {
        AgentShell shell = mock(AgentShell.class);
        serverResource = mock(ServerResource.class);
        doReturn(true).when(serverResource).configure(any(), any());
        doReturn(1).when(shell).getWorkers();
        doReturn(1).when(shell).getPingRetries();
        agent = new Agent(shell, 1, serverResource);
    }

    @After
    public void tearDown() {
        ThreadContext.clearMap();
    }

    /** Sends cmd through processRequest the way the management server's commands arrive; returns the span current during execution. */
    private Span process(Command cmd, Answer answer) throws Exception {
        AtomicReference<Span> current = new AtomicReference<>();
        when(serverResource.executeRequest(any())).thenAnswer(invocation -> {
            current.set(Span.current());
            return answer;
        });
        agent.processRequest(Request.parse(new Request(1L, 1L, cmd, true).getBytes()), mock(Link.class));
        return current.get();
    }

    private static Command traced(String traceparent) {
        Command cmd = new CheckHealthCommand();
        cmd.setContextParam("traceparent", traceparent);
        return cmd;
    }

    private SpanData only() {
        assertEquals(1, otel.getSpans().size());
        return otel.getSpans().get(0);
    }

    @Test
    public void commandSentInsideATraceIsAnAgentExecSpanOfThatTrace() throws Exception {
        Command cmd = traced(TRACEPARENT);
        Span current = process(cmd, new Answer(cmd));

        SpanData span = only();
        assertEquals("agent.exec.CheckHealthCommand", span.getName());
        assertEquals(SpanKind.SERVER, span.getKind());
        assertEquals(TRACE_ID, span.getTraceId());
        assertEquals(PARENT_SPAN_ID, span.getParentSpanId());
        assertTrue(span.getParentSpanContext().isRemote());
        assertEquals("the resource runs under the span, so its own spans join the trace", span.getSpanContext(), current.getSpanContext());
        assertTrue("the span name holds the command, no attribute repeats it", span.getAttributes().isEmpty());
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
        assertFalse("the context is restored after the command", Span.current().getSpanContext().isValid());
    }

    @Test
    public void commandWithoutATraceContextGetsNoSpan() throws Exception {
        Command cmd = new CheckHealthCommand();
        Span current = process(cmd, new Answer(cmd));
        assertTrue(otel.getSpans().isEmpty());
        assertFalse(current.getSpanContext().isValid());
    }

    @Test
    public void malformedTraceContextIsIgnoredAndTheCommandRuns() throws Exception {
        Command cmd = traced("00-not-a-trace-context");
        Span current = process(cmd, new Answer(cmd));
        assertTrue(otel.getSpans().isEmpty());
        assertFalse(current.getSpanContext().isValid());
    }

    @Test
    public void notSampledTraceIsNotRecordedOrMadeCurrent() throws Exception {
        Command cmd = traced("00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-00");
        Span current = process(cmd, new Answer(cmd));
        assertFalse(current.getSpanContext().isValid());
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void withoutTheJavaAgentNothingIsMadeCurrent() throws Exception {
        GlobalOpenTelemetry.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetry.noop());
        Command cmd = traced(TRACEPARENT);
        Span current = process(cmd, new Answer(cmd));
        assertFalse("the no-op API's span would carry the parent's ids into logs and scripts",
                current.getSpanContext().isValid());
    }

    @Test
    public void failedAnswerMarksTheSpanWithoutItsDetails() throws Exception {
        Command cmd = traced(TRACEPARENT);
        process(cmd, new Answer(cmd, false, "mount -o password=s3cr3t failed"));
        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("command failed", span.getStatus().getDescription());
        assertFalse(span.toString().contains("s3cr3t"));
    }

    @Test
    public void exceptionOfTheResourceEndsTheSpanAndIsAnsweredAsBefore() throws Exception {
        Command cmd = traced(TRACEPARENT);
        when(serverResource.executeRequest(any())).thenThrow(new IllegalStateException("key=s3cr3t"));
        Link link = mock(Link.class);

        agent.processRequest(Request.parse(new Request(1L, 1L, cmd, true).getBytes()), link);

        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals(IllegalStateException.class.getName(), span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertFalse(span.toString().contains("s3cr3t"));
        assertFalse(Span.current().getSpanContext().isValid());
    }
}
