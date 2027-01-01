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

import org.apache.commons.lang3.StringUtils;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;

/**
 * Makes an API query string safe to export as the {@code url.query} span attribute. Credentials come in too
 * many forms to recognise, so only the names and the values of {@code command} and {@code response} are kept;
 * every other value, and any part without '=', becomes {@value #REDACTED}. One linear pass, no decoding.
 */
public final class QueryStringSanitizer {

    static final String REDACTED = "REDACTED";

    /** OpenTelemetry semantic convention attribute for the query part of the request URL. */
    static final AttributeKey<String> URL_QUERY = AttributeKey.stringKey("url.query");

    private QueryStringSanitizer() {
    }

    /**
     * Overwrites {@code url.query}, which the OpenTelemetry Java agent sets on the request's server span,
     * with {@link #sanitize(String)}. No-op without the agent or when the span is not recorded.
     */
    public static void redactUrlQueryOnCurrentSpan(String query) {
        Span span = Span.current();
        if (query != null && span.isRecording()) {
            span.setAttribute(URL_QUERY, sanitize(query));
        }
    }

    public static String sanitize(String query) {
        if (query == null || query.isEmpty()) {
            return query;
        }
        StringBuilder out = new StringBuilder(query.length());
        String separator = "";
        for (String part : query.split("&", -1)) {
            out.append(separator);
            separator = "&";
            int eq = part.indexOf('=');
            if (eq < 0) {
                // no name=value pair: may be the rest of a value that contained an unencoded '&'
                if (!part.isEmpty()) {
                    out.append(REDACTED);
                }
            } else if (StringUtils.equalsAnyIgnoreCase(part.substring(0, eq), "command", "response")) {
                out.append(part);
            } else {
                out.append(part, 0, eq + 1).append(REDACTED);
            }
        }
        return out.toString();
    }
}
