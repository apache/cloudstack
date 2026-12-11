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
package org.apache.cloudstack;

import javax.servlet.DispatcherType;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

public class SpanQueryRedactionHandlerTest {

    @Test
    public void queryIsRedactedOnTheRequestSpanBeforeTheWrappedHandlersRun() throws Exception {
        Handler inner = Mockito.mock(Handler.class);
        SpanQueryRedactionHandler handler = new SpanQueryRedactionHandler(inner);
        handler.start();
        Request base = Mockito.mock(Request.class);
        Mockito.when(base.getQueryString()).thenReturn("command=listZones&APIKey=K&password=P");
        Mockito.when(base.getDispatcherType()).thenReturn(DispatcherType.REQUEST);
        HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
        Span span = Mockito.mock(Span.class, Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(true).when(span).isRecording();
        Mockito.doReturn(SpanContext.getInvalid()).when(span).getSpanContext();

        try (Scope ignored = Context.root().with(span).makeCurrent()) {
            handler.handle("/", base, request, response);
        } finally {
            handler.stop();
        }

        InOrder order = Mockito.inOrder(span, inner);
        order.verify(span).setAttribute(AttributeKey.stringKey("url.query"), "command=listZones&APIKey=REDACTED&password=REDACTED");
        order.verify(inner).handle("/", base, request, response);
    }

    @Test
    public void laterDispatchesOfTheSameRequestDoNotTouchTheCurrentSpan() throws Exception {
        Handler inner = Mockito.mock(Handler.class);
        SpanQueryRedactionHandler handler = new SpanQueryRedactionHandler(inner);
        Request base = Mockito.mock(Request.class);
        Mockito.when(base.getQueryString()).thenReturn("apikey=K");
        Mockito.when(base.getDispatcherType()).thenReturn(DispatcherType.ASYNC);
        Span span = Mockito.mock(Span.class, Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(true).when(span).isRecording();
        Mockito.doReturn(SpanContext.getInvalid()).when(span).getSpanContext();
        handler.start();
        try (Scope ignored = Context.root().with(span).makeCurrent()) {
            handler.handle("/", base, Mockito.mock(HttpServletRequest.class), Mockito.mock(HttpServletResponse.class));
        } finally {
            handler.stop();
        }
        Mockito.verify(span, Mockito.never()).setAttribute(Mockito.eq(AttributeKey.stringKey("url.query")), Mockito.anyString());
        Mockito.verify(inner).handle(Mockito.eq("/"), Mockito.eq(base), Mockito.any(), Mockito.any());
    }

    @Test
    public void aFailingRedactionDoesNotFailTheRequest() throws Exception {
        Handler inner = Mockito.mock(Handler.class);
        SpanQueryRedactionHandler handler = new SpanQueryRedactionHandler(inner);
        Request base = Mockito.mock(Request.class);
        Mockito.when(base.getQueryString()).thenReturn("apikey=K");
        Mockito.when(base.getDispatcherType()).thenReturn(DispatcherType.REQUEST);
        Span span = Mockito.mock(Span.class, Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(true).when(span).isRecording();
        Mockito.doReturn(SpanContext.getInvalid()).when(span).getSpanContext();
        Mockito.doThrow(new IllegalStateException("broken span")).when(span).setAttribute(Mockito.eq(AttributeKey.stringKey("url.query")), Mockito.anyString());
        handler.start();
        try (Scope ignored = Context.root().with(span).makeCurrent()) {
            handler.handle("/", base, Mockito.mock(HttpServletRequest.class), Mockito.mock(HttpServletResponse.class));
        } finally {
            handler.stop();
        }
        Mockito.verify(inner).handle(Mockito.eq("/"), Mockito.eq(base), Mockito.any(), Mockito.any());
    }
}
