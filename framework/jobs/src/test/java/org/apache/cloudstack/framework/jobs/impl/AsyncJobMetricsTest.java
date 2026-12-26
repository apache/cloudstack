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

import java.util.Collection;
import java.util.concurrent.TimeUnit;

import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.jobs.JobInfo;
import org.junit.Rule;
import org.junit.Test;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;

public class AsyncJobMetricsTest {
    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private AsyncJobMetrics metrics() {
        return new AsyncJobMetrics(otel.getOpenTelemetry().getMeterProvider());
    }

    private MetricData metric(String name) {
        return otel.getMetrics().stream().filter(m -> m.getName().equals(name)).findFirst().orElseThrow(AssertionError::new);
    }

    private HistogramPointData onlyPoint(String name) {
        Collection<HistogramPointData> points = metric(name).getHistogramData().getPoints();
        assertEquals(1, points.size());
        return points.iterator().next();
    }

    private static AsyncJobVO job(String cmd, String dispatcher) {
        AsyncJobVO job = new AsyncJobVO();
        job.setCmd(cmd);
        job.setDispatcher(dispatcher);
        return job;
    }

    private static AsyncJobVO after(JobInfo.Status status) {
        AsyncJobVO job = new AsyncJobVO();
        job.setStatus(status);
        return job;
    }

    @Test
    public void withoutTheJavaAgentNothingIsRecorded() {
        AsyncJobMetrics metrics = new AsyncJobMetrics(MeterProvider.noop());
        assertFalse(metrics.isEnabled());
        metrics.recordQueueWait(job("DeployVMCmd", null), 10);
        metrics.recordDuration(job("DeployVMCmd", null), after(JobInfo.Status.SUCCEEDED), null, 10);
        metrics.registerRunningGauge(() -> 1, () -> 1).close();
        assertTrue(otel.getMetrics().isEmpty());
    }

    @Test
    public void durationIsInSecondsWithBucketsUpToAnHourAndBoundedAttributes() {
        AsyncJobMetrics metrics = metrics();
        assertTrue(metrics.isEnabled());
        metrics.recordDuration(job("org.apache.cloudstack.api.command.user.vm.DeployVMCmd", "ApiAsyncJobDispatcher"),
                after(JobInfo.Status.SUCCEEDED), null, TimeUnit.MILLISECONDS.toNanos(1500));

        assertEquals("s", metric(AsyncJobMetrics.DURATION).getUnit());
        HistogramPointData point = onlyPoint(AsyncJobMetrics.DURATION);
        assertEquals(1.5d, point.getSum(), 0d);
        assertEquals(AsyncJobMetrics.SECONDS_BUCKETS, point.getBoundaries());
        assertEquals(3600d, AsyncJobMetrics.SECONDS_BUCKETS.get(AsyncJobMetrics.SECONDS_BUCKETS.size() - 1), 0d);
        assertEquals(Attributes.builder()
                .put(AsyncJobMetrics.JOB_CMD, "DeployVMCmd")
                .put(AsyncJobMetrics.JOB_KIND, "api")
                .put(AsyncJobMetrics.JOB_STATUS, "SUCCEEDED")
                .build(), point.getAttributes());
    }

    @Test
    public void aSampledJobsTraceIsTheExemplarOfItsBucket() {
        Span jobSpan = otel.getOpenTelemetry().getTracer("test").spanBuilder("job.execute DeployVMCmd").startSpan();
        try (Scope ignored = jobSpan.makeCurrent()) {
            metrics().recordDuration(job("DeployVMCmd", null), after(JobInfo.Status.SUCCEEDED), null, 1000);
        }
        assertEquals(jobSpan.getSpanContext().getTraceId(),
                onlyPoint(AsyncJobMetrics.DURATION).getExemplars().get(0).getSpanContext().getTraceId());
    }

    @Test
    public void failedJobsCarryTheirErrorClass() {
        Attributes attributes = AsyncJobMetrics.durationAttributes(job("com.cloud.vm.VmWorkStart", "VmWorkJobDispatcher"),
                after(JobInfo.Status.FAILED), JobTraceContext.CLIENT);
        assertEquals("VmWorkStart", attributes.get(AsyncJobMetrics.JOB_CMD));
        assertEquals("work", attributes.get(AsyncJobMetrics.JOB_KIND));
        assertEquals("FAILED", attributes.get(AsyncJobMetrics.JOB_STATUS));
        assertEquals("client", attributes.get(AsyncJobMetrics.JOB_ERROR_CLASS));

        Attributes succeeded = AsyncJobMetrics.durationAttributes(job("DeployVMCmd", null), after(JobInfo.Status.SUCCEEDED),
                JobTraceContext.SERVER);
        assertNull(succeeded.get(AsyncJobMetrics.JOB_ERROR_CLASS));
        assertEquals("api", succeeded.get(AsyncJobMetrics.JOB_KIND));
    }

    @Test
    public void aJobThatCannotBeReadAgainHasStatusUnknown() {
        Attributes attributes = AsyncJobMetrics.durationAttributes(job(null, null), null, null);
        assertEquals("UNKNOWN", attributes.get(AsyncJobMetrics.JOB_STATUS));
        assertEquals("unknown", attributes.get(AsyncJobMetrics.JOB_CMD));
        assertEquals("unknown", AsyncJobMetrics.commandName(job("trailing.", null)));
    }

    @Test
    public void queueWaitIsRecordedInSecondsAndNotWhenUnknown() {
        AsyncJobMetrics metrics = metrics();
        metrics.recordQueueWait(job("DeployVMCmd", null), 250);
        metrics.recordQueueWait(job("DeployVMCmd", null), -1);
        HistogramPointData point = onlyPoint(AsyncJobMetrics.QUEUE_WAIT);
        assertEquals(1, point.getCount());
        assertEquals(0.25d, point.getSum(), 0d);
        assertEquals(Attributes.builder().put(AsyncJobMetrics.JOB_CMD, "DeployVMCmd").put(AsyncJobMetrics.JOB_KIND, "api").build(),
                point.getAttributes());
    }

    @Test
    public void runningGaugeReportsApiAndWorkJobs() {
        metrics().registerRunningGauge(() -> 5, () -> 1);
        Collection<LongPointData> points = metric(AsyncJobMetrics.RUNNING).getLongGaugeData().getPoints();
        assertEquals(2, points.size());
        for (LongPointData point : points) {
            assertEquals("api".equals(point.getAttributes().get(AsyncJobMetrics.JOB_KIND)) ? 5 : 1, point.getValue());
        }
    }

    @Test
    public void kindFollowsTheExecutorTheJobRunsOn() {
        AsyncJob api = job("X", "apiasyncjobdispatcher");
        assertEquals("api", AsyncJobMetrics.kind(api));
        assertEquals("work", AsyncJobMetrics.kind(job("X", "VmWorkJobDispatcher")));
    }
}
