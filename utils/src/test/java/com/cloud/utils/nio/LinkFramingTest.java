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
package com.cloud.utils.nio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLSession;

import org.junit.Test;

public class LinkFramingTest {
    @Test
    public void drainsBufferedPlaintextAndTlsRecordsWithoutAnotherSocketRead() throws Exception {
        SSLEngine engine = mock(SSLEngine.class);
        when(engine.getSession()).thenReturn(mock(SSLSession.class));
        SocketChannel channel = mock(SocketChannel.class);
        when(channel.read(any(ByteBuffer.class))).thenAnswer(invocation -> {
            ByteBuffer network = invocation.getArgument(0);
            network.put((byte) 2).put((byte) 1);
            return 2;
        }).thenReturn(0);
        when(engine.unwrap(any(ByteBuffer.class), any(ByteBuffer.class))).thenAnswer(invocation -> {
            ByteBuffer network = invocation.getArgument(0);
            ByteBuffer plaintext = invocation.getArgument(1);
            int frameCount = network.get();
            for (int index = 0; index < frameCount; index++) {
                plaintext.putInt(1).put((byte) (frameCount + index));
            }
            return new SSLEngineResult(SSLEngineResult.Status.OK, SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING,
                    1, frameCount * 5);
        });
        Link link = new Link(new InetSocketAddress(0), null);
        link.setSSLEngine(engine);

        assertArrayEquals(new byte[] {2}, link.read(channel));
        assertArrayEquals(new byte[] {3}, link.read(channel));
        assertArrayEquals(new byte[] {1}, link.read(channel));
        verify(channel, times(1)).read(any(ByteBuffer.class));
        assertNull(link.read(channel));
    }

    @Test
    public void keepsPartialHeaderAndPayloadAcrossReadEvents() throws Exception {
        SSLEngine engine = mock(SSLEngine.class);
        when(engine.getSession()).thenReturn(mock(SSLSession.class));
        when(engine.unwrap(any(ByteBuffer.class), any(ByteBuffer.class))).thenAnswer(invocation -> {
            ByteBuffer network = invocation.getArgument(0);
            ByteBuffer plaintext = invocation.getArgument(1);
            int count = network.remaining();
            plaintext.put(network);
            return new SSLEngineResult(SSLEngineResult.Status.OK, SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING,
                    count, count);
        });
        SocketChannel channel = mock(SocketChannel.class);
        when(channel.read(any(ByteBuffer.class)))
                .thenAnswer(invocation -> putBytes(invocation.getArgument(0), new byte[] {0, 0}))
                .thenReturn(0)
                .thenAnswer(invocation -> putBytes(invocation.getArgument(0), new byte[] {0, 2, 10}))
                .thenReturn(0)
                .thenAnswer(invocation -> putBytes(invocation.getArgument(0), new byte[] {20}));
        Link link = new Link(new InetSocketAddress(0), null);
        link.setSSLEngine(engine);

        assertNull(link.read(channel));
        assertNull(link.read(channel));
        assertArrayEquals(new byte[] {10, 20}, link.read(channel));
    }

    @Test
    public void failsWriteWhenEngineNeedsPeerDataBeforeConsumingFrame() throws Exception {
        SSLEngine engine = mock(SSLEngine.class);
        SSLSession session = mock(SSLSession.class);
        when(session.getPacketBufferSize()).thenReturn(1024);
        when(engine.getSession()).thenReturn(session);
        when(engine.getHandshakeStatus()).thenReturn(SSLEngineResult.HandshakeStatus.NEED_UNWRAP);
        when(engine.wrap(any(ByteBuffer[].class), any(ByteBuffer.class)))
                .thenReturn(new SSLEngineResult(SSLEngineResult.Status.OK, SSLEngineResult.HandshakeStatus.NEED_UNWRAP, 0, 0));
        SocketChannel channel = mock(SocketChannel.class);
        try {
            Link.write(channel, new ByteBuffer[] {ByteBuffer.wrap(new byte[] {1})}, engine);
            fail("Expected an IOException for an incomplete write");
        } catch (IOException exception) {
            assertEquals("SSLEngine requires peer data during write", exception.getMessage());
        }
    }

    private static int putBytes(ByteBuffer buffer, byte[] bytes) {
        buffer.put(bytes);
        return bytes.length;
    }
}
