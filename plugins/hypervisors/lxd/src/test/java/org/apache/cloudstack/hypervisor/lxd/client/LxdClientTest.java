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

package org.apache.cloudstack.hypervisor.lxd.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.cloudstack.hypervisor.lxd.storage.LxdStorageAdaptor;
import org.junit.Assert;
import org.junit.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

public class LxdClientTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void testRemoteRestModeDetection() {
        LxdClient localClient = new LxdClient("https://127.0.0.1:8443");
        Assert.assertFalse(localClient.isRemoteRestMode());

        LxdClient unixClient = new LxdClient("unix://local");
        Assert.assertFalse(unixClient.isRemoteRestMode());

        LxdClient remoteClient = new LxdClient("https://10.0.0.50:8443/");
        Assert.assertTrue(remoteClient.isRemoteRestMode());
        Assert.assertEquals("https://10.0.0.50:8443", remoteClient.getEndpoint());
    }

    @Test
    public void testParseSizeAndMemoryHelpers() {
        Assert.assertEquals(2048L, LxdClient.parseMemoryLimitMB("2GB"));
        Assert.assertEquals(512L, LxdClient.parseMemoryLimitMB("512MB"));
        Assert.assertEquals(1024L, LxdClient.parseMemoryLimitMB("1GiB"));
        Assert.assertEquals(4, LxdClient.parseCpuLimit("4"));
        Assert.assertEquals(1, LxdClient.parseCpuLimit("invalid"));
    }

    @Test
    public void testParseContainersJson() throws Exception {
        String json = "["
                + "{"
                + "  \"name\": \"i-2-5-VM\","
                + "  \"status\": \"Running\","
                + "  \"config\": {\"limits.cpu\": \"2\", \"limits.memory\": \"2GB\", \"image.description\": \"Ubuntu 22.04\"},"
                + "  \"state\": {"
                + "    \"memory\": {\"usage\": 268435456},"
                + "    \"cpu\": {\"usage\": 123456789},"
                + "    \"network\": {"
                + "      \"eth0\": {"
                + "        \"counters\": {\"bytes_received\": 1024, \"bytes_sent\": 2048},"
                + "        \"addresses\": [{\"family\": \"inet\", \"address\": \"10.1.1.15\"}]"
                + "      }"
                + "    }"
                + "  }"
                + "}"
                + "]";

        LxdClient client = new LxdClient("unix://local");
        JsonNode root = mapper.readTree(json);
        Map<String, LxdClient.ContainerInfo> map = client.parseContainersJson(root);

        Assert.assertEquals(1, map.size());
        LxdClient.ContainerInfo info = map.get("i-2-5-VM");
        Assert.assertNotNull(info);
        Assert.assertEquals("Running", info.getState());
        Assert.assertEquals(2, info.getCpus());
        Assert.assertEquals(2048L, info.getMemoryMB());
        Assert.assertEquals(268435456L, info.getMemoryUsageBytes());
        Assert.assertEquals("10.1.1.15", info.getIpAddress());
        Assert.assertEquals(1024L, info.getNetworkRxBytes());
        Assert.assertEquals(2048L, info.getNetworkTxBytes());
    }

    @Test
    public void testValidationRejectsBlankAndInjectionInputs() {
        LxdClient client = new LxdClient("unix://local");
        Assert.assertFalse(client.createContainer("", "ubuntu:22.04", 1, 512));
        Assert.assertFalse(client.createContainer("--force", "ubuntu:22.04", 1, 512));
        Assert.assertFalse(client.createContainer("../evil", "ubuntu:22.04", 1, 512));
        Assert.assertFalse(client.startContainer("vm;rm -rf /"));
        Assert.assertFalse(client.pushFile("vm1", "data", "../etc/passwd"));
        Assert.assertFalse(client.pushFile("vm1", "data", "/var/cache/../etc/passwd"));
        Assert.assertFalse(client.applyCloudInit("", "user-data", null));
        Assert.assertFalse(client.migrateContainer("vm1", ""));
    }

    @Test
    public void testRestApiClientAndStorageFlow() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.2", 0), 0);
        int port = server.getAddress().getPort();

        server.createContext("/1.0", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String resp;
            if ("/1.0/resources".equals(path)) {
                resp = "{\"type\":\"sync\",\"metadata\":{\"cpu\":{\"total\":8},\"memory\":{\"total\":17179869184,\"used\":4294967296},\"storage\":{\"total\":107374182400}}}";
            } else if (path.startsWith("/1.0/operations/") && path.endsWith("/wait")) {
                resp = "{\"type\":\"sync\",\"metadata\":{\"status_code\":200}}";
            } else if ("/1.0/instances".equals(path) && "POST".equals(exchange.getRequestMethod())) {
                resp = "{\"type\":\"async\",\"operation\":\"/1.0/operations/op-1\"}";
            } else if (path.endsWith("/console")) {
                resp = "{\"type\":\"sync\",\"operation\":\"/1.0/operations/op-console\"}";
            } else if (path.endsWith("/files")) {
                resp = "{\"type\":\"sync\"}";
            } else if (path.startsWith("/1.0/storage-pools/default/resources")) {
                resp = "{\"type\":\"sync\",\"metadata\":{\"space\":{\"total\":50000000000,\"used\":10000000000}}}";
            } else if (path.startsWith("/1.0/storage-pools/default/volumes/custom")) {
                resp = "{\"type\":\"sync\",\"metadata\":{}}";
            } else {
                resp = "{\"type\":\"sync\",\"metadata\":{}}";
            }
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            LxdClient restClient = new LxdClient("http://127.0.0.2:" + port);
            Assert.assertTrue(restClient.isRemoteRestMode());
            Assert.assertTrue(restClient.checkConnectivity());

            LxdClient.HostResources res = restClient.getHostResources();
            Assert.assertEquals(8, res.getCpus());
            Assert.assertEquals(17179869184L, res.getTotalMemoryBytes());

            Assert.assertTrue(restClient.createContainer("vm-rest-1", "ubuntu:24.04", 2, 1024));
            Assert.assertTrue(restClient.pushFile("vm-rest-1", "template=domP", "/var/cache/cloud/cmdline"));
            Assert.assertTrue(restClient.applySecurityGroupRules("vm-rest-1", "eth0", "10.1.1.10",
                    Collections.singletonList(Map.of("action", "allow", "protocol", "tcp", "destination_port", "22", "source", "0.0.0.0/0")),
                    Collections.emptyList()));
            String consoleWs = restClient.getConsoleEndpoint("vm-rest-1");
            Assert.assertEquals("ws://127.0.0.2:" + port + "/1.0/operations/op-console/websocket", consoleWs);

            LxdStorageAdaptor restStorage = new LxdStorageAdaptor("default", "zfs", restClient);
            Assert.assertTrue(restStorage.createVolume("vol-rest-1", 1073741824L));
            Assert.assertTrue(restStorage.createSnapshot("vol-rest-1", "snap-1"));
            Assert.assertTrue(restStorage.deleteSnapshot("vol-rest-1", "snap-1"));
            Assert.assertTrue(restStorage.deleteVolume("vol-rest-1"));
            long[] stats = restStorage.getPoolStats();
            Assert.assertEquals(50000000000L, stats[0]);
            Assert.assertEquals(10000000000L, stats[1]);
        } finally {
            server.stop(0);
        }
    }
}

