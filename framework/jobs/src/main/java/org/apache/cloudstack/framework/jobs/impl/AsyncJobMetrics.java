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

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.commons.lang3.StringUtils;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.metrics.ObservableLongGauge;

/**
 * Async job metrics: the {@code cloudstack.async_job.duration} and {@code .queue_wait} histograms (s), recorded on the
 * job thread while the job span is current so that a sampled job's trace id is the bucket's exemplar, and the
 * {@code cloudstack.async_job.running} gauge. Attribute values come from fixed sets, no ids. No-op without the Java agent.
 */
public final class AsyncJobMetrics {
    static final String INSTRUMENTATION = "org.apache.cloudstack.framework.jobs";

    static final String DURATION = "cloudstack.async_job.duration";
    static final String QUEUE_WAIT = "cloudstack.async_job.queue_wait";
    static final String RUNNING = "cloudstack.async_job.running";

    /** Command class name without the package, e.g. {@code DeployVMCmd}, {@code VmWorkStart}. */
    public static final AttributeKey<String> JOB_CMD = AttributeKey.stringKey("cloudstack.job.cmd");
    /** {@code api} for jobs of the API job dispatcher, {@code work} for VM work and other jobs. */
    public static final AttributeKey<String> JOB_KIND = AttributeKey.stringKey("cloudstack.job.kind");
    /** Job status after the executor returned: {@link JobInfo.Status} or {@code UNKNOWN}. */
    public static final AttributeKey<String> JOB_STATUS = AttributeKey.stringKey("cloudstack.job.status");
    /** For failed jobs: {@code client} (the caller's mistake) or {@code server}, see {@link JobTraceContext#errorClass}. */
    public static final AttributeKey<String> JOB_ERROR_CLASS = AttributeKey.stringKey("cloudstack.job.error_class");

    static final String KIND_API = "api";
    static final String KIND_WORK = "work";
    static final String STATUS_UNKNOWN = "UNKNOWN";

    static final List<Double> SECONDS_BUCKETS = Collections.unmodifiableList(Arrays.asList(0.005, 0.01, 0.025, 0.05, 0.1, 0.25,
            0.5, 1d, 2.5, 5d, 10d, 30d, 60d, 120d, 300d, 600d, 1800d, 3600d));

    private static final class Holder {
        static final AsyncJobMetrics GLOBAL = new AsyncJobMetrics(GlobalOpenTelemetry.getMeterProvider());
    }

    private final boolean enabled;
    private final Meter meter;
    private final DoubleHistogram duration;
    private final DoubleHistogram queueWait;

    AsyncJobMetrics(MeterProvider provider) {
        enabled = provider != MeterProvider.noop();
        meter = provider.get(INSTRUMENTATION);
        duration = seconds(DURATION, "Execution time of async jobs (API and VM work jobs), from the start of execution until the executor returns");
        queueWait = seconds(QUEUE_WAIT, "Time from the submission of an async job until the start of its execution, sync queue wait included");
    }

    /** The instance of the global meter provider: no-op without the OpenTelemetry Java agent. */
    public static AsyncJobMetrics global() {
        return Holder.GLOBAL;
    }

    private DoubleHistogram seconds(String name, String description) {
        return meter.histogramBuilder(name).setUnit("s").setDescription(description)
                .setExplicitBucketBoundariesAdvice(SECONDS_BUCKETS).build();
    }

    public boolean isEnabled() {
        return enabled;
    }

    static String kind(AsyncJob job) {
        String dispatcher = job.getDispatcher();
        return dispatcher == null || "ApiAsyncJobDispatcher".equalsIgnoreCase(dispatcher) ? KIND_API : KIND_WORK;
    }

    static String commandName(AsyncJob job) {
        String cmd = StringUtils.trimToEmpty(job.getCmd());
        String shortName = cmd.substring(cmd.lastIndexOf('.') + 1);
        return shortName.isEmpty() ? "unknown" : shortName;
    }

    static AttributesBuilder jobAttributes(AsyncJob job) {
        return Attributes.builder().put(JOB_CMD, commandName(job)).put(JOB_KIND, kind(job));
    }

    /** Time from submit to the start of execution; not recorded for wakeup runs or an unknown submit time (-1). */
    void recordQueueWait(AsyncJob job, long waitMs) {
        if (waitMs >= 0) {
            queueWait.record(waitMs / 1000d, jobAttributes(job).build());
        }
    }

    /**
     * @param jobAfterRun the job as stored after the executor returned, or {@code null} if it could not be read
     * @param errorClass  for a failed job, see {@link JobTraceContext#errorClass(int, String)}
     */
    void recordDuration(AsyncJob job, AsyncJob jobAfterRun, String errorClass, long nanos) {
        duration.record(nanos / (double) TimeUnit.SECONDS.toNanos(1), durationAttributes(job, jobAfterRun, errorClass));
    }

    static Attributes durationAttributes(AsyncJob job, AsyncJob jobAfterRun, String errorClass) {
        JobInfo.Status status = jobAfterRun == null ? null : jobAfterRun.getStatus();
        AttributesBuilder attributes = jobAttributes(job).put(JOB_STATUS, status == null ? STATUS_UNKNOWN : status.name());
        if (status == JobInfo.Status.FAILED && errorClass != null) {
            attributes.put(JOB_ERROR_CLASS, errorClass);
        }
        return attributes.build();
    }

    /** Registers the gauge of the jobs executing on this management server, from in-memory counters. */
    ObservableLongGauge registerRunningGauge(IntSupplier apiJobs, IntSupplier workJobs) {
        return meter.gaugeBuilder(RUNNING).ofLongs()
                .setDescription("Async jobs executing on this management server: api = API jobs, work = VM work jobs")
                .buildWithCallback(measurement -> {
                    measurement.record(apiJobs.getAsInt(), Attributes.of(JOB_KIND, KIND_API));
                    measurement.record(workJobs.getAsInt(), Attributes.of(JOB_KIND, KIND_WORK));
                });
    }
}
