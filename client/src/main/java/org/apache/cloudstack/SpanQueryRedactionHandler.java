//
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
//
package org.apache.cloudstack;

import java.io.IOException;

import javax.servlet.DispatcherType;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.cloudstack.api.filter.QueryStringSanitizer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.handler.HandlerWrapper;

/**
 * Outermost Jetty handler: redacts the query string on the request span of the OpenTelemetry Java agent for
 * every request Jetty serves, see {@link QueryStringSanitizer}. Needs the agent's Jetty instrumentation
 * (enabled by default), which starts that span around the server's handlers. No-op without the agent.
 */
public class SpanQueryRedactionHandler extends HandlerWrapper {
    private static final Logger LOGGER = LogManager.getLogger(SpanQueryRedactionHandler.class);

    public SpanQueryRedactionHandler(org.eclipse.jetty.server.Handler handler) {
        setHandler(handler);
    }

    @Override
    public void handle(String target, Request baseRequest, HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {
        if (baseRequest.getDispatcherType() == DispatcherType.REQUEST) {
            try {
                QueryStringSanitizer.redactUrlQueryOnCurrentSpan(baseRequest.getQueryString());
            } catch (RuntimeException e) {
                // tracing must never fail a request
                LOGGER.debug("Unable to redact the query string on the request span: {}", e.toString());
            }
        }
        super.handle(target, baseRequest, request, response);
    }
}
