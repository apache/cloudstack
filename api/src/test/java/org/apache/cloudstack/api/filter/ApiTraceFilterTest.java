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
package org.apache.cloudstack.api.filter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.managed.threadlocal.ManagedThreadLocal;
import org.apache.logging.log4j.ThreadContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * The filter runs on pooled Jetty threads: whatever it leaves in the log context is seen by the next request
 * on that thread (and, with the inheritable MDC, by any thread that one spawns).
 */
public class ApiTraceFilterTest {

    private final ApiTraceFilter filter = new ApiTraceFilter();
    private HttpServletRequest request;
    private HttpServletResponse response;

    @Before
    public void setUp() {
        clearThread();
        request = Mockito.mock(HttpServletRequest.class);
        response = Mockito.mock(HttpServletResponse.class);
    }

    @After
    public void tearDown() {
        clearThread();
    }

    private static void clearThread() {
        LogContext.unregister();
        ManagedThreadLocal.reset();
        ThreadContext.clearAll();
    }

    /** What ApiServlet's managed context does when the request ends. */
    private static void servletTeardown() {
        LogContext.unregister();
        ManagedThreadLocal.reset();
    }

    private static Map<String, String> mdc() {
        return new HashMap<>(ThreadContext.getImmutableContext());
    }

    @Test
    public void requestSeesItsTraceIdAndLeavesNothingBehind() throws Exception {
        Mockito.when(request.getHeader(LogContext.TRACEID_KEY)).thenReturn("caller-trace-1");
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain chain = (req, res) -> seen.set(ThreadContext.get(LogContext.TRACEID_KEY));
        filter.doFilter(request, response, chain);
        Assert.assertEquals("caller-trace-1", seen.get());
        Assert.assertEquals(new HashMap<>(), mdc());
    }

    @Test
    public void nothingLeftWhenTheChainThrows() throws Exception {
        FilterChain chain = (req, res) -> {
            throw new ServletException("boom");
        };
        try {
            filter.doFilter(request, response, chain);
            Assert.fail("exception expected");
        } catch (ServletException expected) {
            // fine
        }
        Assert.assertEquals(new HashMap<>(), mdc());
    }

    @Test
    public void otherValuesPresentBeforeTheFilterAreKeptButStaleRequestIdsAreNot() throws Exception {
        // a Jetty thread started during a request inherits that request's ids (inheritable MDC)
        ThreadContext.put("logcontextid", "stale-ctx");
        ThreadContext.put(LogContext.TRACEID_KEY, "stale-trace");
        ThreadContext.put("custom", "x");
        FilterChain chain = (req, res) -> {
            // early return path: the request never reached a managed context
        };
        filter.doFilter(request, response, chain);
        Map<String, String> expected = new HashMap<>();
        expected.put("custom", "x");
        Assert.assertEquals(expected, mdc());
    }

    @Test
    public void valuesPresentBeforeAreKeptEvenAfterServletTeardown() throws Exception {
        ThreadContext.put("custom", "x");
        filter.doFilter(request, response, (req, res) -> {
            servletTeardown();
        });
        Map<String, String> expected = new HashMap<>();
        expected.put("custom", "x");
        Assert.assertEquals("no fresh logcontextid may be left on the pooled thread", expected, mdc());
    }

    @Test
    public void unsafeCallerTraceIdIsReplaced() throws Exception {
        Mockito.when(request.getHeader(LogContext.TRACEID_KEY)).thenReturn("bad\nINFO forged line");
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seen.set(ThreadContext.get(LogContext.TRACEID_KEY)));
        Assert.assertNotNull(seen.get());
        Assert.assertFalse(seen.get().contains("\n"));
    }

    private static final String OTEL_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String OTEL_SPAN_ID = "00f067aa0ba902b7";

    /** The request span the OpenTelemetry Java agent's servlet instrumentation makes current. */
    @SuppressWarnings("MustBeClosedChecker") // the caller closes the Scope
    private static Scope requestSpan(TraceFlags flags) {
        return Context.root()
                .with(Span.wrap(SpanContext.create(OTEL_TRACE_ID, OTEL_SPAN_ID, flags, TraceState.getDefault())))
                .makeCurrent();
    }

    @Test
    public void withoutCallerTraceIdTheOpenTelemetryTraceIdIsUsedAndReturned() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        try (Scope ignored = requestSpan(TraceFlags.getSampled())) {
            filter.doFilter(request, response, (req, res) -> seen.set(ThreadContext.get(LogContext.TRACEID_KEY)));
        }
        Assert.assertEquals(OTEL_TRACE_ID, seen.get());
        Mockito.verify(response).setHeader(LogContext.TRACEID_KEY, OTEL_TRACE_ID);
        Mockito.verify(response).setHeader(ApiTraceFilter.TRACERESPONSE_HEADER, "00-" + OTEL_TRACE_ID + "-" + OTEL_SPAN_ID + "-01");
        Assert.assertEquals(new HashMap<>(), mdc());
    }

    @Test
    public void callerTraceIdIsKeptAndTheTraceResponseStillPointsToTheTrace() throws Exception {
        Mockito.when(request.getHeader(LogContext.TRACEID_KEY)).thenReturn("caller-trace-1");
        try (Scope ignored = requestSpan(TraceFlags.getDefault())) {
            filter.doFilter(request, response, (req, res) -> { });
        }
        Mockito.verify(response).setHeader(LogContext.TRACEID_KEY, "caller-trace-1");
        Mockito.verify(response).setHeader(ApiTraceFilter.TRACERESPONSE_HEADER, "00-" + OTEL_TRACE_ID + "-" + OTEL_SPAN_ID + "-00");
    }

    @Test
    public void notSampledRequestGetsARandomTraceIdBecauseItsTraceIsNeverExported() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        try (Scope ignored = requestSpan(TraceFlags.getDefault())) {
            filter.doFilter(request, response, (req, res) -> seen.set(ThreadContext.get(LogContext.TRACEID_KEY)));
        }
        Assert.assertNotNull(seen.get());
        Assert.assertNotEquals(OTEL_TRACE_ID, seen.get());
        Mockito.verify(response).setHeader(ApiTraceFilter.TRACERESPONSE_HEADER, "00-" + OTEL_TRACE_ID + "-" + OTEL_SPAN_ID + "-00");
    }

    @Test
    public void withoutAnActiveSpanARandomTraceIdIsReturnedAndNoTraceResponse() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seen.set(ThreadContext.get(LogContext.TRACEID_KEY)));
        Assert.assertNotNull(seen.get());
        Assert.assertNotEquals(OTEL_TRACE_ID, seen.get());
        Mockito.verify(response).setHeader(LogContext.TRACEID_KEY, seen.get());
        Mockito.verify(response, Mockito.never()).setHeader(Mockito.eq(ApiTraceFilter.TRACERESPONSE_HEADER), Mockito.anyString());
    }

    @Test
    public void headersAreSetBeforeTheChainCommitsTheResponse() throws Exception {
        AtomicReference<Boolean> setBeforeChain = new AtomicReference<>(false);
        filter.doFilter(request, response, (req, res) -> {
            try {
                Mockito.verify(response).setHeader(Mockito.eq(LogContext.TRACEID_KEY), Mockito.anyString());
                setBeforeChain.set(true);
            } catch (AssertionError e) {
                setBeforeChain.set(false);
            }
        });
        Assert.assertTrue(setBeforeChain.get());
    }
}
