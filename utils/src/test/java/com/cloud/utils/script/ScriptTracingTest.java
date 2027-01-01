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
package com.cloud.utils.script;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Rule;
import org.junit.Test;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

public class ScriptTracingTest {
    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private Span parent;

    /** A recording parent that is never ended, so the exporter only holds the script's span. */
    @SuppressWarnings("MustBeClosedChecker") // every caller closes it with try-with-resources
    private Scope inTrace() {
        parent = otel.getOpenTelemetry().getTracer("test").spanBuilder("parent").startSpan();
        return parent.makeCurrent();
    }

    private SpanData only() {
        assertEquals(1, otel.getSpans().size());
        return otel.getSpans().get(0);
    }

    @Test
    public void scriptOutsideATraceGetsNoSpan() {
        Script script = new Script("/bin/sh", 10000);
        script.add("-c", "true");
        script.execute();
        assertTrue(otel.getSpans().isEmpty());
    }

    @Test
    public void scriptInsideATraceGetsASpanWithoutItsArguments() {
        Script script = new Script("/bin/sh", 10000);
        script.add("-c", "exit 0");
        script.addSensitive("password=s3cr3t");
        try (Scope ignored = inTrace()) {
            script.execute();
            assertSame("the parent is current again", parent, Span.current());
        }
        SpanData span = only();
        assertEquals("script.exec sh", span.getName());
        assertEquals(parent.getSpanContext().getSpanId(), span.getParentSpanId());
        assertEquals("sh", span.getAttributes().get(AttributeKey.stringKey("cloudstack.script.name")));
        assertEquals(Long.valueOf(0), span.getAttributes().get(AttributeKey.longKey("cloudstack.script.exit_code")));
        assertEquals(Long.valueOf(10000), span.getAttributes().get(AttributeKey.longKey("cloudstack.script.timeout_ms")));
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
        assertFalse(span.getAttributes().toString().contains("s3cr3t"));
        assertFalse(span.getAttributes().toString().contains("exit 0"));
    }

    @Test
    public void nonZeroExitIsRecordedButNotAnError() {
        Script script = new Script("/bin/sh", 10000);
        script.add("-c", "exit 32");
        try (Scope ignored = inTrace()) {
            script.execute();
        }
        SpanData span = only();
        assertEquals(Long.valueOf(32), span.getAttributes().get(AttributeKey.longKey("cloudstack.script.exit_code")));
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
    }

    @Test
    public void timeoutIsAnError() {
        Script script = new Script("/bin/sh", 200);
        script.add("-c", "sleep 5");
        try (Scope ignored = inTrace()) {
            assertEquals(Script.ERR_TIMEOUT, script.execute());
        }
        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("timed out", span.getStatus().getDescription());
    }

    @Test
    public void scriptThatCannotStartIsAnError() {
        Script script = new Script("/nonexistent/script.sh", 10000);
        try (Scope ignored = inTrace()) {
            script.execute();
        }
        SpanData span = only();
        assertEquals("script.exec script.sh", span.getName());
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
    }

    @Test
    public void traceNameNeverHoldsAnOptionValueOrAnAssignment() {
        assertEquals("cmd", Script.traceName(Arrays.asList("sudo", "-E", "--", "PASS=x", "cmd")));
        assertEquals("sudo", Script.traceName(Arrays.asList("sudo", "-E", "--", "PASS=x")));
        assertEquals("virsh", Script.traceName(Arrays.asList("sudo", "--user", "cloud", "virsh")));
        assertEquals("virsh", Script.traceName(Arrays.asList("sudo", "--user=cloud", "virsh")));
        assertEquals("virsh", Script.traceName(Arrays.asList("sudo", "-nu", "cloud", "virsh")));
        // a value attached to a short option: the next word is the executable, never an argument after it
        assertEquals("echo", Script.traceName(Arrays.asList("sudo", "-uroot", "/bin/echo", "s3cr3t")));
        assertEquals("echo", Script.traceName(Arrays.asList("sudo", "-nuroot", "/bin/echo", "s3cr3t")));
        assertEquals("echo", Script.traceName(Arrays.asList("sudo", "-unt", "/bin/echo", "s3cr3t")));
        assertEquals("echo", Script.traceName(Arrays.asList("sudo", "-nu", "root", "/bin/echo", "s3cr3t")));
        assertEquals("unknown", Script.traceName(Arrays.asList("PASS=secret")));
    }

    @Test
    public void traceNameIsTheExecutableOnly() {
        assertEquals("unknown", Script.traceName(null));
        assertEquals("unknown", Script.traceName(Collections.emptyList()));
        assertEquals("router_proxy.sh", Script.traceName(Arrays.asList("/usr/share/cloudstack-common/scripts/network/domr/router_proxy.sh", "vr_cfg.sh", "169.254.1.1")));
        assertEquals("virsh", Script.traceName(Arrays.asList("sudo", "/usr/bin/virsh", "secret-set-value", "--base64", "KEY")));
        assertEquals("bash", Script.traceName(Arrays.asList("/bin/bash", "-c", "echo password | cryptsetup")));
        assertEquals("a command given as one string is cut at the first blank", "ls", Script.traceName(Arrays.asList("/bin/ls -l /etc/secret")));
        assertEquals("virsh", Script.traceName(Arrays.asList("sudo", "-n", "/usr/bin/virsh", "list")));
        assertEquals("the user is not the executable", "qemu-img",
                Script.traceName(Arrays.asList("/usr/bin/sudo", "-u", "cloud", "-n", "qemu-img", "info", "/x")));
        assertEquals("ipmitool", Script.traceName(Arrays.asList("sudo", "-E", "IPMI_PASSWORD=secret", "--", "ipmitool", "-E")));
        assertEquals("sudo", Script.traceName(Arrays.asList("sudo", "-u", "cloud")));
        assertEquals("sudo", Script.traceName(Arrays.asList("sudo", "-l")));
    }
}
