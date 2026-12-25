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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jetty.server.HttpChannel;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

public class ACSRequestLogTest {

    private static class CapturingRequestLog extends ACSRequestLog {
        private final List<String> lines = new ArrayList<>();

        @Override
        public void write(String line) {
            lines.add(line);
        }
    }

    private String logLine(String method, String uri, String parsedCommand) {
        Request request = Mockito.mock(Request.class);
        Mockito.when(request.getMethod()).thenReturn(method);
        Mockito.when(request.getOriginalURI()).thenReturn(uri);
        Mockito.when(request.getRequestURI()).thenReturn(uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri);
        Mockito.when(request.getParameter("command")).thenReturn(parsedCommand);
        Mockito.when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        Mockito.when(request.getProtocol()).thenReturn("HTTP/1.1");
        Mockito.when(request.getHeader("User-Agent")).thenReturn("test");
        Response response = Mockito.mock(Response.class);
        HttpChannel channel = Mockito.mock(HttpChannel.class);
        Mockito.when(response.getStatus()).thenReturn(200);
        Mockito.when(response.getHttpChannel()).thenReturn(channel);
        CapturingRequestLog log = new CapturingRequestLog();
        log.log(request, response);
        Assert.assertEquals(1, log.lines.size());
        return log.lines.get(0);
    }

    @Test
    public void masksTheValueOfUpdateConfiguration() {
        String line = logLine("GET", "/client/api?command=updateConfiguration&name=ldap.bind.password&value=CONFIG_SECRET&response=json",
                "updateConfiguration");
        Assert.assertFalse(line, line.contains("CONFIG_SECRET"));
        Assert.assertTrue(line, line.contains("\"GET /client/api?command=updateConfiguration&name=ldap.bind.password&value=*****&response=json HTTP/1.1\" 200"));
    }

    @Test
    public void masksTheValueWhenTheCommandIsInThePostBody() {
        String line = logLine("POST", "/client/api?value=CONFIG_SECRET", "updateConfiguration");
        Assert.assertFalse(line, line.contains("CONFIG_SECRET"));
    }

    @Test
    public void masksEncodedNamesAndValuesWithQuotes() {
        String line = logLine("GET", "/client/api?command=updateConfigur%61tion&name=x&%76alue=ab'cd\"CONFIG_SECRET", "updateConfiguration");
        Assert.assertFalse(line, line.contains("CONFIG_SECRET"));
    }

    @Test
    public void keepsTheValueOfOtherCommands() {
        String line = logLine("GET", "/client/api?command=createTags&tags[0].key=a&tags[0].value=b", "createTags");
        Assert.assertTrue(line, line.contains("/client/api?command=createTags&tags[0].key=a&tags[0].value=b HTTP/1.1"));
    }
}
