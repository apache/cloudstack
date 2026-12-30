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
package org.apache.cloudstack.trace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import org.junit.Test;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

public class TraceContextCarrierTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";
    private static final String SAMPLED = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";
    private static final String STALE = "00-11111111111111111111111111111111-2222222222222222-01";

    @SuppressWarnings("MustBeClosedChecker") // every caller closes it with try-with-resources
    private static Scope current(boolean sampled) {
        SpanContext sc = SpanContext.create(TRACE_ID, SPAN_ID, sampled ? TraceFlags.getSampled() : TraceFlags.getDefault(),
                TraceState.getDefault());
        return Span.wrap(sc).makeCurrent();
    }

    @Test
    public void injectWritesTheCurrentSampledContext() {
        Map<String, String> carrier = new HashMap<>();
        try (Scope ignored = current(true)) {
            TraceContextCarrier.injectCurrent(carrier);
        }
        assertEquals(SAMPLED, carrier.get(TraceContextCarrier.TRACEPARENT));
    }

    @Test
    public void injectThenExtractIsARoundTrip() {
        Map<String, String> carrier = new HashMap<>();
        try (Scope ignored = current(true)) {
            TraceContextCarrier.injectCurrent(carrier);
        }
        Context parent = TraceContextCarrier.extract(carrier);
        SpanContext extracted = Span.fromContext(parent).getSpanContext();
        assertTrue(extracted.isRemote());
        assertEquals(TRACE_ID, extracted.getTraceId());
        assertEquals(SPAN_ID, extracted.getSpanId());
        assertTrue(extracted.isSampled());
    }

    /**
     * A command's context map is a HashMap that another thread may be serializing (a command object sent twice at the
     * same time). Replacing the context of an earlier send must not change the map's structure, which makes such an
     * iteration fail; only adding or dropping the context does.
     */
    @Test
    public void injectReplacesAnEarlierContextInPlace() {
        Map<String, String> carrier = new HashMap<>();
        carrier.put("logid", "abc");
        carrier.put(TraceContextCarrier.TRACEPARENT, STALE);
        Iterator<Map.Entry<String, String>> serializing = carrier.entrySet().iterator();
        serializing.next();
        try (Scope ignored = current(true)) {
            TraceContextCarrier.injectCurrent(carrier);
        }
        serializing.next();
        assertFalse(serializing.hasNext());
        assertEquals(SAMPLED, carrier.get(TraceContextCarrier.TRACEPARENT));
        assertEquals(2, carrier.size());
    }

    @Test
    public void injectOutsideATraceLeavesACarrierWithoutContextUnchanged() {
        Map<String, String> carrier = new HashMap<>();
        carrier.put("logid", "abc");
        Iterator<Map.Entry<String, String>> serializing = carrier.entrySet().iterator();
        TraceContextCarrier.injectCurrent(carrier);
        serializing.next();
        assertEquals(1, carrier.size());
    }

    @Test
    public void injectRemovesAStaleContextWhenThereIsNoCurrentSpan() {
        Map<String, String> carrier = new HashMap<>();
        carrier.put(TraceContextCarrier.TRACEPARENT, STALE);
        carrier.put(TraceContextCarrier.TRACESTATE, "k=v");
        carrier.put("logid", "abc");
        TraceContextCarrier.injectCurrent(carrier);
        assertFalse(carrier.containsKey(TraceContextCarrier.TRACEPARENT));
        assertFalse(carrier.containsKey(TraceContextCarrier.TRACESTATE));
        assertEquals("other entries are kept", "abc", carrier.get("logid"));
    }

    @Test
    public void injectReplacesAStaleContext() {
        Map<String, String> carrier = new HashMap<>();
        carrier.put(TraceContextCarrier.TRACEPARENT, STALE);
        carrier.put(TraceContextCarrier.TRACESTATE, "k=v");
        try (Scope ignored = current(true)) {
            TraceContextCarrier.injectCurrent(carrier);
        }
        assertEquals(SAMPLED, carrier.get(TraceContextCarrier.TRACEPARENT));
        assertFalse("the stale tracestate belongs to the old trace", carrier.containsKey(TraceContextCarrier.TRACESTATE));
    }

    @Test
    public void notSampledContextIsNotCarried() {
        Map<String, String> carrier = new HashMap<>();
        carrier.put(TraceContextCarrier.TRACEPARENT, STALE);
        try (Scope ignored = current(false)) {
            TraceContextCarrier.injectCurrent(carrier);
            assertNull(TraceContextCarrier.currentTraceparent());
        }
        assertFalse(carrier.containsKey(TraceContextCarrier.TRACEPARENT));
    }

    @Test
    public void injectIntoNullCarrierDoesNothing() {
        TraceContextCarrier.injectCurrent(null);
    }

    @Test
    public void currentTraceparent() {
        assertNull(TraceContextCarrier.currentTraceparent());
        try (Scope ignored = current(true)) {
            assertEquals(SAMPLED, TraceContextCarrier.currentTraceparent());
        }
    }

    @Test
    public void malformedTraceparentsAreRejected() {
        assertTrue(TraceContextCarrier.isValidTraceparent(SAMPLED));
        assertFalse(TraceContextCarrier.isValidTraceparent(null));
        assertFalse(TraceContextCarrier.isValidTraceparent(""));
        assertFalse(TraceContextCarrier.isValidTraceparent(SAMPLED.toUpperCase()));
        assertFalse(TraceContextCarrier.isValidTraceparent(SAMPLED + " "));
        assertFalse(TraceContextCarrier.isValidTraceparent(SAMPLED + "; rm -rf /"));
        assertFalse(TraceContextCarrier.isValidTraceparent("00-" + TRACE_ID + "-" + SPAN_ID + "-0%"));
        assertFalse(TraceContextCarrier.isValidTraceparent("ff-" + TRACE_ID + "-" + SPAN_ID + "-01"));
        assertFalse(TraceContextCarrier.isValidTraceparent("00-00000000000000000000000000000000-" + SPAN_ID + "-01"));
        assertFalse(TraceContextCarrier.isValidTraceparent("00-" + TRACE_ID + "-0000000000000000-01"));
    }

    @Test
    public void extractIgnoresMissingAndMalformedContexts() {
        assertNull(TraceContextCarrier.extract(null));
        assertNull(TraceContextCarrier.extract(new HashMap<>()));
        Map<String, String> carrier = new HashMap<>();
        carrier.put(TraceContextCarrier.TRACEPARENT, "garbage");
        assertNull(TraceContextCarrier.extract(carrier));
    }
}
