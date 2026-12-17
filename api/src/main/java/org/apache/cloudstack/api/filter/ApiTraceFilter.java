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
package org.apache.cloudstack.api.filter;

import org.apache.cloudstack.context.LogContext;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.ThreadContext;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.servlet.FilterConfig;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;

public class ApiTraceFilter implements Filter {

    // Cap the accepted trace id length to avoid log/DB bloat from a crafted header.
    private static final int MAX_TRACE_ID_LENGTH = 128;
    /** MDC key of the log context id (LogContext's, which keeps it private). */
    static final String LOG_CONTEXT_ID = "logcontextid";
    /** W3C Trace Context Level 2 response header: version-traceid-spanid-flags of the request's span. */
    static final String TRACERESPONSE_HEADER = "traceresponse";

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        // Jetty threads are pooled: leave the logging context exactly as it was before this request,
        // whether the request completes, fails or the servlet has already torn its context down.
        final Map<String, String> mdcBefore = new HashMap<>(ThreadContext.getImmutableContext());
        // traceid and logcontextid belong to the request only: a Jetty thread may have inherited the ids of
        // a request that was running when it started (inheritable MDC), so they are not restored.
        mdcBefore.remove(LogContext.TRACEID_KEY);
        mdcBefore.remove(LOG_CONTEXT_ID);
        final boolean hadLogContext = LogContext.currentIfPresent() != null;
        final LogContext logContext = LogContext.current();
        try {
            HttpServletRequest httpReq = (HttpServletRequest) request;
            String traceId = sanitizeTraceId(httpReq.getHeader(LogContext.TRACEID_KEY));
            // Without a caller-supplied id, use the OpenTelemetry trace id of the request (when the Java agent
            // is attached), so the log lines, async_job.context and the trace backend share one id.
            SpanContext span = Span.current().getSpanContext();
            if (StringUtils.isBlank(traceId)) {
                traceId = span.isSampled() ? span.getTraceId() : UUID.randomUUID().toString();
            }

            logContext.putContextParameter(LogContext.TRACEID_KEY, traceId);
            // set before the chain runs: once the response is committed headers can no longer be added
            if (response instanceof HttpServletResponse) {
                HttpServletResponse httpResp = (HttpServletResponse) response;
                httpResp.setHeader(LogContext.TRACEID_KEY, traceId);
                if (span.isValid()) {
                    httpResp.setHeader(TRACERESPONSE_HEADER,
                            "00-" + span.getTraceId() + "-" + span.getSpanId() + "-" + span.getTraceFlags().asHex());
                }
            }
            chain.doFilter(request, response);
        } finally {
            logContext.removeContextParameter(LogContext.TRACEID_KEY);
            if (!hadLogContext && LogContext.currentIfPresent() == logContext) {
                // registered by this filter, not by the servlet: do not leave it on the pooled thread
                LogContext.unregister();
            }
            ThreadContext.clearMap();
            ThreadContext.putAll(mdcBefore);
        }
    }

    /**
     * Returns the caller-supplied trace id only if it is safe to log and store: no control
     * characters (prevents log forging) and within a bounded length. Otherwise returns null so a
     * fresh id is generated.
     */
    private String sanitizeTraceId(String traceId) {
        if (traceId == null) {
            return null;
        }
        String trimmed = traceId.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TRACE_ID_LENGTH) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isISOControl(trimmed.charAt(i))) {
                return null;
            }
        }
        return trimmed;
    }

    @Override
    public void destroy() {
    }
}
