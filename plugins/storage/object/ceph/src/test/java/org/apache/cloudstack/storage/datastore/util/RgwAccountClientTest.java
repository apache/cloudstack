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
package org.apache.cloudstack.storage.datastore.util;

import com.cloud.utils.exception.CloudRuntimeException;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class RgwAccountClientTest {

    private static final String ACCOUNTS_WRITE = "{\"caps\":[{\"type\":\"accounts\",\"perm\":\"*\"}]}";

    private HttpServer gateway;

    @Before
    public void setUp() throws IOException {
        gateway = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        gateway.start();
    }

    @After
    public void tearDown() {
        gateway.stop(0);
    }

    private void answer(String resource, int status, String body) {
        gateway.createContext("/admin/" + resource, exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private RgwAccountClient client(int port) {
        return new RgwAccountClient("http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + port + "/admin", "ak", "sk");
    }

    private String unsupportedReason(int info, int account, String user) {
        answer("info", info, "{}");
        answer("account", account, "{}");
        answer("user", 200, user);
        return client(gateway.getAddress().getPort()).unsupportedReason();
    }

    @Test
    public void testGatewayWithAccountsIsSupported() {
        // Squid answers 403 to account reads
        assertNull(unsupportedReason(200, 403, ACCOUNTS_WRITE));
    }

    @Test
    public void testGatewayWithoutInfoIsTooOld() {
        assertTrue(unsupportedReason(405, 405, ACCOUNTS_WRITE).contains("predates RGW accounts"));
    }

    @Test
    public void testGatewayWithoutAccountsIsTooOld() {
        assertTrue(unsupportedReason(200, 405, ACCOUNTS_WRITE).contains("does not implement RGW accounts"));
    }

    @Test
    public void testMissingAccountsCapabilityIsNamed() {
        assertTrue(unsupportedReason(200, 403, "{\"caps\":[]}").contains("missing the 'accounts' capability"));
    }

    @Test
    public void testGatewayErrorIsNoAnswer() {
        assertThrows(CloudRuntimeException.class, () -> unsupportedReason(503, 503, ACCOUNTS_WRITE));
    }

    @Test(timeout = 15000)
    public void testHangingGatewayIsGivenUpOnEarly() throws IOException {
        // accepts the connection and never answers
        try (ServerSocket hanging = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertThrows(CloudRuntimeException.class, () -> client(hanging.getLocalPort()).unsupportedReason());
        }
    }
}
