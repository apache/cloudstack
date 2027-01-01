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

import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.trace.TraceContextCarrier;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * Carries the W3C trace context across the async job boundary. Jobs run on whichever thread dispatches them,
 * so the submitter's context is stored in {@code async_job.context} and used as the explicit parent of the
 * job's {@code job.execute <Cmd>} span. Without the OpenTelemetry Java agent only the log context and the submit time are stored.
 */
public final class JobTraceContext {
    private static final Logger LOGGER = LogManager.getLogger(JobTraceContext.class);
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() { }.getType();
    private static final String INSTRUMENTATION = "org.apache.cloudstack.framework.jobs";

    /** {@code async.job.trace.mode}: the job span is a child of the span that submitted the job. */
    static final String MODE_PARENT = "parent";
    /** {@code async.job.trace.mode}: the job span starts a new trace, with a span link to the submitter. */
    static final String MODE_LINK = "link";

    /** Error class of a failed job caused by the caller. */
    public static final String CLIENT = "client";
    /** Error class of every other failed job. */
    public static final String SERVER = "server";

    private static final ThreadLocal<String> ERROR_CLASS_HINT = new ThreadLocal<>();

    /** Submit time in epoch milliseconds; {@code async_job.created} only has second resolution. */
    static final String SUBMIT_TIME_MS = "queuedms";

    private JobTraceContext() {
    }

    private static Tracer tracer() {
        return GlobalOpenTelemetry.getTracer(INSTRUMENTATION);
    }

    static Map<String, String> parse(String json) {
        if (StringUtils.isBlank(json)) {
            return new HashMap<>();
        }
        try {
            Map<String, String> m = new Gson().fromJson(json, MAP_TYPE);
            return m == null ? new HashMap<>() : m;
        } catch (JsonParseException e) {
            LOGGER.debug("Unparseable async job context, ignoring it: {}", json);
            return new HashMap<>();
        }
    }

    /** Removes the tracing keys, so they do not become log fields when the job's log context is restored. */
    static void removeTracingKeys(Map<String, String> context) {
        if (context != null) {
            context.remove(TraceContextCarrier.TRACEPARENT);
            context.remove(TraceContextCarrier.TRACESTATE);
            context.remove(SUBMIT_TIME_MS);
        }
    }

    /**
     * Called right before a job (API or VM work job) is persisted: stores the submitting thread's log context,
     * the submit time and, if the current span is sampled, its W3C trace context. Work jobs bypass AsyncJobDaoImpl.persist.
     */
    static void capture(AsyncJob job) {
        if (!(job instanceof AsyncJobVO)) {
            return;
        }
        try {
            AsyncJobVO vo = (AsyncJobVO) job;
            Map<String, String> ctx = parse(vo.getContextJson());
            // currentIfPresent: do not register a log context on a thread that has none
            LogContext logContext = LogContext.currentIfPresent();
            if (ctx.isEmpty() && logContext != null) {
                Map<String, String> logCtx = logContext.getContextParameters();
                if (logCtx != null) {
                    ctx.putAll(logCtx);
                }
            }
            removeTracingKeys(ctx);
            ctx.put(SUBMIT_TIME_MS, String.valueOf(System.currentTimeMillis()));
            TraceContextCarrier.injectCurrent(ctx);
            vo.setContextJson(new Gson().toJson(ctx));
        } catch (RuntimeException e) {
            LOGGER.debug("Unable to store the trace context of job {}: {}", job.getId(), e.toString());
        }
    }

    /**
     * Without the Java agent the no-op tracer returns a span carrying the stored parent's ids; made current,
     * it would put them on log lines and work jobs although nothing is traced.
     */
    @SuppressWarnings("MustBeClosedChecker") // the caller closes the Scope with try-with-resources
    static Scope makeCurrentIfRecording(Span span) {
        return span.isRecording() ? span.makeCurrent() : Scope.noop();
    }

    /** Parent context stored with the job, or {@code null} if none was stored. */
    static Context extract(String json) {
        return TraceContextCarrier.extract(parse(json));
    }

    /**
     * A job run again after a wakeup signal (it waited for joined jobs): its submit time is from the first run,
     * so it has no queue wait to report.
     */
    static boolean isWakeupRun(AsyncJob job) {
        return (job.getPendingSignals() & AsyncJob.Constants.SIGNAL_MASK_WAKEUP) != 0;
    }

    /** When the job was submitted (ms), from the stored context, else {@code created} (1 s resolution), else -1. */
    static long submittedAtMs(AsyncJob job) {
        long ms = NumberUtils.toLong(parse(job.getContextJson()).get(SUBMIT_TIME_MS), -1);
        if (ms > 0) {
            return ms;
        }
        return job.getCreated() == null ? -1 : job.getCreated().getTime();
    }

    /** Executors must not hand the submitting thread's context to a job: its parent comes from the stored context. */
    static Runnable detached(Runnable r) {
        return Context.root().wrap(r);
    }

    /**
     * Tracing must never stop a job: if the span cannot be started (stored context, {@code mode} setting) the job
     * runs untraced. {@code mode} ({@link #MODE_PARENT} or {@link #MODE_LINK}) is only read for a job with a stored context.
     */
    static Span startJobSpanSafely(AsyncJob job, Supplier<String> mode) {
        try {
            return startJobSpan(job, mode);
        } catch (RuntimeException e) {
            LOGGER.debug("Unable to start the span of job {}, running it untraced: {}", job.getId(), e.toString());
            return Span.getInvalid();
        }
    }

    static boolean isLinkMode(String mode) {
        return MODE_LINK.equalsIgnoreCase(StringUtils.trimToEmpty(mode));
    }

    /**
     * {@code job.execute <Cmd>} span whose parent is the stored context, never the executing thread's (in link mode a
     * new trace with a span link to it). With a stored parent and a known submit time not in the future (another
     * management server's clock), a {@code job.queue_wait} sibling span from submit to now is recorded.
     */
    static Span startJobSpan(AsyncJob job, Supplier<String> mode) {
        Tracer tracer = tracer();
        Context stored = extract(job.getContextJson());
        boolean link = stored != null && isLinkMode(mode.get());
        Context parent = link ? null : stored;
        String cmd = StringUtils.defaultString(job.getCmd());

        SpanBuilder builder = tracer.spanBuilder("job.execute " + shortName(cmd)).setSpanKind(SpanKind.INTERNAL);
        if (parent != null) {
            builder.setParent(parent);
        } else {
            builder.setNoParent();
        }
        if (link) {
            builder.addLink(Span.fromContext(stored).getSpanContext());
        }
        builder.setAttribute("cloudstack.job.id", job.getId());
        if (StringUtils.isNotBlank(job.getUuid())) {
            builder.setAttribute("cloudstack.job.uuid", job.getUuid());
        }
        builder.setAttribute("cloudstack.job.cmd", cmd);
        builder.setAttribute("cloudstack.job.dispatcher", StringUtils.defaultString(job.getDispatcher()));
        if (StringUtils.isNotBlank(job.getRelated())) {
            builder.setAttribute("cloudstack.job.related", job.getRelated());
        }
        boolean wakeup = isWakeupRun(job);
        builder.setAttribute("cloudstack.job.wakeup", wakeup);

        long now = System.currentTimeMillis();
        Span span = builder.setStartTimestamp(now, TimeUnit.MILLISECONDS).startSpan();

        long submittedMs = wakeup ? -1 : submittedAtMs(job);
        if (submittedMs > 0) {
            span.setAttribute("cloudstack.job.queue_wait_ms", Math.max(0, now - submittedMs));
            if (parent != null && submittedMs <= now) {
                tracer.spanBuilder("job.queue_wait")
                        .setParent(parent)
                        .setAttribute("cloudstack.job.id", job.getId())
                        .setStartTimestamp(submittedMs, TimeUnit.MILLISECONDS)
                        .startSpan()
                        .end(now, TimeUnit.MILLISECONDS);
            }
        }
        return span;
    }

    /** Simple class name of a job command, {@code unknown} if there is none. */
    private static String shortName(String cmd) {
        return StringUtils.defaultIfBlank(StringUtils.substringAfterLast(cmd, "."), StringUtils.defaultIfBlank(cmd, "unknown"));
    }

    /**
     * On the job thread, with the job span current, before the job runs: records the queue wait metric (so that it
     * carries the job's trace as exemplar). Returns the start of the execution, for {@link #jobFinished}.
     */
    static long jobStarted(AsyncJob job, AsyncJobMetrics metrics) {
        // executor threads are pooled: never inherit the hint of a job that ran on this thread before
        ERROR_CLASS_HINT.remove();
        if (metrics.isEnabled()) {
            metrics.recordQueueWait(job, queueWaitMs(job, System.currentTimeMillis()));
        }
        return System.nanoTime();
    }

    /** Milliseconds from submit to {@code nowMs}, or -1 for a wakeup run, an unknown or a future submit time. */
    static long queueWaitMs(AsyncJob job, long nowMs) {
        long submittedMs = isWakeupRun(job) ? -1 : submittedAtMs(job);
        return submittedMs > 0 && submittedMs <= nowMs ? nowMs - submittedMs : -1;
    }

    /**
     * On the job thread when the executor returned, with the job span still current: records the job's final status
     * as stored after the run, with its error class, on the span and the duration metric. The job is read again only
     * if the span records or metrics are enabled; a failure to read it never fails the job. Does not end the span.
     */
    static void jobFinished(Span span, AsyncJob job, Supplier<AsyncJob> jobAfterRun, long startNanos, AsyncJobMetrics metrics) {
        long nanos = System.nanoTime() - startNanos;
        String hint = takeErrorClassHint();
        boolean recording = span.isRecording();
        if (!recording && !metrics.isEnabled()) {
            return;
        }
        AsyncJob after;
        try {
            after = jobAfterRun.get();
        } catch (RuntimeException e) {
            LOGGER.debug("Unable to read job {} after its run: {}", job.getId(), e.toString());
            after = null;
        }
        String errorClass = after == null ? null : errorClass(after.getResultCode(), hint);
        if (recording) {
            setFinalStatus(span, after, errorClass);
        }
        metrics.recordDuration(job, after, errorClass, nanos);
    }

    private static void setFinalStatus(Span span, AsyncJob job, String errorClass) {
        if (job == null || job.getStatus() == null) {
            return;
        }
        span.setAttribute("cloudstack.job.status", job.getStatus().name());
        span.setAttribute("cloudstack.job.result_code", job.getResultCode());
        if (job.getStatus() == JobInfo.Status.FAILED) {
            span.setAttribute(AsyncJobMetrics.JOB_ERROR_CLASS, errorClass);
            span.setStatus(StatusCode.ERROR, "job failed, result code " + job.getResultCode());
        }
    }

    /**
     * Whether an API error code reports a caller error: request, authentication and authorization errors (4xx, 511),
     * account, limit, in use and rule conflict errors (531, 532, 536, 537). The rest (530 internal, 533 capacity,
     * 534 and 535 resource, 503) are server errors.
     */
    public static boolean isCallerError(int resultCode) {
        return resultCode >= 400 && resultCode < 500 || resultCode == 511 || resultCode == 531 || resultCode == 532
                || resultCode == 536 || resultCode == 537;
    }

    /** Who caused a failed job, from its API error code: {@link #CLIENT} or {@link #SERVER}. */
    static String errorClass(int resultCode) {
        return isCallerError(resultCode) ? CLIENT : SERVER;
    }

    /**
     * Like {@link #errorClass(int)}, but a {@link #CLIENT} hint given by the job's dispatcher turns a {@link #SERVER}
     * code (a generic 530) into {@link #CLIENT}. A hint never turns a caller error into a server error.
     */
    static String errorClass(int resultCode, String hint) {
        String byCode = errorClass(resultCode);
        return SERVER.equals(byCode) && CLIENT.equals(hint) ? CLIENT : byCode;
    }

    /**
     * For job dispatchers, on the job thread: the job about to be completed as failed with a generic error code was
     * caused by the caller (e.g. an InvalidParameterValueException wrapped in a CloudRuntimeException, reported as
     * 530). Only changes {@code cloudstack.job.error_class}; the API response is unchanged. Only {@link #CLIENT} has
     * an effect; the hint is cleared when the job run starts and ends.
     */
    public static void hintErrorClass(String errorClass) {
        if (CLIENT.equals(errorClass)) {
            ERROR_CLASS_HINT.set(CLIENT);
        }
    }

    /** Returns and clears the error class hint of the current thread. */
    static String takeErrorClassHint() {
        String hint = ERROR_CLASS_HINT.get();
        ERROR_CLASS_HINT.remove();
        return hint;
    }

    /** A job cancelled without running (left over after a management server restart) shows up in the submitter's trace. */
    static void recordCancelled(AsyncJob job, String reason) {
        Context parent = extract(job.getContextJson());
        if (parent == null) {
            return;
        }
        String cmd = StringUtils.defaultString(job.getCmd());
        Span span = tracer().spanBuilder("job.cancelled " + shortName(cmd))
                .setParent(parent)
                .setAttribute("cloudstack.job.id", job.getId())
                .setAttribute("cloudstack.job.cmd", cmd)
                .setAttribute("cloudstack.job.cancel_reason", reason)
                .startSpan();
        span.setStatus(StatusCode.ERROR, reason);
        span.end();
    }

    private static String traceIdOf(String contextJson) {
        Context ctx = extract(contextJson);
        if (ctx == null) {
            return null;
        }
        SpanContext sc = Span.fromContext(ctx).getSpanContext();
        return sc.isValid() ? sc.getTraceId() : null;
    }

    /**
     * Id to return to API callers for a job: the stored W3C trace id, else the log context {@code traceid}
     * of the submitting request, else {@code null}.
     */
    public static String responseTraceIdOf(String contextJson) {
        String w3c = traceIdOf(contextJson);
        return w3c != null ? w3c : parse(contextJson).get(LogContext.TRACEID_KEY);
    }
}
