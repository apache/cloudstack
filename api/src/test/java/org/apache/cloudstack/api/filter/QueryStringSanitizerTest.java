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

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

public class QueryStringSanitizerTest {

    @Test
    public void onlyCommandAndResponseValuesAreKept() {
        Assert.assertEquals("command=listZones&apikey=REDACTED&apiKey=REDACTED&signature=REDACTED&Signature=REDACTED"
                        + "&sessionkey=REDACTED&response=json",
                QueryStringSanitizer.sanitize("command=listZones&apikey=A&apiKey=B&signature=D&Signature=E&sessionkey=F&response=json"));
        Assert.assertEquals("COMMAND=listZones&Response=json&id=REDACTED",
                QueryStringSanitizer.sanitize("COMMAND=listZones&Response=json&id=42"));
    }

    @Test
    public void credentialsInAnyFormAreRedacted() {
        // details maps, configuration values, user data, look-alike and encoded names, values hiding credentials
        String q = "command=addImageStore&details[-0].key=secretkey&details%5B0%5D.value=LEAK1&name=x.password&value=LEAK2"
                + "&userdata=LEAK3&%C5%BFignature=LEAK4&ap%C4%B1key=LEAK5&url=cifs%3A%2F%2Fh%2Fs%3Fpassword%3DLEAK6";
        String out = QueryStringSanitizer.sanitize(q);
        Assert.assertFalse(out, out.contains("LEAK"));
        Assert.assertEquals("command=addImageStore&details[-0].key=REDACTED&details%5B0%5D.value=REDACTED&name=REDACTED"
                + "&value=REDACTED&userdata=REDACTED&%C5%BFignature=REDACTED&ap%C4%B1key=REDACTED&url=REDACTED", out);
    }

    @Test
    public void structureIsPreservedExceptForValues() {
        Assert.assertEquals("&a=REDACTED", QueryStringSanitizer.sanitize("&a=1"));
        Assert.assertEquals("a=REDACTED&", QueryStringSanitizer.sanitize("a=1&"));
        Assert.assertEquals("&&a=REDACTED&&REDACTED&b=REDACTED", QueryStringSanitizer.sanitize("&&a=1&&flag&b=2"));
        // a value with an unencoded '&': a tail without '=' is redacted, a tail that looks like a pair keeps its name
        Assert.assertEquals("password=REDACTED&REDACTED&cd=REDACTED", QueryStringSanitizer.sanitize("password=ab&secret&cd=ef"));
        Assert.assertEquals("a=REDACTED", QueryStringSanitizer.sanitize("a==1"));
        Assert.assertEquals("=REDACTED", QueryStringSanitizer.sanitize("=x"));
        Assert.assertEquals("%zz=REDACTED&REDACTED", QueryStringSanitizer.sanitize("%zz=1&%"));
        Assert.assertNull(QueryStringSanitizer.sanitize(null));
        Assert.assertEquals("", QueryStringSanitizer.sanitize(""));
    }

    @Test(timeout = 2000)
    public void longCraftedQueriesAreHandledInLinearTime() {
        StringBuilder q = new StringBuilder("command=listZones&x[");
        for (int i = 0; i < 200_000; i++) {
            q.append('+');
        }
        q.append("y=1");
        for (int i = 0; i < 50_000; i++) {
            q.append("&a=b");
        }
        String out = QueryStringSanitizer.sanitize(q.toString());
        Assert.assertTrue(out.startsWith("command=listZones&x["));
        Assert.assertFalse(out.contains("a=b"));
        // separators only, or one '=' at the very end: no rescanning per segment
        Assert.assertEquals(200_000, QueryStringSanitizer.sanitize("&".repeat(200_000)).length());
        Assert.assertTrue(QueryStringSanitizer.sanitize("&".repeat(200_000) + "x=1").endsWith("x=REDACTED"));
    }

    private static Span span(boolean recording) {
        Span span = Mockito.mock(Span.class, Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(recording).when(span).isRecording();
        Mockito.doReturn(SpanContext.getInvalid()).when(span).getSpanContext();
        return span;
    }

    @Test
    public void urlQueryOfTheCurrentSpanIsReplaced() {
        Span span = span(true);
        try (Scope ignored = Context.root().with(span).makeCurrent()) {
            QueryStringSanitizer.redactUrlQueryOnCurrentSpan("cmd=auth&vm=v&sid=VNCPASSWORD&APIKEY=K&SIGNATURE=S");
        }
        Mockito.verify(span).setAttribute(QueryStringSanitizer.URL_QUERY, "cmd=REDACTED&vm=REDACTED&sid=REDACTED&APIKEY=REDACTED&SIGNATURE=REDACTED");
    }

    @Test
    public void nothingIsSetWithoutARecordingSpanOrQuery() {
        Span notRecording = span(false);
        try (Scope ignored = Context.root().with(notRecording).makeCurrent()) {
            QueryStringSanitizer.redactUrlQueryOnCurrentSpan("apikey=K");
        }
        Mockito.verify(notRecording, Mockito.never()).setAttribute(Mockito.eq(QueryStringSanitizer.URL_QUERY), Mockito.anyString());
        Span recording = span(true);
        try (Scope ignored = Context.root().with(recording).makeCurrent()) {
            QueryStringSanitizer.redactUrlQueryOnCurrentSpan(null);
        }
        Mockito.verify(recording, Mockito.never()).setAttribute(Mockito.eq(QueryStringSanitizer.URL_QUERY), Mockito.anyString());
    }
}
