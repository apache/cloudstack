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
import java.util.function.Supplier;

import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.commons.lang3.StringUtils;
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
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

/**
 * Carries the W3C trace context across the async job boundary. Jobs run on whichever thread dispatches them,
 * so the submitter's context is stored in {@code async_job.context} and used as the explicit parent of the
 * job's {@code job.execute <Cmd>} span. Without the OpenTelemetry Java agent only the log context is stored.
 */
public final class JobTraceContext {
    private static final Logger LOGGER = LogManager.getLogger(JobTraceContext.class);
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() { }.getType();
    private static final String INSTRUMENTATION = "org.apache.cloudstack.framework.jobs";

    static final String TRACEPARENT = "traceparent";
    static final String TRACESTATE = "tracestate";

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<Map<String, String>>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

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
            context.remove(TRACEPARENT);
            context.remove(TRACESTATE);
        }
    }

    /**
     * Called right before a job (API or VM work job) is persisted: stores the submitting thread's log context
     * and, if the current span is sampled, its W3C trace context. Work jobs bypass AsyncJobDaoImpl.persist.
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
            if (Span.current().getSpanContext().isSampled()) {
                W3CTraceContextPropagator.getInstance().inject(Context.current(), ctx, Map::put);
            }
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
        Map<String, String> ctx = parse(json);
        if (!ctx.containsKey(TRACEPARENT)) {
            return null;
        }
        return W3CTraceContextPropagator.getInstance().extract(Context.root(), ctx, GETTER);
    }

    /** Executors must not hand the submitting thread's context to a job: its parent comes from the stored context. */
    static Runnable detached(Runnable r) {
        return Context.root().wrap(r);
    }

    /** Tracing must never stop a job: if the span cannot be started the job runs untraced. */
    static Span startJobSpanSafely(AsyncJob job) {
        try {
            return startJobSpan(job, tracer());
        } catch (RuntimeException e) {
            LOGGER.debug("Unable to start the span of job {}, running it untraced: {}", job.getId(), e.toString());
            return Span.getInvalid();
        }
    }

    /** {@code job.execute <Cmd>} span whose parent is the stored context, never the executing thread's. */
    static Span startJobSpan(AsyncJob job, Tracer tracer) {
        Context parent = extract(job.getContextJson());
        String cmd = StringUtils.defaultString(job.getCmd());

        SpanBuilder builder = tracer.spanBuilder("job.execute " + shortName(cmd)).setSpanKind(SpanKind.INTERNAL);
        if (parent != null) {
            builder.setParent(parent);
        } else {
            builder.setNoParent();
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
        return builder.startSpan();
    }

    /** Simple class name of a job command, {@code unknown} if there is none. */
    private static String shortName(String cmd) {
        return StringUtils.defaultIfBlank(StringUtils.substringAfterLast(cmd, "."), StringUtils.defaultIfBlank(cmd, "unknown"));
    }

    /**
     * Records the job's final status as stored after the run (the job is read again only for a recording
     * span) and ends the span. Never throws; the span is always ended.
     */
    static void endJobSpan(Span span, Supplier<AsyncJob> jobAfterRun) {
        try {
            if (span.isRecording()) {
                setFinalStatus(span, jobAfterRun.get());
            }
        } catch (RuntimeException e) {
            LOGGER.debug("Unable to record the final status of a job span: {}", e.toString());
        } finally {
            span.end();
        }
    }

    private static void setFinalStatus(Span span, AsyncJob job) {
        if (job == null || job.getStatus() == null) {
            return;
        }
        span.setAttribute("cloudstack.job.status", job.getStatus().name());
        span.setAttribute("cloudstack.job.result_code", job.getResultCode());
        if (job.getStatus() == JobInfo.Status.FAILED) {
            span.setStatus(StatusCode.ERROR, "job failed, result code " + job.getResultCode());
        }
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
