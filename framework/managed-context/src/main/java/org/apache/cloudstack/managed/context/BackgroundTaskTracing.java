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

import java.util.concurrent.ThreadLocalRandom;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.Scope;

/**
 * One tracing decision per background task run outside a trace: a {@code task <Class>} root span with probability
 * {@link #RATIO_ENV} (default 0), otherwise a valid but unsampled context, so that the Java agent's parent based sampler
 * records nothing the run does (each JDBC statement of a scanner would otherwise start a trace). No-op without the agent.
 */
public final class BackgroundTaskTracing {
    public static final String RATIO_PROPERTY = "cloudstack.otel.background.sample.ratio";
    public static final String RATIO_ENV = "CLOUDSTACK_OTEL_BACKGROUND_SAMPLE_RATIO";
    static final String INSTRUMENTATION = "org.apache.cloudstack.managed.context";
    static final String TASK_ATTRIBUTE = "cloudstack.task";
    static final String RATIO_ATTRIBUTE = "cloudstack.task.sample_ratio";

    private static final Logger LOGGER = LogManager.getLogger(BackgroundTaskTracing.class);
    private static volatile double ratio = parseRatio(System.getProperty(RATIO_PROPERTY, System.getenv(RATIO_ENV)));

    private BackgroundTaskTracing() {
    }

    /** A number between 0 and 1; anything else counts as 0 (or 1 above it). */
    static double parseRatio(String value) {
        if (value == null) {
            return 0d;
        }
        try {
            double d = Double.parseDouble(value.trim());
            return d > 0d ? Math.min(1d, d) : 0d;
        } catch (NumberFormatException e) {
            LOGGER.warn("Ignoring background task sample ratio [{}], it is not a number", value);
            return 0d;
        }
    }

    static void setRatio(double value) {
        ratio = value;
    }

    /**
     * Runs one background task run.
     *
     * @param task        names the {@code task <Class>} span
     * @param longRunning a loop that runs until shutdown: never a sampled root span, whose span would never end
     */
    public static void run(Class<?> task, boolean longRunning, Runnable body) {
        TracerProvider provider = GlobalOpenTelemetry.getTracerProvider();
        if (provider == TracerProvider.noop() || Span.current().getSpanContext().isValid()) {
            body.run();
            return;
        }
        double sampleRatio = ratio;
        Span span = !longRunning && sampleRatio > 0d && ThreadLocalRandom.current().nextDouble() < sampleRatio
                ? provider.get(INSTRUMENTATION).spanBuilder("task " + taskName(task)).setNoParent()
                        .setAttribute(TASK_ATTRIBUTE, task.getName()).setAttribute(RATIO_ATTRIBUTE, sampleRatio).startSpan()
                : unsampled();
        try (Scope ignored = span.makeCurrent()) {
            body.run();
        } catch (RuntimeException | Error e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    /** Class name without the package; anonymous and inner classes keep their {@code Outer$Inner} name. */
    static String taskName(Class<?> task) {
        String name = task.getName();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** A valid span context that is not sampled: under parent based sampling nothing below it is recorded. */
    static Span unsampled() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long spanId = random.nextLong();
        return Span.wrap(SpanContext.create(TraceId.fromLongs(random.nextLong(), random.nextLong() | 1L),
                SpanId.fromLong(spanId == 0L ? 1L : spanId), TraceFlags.getDefault(), TraceState.getDefault()));
    }
}
