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

import java.util.Map;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * A span that only exists inside a recorded trace, for code that runs both as part of an operation and on its own
 * (scripts, agent commands, cluster messages). {@link #child} adds a span under the current span if that one records;
 * {@link #continueFrom} continues a context carried from another process ({@link TraceContextCarrier}).
 * Otherwise nothing is created or made current, so such code never starts a trace of its own. A span that does not
 * record (not sampled, or the no-op API without the Java agent) is never made current: it would hand its ids to the
 * log context and to child processes although nothing is exported.
 *
 * <pre>
 * try (TraceScope trace = TraceScope.child("kvm.start.domain")) {
 *     ...
 * }
 * </pre>
 */
public final class TraceScope implements AutoCloseable {
    static final String INSTRUMENTATION_NAME = "org.apache.cloudstack";
    private static final TraceScope NOOP = new TraceScope(Span.getInvalid(), Scope.noop());

    private final Span span;
    private final Scope scope;

    private TraceScope(Span span, Scope scope) {
        this.span = span;
        this.scope = scope;
    }

    /** A scope that records nothing. */
    public static TraceScope noop() {
        return NOOP;
    }

    /** Whether the current span is recording, i.e. the code runs inside a sampled trace of this process. */
    public static boolean inRecordedTrace() {
        return Span.current().isRecording();
    }

    public static TraceScope child(String name) {
        return child(name, SpanKind.INTERNAL);
    }

    public static TraceScope child(String name, SpanKind kind) {
        if (!inRecordedTrace()) {
            return NOOP;
        }
        return open(tracer().spanBuilder(name).setSpanKind(kind).startSpan());
    }

    /**
     * Continues the trace carried in {@code carrier} with a span named {@code name}. The carried context is the parent
     * even when the thread has a current span of its own (a pooled or long-running thread).
     */
    public static TraceScope continueFrom(Map<String, String> carrier, String name, SpanKind kind) {
        Context parent = TraceContextCarrier.extract(carrier);
        if (parent == null) {
            return NOOP;
        }
        return open(tracer().spanBuilder(name).setParent(parent).setSpanKind(kind).startSpan());
    }

    // The Scope is owned by the returned TraceScope and closed by its close(); callers close the TraceScope.
    @SuppressWarnings("MustBeClosedChecker")
    private static TraceScope open(Span span) {
        if (!span.isRecording()) {
            span.end();
            return NOOP;
        }
        return new TraceScope(span, span.makeCurrent());
    }

    private static Tracer tracer() {
        return GlobalOpenTelemetry.getTracer(INSTRUMENTATION_NAME);
    }

    public boolean isRecording() {
        return this != NOOP;
    }

    public TraceScope attr(String key, String value) {
        span.setAttribute(key, value);
        return this;
    }

    public TraceScope attr(String key, long value) {
        span.setAttribute(key, value);
        return this;
    }

    public TraceScope attr(String key, boolean value) {
        span.setAttribute(key, value);
        return this;
    }

    /** Marks the span as failed. {@code description} is exported: it must be a fixed text, never command output. */
    public TraceScope error(String description) {
        span.setStatus(StatusCode.ERROR, description);
        return this;
    }

    /**
     * Marks the span as failed by {@code t}, recording only the exception class ({@code error.type}): messages of command
     * failures can hold arguments and credentials. They stay in the log, under the same trace id.
     */
    public TraceScope error(Throwable t) {
        span.setAttribute("error.type", t.getClass().getName());
        span.setStatus(StatusCode.ERROR, t.getClass().getSimpleName());
        return this;
    }

    @Override
    public void close() {
        scope.close();
        span.end();
    }
}
