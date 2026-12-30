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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.trace.TraceContextCarrier;
import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import com.google.gson.Gson;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;

public class JobTraceContextTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";
    private static final String OTHER_TRACE_ID = "d75597dcda4f6e7b9c1a2b3c4d5e6f70";
    private static final String OTHER_SPAN_ID = "aabbccddeeff0011";

    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    @Before
    public void setUp() {
        LogContext.unregister();
    }

    @After
    public void tearDown() {
        LogContext.unregister();
        JobTraceContext.takeErrorClassHint();
    }

    @SuppressWarnings("MustBeClosedChecker") // the caller closes the Scope
    private static Scope activate(String traceId, String spanId, TraceFlags flags) {
        return Context.root()
                .with(Span.wrap(SpanContext.create(traceId, spanId, flags, TraceState.getDefault())))
                .makeCurrent();
    }

    /** Context JSON as {@link JobTraceContext#capture} stores it when the given span submitted the job. */
    private static String storedContext(String traceId, String spanId) {
        return storedContext(traceId, spanId, 0);
    }

    private static String storedContext(String traceId, String spanId, long submittedMs) {
        Map<String, String> ctx = new HashMap<>();
        Context parent = Context.root().with(Span.wrap(SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault())));
        W3CTraceContextPropagator.getInstance().inject(parent, ctx, Map::put);
        if (submittedMs > 0) {
            ctx.put(JobTraceContext.SUBMIT_TIME_MS, String.valueOf(submittedMs));
        }
        return new Gson().toJson(ctx);
    }

    private SpanData span(String name) {
        return otel.getSpans().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow(AssertionError::new);
    }

    private static Span start(AsyncJob job, String mode) {
        Span span = JobTraceContext.startJobSpanSafely(job, () -> mode);
        span.end();
        return span;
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
    public void captureStoresLogContextSubmitTimeAndSampledTraceContext() {
        LogContext.current().putContextParameter(LogContext.TRACEID_KEY, "request-trace");
        AsyncJobVO job = new AsyncJobVO();
        long before = System.currentTimeMillis();
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getSampled())) {
            JobTraceContext.capture(job);
        }

        Map<String, String> stored = JobTraceContext.parse(job.getContextJson());
        assertEquals("request-trace", stored.get(LogContext.TRACEID_KEY));
        long submitted = Long.parseLong(stored.get(JobTraceContext.SUBMIT_TIME_MS));
        assertTrue(submitted >= before && submitted <= System.currentTimeMillis());
        assertEquals("00-" + TRACE_ID + "-" + SPAN_ID + "-01", stored.get(TraceContextCarrier.TRACEPARENT));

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
        assertNull(JobTraceContext.parse(job.getContextJson()).get(TraceContextCarrier.TRACEPARENT));
        assertEquals("request-trace", JobTraceContext.parse(job.getContextJson()).get(LogContext.TRACEID_KEY));
    }

    @Test
    public void captureReplacesAStaleTraceContext() {
        AsyncJobVO job = job(storedContext(OTHER_TRACE_ID, OTHER_SPAN_ID));
        try (Scope ignored = activate(TRACE_ID, SPAN_ID, TraceFlags.getSampled())) {
            JobTraceContext.capture(job);
        }
        assertEquals(TRACE_ID, storedTraceId(job.getContextJson()));
        assertTrue(JobTraceContext.submittedAtMs(job) > 1L);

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
        ctx.put(TraceContextCarrier.TRACESTATE, "k=v");
        ctx.put(JobTraceContext.SUBMIT_TIME_MS, "1000");
        ctx.put(LogContext.TRACEID_KEY, "request-trace");
        JobTraceContext.removeTracingKeys(ctx);
        Map<String, String> expected = new HashMap<>();
        expected.put(LogContext.TRACEID_KEY, "request-trace");
        assertEquals(expected, ctx);
        JobTraceContext.removeTracingKeys(null);
    }

    @Test
    public void aSubmitTimeThatIsNotALongFallsBackToCreated() {
        AsyncJobVO job = new AsyncJobVO();
        job.setCreated(new Date(1_000_000L));
        job.setContextJson("{\"queuedms\":\"99999999999999999999\"}");
        assertEquals("an overflowing value must not throw into the job", 1_000_000L, JobTraceContext.submittedAtMs(job));
        job.setContextJson("{\"queuedms\":\"12x\"}");
        assertEquals(1_000_000L, JobTraceContext.submittedAtMs(job));
    }

    @Test
    public void submitTimePrefersTheMillisecondValueOverCreated() {
        AsyncJobVO job = new AsyncJobVO();
        assertEquals(-1L, JobTraceContext.submittedAtMs(job));
        job.setCreated(new Date(1_000_000L));
        assertEquals(1_000_000L, JobTraceContext.submittedAtMs(job));
        job.setContextJson("{\"queuedms\":\"1000789\",\"logcontextid\":\"abc\"}");
        assertEquals(1_000_789L, JobTraceContext.submittedAtMs(job));
    }

    @Test
    public void jobSpanParentIsTheStoredContextNotTheExecutingThread() {
        AsyncJobVO stored = job(storedContext(TRACE_ID, SPAN_ID));
        AsyncJobVO none = job(null);
        try (Scope ignored = activate(OTHER_TRACE_ID, OTHER_SPAN_ID, TraceFlags.getSampled())) {
            assertEquals(TRACE_ID, start(stored, "parent").getSpanContext().getTraceId());
            assertNotEquals("without a stored context the job span is a root, not a child of the dispatching thread",
                    OTHER_TRACE_ID, start(none, "parent").getSpanContext().getTraceId());
        }
        for (SpanData span : otel.getSpans()) {
            assertNotEquals(OTHER_SPAN_ID, span.getParentSpanId());
        }
    }

    @Test
    public void queueWaitIsASiblingThatStartsAtSubmitTime() {
        long submitted = System.currentTimeMillis() - 5_000;
        start(job(storedContext(TRACE_ID, SPAN_ID, submitted)), "parent");

        SpanData job = span("job.execute DeployVMCmd");
        SpanData queueWait = span("job.queue_wait");
        assertEquals(SPAN_ID, job.getParentSpanId());
        assertEquals("sibling of the job span, so it does not start before its parent", SPAN_ID, queueWait.getParentSpanId());
        assertEquals(TimeUnit.MILLISECONDS.toNanos(submitted), queueWait.getStartEpochNanos());
        assertEquals(job.getStartEpochNanos(), queueWait.getEndEpochNanos());
        assertTrue(job.getAttributes().get(AttributeKey.longKey("cloudstack.job.queue_wait_ms")) >= 5_000);
        assertEquals(false, job.getAttributes().get(AttributeKey.booleanKey("cloudstack.job.wakeup")));
    }

    @Test
    public void noQueueWaitSpanWithoutParentForFutureSubmitTimeOrOnWakeup() {
        start(job("{\"queuedms\":\"1000\"}"), "parent");
        start(job(storedContext(TRACE_ID, SPAN_ID, System.currentTimeMillis() + 60_000)), "parent");
        AsyncJobVO wakeup = job(storedContext(TRACE_ID, SPAN_ID, 1000L));
        wakeup.setPendingSignals(AsyncJob.Constants.SIGNAL_MASK_WAKEUP);
        assertTrue(JobTraceContext.isWakeupRun(wakeup));
        start(wakeup, "parent");

        assertEquals(3, otel.getSpans().size());
        assertTrue(otel.getSpans().stream().allMatch(s -> s.getName().startsWith("job.execute")));
        assertFalse(JobTraceContext.isWakeupRun(new AsyncJobVO()));
    }

    @Test
    public void linkModeStartsANewTraceLinkedToTheSubmitter() {
        start(job(storedContext(TRACE_ID, SPAN_ID, System.currentTimeMillis() - 5_000)), " LINK ");

        assertEquals(1, otel.getSpans().size());
        SpanData job = otel.getSpans().get(0);
        assertFalse(job.getParentSpanContext().isValid());
        assertNotEquals(TRACE_ID, job.getTraceId());
        List<LinkData> links = job.getLinks();
        assertEquals(1, links.size());
        assertEquals(TRACE_ID, links.get(0).getSpanContext().getTraceId());
        assertEquals(SPAN_ID, links.get(0).getSpanContext().getSpanId());
        assertTrue("the wait stays available as an attribute",
                job.getAttributes().get(AttributeKey.longKey("cloudstack.job.queue_wait_ms")) >= 5_000);
    }

    @Test
    public void parentModeAndUnknownModesKeepTheSubmitterAsParent() {
        for (String mode : new String[] {"parent", "", null, "something"}) {
            start(job(storedContext(TRACE_ID, SPAN_ID)), mode);
        }
        assertEquals(4, otel.getSpans().size());
        for (SpanData span : otel.getSpans()) {
            assertEquals(SPAN_ID, span.getParentSpanId());
            assertTrue(span.getLinks().isEmpty());
        }
    }

    @Test
    public void theModeIsOnlyReadForJobsWithAStoredContext() {
        AtomicReference<Boolean> read = new AtomicReference<>(false);
        JobTraceContext.startJobSpanSafely(job(null), () -> {
            read.set(true);
            return "link";
        }).end();
        assertFalse(read.get());
        assertTrue(otel.getSpans().get(0).getLinks().isEmpty());
    }

    @Test
    public void aModeThatCannotBeReadDoesNotStopTheJob() {
        Span span = JobTraceContext.startJobSpanSafely(job(storedContext(TRACE_ID, SPAN_ID)), () -> {
            throw new RuntimeException("db down");
        });
        assertFalse(span.getSpanContext().isValid());
    }

    @Test
    public void startJobSpanSafelyNeverThrows() {
        AsyncJob job = Mockito.mock(AsyncJob.class);
        Mockito.when(job.getContextJson()).thenThrow(new RuntimeException("db down"));
        assertFalse(JobTraceContext.startJobSpanSafely(job, () -> "parent").getSpanContext().isValid());
    }

    @Test
    public void aCancelledJobIsAFailedSpanInTheSubmittersTrace() {
        JobTraceContext.recordCancelled(job(storedContext(TRACE_ID, SPAN_ID, 1000L)), "restart");
        JobTraceContext.recordCancelled(job("not json"), "restart");
        JobTraceContext.recordCancelled(job(null), "restart");

        assertEquals(1, otel.getSpans().size());
        SpanData cancelled = span("job.cancelled DeployVMCmd");
        assertEquals(SPAN_ID, cancelled.getParentSpanId());
        assertEquals(StatusCode.ERROR, cancelled.getStatus().getStatusCode());
        assertEquals("restart", cancelled.getAttributes().get(AttributeKey.stringKey("cloudstack.job.cancel_reason")));
    }

    private static final AsyncJobMetrics NO_METRICS = new AsyncJobMetrics(MeterProvider.noop());

    private static AsyncJobVO failedJob(int resultCode) {
        AsyncJobVO failed = new AsyncJobVO();
        failed.setStatus(JobInfo.Status.FAILED);
        failed.setResultCode(resultCode);
        return failed;
    }

    private static Span recordingSpan() {
        Span span = Mockito.mock(Span.class);
        Mockito.when(span.isRecording()).thenReturn(true);
        return span;
    }

    @Test
    public void jobFinishedRecordsAFailureWithItsErrorClass() {
        Span span = recordingSpan();
        JobTraceContext.jobFinished(span, job(null), () -> failedJob(530), System.nanoTime(), NO_METRICS);
        Mockito.verify(span).setAttribute("cloudstack.job.status", "FAILED");
        Mockito.verify(span).setAttribute("cloudstack.job.result_code", 530L);
        Mockito.verify(span).setAttribute(AsyncJobMetrics.JOB_ERROR_CLASS, JobTraceContext.SERVER);
        Mockito.verify(span).setStatus(StatusCode.ERROR, "job failed, result code 530");
        Mockito.verify(span, Mockito.never()).end();
    }

    @Test
    public void aSucceededJobHasNoErrorClass() {
        Span span = recordingSpan();
        AsyncJobVO succeeded = new AsyncJobVO();
        succeeded.setStatus(JobInfo.Status.SUCCEEDED);

        JobTraceContext.jobFinished(span, job(null), () -> succeeded, System.nanoTime(), NO_METRICS);
        Mockito.verify(span).setAttribute("cloudstack.job.status", "SUCCEEDED");
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.eq(AsyncJobMetrics.JOB_ERROR_CLASS), Mockito.any());
        Mockito.verify(span, Mockito.never()).setStatus(Mockito.any(), Mockito.anyString());
    }

    @Test
    public void aJobThatCannotBeReadAgainDoesNotFailTheRun() {
        JobTraceContext.jobFinished(recordingSpan(), job(null), () -> {
            throw new RuntimeException("db down");
        }, System.nanoTime(), NO_METRICS);
    }

    @Test
    public void jobFinishedDoesNotReadTheJobWhenNeitherTracingNorMetricsNeedIt() {
        AtomicReference<Boolean> read = new AtomicReference<>(false);
        JobTraceContext.jobFinished(Span.getInvalid(), job(null), () -> {
            read.set(true);
            return null;
        }, System.nanoTime(), NO_METRICS);
        assertFalse(read.get());
    }

    @Test
    public void jobFinishedRecordsTheDurationForAJobThatIsNotTraced() {
        AsyncJobMetrics metrics = Mockito.mock(AsyncJobMetrics.class);
        Mockito.when(metrics.isEnabled()).thenReturn(true);
        AsyncJobVO failed = failedJob(431);
        long start = System.nanoTime() - TimeUnit.SECONDS.toNanos(2);

        JobTraceContext.jobFinished(Span.getInvalid(), job(null), () -> failed, start, metrics);

        ArgumentCaptor<Long> nanos = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(metrics).recordDuration(Mockito.any(), Mockito.same(failed), Mockito.eq(JobTraceContext.CLIENT), nanos.capture());
        assertTrue(nanos.getValue() >= TimeUnit.SECONDS.toNanos(2));
    }

    @Test
    public void jobStartedRecordsTheQueueWaitOnlyWithMetricsEnabled() {
        AsyncJobMetrics metrics = Mockito.mock(AsyncJobMetrics.class);
        AsyncJobVO job = job("{\"queuedms\":\"" + (System.currentTimeMillis() - 3_000) + "\"}");

        JobTraceContext.jobStarted(job, metrics);
        Mockito.verify(metrics, Mockito.never()).recordQueueWait(Mockito.any(), Mockito.anyLong());

        Mockito.when(metrics.isEnabled()).thenReturn(true);
        JobTraceContext.jobStarted(job, metrics);
        ArgumentCaptor<Long> waitMs = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(metrics).recordQueueWait(Mockito.same(job), waitMs.capture());
        assertTrue(waitMs.getValue() >= 3_000);
    }

    @Test
    public void queueWaitIsUnknownForWakeupRunsMissingOrFutureSubmitTimes() {
        assertEquals(2_000L, JobTraceContext.queueWaitMs(job("{\"queuedms\":\"1000\"}"), 3_000L));
        assertEquals(-1L, JobTraceContext.queueWaitMs(job("{\"queuedms\":\"5000\"}"), 3_000L));
        assertEquals(-1L, JobTraceContext.queueWaitMs(job(null), 3_000L));
        AsyncJobVO wakeup = job("{\"queuedms\":\"1000\"}");
        wakeup.setPendingSignals(AsyncJob.Constants.SIGNAL_MASK_WAKEUP);
        assertEquals(-1L, JobTraceContext.queueWaitMs(wakeup, 3_000L));
    }

    @Test
    public void errorClassFollowsTheApiErrorCode() {
        for (int code : new int[] {400, 401, 405, 429, 430, 431, 432, 511, 531, 532, 536, 537}) {
            assertEquals("code " + code, JobTraceContext.CLIENT, JobTraceContext.errorClass(code));
        }
        for (int code : new int[] {0, 500, 503, 530, 533, 534, 535}) {
            assertEquals("code " + code, JobTraceContext.SERVER, JobTraceContext.errorClass(code));
        }
    }

    @Test
    public void aCallerErrorHintTurnsAGenericInternalErrorIntoAClientError() {
        Span span = recordingSpan();
        long start = JobTraceContext.jobStarted(job(null), NO_METRICS);
        JobTraceContext.hintErrorClass(JobTraceContext.CLIENT);

        JobTraceContext.jobFinished(span, job(null), () -> failedJob(530), start, NO_METRICS);

        Mockito.verify(span).setAttribute(AsyncJobMetrics.JOB_ERROR_CLASS, JobTraceContext.CLIENT);
        assertNull("the hint is cleared at the end of the run", JobTraceContext.takeErrorClassHint());
    }

    @Test
    public void theHintOfAPreviousJobOnThePooledThreadIsIgnored() {
        JobTraceContext.hintErrorClass(JobTraceContext.CLIENT);
        Span span = recordingSpan();

        long start = JobTraceContext.jobStarted(job(null), NO_METRICS);
        JobTraceContext.jobFinished(span, job(null), () -> failedJob(530), start, NO_METRICS);

        Mockito.verify(span).setAttribute(AsyncJobMetrics.JOB_ERROR_CLASS, JobTraceContext.SERVER);
    }

    @Test
    public void theHintIsClearedOnEveryPathOfTheEndOfARun() {
        JobTraceContext.hintErrorClass(JobTraceContext.CLIENT);
        JobTraceContext.jobFinished(Span.getInvalid(), job(null), () -> failedJob(530), System.nanoTime(), NO_METRICS);
        assertNull("untraced and without metrics", JobTraceContext.takeErrorClassHint());

        Span span = recordingSpan();
        JobTraceContext.hintErrorClass(JobTraceContext.CLIENT);
        JobTraceContext.jobFinished(span, job(null), () -> {
            throw new RuntimeException("db down");
        }, System.nanoTime(), NO_METRICS);
        assertNull("the job cannot be read again", JobTraceContext.takeErrorClassHint());

        JobTraceContext.hintErrorClass(JobTraceContext.CLIENT);
        AsyncJobVO succeeded = new AsyncJobVO();
        succeeded.setStatus(JobInfo.Status.SUCCEEDED);
        JobTraceContext.jobFinished(span, job(null), () -> succeeded, System.nanoTime(), NO_METRICS);
        assertNull("the job succeeded", JobTraceContext.takeErrorClassHint());
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.eq(AsyncJobMetrics.JOB_ERROR_CLASS), Mockito.any());
    }

    @Test
    public void aHintNeverTurnsACallerErrorIntoAServerError() {
        JobTraceContext.hintErrorClass(JobTraceContext.SERVER);
        assertNull("only the client hint is kept", JobTraceContext.takeErrorClassHint());
        JobTraceContext.hintErrorClass("anything");
        assertNull(JobTraceContext.takeErrorClassHint());
        assertEquals(JobTraceContext.CLIENT, JobTraceContext.errorClass(531, JobTraceContext.SERVER));
        assertEquals(JobTraceContext.CLIENT, JobTraceContext.errorClass(530, JobTraceContext.CLIENT));
        assertEquals(JobTraceContext.SERVER, JobTraceContext.errorClass(530, null));
        assertEquals(JobTraceContext.SERVER, JobTraceContext.errorClass(533, null));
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
