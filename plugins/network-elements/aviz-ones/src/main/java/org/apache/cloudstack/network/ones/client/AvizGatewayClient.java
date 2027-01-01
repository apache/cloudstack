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

import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.FirewallRule;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.PortMapping;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.Vip;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.apache.cloudstack.network.ones.agent.api.RemoveOnesEdgeCommand;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpEntityEnclosingRequestBase;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.agent.api.Answer;
import com.cloud.utils.exception.CloudRuntimeException;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Client for the Aviz Gateway REST API (/api/v1): a ONES tenant's edge, i.e. its internet access
 * (outbound translation and port forwards), load-balancer VIPs and firewall rules. The tenant
 * itself reaches the gateway through ONES; this adds what CloudStack decides on top of it.
 * Authenticates with a gateway API token (role operator); TLS is always verified.
 *
 * Only what this plugin made is ever changed or removed: VIPs named {@value #VIP_PREFIX}... and
 * firewall rules named after the tenant plus {@value #FIREWALL_INFIX}..., so rules an operator
 * adds by hand stay. A client holds a connection pool: close it after use.
 */
public class AvizGatewayClient implements Closeable {

    private static final Logger LOG = LogManager.getLogger(AvizGatewayClient.class);

    public static final String VIP_PREFIX = "cs-lb-";
    public static final String FIREWALL_INFIX = "-fw-";
    /** Outbound translation sessions one tenant may hold on the gateway. */
    static final int SESSION_LIMIT = 10000;

    private final String base;
    private final String token;
    private final CloseableHttpClient http;
    long tenantWaitMs = 180_000;
    long tenantPollMs = 5_000;

    public AvizGatewayClient(final String url, final String token, final String caCertPath) {
        this.base = (url.endsWith("/") ? url.substring(0, url.length() - 1) : url) + "/api/v1";
        this.token = token;
        try {
            SSLContext ssl = SSLContext.getInstance("TLS");
            TrustManagerFactory tmf = null;
            if (caCertPath != null) {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                ks.load(null, null);
                try (InputStream in = new FileInputStream(caCertPath)) {
                    int i = 0;
                    for (java.security.cert.Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                        ks.setCertificateEntry("gw-" + i++, c);
                    }
                }
                tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ks);
            }
            ssl.init(null, tmf != null ? tmf.getTrustManagers() : null, new SecureRandom());
            this.http = HttpClients.custom()
                    .setSSLSocketFactory(new SSLConnectionSocketFactory(ssl))
                    .setDefaultRequestConfig(RequestConfig.custom().setConnectTimeout(10000).setSocketTimeout(60000).build())
                    .build();
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to set up the Aviz Gateway client: " + e.getMessage(), e);
        }
    }

    /** Closes the client's connection pool. */
    @Override
    public void close() {
        try {
            http.close();
        } catch (IOException e) {
            LOG.debug("Closing the Aviz Gateway client at {}: {}", base, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- commands

    /**
     * Makes the tenant's edge on the gateway what the command says. Order keeps nothing open by
     * accident: denies go first, then permits, then stale permits go (that only narrows), then the
     * mappings and VIPs, and stale denies last. Rules are named after what they do, so a PUT never
     * turns an existing guard into something else; a failure part way leaves every old deny in
     * place, and no mapping or VIP goes live while a permit the command no longer has is there.
     */
    public Answer configureEdge(final ConfigureOnesEdgeCommand cmd) {
        String tenant = cmd.getTenantName();
        try {
            boolean healthChecks = hasLoopback(waitForTenant(tenant));
            Set<String> wantedRules = new HashSet<>();
            for (boolean permits : new boolean[]{false, true}) {
                for (FirewallRule r : cmd.getFirewallRules()) {
                    if (r.isPermit() == permits) {
                        putFirewallRule(tenant, r);
                        wantedRules.add(r.getName());
                    }
                }
            }
            // a permit left by an earlier failed run would let its sources reach a new mapping or VIP
            // on the same port, past the new deny: it goes before anything is activated
            Map<String, String> have = firewallRules(tenant);
            for (Map.Entry<String, String> r : have.entrySet()) {
                if (!wantedRules.contains(r.getKey()) && "permit".equals(r.getValue())) {
                    deleteFirewallRule(r.getKey());
                }
            }
            if (cmd.getSourceNatAddress() != null) {
                putInternetAccess(tenant, cmd.getSourceNatAddress(), cmd.getPortMappings());
            } else {
                if (!cmd.getPortMappings().isEmpty()) {
                    throw new IOException("port forwards need the network's source NAT address, and it has none");
                }
                deleteInternetAccess(tenant);
            }
            if (!healthChecks && !cmd.getVips().isEmpty()) {
                LOG.info("ONES tenant {} has no loopback on the Aviz Gateway, which its health probes need: its VIP members are not "
                        + "health-checked until the tenant gets one", tenant);
            }
            syncVips(tenant, cmd.getVips(), healthChecks);
            for (Map.Entry<String, String> r : have.entrySet()) {
                if (!wantedRules.contains(r.getKey()) && !"permit".equals(r.getValue())) {
                    deleteFirewallRule(r.getKey());
                }
            }
            LOG.info("Aviz Gateway edge of ONES tenant {}: source NAT {}, {} port mapping(s), {} VIP(s), {} firewall rule(s)",
                    tenant, cmd.getSourceNatAddress(), cmd.getPortMappings().size(), cmd.getVips().size(), cmd.getFirewallRules().size());
            return new Answer(cmd, true, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Answer(cmd, false, "interrupted while configuring the Aviz Gateway for ONES tenant " + tenant);
        } catch (Exception e) {
            LOG.warn("Could not configure the Aviz Gateway for ONES tenant {}: {}", tenant, e.getMessage());
            return new Answer(cmd, false, "Aviz Gateway, ONES tenant " + tenant + ": " + e.getMessage());
        }
    }

    /** Takes the tenant's edge away: mappings and VIPs first, then the rules that guarded them. */
    public Answer removeEdge(final RemoveOnesEdgeCommand cmd) {
        String tenant = cmd.getTenantName();
        try {
            deleteInternetAccess(tenant);
            for (String name : vipNames(tenant)) {
                deleteVip(tenant, name);
            }
            for (String name : firewallRuleNames(tenant)) {
                deleteFirewallRule(name);
            }
            LOG.info("Aviz Gateway edge of ONES tenant {} removed", tenant);
            return new Answer(cmd, true, null);
        } catch (Exception e) {
            LOG.warn("Could not remove the Aviz Gateway edge of ONES tenant {}: {}", tenant, e.getMessage());
            return new Answer(cmd, false, "Aviz Gateway, ONES tenant " + tenant + ": " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- tenant

    /** ONES puts the tenant on the gateway (FM tenant webhook) once a server joined it: wait for that. */
    JsonObject waitForTenant(final String tenant) throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + tenantWaitMs;
        while (true) {
            Reply r = call(new HttpGet(base + "/tenants/" + tenant));
            if (r.status == 200) {
                JsonElement root = parse(r.body);
                return root != null && root.isJsonObject() ? root.getAsJsonObject() : new JsonObject();
            }
            if (r.status != 404) {
                throw new IOException("GET tenant " + tenant + ": HTTP " + r.status + ": " + abbreviate(r.body));
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IOException("the gateway does not have the tenant after " + tenantWaitMs / 1000
                        + " s (ONES puts it there once a server joined it)");
            }
            Thread.sleep(tenantPollMs);
        }
    }

    /**
     * The gateway health-checks VIP members from the tenant's loopback; an EVPN tenant without one
     * (ONES does not always give it one) refuses health checks, so its VIPs go without.
     */
    static boolean hasLoopback(final JsonObject tenant) {
        return tenant.has("loopback") && !tenant.get("loopback").isJsonNull() && !tenant.get("loopback").getAsString().isEmpty();
    }

    // ---------------------------------------------------------------- internet access

    void putInternetAccess(final String tenant, final String sourceNatAddress, final List<PortMapping> mappings) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", true);
        JsonArray pool = new JsonArray();
        pool.add(sourceNatAddress);
        body.add("pool", pool);
        body.addProperty("session_limit", SESSION_LIMIT);
        body.addProperty("announce_pool", true);
        JsonArray elastic = new JsonArray();
        for (PortMapping m : mappings) {
            JsonObject e = new JsonObject();
            e.addProperty("external", m.getExternal());
            e.addProperty("local", m.getLocal());
            e.addProperty("protocol", m.getProtocol());
            e.addProperty("external_port", m.getExternalPort());
            e.addProperty("local_port", m.getLocalPort());
            e.addProperty("announce", true);
            elastic.add(e);
        }
        body.add("elastic_ips", elastic);
        expectOk(send(new HttpPut(base + "/tenants/" + tenant + "/internet-access"), body), "internet access");
    }

    void deleteInternetAccess(final String tenant) throws IOException {
        Reply r = call(new HttpDelete(base + "/tenants/" + tenant + "/internet-access"));
        if (r.status != 404) {
            expectOk(r, "remove internet access");
        }
    }

    // ---------------------------------------------------------------- VIPs

    List<String> vipNames(final String tenant) throws IOException {
        Reply r = call(new HttpGet(base + "/tenants/" + tenant + "/lb/vips"));
        if (r.status == 404) {
            return new ArrayList<>();
        }
        expectStatus(r, "list VIPs");
        return names(r.body, VIP_PREFIX);
    }

    void syncVips(final String tenant, final List<Vip> wanted, final boolean healthChecks) throws IOException {
        Set<String> have = new HashSet<>(vipNames(tenant));
        Set<String> keep = new HashSet<>();
        for (Vip v : wanted) {
            keep.add(v.getName());
        }
        for (String name : have) {
            if (!keep.contains(name)) {
                deleteVip(tenant, name);
            }
        }
        for (Vip v : wanted) {
            JsonObject body = new JsonObject();
            body.addProperty("name", v.getName());
            body.addProperty("address", v.getAddress());
            body.addProperty("port", v.getPort());
            body.addProperty("protocol", v.getProtocol());
            body.addProperty("backend_port", v.getBackendPort());
            JsonArray backends = new JsonArray();
            for (String b : v.getBackends()) {
                JsonObject o = new JsonObject();
                o.addProperty("address", b);
                backends.add(o);
            }
            body.add("backends", backends);
            body.addProperty("src_ip_sticky", v.isSourceSticky());
            // the gateway's probe is TCP: it would mark a UDP-only member down, so UDP VIPs go unchecked
            if (!healthChecks || "udp".equals(v.getProtocol())) {
                JsonObject none = new JsonObject();
                none.addProperty("type", "none");
                body.add("health", none);
            }
            body.addProperty("announce", true);
            HttpEntityEnclosingRequestBase req = have.contains(v.getName())
                    ? new HttpPut(base + "/tenants/" + tenant + "/lb/vips/" + v.getName())
                    : new HttpPost(base + "/tenants/" + tenant + "/lb/vips");
            expectOk(send(req, body), "VIP " + v);
        }
    }

    void deleteVip(final String tenant, final String name) throws IOException {
        Reply r = call(new HttpDelete(base + "/tenants/" + tenant + "/lb/vips/" + name));
        if (r.status != 404) {
            expectOk(r, "delete VIP " + name);
        }
    }

    // ---------------------------------------------------------------- firewall

    /** The plugin's rules of this tenant (rule names are global on the gateway, so they carry the tenant). */
    List<String> firewallRuleNames(final String tenant) throws IOException {
        return new ArrayList<>(firewallRules(tenant).keySet());
    }

    /** As firewallRuleNames, with each rule's action ("permit", "deny"; empty if the gateway gave none). */
    Map<String, String> firewallRules(final String tenant) throws IOException {
        URIBuilder uri;
        try {
            uri = new URIBuilder(base + "/firewall/rules").addParameter("tenant", tenant);
            Reply r = call(new HttpGet(uri.build()));
            expectStatus(r, "list firewall rules");
            return named(r.body, tenant + FIREWALL_INFIX, "action");
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        }
    }

    void putFirewallRule(final String tenant, final FirewallRule rule) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("name", rule.getName());
        body.addProperty("tenant", tenant);
        body.addProperty("src", rule.getSource());
        body.addProperty("dst", rule.getDestination());
        body.addProperty("protocol", rule.getProtocol());
        body.addProperty("dst_ports", String.valueOf(rule.getPort()));
        body.addProperty("action", rule.isPermit() ? "permit" : "deny");
        body.addProperty("established", rule.isPermit());     // stateful permits; the gateway refuses it on a deny
        body.addProperty("comment", "CloudStack");
        expectOk(send(new HttpPut(base + "/firewall/rules/" + rule.getName()), body), "firewall rule " + rule);
    }

    void deleteFirewallRule(final String name) throws IOException {
        Reply r = call(new HttpDelete(base + "/firewall/rules/" + name));
        if (r.status != 404) {
            expectOk(r, "delete firewall rule " + name);
        }
    }

    // ---------------------------------------------------------------- HTTP

    static final class Reply {
        final int status;
        final String body;

        Reply(final int status, final String body) {
            this.status = status;
            this.body = body;
        }
    }

    private Reply send(final HttpEntityEnclosingRequestBase req, final JsonObject body) throws IOException {
        req.setEntity(new StringEntity(body.toString(), "UTF-8"));
        return call(req);
    }

    private Reply call(final HttpRequestBase req) throws IOException {
        req.setHeader("Authorization", "Bearer " + token);
        req.setHeader("Content-Type", "application/json");
        req.setHeader("Accept", "application/json");
        try (CloseableHttpResponse r = http.execute(req)) {
            HttpEntity e = r.getEntity();
            return new Reply(r.getStatusLine().getStatusCode(), e != null ? EntityUtils.toString(e) : "");
        }
    }

    /**
     * 2xx, and a change the gateway applied. A write answers with its apply report: "failed" or
     * "blocked" above 0, or "rolled_back", mean it was not applied. "converged": false with an
     * empty "detail" only means the change needs another background cycle (the gateway's API
     * reference: not an error); with a detail (observe mode, a conflict) it was not applied. A body
     * without the report's numeric "revision" and boolean "converged" (an error page, an error
     * object, a cut-off reply) is no report: an error. An empty body is taken as done.
     */
    static void expectOk(final Reply r, final String what) throws IOException {
        expectStatus(r, what);
        if (r.body == null || r.body.trim().isEmpty()) {
            return;
        }
        JsonElement root = parse(r.body);
        JsonObject report = root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
        if (report == null || !isNumber(report.get("revision")) || !isBoolean(report.get("converged"))) {
            // an error page, an error object or a broken reply says nothing was applied: taking it as done would end a retry
            throw new IOException(what + ": the gateway's reply is not an apply report: " + abbreviate(r.body));
        }
        boolean notConverged = report.has("converged") && isFalse(report.get("converged"))
                && report.has("detail") && report.get("detail").isJsonArray() && report.getAsJsonArray("detail").size() > 0;
        if (count(report, "failed") > 0 || count(report, "blocked") > 0 || isTrue(report.get("rolled_back")) || notConverged) {
            throw new IOException(what + ": the gateway could not apply it: " + abbreviate(r.body));
        }
    }

    /** 2xx; for a list, whose contents names() and named() check. */
    static void expectStatus(final Reply r, final String what) throws IOException {
        if (r.status < 200 || r.status > 299) {
            throw new IOException(what + ": HTTP " + r.status + ": " + abbreviate(r.body));
        }
    }

    private static int count(final JsonObject o, final String field) {
        JsonElement e = o.get(field);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : 0;
    }

    private static boolean isNumber(final JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber();
    }

    private static boolean isBoolean(final JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean();
    }

    private static boolean isTrue(final JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }

    private static boolean isFalse(final JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && !e.getAsBoolean();
    }

    private static JsonElement parse(final String body) {
        try {
            return body == null || body.isEmpty() ? null : JsonParser.parseString(body);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The "name" of every object in a JSON array that starts with the prefix. A body that is not
     * a JSON array fails: read as an empty list, it would let a cleanup skip what is there.
     */
    static List<String> names(final String body, final String prefix) throws IOException {
        return new ArrayList<>(named(body, prefix, "name").keySet());
    }

    /** As names, each with the object's string field (empty when it has none). */
    static Map<String, String> named(final String body, final String prefix, final String field) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        JsonElement root = parse(body);
        if (root == null || !root.isJsonArray()) {
            throw new IOException("the gateway's list is not a JSON array: " + abbreviate(String.valueOf(body)));
        }
        for (JsonElement e : root.getAsJsonArray()) {
            if (e.isJsonObject() && e.getAsJsonObject().has("name")) {
                JsonObject o = e.getAsJsonObject();
                String n = o.get("name").getAsString();
                if (n.startsWith(prefix)) {
                    JsonElement f = o.get(field);
                    out.put(n, f != null && f.isJsonPrimitive() ? f.getAsString() : "");
                }
            }
        }
        return out;
    }

    private static String abbreviate(final CharSequence s) {
        return s.length() > 300 ? s.subSequence(0, 300) + "..." : s.toString();
    }
}
