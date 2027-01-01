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
package com.cloud.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.rmi.RemoteException;
import java.util.List;
import java.util.Optional;

import org.apache.cloudstack.trace.TraceScope;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.NameValuePair;
import org.apache.http.params.BasicHttpParams;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.junit4.OpenTelemetryRule;
import io.opentelemetry.sdk.trace.data.SpanData;

public class ClusterTracingTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";
    private static final String OTHER = "00-11111111111111111111111111111111-2222222222222222-01";

    @Rule
    public final OpenTelemetryRule otel = OpenTelemetryRule.create();

    private SpanData only() {
        assertEquals(1, otel.getSpans().size());
        return otel.getSpans().get(0);
    }

    @SuppressWarnings("MustBeClosedChecker") // every caller closes it with try-with-resources
    private static Scope inSampledTrace() {
        return Span.wrap(SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault())).makeCurrent();
    }

    private static ClusterServicePdu pdu(int type) {
        ClusterServicePdu pdu = new ClusterServicePdu();
        pdu.setPduType(type);
        pdu.setSourcePeer("1");
        pdu.setDestPeer("2");
        pdu.setAgentId(7L);
        pdu.setJsonPackage("[{\"com.cloud.agent.api.SomeCommand\":{\"password\":\"s3cr3t\"}}]");
        return pdu;
    }

    @SuppressWarnings("unchecked")
    private static ClusterServicePdu queued(ClusterManagerImpl mgr, ClusterServicePdu pdu) {
        ReflectionTestUtils.invokeMethod(mgr, "addOutgoingClusterPdu", pdu);
        List<ClusterServicePdu> queue = (List<ClusterServicePdu>)ReflectionTestUtils.getField(mgr, "_clusterPduOutgoingQueue");
        return queue.get(queue.size() - 1);
    }

    @Test
    public void pduQueuedInsideATraceCarriesItsContext() {
        ClusterManagerImpl mgr = new ClusterManagerImpl();
        try (Scope ignored = inSampledTrace()) {
            assertEquals(TRACEPARENT, queued(mgr, pdu(ClusterServicePdu.PDU_TYPE_REQUEST)).getTraceParent());
            assertNull("a response needs no context", queued(mgr, pdu(ClusterServicePdu.PDU_TYPE_RESPONSE)).getTraceParent());
        }
        assertNull(queued(mgr, pdu(ClusterServicePdu.PDU_TYPE_MESSAGE)).getTraceParent());
    }

    private static Optional<String> postedTraceparent(ClusterServicePdu pdu) {
        List<NameValuePair> parameters = new ClusterServiceServletImpl().getClusterServicePduPostParameters(pdu);
        return parameters.stream().filter(p -> p.getName().equals("traceparent")).map(NameValuePair::getValue).findFirst();
    }

    @Test
    public void postedPduCarriesTheSendSpanOrItsOwnContext() {
        ClusterServicePdu traced = pdu(ClusterServicePdu.PDU_TYPE_REQUEST);
        traced.setTraceParent(OTHER);
        assertEquals(OTHER, postedTraceparent(traced).get());
        try (Scope ignored = inSampledTrace()) {
            assertEquals("the current (send) span is the peer's parent", TRACEPARENT, postedTraceparent(traced).get());
        }
        assertFalse(postedTraceparent(pdu(ClusterServicePdu.PDU_TYPE_REQUEST)).isPresent());
    }

    private static ClusterServicePdu received(String traceparent) {
        ClusterManager manager = Mockito.mock(ClusterManager.class);
        BasicHttpParams params = new BasicHttpParams();
        params.setParameter("method", Integer.toString(RemoteMethodConstants.METHOD_DELIVER_PDU));
        params.setParameter("pduSeq", "3");
        params.setParameter("pduAckSeq", "0");
        params.setParameter("sourcePeer", "1");
        params.setParameter("destPeer", "2");
        params.setParameter("agentId", "7");
        params.setParameter("gsonPackage", "[]");
        params.setParameter("stopOnError", "1");
        params.setParameter("pduType", "1");
        if (traceparent != null) {
            params.setParameter("traceparent", traceparent);
        }
        HttpRequest request = Mockito.mock(HttpRequest.class);
        Mockito.when(request.getParams()).thenReturn(params);
        new ClusterServiceServletHttpHandler(manager).handleRequest(request, Mockito.mock(HttpResponse.class));
        ArgumentCaptor<ClusterServicePdu> pdu = ArgumentCaptor.forClass(ClusterServicePdu.class);
        Mockito.verify(manager).OnReceiveClusterServicePdu(pdu.capture());
        return pdu.getValue();
    }

    @Test
    public void receivedPduKeepsAValidContextOnly() {
        assertEquals(TRACEPARENT, received(TRACEPARENT).getTraceParent());
        assertNull("older peers send none", received(null).getTraceParent());
        assertNull(received("00-" + TRACE_ID + "-" + SPAN_ID + "-01\r\nX: y").getTraceParent());
        assertNull(received("garbage").getTraceParent());
    }

    @Test
    public void pduSpanContinuesTheCarriedTraceWithoutThePayload() {
        ClusterServicePdu pdu = pdu(ClusterServicePdu.PDU_TYPE_REQUEST);
        pdu.setTraceParent(TRACEPARENT);
        try (TraceScope scope = ClusterManagerImpl.startPduSpan(ClusterManagerImpl.SPAN_PDU_HANDLE, SpanKind.SERVER, pdu)) {
            assertTrue(scope.isRecording());
        }
        SpanData span = only();
        assertEquals("cluster.pdu.handle", span.getName());
        assertEquals(SPAN_ID, span.getParentSpanId());
        assertEquals(SpanKind.SERVER, span.getKind());
        assertEquals("2", span.getAttributes().get(AttributeKey.stringKey("cloudstack.cluster.dest_peer")));
        assertEquals(Long.valueOf(7), span.getAttributes().get(AttributeKey.longKey("cloudstack.cluster.agent_id")));
        assertFalse(span.toString().contains("s3cr3t"));
    }

    @Test
    public void pduOfNoAgentRecordsNoAgentId() {
        ClusterServicePdu pdu = pdu(ClusterServicePdu.PDU_TYPE_MESSAGE);
        pdu.setAgentId(0);
        pdu.setTraceParent(TRACEPARENT);
        try (TraceScope ignored = ClusterManagerImpl.startPduSpan(ClusterManagerImpl.SPAN_PDU_HANDLE, SpanKind.SERVER, pdu)) {
            assertTrue(ignored.isRecording());
        }
        assertNull(only().getAttributes().get(AttributeKey.longKey("cloudstack.cluster.agent_id")));
        assertEquals("1", only().getAttributes().get(AttributeKey.stringKey("cloudstack.cluster.source_peer")));
    }

    @Test
    public void failedSendMarksTheSendSpan() throws Exception {
        ClusterServicePdu pdu = pdu(ClusterServicePdu.PDU_TYPE_REQUEST);
        pdu.setTraceParent(TRACEPARENT);
        ClusterService peer = Mockito.mock(ClusterService.class);
        RemoteException failure = new RemoteException("peer down, s3cr3t");
        Mockito.when(peer.execute(pdu)).thenThrow(failure);
        try {
            ClusterManagerImpl.executeInPduSpan(peer, pdu);
            fail("the exception must reach the send loop");
        } catch (RemoteException e) {
            assertSame(failure, e);
        }
        SpanData span = only();
        assertEquals("cluster.pdu.send", span.getName());
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals(RemoteException.class.getName(), span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertFalse(span.toString().contains("s3cr3t"));
    }

    @Test
    public void successfulSendIsNotMarked() throws Exception {
        ClusterServicePdu pdu = pdu(ClusterServicePdu.PDU_TYPE_REQUEST);
        pdu.setTraceParent(TRACEPARENT);
        ClusterService peer = Mockito.mock(ClusterService.class);
        Mockito.when(peer.execute(pdu)).thenReturn("true");
        assertEquals("true", ClusterManagerImpl.executeInPduSpan(peer, pdu));
        assertEquals(StatusCode.UNSET, only().getStatus().getStatusCode());
    }

    @Test
    public void pduWithoutAContextGetsNoSpan() {
        try (TraceScope scope = ClusterManagerImpl.startPduSpan(ClusterManagerImpl.SPAN_PDU_SEND, SpanKind.CLIENT,
                pdu(ClusterServicePdu.PDU_TYPE_MESSAGE))) {
            assertSame(TraceScope.noop(), scope);
        }
        assertTrue(otel.getSpans().isEmpty());
    }
}
