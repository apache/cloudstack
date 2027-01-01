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
package org.apache.cloudstack.framework.jobs.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import com.google.gson.Gson;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/** Runs without an OpenTelemetry SDK: span contexts are built by hand. */
public class JobTraceContextTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";
    private static final String OTHER_TRACE_ID = "d75597dcda4f6e7b9c1a2b3c4d5e6f70";
    private static final String OTHER_SPAN_ID = "aabbccddeeff0011";

    @Before
    public void setUp() {
        LogContext.unregister();
    }

    @After
    public void tearDown() {
        LogContext.unregister();
    }

    @SuppressWarnings("MustBeClosedChecker") // the caller closes the Scope
    private static Scope activate(String traceId, String spanId, TraceFlags flags) {
        return Context.root()
                .with(Span.wrap(SpanContext.create(traceId, spanId, flags, TraceState.getDefault())))
                .makeCurrent();
    }

    /** Context JSON as {@link JobTraceContext#capture} stores it when the given span submitted the job. */
    private static String storedContext(String traceId, String spanId) {
        Map<String, String> ctx = new HashMap<>();
        Context parent = Context.root().with(Span.wrap(SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault())));
        W3CTraceContextPropagator.getInstance().inject(parent, ctx, Map::put);
        return new Gson().toJson(ctx);
    }

    private static String storedTraceId(String contextJson) {
        Context parent = JobTraceContext.extract(contextJson);
        return parent == null ? null : Span.fromContext(parent).getSpanContext().getTraceId();
    }

    private static AsyncJobVO job(String contextJson) {
        AsyncJobVO job = new AsyncJobVO();
        job.setCmd("org.apache.cloudstack.api.command.user.vm.DeployVMCmd");
        job.setContextJson(contextJson);
        return job;
    }

    @Test
    public void captureStoresLogContextAndSampledTraceContext() {
        LogContext.current().putContextParameter(LogContext.TRACEID_KEY, "request-trace");
        AsyncJobVO job = new AsyncJobVO();
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getSampled())) {
            JobTraceContext.capture(job);
        }

        Map<String, String> stored = JobTraceContext.parse(job.getContextJson());
        assertEquals("request-trace", stored.get(LogContext.TRACEID_KEY));
        assertEquals("00-" + TRACE_ID + "-" + SPAN_ID + "-01", stored.get(JobTraceContext.TRACEPARENT));

        SpanContext parent = Span.fromContext(JobTraceContext.extract(job.getContextJson())).getSpanContext();
        assertEquals(TRACE_ID, parent.getTraceId());
        assertEquals(SPAN_ID, parent.getSpanId());
        assertTrue(parent.isRemote());
    }

    @Test
    public void captureDoesNotStoreNonSampledTraceContext() {
        LogContext.current().putContextParameter(LogContext.TRACEID_KEY, "request-trace");
        AsyncJobVO job = new AsyncJobVO();
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getDefault())) {
            JobTraceContext.capture(job);
        }
        assertNull(JobTraceContext.parse(job.getContextJson()).get(JobTraceContext.TRACEPARENT));
        assertEquals("request-trace", JobTraceContext.parse(job.getContextJson()).get(LogContext.TRACEID_KEY));
    }

    @Test
    public void captureReplacesAStaleTraceContext() {
        AsyncJobVO job = job(storedContext(OTHER_TRACE_ID, OTHER_SPAN_ID));
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getSampled())) {
            JobTraceContext.capture(job);
        }
        assertEquals(TRACE_ID, storedTraceId(job.getContextJson()));

        AsyncJobVO notSampled = job(storedContext(OTHER_TRACE_ID, OTHER_SPAN_ID));
        JobTraceContext.capture(notSampled);
        assertNull("no current span: the stale parent must not survive", storedTraceId(notSampled.getContextJson()));
    }

    @Test
    public void captureDoesNotRegisterALogContextOnAThreadWithout() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = new Thread(() -> {
            JobTraceContext.capture(new AsyncJobVO());
            assertNull(LogContext.currentIfPresent());
            assertNull(ThreadContext.get("logcontextid"));
        });
        t.setUncaughtExceptionHandler((th, e) -> failure.set(e));
        t.start();
        t.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    public void tracingKeysAreNotLogFields() {
        Map<String, String> ctx = JobTraceContext.parse(storedContext(TRACE_ID, SPAN_ID));
        ctx.put(JobTraceContext.TRACESTATE, "k=v");
        ctx.put(LogContext.TRACEID_KEY, "request-trace");
        JobTraceContext.removeTracingKeys(ctx);
        Map<String, String> expected = new HashMap<>();
        expected.put(LogContext.TRACEID_KEY, "request-trace");
        assertEquals(expected, ctx);
        JobTraceContext.removeTracingKeys(null);
    }

    @Test
    public void jobSpanParentIsTheStoredContextNotTheExecutingThread() {
        // no SDK: the API's no-op tracer propagates the parent's span context, which shows which parent was used
        AsyncJobVO stored = job(storedContext(TRACE_ID, SPAN_ID));
        AsyncJobVO none = job(null);
        try (Scope ignored = activate(OTHER_TRACE_ID, OTHER_SPAN_ID, TraceFlags.getSampled())) {
            assertEquals(TRACE_ID, JobTraceContext.startJobSpanSafely(stored).getSpanContext().getTraceId());
            assertFalse("without a stored context the job span is a root, not a child of the dispatching thread",
                    JobTraceContext.startJobSpanSafely(none).getSpanContext().isValid());
        }
    }

    @Test
    public void startJobSpanSafelyNeverThrows() {
        AsyncJob job = Mockito.mock(AsyncJob.class);
        Mockito.when(job.getContextJson()).thenThrow(new RuntimeException("db down"));
        assertFalse(JobTraceContext.startJobSpanSafely(job).getSpanContext().isValid());
    }

    @Test
    public void endJobSpanRecordsAFailureAndAlwaysEndsTheSpan() {
        Span span = Mockito.mock(Span.class);
        Mockito.when(span.isRecording()).thenReturn(true);
        AsyncJobVO failed = new AsyncJobVO();
        failed.setStatus(JobInfo.Status.FAILED);
        failed.setResultCode(530);

        JobTraceContext.endJobSpan(span, () -> failed);
        Mockito.verify(span).setAttribute("cloudstack.job.status", "FAILED");
        Mockito.verify(span).setAttribute("cloudstack.job.result_code", 530L);
        Mockito.verify(span).setStatus(StatusCode.ERROR, "job failed, result code 530");
        Mockito.verify(span).end();

        Span broken = Mockito.mock(Span.class);
        Mockito.when(broken.isRecording()).thenReturn(true);
        JobTraceContext.endJobSpan(broken, () -> {
            throw new RuntimeException("db down");
        });
        Mockito.verify(broken).end();
    }

    @Test
    public void endJobSpanDoesNotReadTheJobForASpanThatIsNotRecording() {
        AtomicReference<Boolean> read = new AtomicReference<>(false);
        JobTraceContext.endJobSpan(Span.getInvalid(), () -> {
            read.set(true);
            return null;
        });
        assertFalse(read.get());
    }

    @Test
    public void detachedRunnableDoesNotSeeTheSubmittersSpan() {
        AtomicReference<SpanContext> seen = new AtomicReference<>();
        Runnable task = JobTraceContext.detached(() -> seen.set(Span.current().getSpanContext()));
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getSampled())) {
            task.run();
        }
        assertFalse(seen.get().isValid());
    }

    @Test
    public void nonRecordingJobSpanIsNotMadeCurrent() {
        // what the no-op tracer returns without the Java agent: valid, sampled ids, not recording
        Span noAgent = Span.wrap(SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
        try (Scope ignored = JobTraceContext.makeCurrentIfRecording(noAgent)) {
            assertFalse(Span.current().getSpanContext().isValid());
        }
    }

    @Test
    public void recordingJobSpanIsMadeCurrent() {
        Span recording = Mockito.mock(Span.class, Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(true).when(recording).isRecording();
        Mockito.doReturn(SpanContext.getInvalid()).when(recording).getSpanContext();
        try (Scope ignored = JobTraceContext.makeCurrentIfRecording(recording)) {
            assertTrue(Span.current() == recording);
        }
    }

    @Test
    public void responseTraceIdIsTheStoredW3cTraceIdElseTheLogTraceId() {
        assertEquals(TRACE_ID, JobTraceContext.responseTraceIdOf(storedContext(TRACE_ID, SPAN_ID)));
        assertEquals("request-trace", JobTraceContext.responseTraceIdOf("{\"traceid\":\"request-trace\"}"));
        assertNull(JobTraceContext.responseTraceIdOf(null));
    }
}
