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

import com.cloud.api.ApiServlet;
import com.cloud.utils.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.RequestLog;
import org.eclipse.jetty.server.RequestLogWriter;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.DateCache;
import org.eclipse.jetty.util.NanoTime;
import org.eclipse.jetty.util.component.ContainerLifeCycle;

import java.net.InetAddress;
import java.util.Locale;
import java.util.TimeZone;

import static org.apache.commons.configuration.DataConfiguration.DEFAULT_DATE_FORMAT;

public class ACSRequestLog extends ContainerLifeCycle implements RequestLog {
    private static final Logger LOGGER = LogManager.getLogger(ACSRequestLog.class);
    private static final ThreadLocal<StringBuilder> buffers =
            ThreadLocal.withInitial(() -> new StringBuilder(256));

    private final DateCache dateCache;
    private final RequestLogWriter writer = new RequestLogWriter();

    public ACSRequestLog() {
        super();
        addBean(writer);

        TimeZone timeZone = TimeZone.getTimeZone("GMT");
        Locale locale = Locale.getDefault();
        dateCache = new DateCache(DEFAULT_DATE_FORMAT, locale, timeZone);
    }

    public void setFilename(String filename) {
        writer.setFilename(filename);
    }

    public void setAppend(boolean append) {
        writer.setAppend(append);
    }

    public void setLogTimeZone(String timeZone) {
        writer.setTimeZone(timeZone);
    }

    @Override
    public void log(Request request, Response response) {
        try {
            String requestURI = StringUtils.cleanString(request.getHttpURI().getPathQuery());
            StringBuilder sb = buffers.get();
            sb.setLength(0);

            InetAddress remoteAddress = ApiServlet.getClientAddress(Request.getRemoteAddr(request),
                    name -> request.getHeaders().get(name));
            long timeStamp = System.currentTimeMillis() - NanoTime.millisSince(request.getBeginNanoTime());
            sb.append(remoteAddress.getHostAddress())
                    .append(" - - [")
                    .append(dateCache.format(timeStamp))
                    .append("] \"")
                    .append(request.getMethod())
                    .append(" ")
                    .append(requestURI)
                    .append(" ")
                    .append(request.getConnectionMetaData().getProtocol())
                    .append("\" ")
                    .append(response.getStatus())
                    .append(" ")
                    .append(Response.getContentBytesWritten(response))
                    .append(" \"-\" \"")
                    .append(request.getHeaders().get("User-Agent"))
                    .append("\"");

            writer.write(sb.toString());
        } catch (Exception e) {
            LOGGER.warn("Unable to log request", e);
        }
    }

    @Override
    protected void doStop() throws Exception {
        buffers.remove();
        super.doStop();
    }
}
