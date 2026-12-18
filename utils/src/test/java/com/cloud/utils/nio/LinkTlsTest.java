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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;

import org.apache.cloudstack.utils.security.CertUtils;
import org.apache.cloudstack.utils.security.SSLUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

public class LinkTlsTest {
    private static final char[] PASSWORD = "password".toCharArray();
    private static SSLContext serverContext;
    private static SSLContext clientContext;

    private ServerSocketChannel listener;
    private SocketChannel client;
    private SocketChannel server;
    private SSLEngine clientEngine;
    private SSLEngine serverEngine;
    private ExecutorService executor;

    @BeforeClass
    public static void setUpContexts() throws Exception {
        KeyPair keyPair = CertUtils.generateRandomKeyPair(2048);
        X509Certificate cert = CertUtils.generateV3Certificate(null, keyPair, keyPair.getPublic(), "CN=localhost",
                "SHA256WithRSAEncryption", 1, null, null);
        KeyStore ks = KeyStore.getInstance("JKS");
        ks.load(null, PASSWORD);
        ks.setKeyEntry("server", keyPair.getPrivate(), PASSWORD, new Certificate[] {cert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, PASSWORD);

        serverContext = SSLUtils.getSSLContextWithLatestProtocolVersion();
        serverContext.init(kmf.getKeyManagers(), null, new SecureRandom());
        clientContext = SSLUtils.getSSLContextWithLatestProtocolVersion();
        clientContext.init(null, new TrustManager[] {new TrustAllManager()}, new SecureRandom());
    }

    @Before
    public void setUp() throws Exception {
        executor = Executors.newSingleThreadExecutor();
        listener = ServerSocketChannel.open();
        listener.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        client = SocketChannel.open(listener.getLocalAddress());
        server = listener.accept();
        client.configureBlocking(false);
        server.configureBlocking(false);

        serverEngine = serverContext.createSSLEngine();
        serverEngine.setUseClientMode(false);
        clientEngine = clientContext.createSSLEngine("localhost", 0);
        clientEngine.setUseClientMode(true);
        serverEngine.beginHandshake();
        clientEngine.beginHandshake();
    }

    @After
    public void tearDown() throws Exception {
        executor.shutdownNow();
        client.close();
        server.close();
        listener.close();
    }

    @Test
    public void negotiatesTls13AndKeepsDataSentRightAfterHandshake() throws Exception {
        // Delay server reads so the client's Finished and first frame arrive together
        SocketChannel slowServer = slowReadChannel(server);
        Future<Link> serverHandshake = executor.submit(() -> {
            Link link = new Link((InetSocketAddress) server.getRemoteAddress(), null);
            assertTrue(Link.doHandshake(slowServer, serverEngine, 10, link));
            return link;
        });
        assertTrue(Link.doHandshake(client, clientEngine, 10));
        byte[] payload = "startup".getBytes();
        Link.write(client, new ByteBuffer[] {ByteBuffer.wrap(payload)}, clientEngine);

        Link serverLink = serverHandshake.get(30, TimeUnit.SECONDS);
        assertEquals("TLSv1.3", serverEngine.getSession().getProtocol());
        assertArrayEquals(payload, readFrame(serverLink, server));
    }

    @Test
    public void exchangesLargeAndBackToBackFramesBothWays() throws Exception {
        Link serverLink = new Link((InetSocketAddress) server.getRemoteAddress(), null);
        Link clientLink = new Link((InetSocketAddress) client.getRemoteAddress(), null);
        handshake(serverLink, clientLink);

        Random random = new Random(42);
        byte[] large = new byte[300 * 1024];
        random.nextBytes(large);
        byte[] small = {1, 2, 3};
        byte[] empty = {};

        for (byte[] frame : new byte[][] {large, small, empty}) {
            Link.write(client, new ByteBuffer[] {ByteBuffer.wrap(frame)}, clientEngine);
        }
        assertArrayEquals(large, readFrame(serverLink, server));
        assertArrayEquals(small, readFrame(serverLink, server));
        assertArrayEquals(empty, readFrame(serverLink, server));

        Link.write(server, new ByteBuffer[] {ByteBuffer.wrap(small), ByteBuffer.wrap(large)}, serverEngine);
        byte[] combined = new byte[small.length + large.length];
        System.arraycopy(small, 0, combined, 0, small.length);
        System.arraycopy(large, 0, combined, small.length, large.length);
        assertArrayEquals(combined, readFrame(clientLink, client));
    }

    @Test
    public void survivesPeerRequestedKeyUpdate() throws Exception {
        Link serverLink = new Link((InetSocketAddress) server.getRemoteAddress(), null);
        Link clientLink = new Link((InetSocketAddress) client.getRemoteAddress(), null);
        handshake(serverLink, clientLink);

        // One-way traffic; run with a low jdk.tls.keyLimits security property to force KeyUpdates
        byte[] frame = new byte[64 * 1024];
        for (int i = 0; i < 64; i++) {
            Link.write(client, new ByteBuffer[] {ByteBuffer.wrap(frame)}, clientEngine);
            assertArrayEquals(frame, readFrame(serverLink, server));
        }
        byte[] reply = {7};
        Link.write(server, new ByteBuffer[] {ByteBuffer.wrap(reply)}, serverEngine);
        assertArrayEquals(reply, readFrame(clientLink, client));
    }

    private void handshake(Link serverLink, Link clientLink) throws Exception {
        Future<Boolean> serverHandshake = executor.submit(() -> Link.doHandshake(server, serverEngine, 10, serverLink));
        assertTrue(Link.doHandshake(client, clientEngine, 10, clientLink));
        assertTrue(serverHandshake.get(30, TimeUnit.SECONDS));
    }

    private static byte[] readFrame(Link link, SocketChannel channel) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            byte[] frame = link.read(channel);
            if (frame != null) {
                return frame;
            }
            Thread.sleep(5);
        }
        assertNotNull("Timed out waiting for a frame", null);
        return null;
    }

    private static SocketChannel slowReadChannel(SocketChannel real) throws IOException {
        SocketChannel channel = mock(SocketChannel.class);
        when(channel.read(any(ByteBuffer.class))).thenAnswer(invocation -> {
            Thread.sleep(200);
            return real.read((ByteBuffer) invocation.getArgument(0));
        });
        when(channel.write(any(ByteBuffer.class))).thenAnswer(invocation -> real.write((ByteBuffer) invocation.getArgument(0)));
        when(channel.getRemoteAddress()).thenReturn(real.getRemoteAddress());
        when(channel.getLocalAddress()).thenReturn(real.getLocalAddress());
        return channel;
    }
}
