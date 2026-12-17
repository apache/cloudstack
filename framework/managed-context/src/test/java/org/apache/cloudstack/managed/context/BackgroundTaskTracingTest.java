/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.cloudstack.managed.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

public class BackgroundTaskTracingTest {
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    @After
    public void tearDown() {
        BackgroundTaskTracing.setRatio(0d);
    }

    private static class ScannerTask {
    }

    /** The span context the body saw as current. */
    private static SpanContext runAndCapture(boolean longRunning, double ratio) {
        BackgroundTaskTracing.setRatio(ratio);
        AtomicReference<SpanContext> seen = new AtomicReference<>();
        BackgroundTaskTracing.run(ScannerTask.class, longRunning, () -> seen.set(Span.current().getSpanContext()));
        return seen.get();
    }

    @Test
    public void ratioIsANumberBetweenZeroAndOne() {
        assertEquals(0d, BackgroundTaskTracing.parseRatio(null), 0d);
        assertEquals(0d, BackgroundTaskTracing.parseRatio(" "), 0d);
        assertEquals(0.5d, BackgroundTaskTracing.parseRatio(" 0.5 "), 0d);
        assertEquals(1d, BackgroundTaskTracing.parseRatio("7"), 0d);
        assertEquals(0d, BackgroundTaskTracing.parseRatio("-1"), 0d);
        assertEquals(0d, BackgroundTaskTracing.parseRatio("NaN"), 0d);
        assertEquals(0d, BackgroundTaskTracing.parseRatio("one"), 0d);
    }

    @Test
    public void withoutTheJavaAgentNothingIsDoneAtAll() {
        GlobalOpenTelemetry.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetry.noop());
        assertFalse(runAndCapture(false, 1d).isValid());
    }

    @Test
    public void anIdleRunIsNotSampledByDefault() {
        SpanContext seen = runAndCapture(false, 0d);
        assertTrue(seen.isValid());
        assertFalse(seen.isSampled());
        assertTrue(otel.getSpans().isEmpty());
        assertFalse("the previous context is restored", Span.current().getSpanContext().isValid());
    }

    @Test
    public void eachUnsampledRunGetsItsOwnIds() {
        SpanContext first = runAndCapture(false, 0d);
        SpanContext second = runAndCapture(false, 0d);
        assertNotEquals(first.getTraceId(), second.getTraceId());
        assertNotEquals(first.getSpanId(), second.getSpanId());
    }

    @Test
    public void aSampledRunIsOneTaskRootSpan() {
        SpanContext seen = runAndCapture(false, 1d);

        SpanData span = otel.getSpans().get(0);
        assertEquals(span.getSpanContext(), seen);
        assertEquals("task BackgroundTaskTracingTest$ScannerTask", span.getName());
        assertFalse(span.getParentSpanContext().isValid());
        assertEquals(ScannerTask.class.getName(), span.getAttributes().get(AttributeKey.stringKey(BackgroundTaskTracing.TASK_ATTRIBUTE)));
        assertEquals(1d, span.getAttributes().get(AttributeKey.doubleKey(BackgroundTaskTracing.RATIO_ATTRIBUTE)), 0d);
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    public void aLongRunningLoopIsNeverASampledRoot() {
        SpanContext seen = runAndCapture(true, 1d);
        assertTrue(seen.isValid());
        assertFalse(seen.isSampled());
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void aRunInsideATraceIsLeftAlone() {
        for (TraceFlags flags : new TraceFlags[] {TraceFlags.getSampled(), TraceFlags.getDefault()}) {
            SpanContext parent = SpanContext.create(TRACE_ID, SPAN_ID, flags, TraceState.getDefault());
            try (Scope ignored = Span.wrap(parent).makeCurrent()) {
                assertSame(parent, runAndCapture(false, 1d));
            }
        }
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void theTasksExceptionPassesThroughAndIsRecordedOnTheTaskSpan() {
        BackgroundTaskTracing.setRatio(1d);
        IllegalStateException failure = new IllegalStateException("scanner failed");
        try {
            BackgroundTaskTracing.run(ScannerTask.class, false, () -> {
                throw failure;
            });
            fail("the task's exception must pass through");
        } catch (IllegalStateException e) {
            assertSame(failure, e);
        }
        SpanData span = otel.getSpans().get(0);
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals(1, span.getEvents().size());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    public void anErrorOfAnUnsampledRunPassesThroughAndTheContextIsRestored() {
        AssertionError failure = new AssertionError("boom");
        try {
            BackgroundTaskTracing.run(ScannerTask.class, false, () -> {
                throw failure;
            });
            fail("the task's error must pass through");
        } catch (AssertionError e) {
            assertSame(failure, e);
        }
        assertFalse(Span.current().getSpanContext().isValid());
    }

    private abstract static class CapturingRunnable extends ManagedContextRunnable {
        final AtomicReference<SpanContext> seen = new AtomicReference<>();

        @Override
        protected void runInContext() {
            seen.set(Span.current().getSpanContext());
        }
    }

    @Test
    public void managedContextRunnablesAreBackgroundTasks() {
        BackgroundTaskTracing.setRatio(1d);
        CapturingRunnable runnable = new CapturingRunnable() {
        };
        runnable.run();
        SpanData span = otel.getSpans().get(0);
        assertEquals(span.getSpanContext(), runnable.seen.get());
        assertEquals("task " + BackgroundTaskTracing.taskName(runnable.getClass()), span.getName());
    }

    @Test
    public void runnablesThatAreNotBackgroundTasksAreLeftAlone() {
        BackgroundTaskTracing.setRatio(1d);
        CapturingRunnable runnable = new CapturingRunnable() {
            @Override
            protected boolean isBackgroundTask() {
                return false;
            }
        };
        runnable.run();
        assertFalse(runnable.seen.get().isValid());
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void longRunningRunnablesAreNotSampled() {
        BackgroundTaskTracing.setRatio(1d);
        CapturingRunnable runnable = new CapturingRunnable() {
            @Override
            protected boolean isLongRunning() {
                return true;
            }
        };
        runnable.run();
        assertTrue(runnable.seen.get().isValid());
        assertFalse(runnable.seen.get().isSampled());
        assertTrue(otel.getSpans().isEmpty());
    }

    private static class StatsTimerTask extends ManagedContextTimerTask {
        final AtomicReference<SpanContext> seen = new AtomicReference<>();

        @Override
        protected void runInContext() {
            seen.set(Span.current().getSpanContext());
        }
    }

    @Test
    public void timerTasksAreNamedAfterTheTimerTaskClass() {
        BackgroundTaskTracing.setRatio(1d);
        StatsTimerTask task = new StatsTimerTask();
        task.run();
        assertEquals(otel.getSpans().get(0).getSpanContext(), task.seen.get());
        assertEquals("task BackgroundTaskTracingTest$StatsTimerTask", otel.getSpans().get(0).getName());
    }
}
