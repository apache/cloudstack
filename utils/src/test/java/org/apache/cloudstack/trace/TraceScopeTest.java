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
package org.apache.cloudstack.trace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

public class TraceScopeTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";
    private static final String PARENT = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";

    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private static Map<String, String> carrier(String traceparent) {
        return Collections.singletonMap(TraceContextCarrier.TRACEPARENT, traceparent);
    }

    private Span startParent() {
        return otel.getOpenTelemetry().getTracer("test").spanBuilder("parent").startSpan();
    }

    @Test
    public void noChildSpanWithoutARecordingParent() {
        TraceScope scope = TraceScope.child("script.exec x");
        assertSame(TraceScope.noop(), scope);
        assertFalse(scope.isRecording());
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void noChildSpanUnderANotSampledParent() {
        SpanContext notSampled = SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault());
        try (Scope ignored = Span.wrap(notSampled).makeCurrent()) {
            assertSame(TraceScope.noop(), TraceScope.child("x"));
        }
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void childSpanIsCurrentUntilClosed() {
        Span parent = startParent();
        Span child;
        try (Scope ignored = parent.makeCurrent()) {
            try (TraceScope scope = TraceScope.child("kvm.start.domain")) {
                child = Span.current();
                assertTrue(scope.isRecording());
                assertEquals("00-" + child.getSpanContext().getTraceId() + "-" + child.getSpanContext().getSpanId() + "-"
                        + child.getSpanContext().getTraceFlags().asHex(),
                        TraceContextCarrier.currentTraceparent());
                scope.attr("a", "b").attr("n", 3L).attr("f", true).attr("skipped", (String)null);
            }
            assertSame("closing restores the parent", parent, Span.current());
        }
        SpanData span = otel.getSpans().get(0);
        assertEquals("kvm.start.domain", span.getName());
        assertEquals(child.getSpanContext(), span.getSpanContext());
        assertEquals(parent.getSpanContext().getSpanId(), span.getParentSpanId());
        assertTrue(span.hasEnded());
        assertEquals("b", span.getAttributes().get(AttributeKey.stringKey("a")));
        assertEquals(Long.valueOf(3), span.getAttributes().get(AttributeKey.longKey("n")));
        assertEquals(true, span.getAttributes().get(AttributeKey.booleanKey("f")));
        assertEquals(3, span.getAttributes().size());
    }

    @Test
    public void continueFromUsesTheCarriedParentNotTheThreadsSpan() {
        Span threadSpan = startParent();
        try (Scope ignored = threadSpan.makeCurrent()) {
            try (TraceScope scope = TraceScope.continueFrom(carrier(PARENT), "agent.exec.StartCommand", SpanKind.SERVER)) {
                assertTrue(scope.isRecording());
                assertEquals(TRACE_ID, Span.current().getSpanContext().getTraceId());
            }
            assertSame(threadSpan, Span.current());
        }
        SpanData span = otel.getSpans().get(0);
        assertEquals(SPAN_ID, span.getParentSpanId());
        assertTrue(span.getParentSpanContext().isRemote());
        assertEquals(SpanKind.SERVER, span.getKind());
    }

    @Test
    public void continueFromWithoutAContextCreatesNothing() {
        assertSame(TraceScope.noop(), TraceScope.continueFrom(new HashMap<>(), "x", SpanKind.SERVER));
        assertSame(TraceScope.noop(), TraceScope.continueFrom(carrier("00-zz"), "x", SpanKind.SERVER));
        assertSame(TraceScope.noop(), TraceScope.continueFrom(carrier(null), "x", SpanKind.SERVER));
        assertSame(TraceScope.noop(), TraceScope.continueFrom(null, "x", SpanKind.SERVER));
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void notSampledCarriedContextIsNeverMadeCurrent() {
        try (TraceScope scope = TraceScope.continueFrom(carrier("00-" + TRACE_ID + "-" + SPAN_ID + "-00"), "x", SpanKind.SERVER)) {
            assertSame(TraceScope.noop(), scope);
            assertFalse(Span.current().getSpanContext().isValid());
        }
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void withoutTheJavaAgentNothingIsMadeCurrent() {
        // the no-op tracer returns a non-recording span that carries the parent's ids
        GlobalOpenTelemetry.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetry.noop());
        try (TraceScope scope = TraceScope.continueFrom(carrier(PARENT), "agent.exec.X", SpanKind.SERVER)) {
            assertSame(TraceScope.noop(), scope);
            assertFalse(Span.current().getSpanContext().isValid());
        }
    }

    @Test
    public void errorsRecordTheClassButNoMessage() {
        try (TraceScope scope = TraceScope.continueFrom(carrier(PARENT), "x", SpanKind.SERVER)) {
            scope.error(new IllegalArgumentException("password=secret"));
        }
        SpanData span = otel.getSpans().get(0);
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("IllegalArgumentException", span.getStatus().getDescription());
        assertEquals(IllegalArgumentException.class.getName(), span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertTrue(span.getEvents().isEmpty());
        assertFalse(span.toString().contains("secret"));
    }

    @Test
    public void noopScopeIgnoresEverything() {
        TraceScope scope = TraceScope.noop();
        scope.attr("a", "b").attr("n", 1L).attr("f", true).error("x").error(new RuntimeException());
        scope.close();
        scope.close();
        assertTrue(otel.getSpans().isEmpty());
    }
}
