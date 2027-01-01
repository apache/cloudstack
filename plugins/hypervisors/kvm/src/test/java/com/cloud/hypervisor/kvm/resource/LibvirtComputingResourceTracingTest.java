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
package com.cloud.hypervisor.kvm.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.joda.time.Duration;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.libvirt.Connect;
import org.libvirt.LibvirtException;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.StartCommand;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.exception.InternalErrorException;
import com.cloud.host.Host;
import com.cloud.hypervisor.kvm.resource.wrapper.LibvirtStartCommandWrapper;
import com.cloud.hypervisor.kvm.resource.wrapper.LibvirtUtilitiesHelper;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.utils.ExecutionResult;
import com.cloud.vm.VirtualMachine;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

public class LibvirtComputingResourceTracingTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();
    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private final LibvirtComputingResource resource = new LibvirtComputingResource();
    private File seenTraceparent;

    @Before
    public void setUp() throws IOException {
        seenTraceparent = new File(folder.getRoot(), "traceparent");
        // stands in for router_proxy.sh: records the TRACEPARENT it was given, exits with the code in its 3rd argument
        File proxy = folder.newFile("router_proxy.sh");
        Files.write(proxy.toPath(), ("#!/bin/sh\necho \"$TRACEPARENT\" > " + seenTraceparent.getAbsolutePath() + "\nexit ${3%% *}\n")
                .getBytes(StandardCharsets.UTF_8));
        assertTrue(proxy.setExecutable(true));
        ReflectionTestUtils.setField(resource, "routerProxyPath", proxy.getAbsolutePath());
    }

    /** The agent.exec span of the command; never ended, so the exporter only holds the spans below it. */
    private Span agentExec() {
        return otel.getOpenTelemetry().getTracer("test").spanBuilder("agent.exec.X").startSpan();
    }

    private String seenTraceparent() throws IOException {
        return new String(Files.readAllBytes(seenTraceparent.toPath()), StandardCharsets.UTF_8).trim();
    }

    private SpanData span(String name) {
        return otel.getSpans().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow(AssertionError::new);
    }

    private List<String> names() {
        return otel.getSpans().stream().map(SpanData::getName).collect(Collectors.toList());
    }

    @Test
    public void routerScriptOutsideATraceGetsNoSpanAndNoTraceparent() throws IOException {
        ExecutionResult result = resource.executeInVR("169.254.3.4", "vr_cfg.sh", "0 -c /var/cache/cloud/VR.cfg", Duration.standardSeconds(10));
        assertTrue(result.isSuccess());
        assertTrue(otel.getSpans().isEmpty());
        assertEquals("", seenTraceparent());
    }

    @Test
    public void routerScriptInsideATraceIsAClientSpanThatHandsItsContextToTheRouter() throws IOException {
        Span agentExec = agentExec();
        ExecutionResult result;
        try (Scope ignored = agentExec.makeCurrent()) {
            result = resource.executeInVR("169.254.3.4", "savepassword.sh", "0 -v 10.1.1.5 -p S3cretPassw0rd", Duration.standardSeconds(10));
        }
        assertTrue(result.isSuccess());
        assertEquals(Arrays.asList("script.exec router_proxy.sh", "vr.exec savepassword.sh"), names());
        SpanData vrExec = span("vr.exec savepassword.sh");
        assertEquals(SpanKind.CLIENT, vrExec.getKind());
        assertEquals(agentExec.getSpanContext().getSpanId(), vrExec.getParentSpanId());
        assertEquals(vrExec.getSpanId(), span("script.exec router_proxy.sh").getParentSpanId());
        assertEquals("00-" + vrExec.getTraceId() + "-" + vrExec.getSpanId() + "-" + vrExec.getSpanContext().getTraceFlags().asHex(),
                seenTraceparent());
        assertEquals("savepassword.sh", vrExec.getAttributes().get(AttributeKey.stringKey("cloudstack.vr.script")));
        assertEquals("169.254.3.4", vrExec.getAttributes().get(AttributeKey.stringKey("cloudstack.vr.ip")));
        assertEquals(Long.valueOf(0), vrExec.getAttributes().get(AttributeKey.longKey("cloudstack.vr.exit_code")));
        assertEquals(StatusCode.UNSET, vrExec.getStatus().getStatusCode());
        assertFalse(otel.getSpans().toString().contains("S3cretPassw0rd"));
    }

    @Test
    public void failedRouterScriptIsAnError() throws IOException {
        ExecutionResult result;
        try (Scope ignored = agentExec().makeCurrent()) {
            result = resource.executeInVR("169.254.3.4", "vr_cfg.sh", "3", Duration.standardSeconds(10));
        }
        assertFalse(result.isSuccess());
        SpanData vrExec = span("vr.exec vr_cfg.sh");
        assertEquals(Long.valueOf(3), vrExec.getAttributes().get(AttributeKey.longKey("cloudstack.vr.exit_code")));
        assertEquals(StatusCode.ERROR, vrExec.getStatus().getStatusCode());
    }

    private Answer startInATrace(LibvirtComputingResource kvm, VirtualMachineTO vmSpec) {
        try (Scope ignored = agentExec().makeCurrent()) {
            return new LibvirtStartCommandWrapper().execute(new StartCommand(vmSpec, Mockito.mock(Host.class), false), kvm);
        }
    }

    private static VirtualMachineTO vmSpec() {
        VirtualMachineTO vmSpec = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmSpec.getNics()).thenReturn(new NicTO[0]);
        Mockito.when(vmSpec.getType()).thenReturn(VirtualMachine.Type.User);
        Mockito.when(vmSpec.getName()).thenReturn("i-2-3-VM");
        return vmSpec;
    }

    private static LibvirtComputingResource kvm(VirtualMachineTO vmSpec, KVMStoragePoolManager storage, Connect conn) throws Exception {
        LibvirtComputingResource kvm = Mockito.mock(LibvirtComputingResource.class);
        LibvirtUtilitiesHelper helper = Mockito.mock(LibvirtUtilitiesHelper.class);
        LibvirtVMDef vmDef = Mockito.mock(LibvirtVMDef.class);
        Mockito.when(kvm.getStoragePoolMgr()).thenReturn(storage);
        Mockito.when(kvm.getLibvirtUtilitiesHelper()).thenReturn(helper);
        Mockito.when(kvm.createVMFromSpec(vmSpec)).thenReturn(vmDef);
        Mockito.when(helper.getConnectionByType(Mockito.any())).thenReturn(conn);
        return kvm;
    }

    @Test
    public void startStepThatThrowsEndsItsSpanAndTheStartFails() throws Exception {
        VirtualMachineTO vmSpec = vmSpec();
        Connect conn = Mockito.mock(Connect.class);
        LibvirtComputingResource kvm = kvm(vmSpec, Mockito.mock(KVMStoragePoolManager.class), conn);
        Mockito.doThrow(new InternalErrorException("no disk for S3cret")).when(kvm).createVbd(Mockito.eq(conn), Mockito.eq(vmSpec),
                Mockito.anyString(), Mockito.any());

        assertFalse(startInATrace(kvm, vmSpec).getResult());

        assertEquals(Arrays.asList("kvm.start.storage"), names());
        assertFalse(otel.getSpans().toString().contains("S3cret"));
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    public void startStepsAreSpansOfTheCommand() throws Exception {
        VirtualMachineTO vmSpec = vmSpec();
        Connect conn = Mockito.mock(Connect.class);
        KVMStoragePoolManager storage = Mockito.mock(KVMStoragePoolManager.class);
        Mockito.when(storage.connectPhysicalDisksViaVmSpec(vmSpec, false)).thenReturn(true);
        LibvirtComputingResource kvm = kvm(vmSpec, storage, conn);
        Mockito.doThrow(LibvirtException.class).when(kvm).startVM(Mockito.eq(conn), Mockito.anyString(), Mockito.any());

        assertFalse(startInATrace(kvm, vmSpec).getResult());

        assertEquals(Arrays.asList("kvm.start.storage", "kvm.start.network", "kvm.start.domain"), names());
        assertEquals(StatusCode.UNSET, span("kvm.start.storage").getStatus().getStatusCode());
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    public void disksThatCannotBeConnectedMarkTheStorageStep() throws Exception {
        VirtualMachineTO vmSpec = vmSpec();
        Connect conn = Mockito.mock(Connect.class);
        LibvirtComputingResource kvm = kvm(vmSpec, Mockito.mock(KVMStoragePoolManager.class), conn);

        assertFalse(startInATrace(kvm, vmSpec).getResult());

        assertEquals(StatusCode.ERROR, span("kvm.start.storage").getStatus().getStatusCode());
        assertEquals(1, otel.getSpans().size());
    }
}
