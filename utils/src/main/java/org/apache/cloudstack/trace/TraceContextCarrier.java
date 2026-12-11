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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;

/**
 * Carries the W3C trace context (traceparent, tracestate) of a sampled trace in a string map that crosses a process
 * boundary: the context map of an agent {@code Command}, the fields of a cluster PDU. The receiving process continues
 * the trace with {@link TraceScope#continueFrom(Map, String, io.opentelemetry.api.trace.SpanKind)}.
 */
public final class TraceContextCarrier {
    public static final String TRACEPARENT = "traceparent";
    public static final String TRACESTATE = "tracestate";

    public static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<Map<String, String>>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private TraceContextCarrier() {
    }

    /**
     * Replaces the carrier's trace context with the current span's, or removes it outside a sampled trace, so a reused
     * command never carries an earlier send's trace. Entries change only when their value does (no HashMap resize).
     */
    public static void injectCurrent(Map<String, String> carrier) {
        if (carrier == null) {
            return;
        }
        Map<String, String> context = new HashMap<>(2);
        if (Span.current().getSpanContext().isSampled()) {
            W3CTraceContextPropagator.getInstance().inject(Context.current(), context, Map::put);
        }
        replace(carrier, TRACEPARENT, context.get(TRACEPARENT));
        replace(carrier, TRACESTATE, context.get(TRACESTATE));
    }

    private static void replace(Map<String, String> carrier, String key, String value) {
        if (value == null) {
            if (carrier.containsKey(key)) {
                carrier.remove(key);
            }
        } else if (!value.equals(carrier.get(key))) {
            carrier.put(key, value);
        }
    }

    /** The W3C traceparent of the current span if it is sampled, otherwise {@code null}. */
    public static String currentTraceparent() {
        SpanContext current = Span.current().getSpanContext();
        if (!current.isSampled()) {
            return null;
        }
        return "00-" + current.getTraceId() + "-" + current.getSpanId() + "-" + current.getTraceFlags().asHex();
    }

    /** Whether {@code value}, received from another process, is a valid W3C traceparent. */
    public static boolean isValidTraceparent(String value) {
        return value != null && extract(Collections.singletonMap(TRACEPARENT, value)) != null;
    }

    /** The remote parent carried in {@code carrier}, or {@code null} when it carries no valid trace context. */
    public static Context extract(Map<String, String> carrier) {
        if (carrier == null || carrier.get(TRACEPARENT) == null) {
            return null;
        }
        Context parent = W3CTraceContextPropagator.getInstance().extract(Context.root(), carrier, GETTER);
        return Span.fromContext(parent).getSpanContext().isValid() ? parent : null;
    }
}
