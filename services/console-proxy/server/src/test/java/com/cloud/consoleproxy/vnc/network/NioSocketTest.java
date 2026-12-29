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
package com.cloud.consoleproxy.vnc.network;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.sun.management.UnixOperatingSystemMXBean;

public class NioSocketTest {

    private static final int CONNECTIONS = 50;

    private final OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();

    @Before
    public void setUp() {
        Assume.assumeTrue(os instanceof UnixOperatingSystemMXBean);
    }

    private long openFileDescriptors() {
        return ((UnixOperatingSystemMXBean) os).getOpenFileDescriptorCount();
    }

    private void assertNoFileDescriptorsLeaked(long before) {
        long leaked = openFileDescriptors() - before;
        // Each leaked connection holds at least one, leave some room for unrelated ones
        Assert.assertTrue(leaked + " file descriptors leaked by " + CONNECTIONS + " connections", leaked < CONNECTIONS / 2);
    }

    private void connectAndClose(ServerSocket vncServer) throws IOException {
        NioSocket nioSocket = new NioSocket(vncServer.getInetAddress().getHostAddress(), vncServer.getLocalPort());
        try (Socket ignored = vncServer.accept()) {
            nioSocket.close();
        }
    }

    @Test(timeout = 30000)
    public void closeReleasesAllFileDescriptors() throws IOException {
        try (ServerSocket vncServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            connectAndClose(vncServer);
            long before = openFileDescriptors();
            for (int i = 0; i < CONNECTIONS; i++) {
                connectAndClose(vncServer);
            }
            assertNoFileDescriptorsLeaked(before);
        }
    }

    @Test(timeout = 30000)
    public void failedConnectionReleasesAllFileDescriptors() throws IOException {
        String host = InetAddress.getLoopbackAddress().getHostAddress();
        int closedPort;
        try (ServerSocket unused = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = unused.getLocalPort();
        }
        Assert.assertThrows(IOException.class, () -> new NioSocket(host, closedPort));
        long before = openFileDescriptors();
        for (int i = 0; i < CONNECTIONS; i++) {
            Assert.assertThrows(IOException.class, () -> new NioSocket(host, closedPort));
        }
        assertNoFileDescriptorsLeaked(before);
    }
}
