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

package org.apache.cloudstack.network.ones.client;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.FirewallRule;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.PortMapping;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.Vip;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.apache.cloudstack.network.ones.agent.api.RemoveOnesEdgeCommand;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import com.cloud.agent.api.Answer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/** AvizGatewayClient against a fake Aviz Gateway (/api/v1) over verified TLS. */
public class AvizGatewayClientTest {

    private static final String TOKEN = "op-token";
    private static final String TENANT = "cs0123456789";

    private static KeyPair caKeys;
    private static X509Certificate caCert;
    private static File caPem;

    private HttpsServer server;
    private String url;

    // fake gateway state
    private final Set<String> tenants = ConcurrentHashMap.newKeySet();
    private final AtomicInteger tenantMissingFor = new AtomicInteger();
    private final Map<String, JsonObject> internetAccess = new ConcurrentHashMap<>();
    private final Map<String, JsonObject> vips = new ConcurrentHashMap<>();             // name -> VIP (one tenant)
    private final Map<String, JsonObject> firewallRules = new ConcurrentHashMap<>();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean cannotApply;
    private volatile String refusedRule;        // a firewall rule PUT the gateway refuses
    private volatile String undeletableRule;    // a firewall rule DELETE the gateway refuses
    private volatile String brokenList;         // "vips" or "rules": that list comes back as 200 and not a JSON array
    private volatile boolean brokenRemoval;     // DELETE internet-access answers 200 with an error page, removing nothing
    private volatile String tenantLoopback = "10.1.255.1/32";

    @BeforeClass
    public static void makeCertificates() throws Exception {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        caKeys = TestCertificates.keyPair();
        caCert = TestCertificates.certificate(caKeys, null, caKeys.getPublic(), "CN=Test gateway CA", true, false);
        File dir = Files.createTempDirectory("gw-test-").toFile();
        caPem = TestCertificates.pem(new File(dir, "ca.crt"), caCert);
    }

    @Before
    public void startFakeGateway() throws Exception {
        KeyPair serverKeys = TestCertificates.keyPair();
        X509Certificate serverCert = TestCertificates.certificate(caKeys, caCert, serverKeys.getPublic(), "CN=localhost", false, true);
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("server", serverKeys.getPrivate(), "changeit".toCharArray(), new X509Certificate[]{serverCert, caCert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, "changeit".toCharArray());
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(kmf.getKeyManagers(), null, new SecureRandom());

        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext("/", this::handle);
        server.start();
        url = "https://127.0.0.1:" + server.getAddress().getPort() + "/";
        tenants.add(TENANT);
    }

    @After
    public void stopFakeGateway() {
        server.stop(0);
    }

    // ------------------------------------------------------------------ fake gateway

    private static final String APPLIED = "{\"revision\": 1, \"converged\": true, \"applied\": 1, \"failed\": 0, \"blocked\": 0, \"detail\": []}";

    private void handle(final HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(method + " " + path);
        if (!("Bearer " + TOKEN).equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            reply(ex, 401, "{\"detail\": \"not authenticated\"}");
            return;
        }
        String tenantBase = "/api/v1/tenants/" + TENANT;
        String applied = cannotApply ? APPLIED.replace("\"failed\": 0", "\"failed\": 1") : APPLIED;
        if ("GET".equals(method) && path.equals(tenantBase)) {
            boolean there = tenants.contains(TENANT) && tenantMissingFor.getAndDecrement() <= 0;
            JsonObject t = new JsonObject();
            t.addProperty("name", TENANT);
            t.addProperty("loopback", tenantLoopback);
            reply(ex, there ? 200 : 404, there ? t.toString() : "{\"detail\": \"no such tenant\"}");
        } else if (path.equals(tenantBase + "/internet-access")) {
            if ("PUT".equals(method)) {
                internetAccess.put(TENANT, JsonParser.parseString(body).getAsJsonObject());
                reply(ex, 200, applied);
            } else if ("DELETE".equals(method) && brokenRemoval) {
                reply(ex, 200, "<html>proxy error</html>");
            } else if ("DELETE".equals(method)) {
                reply(ex, internetAccess.remove(TENANT) != null ? 200 : 404, internetAccess.isEmpty() ? applied : "{}");
            }
        } else if (path.equals(tenantBase + "/lb/vips")) {
            if ("GET".equals(method) && "vips".equals(brokenList)) {
                reply(ex, 200, "<html>proxy error</html>");
            } else if ("GET".equals(method)) {
                JsonArray a = new JsonArray();
                vips.values().forEach(a::add);
                reply(ex, 200, a.toString());
            } else {
                JsonObject v = JsonParser.parseString(body).getAsJsonObject();
                String name = v.get("name").getAsString();
                boolean checked = !v.has("health") || !"none".equals(v.getAsJsonObject("health").get("type").getAsString());
                if (checked && tenantLoopback == null) {
                    reply(ex, 422, "{\"detail\": \"health checks on an L3VNI tenant need the tenant's loopback\"}");
                    return;
                }
                if (vips.containsKey(name)) {
                    reply(ex, 409, "{\"detail\": \"exists\"}");
                    return;
                }
                vips.put(name, v);
                reply(ex, 201, applied);
            }
        } else if (path.startsWith(tenantBase + "/lb/vips/")) {
            String name = path.substring((tenantBase + "/lb/vips/").length());
            if ("PUT".equals(method)) {
                if (!vips.containsKey(name)) {
                    reply(ex, 404, "{\"detail\": \"no such VIP\"}");
                    return;
                }
                vips.put(name, JsonParser.parseString(body).getAsJsonObject());
                reply(ex, 200, applied);
            } else if ("DELETE".equals(method)) {
                reply(ex, vips.remove(name) != null ? 200 : 404, applied);
            }
        } else if ("GET".equals(method) && path.equals("/api/v1/firewall/rules") && "rules".equals(brokenList)) {
            reply(ex, 200, "{\"items\": []}");
        } else if ("GET".equals(method) && path.equals("/api/v1/firewall/rules")) {
            JsonArray a = new JsonArray();
            for (JsonObject r : firewallRules.values()) {
                if (query == null || query.equals("tenant=" + r.get("tenant").getAsString())) {
                    a.add(r);
                }
            }
            reply(ex, 200, a.toString());
        } else if (path.startsWith("/api/v1/firewall/rules/")) {
            String name = path.substring("/api/v1/firewall/rules/".length());
            if ("PUT".equals(method)) {
                JsonObject rule = JsonParser.parseString(body).getAsJsonObject();
                if (name.equals(refusedRule)) {
                    reply(ex, 422, "{\"detail\": \"refused\"}");
                    return;
                }
                if (rule.get("established").getAsBoolean() && !"permit".equals(rule.get("action").getAsString())) {
                    reply(ex, 422, "{\"detail\": \"established (reflect) only makes sense on a permit\"}");
                    return;
                }
                firewallRules.put(name, rule);
                reply(ex, 200, applied);
            } else if ("DELETE".equals(method)) {
                if (name.equals(undeletableRule)) {
                    reply(ex, 500, "{\"detail\": \"cannot\"}");
                    return;
                }
                reply(ex, firewallRules.remove(name) != null ? 200 : 404, applied);
            }
        } else {
            reply(ex, 404, "{\"detail\": \"not found\"}");
        }
    }

    private static void reply(final HttpExchange ex, final int status, final String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void existingVip(final String name) {
        JsonObject v = new JsonObject();
        v.addProperty("name", name);
        vips.put(name, v);
    }

    private void existingRule(final String name, final String tenant) {
        existingRule(name, tenant, "deny");
    }

    private void existingRule(final String name, final String tenant, final String action) {
        JsonObject r = new JsonObject();
        r.addProperty("name", name);
        r.addProperty("tenant", tenant);
        r.addProperty("action", action);
        firewallRules.put(name, r);
    }

    private AvizGatewayClient client(final String token) {
        AvizGatewayClient c = new AvizGatewayClient(url, token, caPem.getAbsolutePath());
        c.tenantPollMs = 10;
        c.tenantWaitMs = 500;
        return c;
    }

    private static ConfigureOnesEdgeCommand edge(final String sourceNat, final List<PortMapping> mappings) {
        return new ConfigureOnesEdgeCommand(TENANT, sourceNat, mappings,
                Collections.singletonList(new Vip("cs-lb-9", "203.0.113.102", 80, "tcp", 8080, Arrays.asList("10.1.64.10", "10.1.64.12"), true)),
                Arrays.asList(new FirewallRule(TENANT + "-fw-0", "198.51.100.0/24", "10.1.64.10/32", "tcp", 22, true),
                        new FirewallRule(TENANT + "-fw-1", "0.0.0.0/0", "10.1.64.10/32", "tcp", 22, false)));
    }

    private static List<PortMapping> ssh() {
        return Collections.singletonList(new PortMapping("203.0.113.101", "10.1.64.10", "tcp", 2222, 22));
    }

    private int indexOf(final String request) {
        int i = requests.indexOf(request);
        Assert.assertTrue(request + " not in " + requests, i >= 0);
        return i;
    }

    // ------------------------------------------------------------------ configure

    @Test
    public void configurePutsTheWholeEdgeOnTheGateway() {
        Answer a = client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertTrue(a.getDetails(), a.getResult());
        JsonObject access = internetAccess.get(TENANT);
        Assert.assertEquals("203.0.113.100", access.getAsJsonArray("pool").get(0).getAsString());
        Assert.assertTrue(access.get("enabled").getAsBoolean());
        JsonObject e = access.getAsJsonArray("elastic_ips").get(0).getAsJsonObject();
        Assert.assertEquals("203.0.113.101", e.get("external").getAsString());
        Assert.assertEquals("10.1.64.10", e.get("local").getAsString());
        Assert.assertEquals(2222, e.get("external_port").getAsInt());
        Assert.assertEquals(22, e.get("local_port").getAsInt());

        JsonObject vip = vips.get("cs-lb-9");
        Assert.assertEquals("203.0.113.102", vip.get("address").getAsString());
        Assert.assertEquals(8080, vip.get("backend_port").getAsInt());
        Assert.assertEquals(2, vip.getAsJsonArray("backends").size());
        Assert.assertTrue(vip.get("src_ip_sticky").getAsBoolean());

        JsonObject permit = firewallRules.get(TENANT + "-fw-0");
        Assert.assertEquals(TENANT, permit.get("tenant").getAsString());
        Assert.assertEquals("198.51.100.0/24", permit.get("src").getAsString());
        Assert.assertEquals("10.1.64.10/32", permit.get("dst").getAsString());
        Assert.assertEquals("22", permit.get("dst_ports").getAsString());
        Assert.assertEquals("permit", permit.get("action").getAsString());
        Assert.assertTrue(permit.get("established").getAsBoolean());
        Assert.assertEquals("deny", firewallRules.get(TENANT + "-fw-1").get("action").getAsString());
        Assert.assertFalse(firewallRules.get(TENANT + "-fw-1").get("established").getAsBoolean());
    }

    @Test
    public void firewallRulesGoOnBeforeAnythingIsMapped() {
        client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        int lastRule = indexOf("PUT /api/v1/firewall/rules/" + TENANT + "-fw-1");
        Assert.assertTrue(requests.toString(), lastRule < indexOf("PUT /api/v1/tenants/" + TENANT + "/internet-access"));
        Assert.assertTrue(requests.toString(), lastRule < indexOf("POST /api/v1/tenants/" + TENANT + "/lb/vips"));
    }

    private static boolean accepted(final String report) {
        try {
            AvizGatewayClient.expectOk(new AvizGatewayClient.Reply(200, report), "change");
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    @Test
    public void onlyAReportOfAnAppliedChangeCountsAsSuccess() {
        Assert.assertTrue(accepted(APPLIED));
        // converged false with no detail: the change needs another background cycle, not an error
        Assert.assertTrue(accepted("{\"revision\": 2, \"converged\": false, \"applied\": 3, \"failed\": 0, \"blocked\": 0, \"detail\": []}"));
        Assert.assertTrue(accepted(""));      // e.g. 204 without a body

        Assert.assertFalse(accepted(APPLIED.replace("\"failed\": 0", "\"failed\": 1")));
        Assert.assertFalse(accepted(APPLIED.replace("\"blocked\": 0", "\"blocked\": 1")));
        Assert.assertFalse(accepted("{\"revision\": 3, \"converged\": false, \"rolled_back\": true, \"failed\": 0, \"blocked\": 0, \"detail\": []}"));
        Assert.assertFalse(accepted("{\"revision\": 4, \"converged\": false, \"failed\": 0, \"blocked\": 0, "
                + "\"detail\": [\"daemon is in observe mode\"]}"));
    }

    @Test
    public void deniesGoOnBeforePermits() {
        client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertTrue(requests.toString(), indexOf("PUT /api/v1/firewall/rules/" + TENANT + "-fw-1")
                < indexOf("PUT /api/v1/firewall/rules/" + TENANT + "-fw-0"));
    }

    @Test
    public void anUpdateThatStopsPartWayKeepsTheOldGuards() {
        existingRule(TENANT + "-fw-old", TENANT);       // guards a mapping of the previous edge
        refusedRule = TENANT + "-fw-0";

        Answer a = client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(firewallRules.containsKey(TENANT + "-fw-old"));
        Assert.assertTrue(firewallRules.containsKey(TENANT + "-fw-1"));       // the new deny is already on
        Assert.assertTrue("nothing mapped before the rules are all on", internetAccess.isEmpty() && vips.isEmpty());
    }

    @Test
    public void aStalePermitGoesBeforeAnythingIsMappedAndAStaleDenyAfter() {
        existingRule(TENANT + "-fw-oldpermit", TENANT, "permit");   // e.g. left by a run that failed part way
        existingRule(TENANT + "-fw-olddeny", TENANT, "deny");

        Assert.assertTrue(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());

        int permitGone = indexOf("DELETE /api/v1/firewall/rules/" + TENANT + "-fw-oldpermit");
        Assert.assertTrue(requests.toString(), indexOf("PUT /api/v1/firewall/rules/" + TENANT + "-fw-0") < permitGone);
        Assert.assertTrue(requests.toString(), permitGone < indexOf("PUT /api/v1/tenants/" + TENANT + "/internet-access"));
        Assert.assertTrue(requests.toString(), permitGone < indexOf("POST /api/v1/tenants/" + TENANT + "/lb/vips"));
        Assert.assertTrue(requests.toString(), indexOf("DELETE /api/v1/firewall/rules/" + TENANT + "-fw-olddeny")
                > indexOf("POST /api/v1/tenants/" + TENANT + "/lb/vips"));
        Assert.assertFalse(firewallRules.containsKey(TENANT + "-fw-oldpermit"));
        Assert.assertFalse(firewallRules.containsKey(TENANT + "-fw-olddeny"));
    }

    @Test
    public void aStalePermitThatCannotBeRemovedStopsTheUpdateBeforeAnythingIsMapped() {
        existingRule(TENANT + "-fw-oldpermit", TENANT, "permit");
        undeletableRule = TENANT + "-fw-oldpermit";

        Assert.assertFalse(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());

        Assert.assertTrue("nothing mapped while the old permit is there", internetAccess.isEmpty() && vips.isEmpty());
    }

    @Test
    public void staleObjectsOfThePluginGoAndTheOperatorsStay() {
        existingVip("cs-lb-3");
        existingVip("manual-web");
        existingRule(TENANT + "-fw-7", TENANT);
        existingRule("ops-allow-ssh", TENANT);
        existingRule("cs9999999999-fw-0", "cs9999999999");     // another tenant's

        Assert.assertTrue(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());

        Assert.assertEquals(new java.util.HashSet<>(Arrays.asList("cs-lb-9", "manual-web")), vips.keySet());
        Assert.assertEquals(new java.util.HashSet<>(Arrays.asList(TENANT + "-fw-0", TENANT + "-fw-1", "ops-allow-ssh", "cs9999999999-fw-0")),
                firewallRules.keySet());
        Assert.assertTrue(requests.toString(), indexOf("DELETE /api/v1/firewall/rules/" + TENANT + "-fw-7")
                > indexOf("PUT /api/v1/tenants/" + TENANT + "/internet-access"));
    }

    @Test
    public void anExistingVipIsReplaced() {
        existingVip("cs-lb-9");

        Assert.assertTrue(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());

        indexOf("PUT /api/v1/tenants/" + TENANT + "/lb/vips/cs-lb-9");
        Assert.assertEquals(8080, vips.get("cs-lb-9").get("backend_port").getAsInt());
    }

    @Test
    public void vipMembersAreHealthCheckedWhenTheTenantHasALoopback() {
        Assert.assertTrue(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());
        Assert.assertFalse(vips.get("cs-lb-9").has("health"));      // the gateway's default TCP check
    }

    @Test
    public void aUdpVipIsNeverGivenTheGatewaysTcpProbe() {
        ConfigureOnesEdgeCommand udp = new ConfigureOnesEdgeCommand(TENANT, "203.0.113.100", ssh(),
                Collections.singletonList(new Vip("cs-lb-9", "203.0.113.102", 53, "udp", 5353, Arrays.asList("10.1.64.10"), true)),
                Collections.emptyList());

        Answer a = client(TOKEN).configureEdge(udp);

        // a UDP-only member would fail a TCP check and leave the VIP with no healthy member
        Assert.assertTrue(a.getDetails(), a.getResult());
        Assert.assertEquals("none", vips.get("cs-lb-9").getAsJsonObject("health").get("type").getAsString());
    }

    @Test
    public void withoutATenantLoopbackVipsGoWithoutHealthChecks() {
        tenantLoopback = null;

        Answer a = client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertTrue(a.getDetails(), a.getResult());
        Assert.assertEquals("none", vips.get("cs-lb-9").getAsJsonObject("health").get("type").getAsString());
    }

    @Test
    public void itWaitsForOnesToPutTheTenantOnTheGateway() {
        tenantMissingFor.set(3);

        Assert.assertTrue(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());
        Assert.assertEquals(4, Collections.frequency(requests, "GET /api/v1/tenants/" + TENANT));
    }

    @Test
    public void aTenantThatNeverArrivesFailsAndChangesNothing() {
        tenants.clear();

        Answer a = client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(a.getDetails(), a.getDetails().contains("does not have the tenant"));
        Assert.assertTrue(internetAccess.isEmpty() && vips.isEmpty() && firewallRules.isEmpty());
    }

    @Test
    public void withoutASourceNatAddressInternetAccessGoes() {
        JsonObject old = new JsonObject();
        internetAccess.put(TENANT, old);

        Assert.assertTrue(client(TOKEN).configureEdge(edge(null, Collections.emptyList())).getResult());
        Assert.assertFalse(internetAccess.containsKey(TENANT));
    }

    @Test
    public void portForwardsWithoutASourceNatAddressFail() {
        Answer a = client(TOKEN).configureEdge(edge(null, ssh()));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(a.getDetails(), a.getDetails().contains("source NAT"));
    }

    @Test
    public void whatTheGatewayCannotApplyFails() {
        cannotApply = true;

        Answer a = client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(a.getDetails(), a.getDetails().contains("could not apply"));
    }

    @Test
    public void aWrongTokenFails() {
        Answer a = client("stolen").configureEdge(edge("203.0.113.100", ssh()));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(a.getDetails(), a.getDetails().contains("401"));
    }

    // ------------------------------------------------------------------ remove

    @Test
    public void removeTakesThePluginsEdgeAway() {
        client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));
        existingVip("manual-web");
        existingRule("ops-allow-ssh", TENANT);

        Answer a = client(TOKEN).removeEdge(new RemoveOnesEdgeCommand(TENANT));

        Assert.assertTrue(a.getDetails(), a.getResult());
        Assert.assertTrue(internetAccess.isEmpty());
        Assert.assertEquals(Collections.singleton("manual-web"), vips.keySet());
        Assert.assertEquals(Collections.singleton("ops-allow-ssh"), firewallRules.keySet());
    }

    @Test
    public void aListThatIsNotAJsonArrayFailsTheRemovalInsteadOfSkippingIt() {
        client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));

        for (String list : Arrays.asList("vips", "rules")) {
            brokenList = list;
            Answer a = client(TOKEN).removeEdge(new RemoveOnesEdgeCommand(TENANT));
            Assert.assertFalse(list, a.getResult());
            Assert.assertTrue(a.getDetails(), a.getDetails().contains("not a JSON array"));
        }
        Assert.assertTrue("the rules stay", firewallRules.containsKey(TENANT + "-fw-0"));
    }

    @Test
    public void aRuleListThatIsNotAJsonArrayStopsAnUpdateBeforeAnythingIsMapped() {
        brokenList = "rules";

        Assert.assertFalse(client(TOKEN).configureEdge(edge("203.0.113.100", ssh())).getResult());
        Assert.assertTrue(internetAccess.isEmpty() && vips.isEmpty());
    }

    @Test
    public void aWriteAnsweredWithAnErrorPageFailsTheRemovalInsteadOfEndingIt() {
        client(TOKEN).configureEdge(edge("203.0.113.100", ssh()));
        brokenRemoval = true;

        Answer a = client(TOKEN).removeEdge(new RemoveOnesEdgeCommand(TENANT));

        Assert.assertFalse(a.getResult());
        Assert.assertTrue(a.getDetails(), a.getDetails().contains("not an apply report"));
        Assert.assertFalse("still mapped", internetAccess.isEmpty());
    }

    @Test
    public void aWriteIsDoneOnAnApplyReportOrAnEmptyBodyOnly() throws Exception {
        AvizGatewayClient.expectOk(new AvizGatewayClient.Reply(200, APPLIED), "put");
        AvizGatewayClient.expectOk(new AvizGatewayClient.Reply(204, ""), "delete");
        for (String body : Arrays.asList("<html>proxy error</html>", "[]", "\"ok\"", "{\"revision\": 7,", "{}",
                "{\"detail\": \"proxy error\"}", "{\"revision\": \"7\", \"converged\": true}", "{\"revision\": 7}")) {
            try {
                AvizGatewayClient.expectOk(new AvizGatewayClient.Reply(200, body), "put");
                Assert.fail(body);
            } catch (java.io.IOException e) {
                Assert.assertTrue(e.getMessage(), e.getMessage().contains("not an apply report"));
            }
        }
    }

    @Test
    public void removingWhatIsAlreadyGoneSucceeds() {
        Assert.assertTrue(client(TOKEN).removeEdge(new RemoveOnesEdgeCommand(TENANT)).getResult());
    }
}
