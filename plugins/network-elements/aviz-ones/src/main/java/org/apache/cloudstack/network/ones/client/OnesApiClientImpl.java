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
package org.apache.cloudstack.network.ones.client;

import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

import org.apache.cloudstack.network.ones.agent.api.AllocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantAnswer;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantCommand;
import org.apache.cloudstack.network.ones.agent.api.DeallocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.DeleteOnesTenantCommand;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.utils.exception.CloudRuntimeException;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Client for the ONES Fabric Manager (FM) tenant API.
 *
 * Auth: logs in with a user name and password at the ONES UI's login endpoint
 * (POST https://&lt;ones&gt;/api/user/login, the same login the ONES UI and ones-gfx-sdk use) and
 * sends the returned JWT as a Bearer token to FM (https://&lt;ones&gt;:8443). ONES JWTs are short
 * lived, so on a 401 the client logs in again and retries once.
 *
 * Every state-changing call is made ASYNC ("Prefer: respond-async") and the client then polls
 * GET /operations/{id} until it finishes. Besides not holding an HTTP request open for minutes,
 * this matters for correctness: FM sends its tenant webhooks (which is how the edge gateway
 * learns about a tenant) only for async operations.
 */
public class OnesApiClientImpl implements OnesApiClient {

    private static final Logger LOG = LogManager.getLogger(OnesApiClientImpl.class);

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int SOCKET_TIMEOUT_MS = 120000;
    static final long OPERATION_TIMEOUT_MS = 900_000;
    static final long OPERATION_POLL_MS = 5_000;
    private static final char[] KEYSTORE_PASSWORD = "avizones".toCharArray();

    private final String fmUrl;
    private final String loginUrl;
    private final String username;
    private final String password;
    private final CloseableHttpClient httpClient;
    private volatile String token;
    long operationPollMs = OPERATION_POLL_MS;

    public OnesApiClientImpl(final String fmUrl, final String loginUrl, final String username, final String password,
            final String clientCertPath, final String clientKeyPath, final String caCertPath) {
        this.fmUrl = stripSlash(fmUrl);
        this.loginUrl = loginUrl;
        this.username = username;
        this.password = password;
        this.httpClient = buildHttpClient(clientCertPath, clientKeyPath, caCertPath);
    }

    private static String stripSlash(final String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    // ---------------------------------------------------------------- TLS

    private CloseableHttpClient buildHttpClient(final String clientCertPath, final String clientKeyPath, final String caCertPath) {
        try {
            if (Security.getProvider("BC") == null) {
                Security.addProvider(new BouncyCastleProvider());
            }
            // Optional mTLS client certificate; optional CA bundle (else the JVM trust store).
            // Host names are always verified: ONES's stock certificate names "ones-fm" and
            // "localhost", not an IP, so point the URLs at a name the certificate carries.
            KeyManager[] keyManagers = (clientCertPath != null && clientKeyPath != null)
                    ? buildKeyManagers(clientCertPath, clientKeyPath) : null;
            TrustManager[] trustManagers = (caCertPath != null) ? buildTrustManagers(caCertPath) : null;

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagers, trustManagers, new SecureRandom());

            RequestConfig requestConfig = RequestConfig.custom()
                    .setConnectTimeout(CONNECT_TIMEOUT_MS)
                    .setSocketTimeout(SOCKET_TIMEOUT_MS)
                    .build();
            return HttpClients.custom()
                    .setSSLSocketFactory(new SSLConnectionSocketFactory(sslContext))
                    .setDefaultRequestConfig(requestConfig)
                    .build();
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to initialize the HTTPS client for Aviz ONES: " + e.getMessage(), e);
        }
    }

    private KeyManager[] buildKeyManagers(final String certPath, final String keyPath) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        // the client certificate first, then any intermediates, so the controller can build the
        // chain to the CA it trusts
        List<X509Certificate> chain = new ArrayList<>();
        try (InputStream in = new FileInputStream(certPath)) {
            for (java.security.cert.Certificate c : cf.generateCertificates(in)) {
                chain.add((X509Certificate) c);
            }
        }
        if (chain.isEmpty()) {
            throw new CloudRuntimeException("No certificate in " + certPath);
        }
        PrivateKey privateKey;
        try (PEMParser pemParser = new PEMParser(new FileReader(keyPath))) {
            Object obj = pemParser.readObject();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter().setProvider("BC");
            if (obj instanceof PEMKeyPair) {
                privateKey = converter.getKeyPair((PEMKeyPair) obj).getPrivate();
            } else if (obj instanceof org.bouncycastle.asn1.pkcs.PrivateKeyInfo) {
                privateKey = converter.getPrivateKey((org.bouncycastle.asn1.pkcs.PrivateKeyInfo) obj);
            } else {
                throw new CloudRuntimeException("Unsupported (or encrypted) private key format in " + keyPath);
            }
        }
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("ones-client", privateKey, KEYSTORE_PASSWORD, chain.toArray(new X509Certificate[0]));
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, KEYSTORE_PASSWORD);
        return kmf.getKeyManagers();
    }

    private TrustManager[] buildTrustManagers(final String caCertPath) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        try (InputStream in = new FileInputStream(caCertPath)) {
            int i = 0;
            for (java.security.cert.Certificate c : cf.generateCertificates(in)) {
                trustStore.setCertificateEntry("ones-ca-" + i++, c);
            }
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        return tmf.getTrustManagers();
    }

    // ---------------------------------------------------------------- HTTP

    /** HTTP status + body. */
    static final class Reply {
        final int status;
        final String body;

        Reply(final int status, final String body) {
            this.status = status;
            this.body = body;
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private Reply send(final HttpRequestBase request) throws IOException {
        request.setHeader("Content-Type", "application/json");
        request.setHeader("Accept", "application/json");
        try (CloseableHttpResponse response = httpClient.execute(request)) {
            HttpEntity entity = response.getEntity();
            return new Reply(response.getStatusLine().getStatusCode(), entity != null ? EntityUtils.toString(entity) : "");
        }
    }

    private synchronized String login() throws IOException {
        HttpPost post = new HttpPost(loginUrl);
        JsonObject body = new JsonObject();
        body.addProperty("username", username);
        body.addProperty("password", password);
        post.setEntity(new StringEntity(body.toString(), "UTF-8"));
        Reply r = send(post);
        if (!r.ok()) {
            throw new IOException("ONES login at " + loginUrl + " as " + username + " failed: HTTP " + r.status);
        }
        JsonObject data = asObject(parse(r.body), "data");
        String t = data != null ? str(data, "token") : null;
        if (t == null) {
            throw new IOException("ONES login at " + loginUrl + " returned no token");
        }
        token = t;
        return t;
    }

    /** One FM call with the Bearer token; logs in first if needed and once more on a 401. */
    Reply call(final HttpRequestBase request, final boolean async) throws IOException {
        if (async) {
            request.setHeader("Prefer", "respond-async");
        }
        for (int attempt = 0; ; attempt++) {
            String t;
            try {
                t = token != null ? token : login();
            } catch (IOException e) {
                throw new NotSentException(e);
            }
            request.setHeader("Authorization", "Bearer " + t);
            Reply r = send(request);
            if (r.status == 401 && attempt == 0) {
                token = null;
                continue;
            }
            return r;
        }
    }

    /** The request never reached ONES (no login, no connection): ONES cannot have acted on it. */
    static final class NotSentException extends IOException {
        NotSentException(final IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /** False only when the request surely never reached ONES; any other lost answer may hide a change ONES made. */
    static boolean mayHaveReachedOnes(final IOException e) {
        return !(e instanceof NotSentException || e instanceof java.net.ConnectException || e instanceof java.net.UnknownHostException
                || e instanceof org.apache.http.conn.ConnectTimeoutException || e instanceof javax.net.ssl.SSLHandshakeException);
    }

    private Reply callOk(final HttpRequestBase request, final boolean async, final String what) throws IOException {
        Reply r = call(request, async);
        if (!r.ok()) {
            throw new IOException(what + ": ONES returned HTTP " + r.status + ": " + abbreviate(r.body));
        }
        return r;
    }

    /**
     * Waits for the async operation an FM reply names, if any. FM wraps replies as
     * {status, message, data, error} (older builds {success, message, data}) where data is an
     * object or a JSON-encoded string. Only a completed reply (not 202) may come without one, and
     * only as an envelope that says it succeeded (an empty body only with 204): anything else, such
     * as a proxy's error page or a bare {} or {"detail": ...}, does not say ONES did it.
     */
    void awaitOperation(final Reply reply, final String what) throws IOException {
        JsonElement replyRoot = parse(reply.body);
        String op = findOperationId(replyRoot);
        if (op == null) {
            if (reply.status == 202) {
                throw new IOException(what + ": ONES accepted it (HTTP 202) without naming its operation, so it cannot be "
                        + "followed to its end: " + abbreviate(reply.body));
            }
            if (reply.status == 204 && (reply.body == null || reply.body.trim().isEmpty())) {
                return;
            }
            if (replyRoot == null || !replyRoot.isJsonObject()) {
                throw new IOException(what + ": ONES's reply is not one of its JSON envelopes, so it does not say it was done: "
                        + abbreviate(reply.body));
            }
            if (saysFailed(replyRoot)) {
                throw new IOException(what + ": ONES refused it: " + abbreviate(reply.body));
            }
            if (!saysSucceeded(replyRoot)) {
                throw new IOException(what + ": ONES's reply does not say it succeeded, so it is not taken as done: " + abbreviate(reply.body));
            }
            return;    // FM answered synchronously
        }
        long deadline = System.currentTimeMillis() + OPERATION_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Reply r = callOk(new HttpGet(fmUrl + "/operations/" + op), false, what + " (operation " + op + ")");
            JsonElement root = parse(r.body);
            JsonObject o = asObject(root, "data");
            if (o == null && root != null && root.isJsonObject()) {
                o = root.getAsJsonObject();
            }
            String status = o != null ? str(o, "status") : null;
            if ("SUCCESS".equals(status)) {
                return;
            }
            if ("FAILED".equals(status) || "CANCELLED".equals(status)) {
                throw new IOException(what + ": ONES operation " + op + " " + status + ": " + abbreviate(String.valueOf(str(o, "errorMessage"))));
            }
            try {
                Thread.sleep(operationPollMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(what + ": interrupted waiting for ONES operation " + op);
            }
        }
        throw new IOException(what + ": ONES operation " + op + " did not finish in " + OPERATION_TIMEOUT_MS / 1000 + " s");
    }

    private static String findOperationId(final JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            return null;
        }
        JsonObject o = root.getAsJsonObject();
        String id = str(o, "operationId");
        if (id != null) {
            return id;
        }
        JsonObject data = asObject(root, "data");
        return data != null ? str(data, "operationId") : null;
    }

    // ---------------------------------------------------------------- API

    @Override
    public boolean isReachable() {
        try {
            callOk(new HttpGet(fmUrl + "/getAllFabrics"), false, "list fabrics");
            return true;
        } catch (Exception e) {
            LOG.warn("Aviz ONES at {} is not reachable: {}", fmUrl, e.getMessage());
            return false;
        }
    }

    @Override
    public CreateOnesTenantAnswer createTenant(final CreateOnesTenantCommand cmd) {
        String what = "create ONES tenant " + cmd.getTenantName() + " on fabric " + cmd.getFabricName();
        boolean created = false;
        try {
            JsonObject tenant = getTenant(cmd.getFabricName(), cmd.getTenantName());
            if (tenant == null) {
                created = true;     // from here on a failure may leave the tenant behind
                JsonObject body = new JsonObject();
                body.addProperty("tenantName", cmd.getTenantName());
                body.addProperty("description", cmd.getDescription() != null ? cmd.getDescription() : "");
                body.addProperty("maxGpusAllowed", cmd.getMaxGpusAllowed());
                // no tenant-level "shared": ONES refuses it unless the fabric is externally
                // controlled; sharing is per server (see patchServers)
                HttpPost post = new HttpPost(fmUrl + "/fabrics/" + cmd.getFabricName() + "/tenants");
                post.setEntity(new StringEntity(body.toString(), "UTF-8"));
                awaitOperation(callOk(post, true, what), what);
                tenant = getTenant(cmd.getFabricName(), cmd.getTenantName());
            }
            if (tenant == null) {
                throw new IOException(what + ": the tenant is not there after the create finished");
            }
            String gateway = null;
            String pool = str(tenant, "tenantIpPool");
            JsonObject vnets = asObject(tenant, "vnets");
            JsonObject ipPool = vnets != null ? asObject(vnets, "tenant IP Pool") : null;
            if (ipPool != null) {
                gateway = stripPrefix(str(ipPool, "gateway"));
                pool = pool != null ? pool : str(ipPool, "subnet");
            }
            return new CreateOnesTenantAnswer(cmd, tenant.toString(), integer(tenant, "vlanId"), integer(tenant, "vniId"),
                    integer(tenant, "nsVniId"), str(tenant, "vlanSubnetCPU"), pool, gateway);
        } catch (Exception e) {
            LOG.error("Failed to {}: {}", what, e.getMessage());
            String details = e.getMessage();
            if (created) {
                // the caller gets no tenant to clean up, so this call does it
                Answer undone = deleteTenant(new DeleteOnesTenantCommand(cmd.getFabricName(), cmd.getTenantName()));
                if (!undone.getResult()) {
                    details += "; deleting the tenant again failed too, delete " + cmd.getTenantName() + " in ONES: " + undone.getDetails();
                }
            }
            return new CreateOnesTenantAnswer(cmd, new CloudRuntimeException(details, e));
        }
    }

    /**
     * GET /fabrics/{f}/tenants/{t}: the tenant record, or null if there is none. Only a 404 says
     * there is none: FM's 200 always carries {"tenant": {...}}, so a 200 without one (a failure
     * envelope, a proxy's page) is an error, not a missing tenant that createTenant would then create
     * and, on a later failure, delete.
     */
    JsonObject getTenant(final String fabric, final String tenant) throws IOException {
        Reply r = call(new HttpGet(fmUrl + "/fabrics/" + fabric + "/tenants/" + tenant), false);
        if (r.status == 404) {
            return null;
        }
        if (!r.ok()) {
            throw new IOException("get ONES tenant " + tenant + ": HTTP " + r.status + ": " + abbreviate(r.body));
        }
        JsonElement root = parse(r.body);
        JsonObject t = asObject(root, "tenant");
        if (t == null) {
            JsonObject data = asObject(root, "data");
            t = data != null ? asObject(data, "tenant") : null;
        }
        if (t == null) {
            throw new IOException("get ONES tenant " + tenant + ": ONES's reply has no tenant record: " + abbreviate(r.body));
        }
        return t;
    }

    @Override
    public Answer deleteTenant(final DeleteOnesTenantCommand cmd) {
        String what = "delete ONES tenant " + cmd.getTenantName() + " on fabric " + cmd.getFabricName();
        try {
            Reply r = call(new HttpDelete(fmUrl + "/fabrics/" + cmd.getFabricName() + "/tenants/" + cmd.getTenantName()), true);
            if (r.status == 404) {
                return new Answer(cmd, true, "already gone");
            }
            if (!r.ok()) {
                throw new IOException(what + ": HTTP " + r.status + ": " + abbreviate(r.body));
            }
            awaitOperation(r, what);
            return new Answer(cmd, true, r.body);
        } catch (Exception e) {
            LOG.error("Failed to {}: {}", what, e.getMessage());
            return new Answer(cmd, e);
        }
    }

    @Override
    public Answer allocateServers(final AllocateOnesServersCommand cmd) {
        boolean[] accepted = {false};
        Answer added = patchServers(cmd, cmd.getFabricName(), cmd.getTenantName(), "ADD", cmd.getServerNames(), cmd.isShared(), accepted);
        if (!added.getResult()) {
            if (accepted[0]) {
                // ONES took the ADD, or may have (its answer was lost), and it did not finish as far as
                // we know: it may still add the servers, and the caller records only hosts that joined,
                // so take them out again (a DELETE of a server not in the tenant succeeds)
                Answer undone = patchServers(cmd, cmd.getFabricName(), cmd.getTenantName(), "DELETE", cmd.getServerNames(), cmd.isShared(),
                        new boolean[1]);
                if (!undone.getResult()) {
                    LOG.error("Servers {} may stay in ONES tenant {} unrecorded: {}", cmd.getServerNames(), cmd.getTenantName(), undone.getDetails());
                    return new Answer(cmd, false, added.getDetails() + "; taking the servers out of the tenant again failed too, check "
                            + cmd.getServerNames() + " in ONES: " + undone.getDetails());
                }
            }
            return added;
        }
        // Behind a DPU (HBN fabric) the tenant ends at the DPU: the server joining the tenant puts
        // the tenant's VRF/VLAN/SVI on its DPU, and one host-facing DPU port (a "VF") carries the
        // tenant to the hypervisor, untagged. A hypervisor holds several tenants, so each tenant
        // gets its own VF on every server it uses.
        String what = "DPU VF for ONES tenant " + cmd.getTenantName() + " on " + cmd.getServerNames();
        try {
            for (String server : cmd.getServerNames()) {
                assignDpuVf(cmd.getFabricName(), server, cmd.getTenantName());
            }
            return added;
        } catch (Exception e) {
            LOG.error("Failed to assign {}: {}", what, e.getMessage());
            // The caller records only hosts that joined fully, so take the servers out again (their
            // VFs first): left in, nothing would ever remove them.
            Answer undone = deallocateServers(new DeallocateOnesServersCommand(cmd.getFabricName(), cmd.getTenantName(), cmd.getServerNames()));
            String details = "could not assign the " + what + ": " + e.getMessage();
            if (!undone.getResult()) {
                LOG.error("Servers {} stay in ONES tenant {} unrecorded: {}", cmd.getServerNames(), cmd.getTenantName(), undone.getDetails());
                details += "; taking the servers out of the tenant again failed too, remove them in ONES: " + undone.getDetails();
            }
            return new Answer(cmd, false, details);
        }
    }

    /**
     * Servers leave a tenant the way OnesElement adds them: shared. (A server given to one tenant
     * exclusively would be added with shared=false; this plugin never does that.) Their DPU VFs for
     * the tenant are released first. If anything fails, the VFs released so far are assigned again,
     * the same ones: a server that stays in the tenant (and recorded by the caller) keeps the VF its
     * hypervisor is wired to, not whichever VF happens to be free.
     */
    @Override
    public Answer deallocateServers(final DeallocateOnesServersCommand cmd) {
        Map<String, List<String>> released = new LinkedHashMap<>();
        String failure = null;
        for (String server : cmd.getServerNames()) {
            List<String> serverVfs = new ArrayList<>();
            released.put(server, serverVfs);
            try {
                releaseDpuVfs(cmd.getFabricName(), server, cmd.getTenantName(), serverVfs);
            } catch (Exception e) {
                // keep the server in the tenant: removing it now would leave its VF assigned for good
                failure = "could not release the DPU VFs of " + server + " on ONES tenant " + cmd.getTenantName() + ": " + e.getMessage();
                break;
            }
        }
        if (failure == null) {
            boolean[] accepted = {false};
            Answer removed = patchServers(cmd, cmd.getFabricName(), cmd.getTenantName(), "DELETE", cmd.getServerNames(), true, accepted);
            if (removed.getResult()) {
                return removed;
            }
            failure = removed.getDetails();
            if (accepted[0]) {
                // ONES took the DELETE, or may have, and it may have removed the servers. The caller keeps them
                // recorded and prepare() does not add a recorded host again, so they go back into the tenant
                // (a no-op for a server still in it) before their VFs do.
                Answer back = patchServers(cmd, cmd.getFabricName(), cmd.getTenantName(), "ADD", cmd.getServerNames(), true, new boolean[1]);
                if (!back.getResult()) {
                    failure += "; adding the servers back to the tenant failed too, check " + cmd.getServerNames() + " in ONES: " + back.getDetails();
                }
            }
        }
        LOG.error("Servers {} stay in ONES tenant {}: {}", cmd.getServerNames(), cmd.getTenantName(), failure);
        for (Map.Entry<String, List<String>> e : released.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            try {
                restoreDpuVfs(cmd.getFabricName(), e.getKey(), cmd.getTenantName(), e.getValue());
            } catch (Exception ex) {
                failure += "; " + e.getKey() + " stays in the tenant without its DPU VFs " + e.getValue() + ", assign them to it in ONES: "
                        + ex.getMessage();
            }
        }
        return new Answer(cmd, false, failure);
    }

    /**
     * The server's DPU VFs as FM lists them; empty when the server has no DPU (FM answers an empty
     * "dpus" list) or FM has no VF API (404). Any other failure, a reply without a "dpus" list among
     * them, is an error: taking it for "no DPU"
     * would add the server to the tenant without the VF its traffic needs. So is a DPU listed without
     * VFs when the caller needs one (requireVfs): the tenant would get none.
     */
    List<JsonObject> dpuVfs(final String fabric, final String server, final boolean requireVfs) throws IOException {
        List<JsonObject> vfs = new ArrayList<>();
        Reply r = call(new HttpGet(fmUrl + "/fabrics/" + fabric + "/servers/" + server + "/vf-interfaces"), false);
        if (r.status == 404) {
            return vfs;
        }
        if (!r.ok()) {
            throw new IOException("list the DPU VFs of " + server + ": ONES returned HTTP " + r.status + ": " + abbreviate(r.body));
        }
        JsonElement root = parse(r.body);
        JsonObject o = root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
        JsonObject data = asObject(root, "data");
        if (data != null && data.has("dpus")) {
            o = data;
        }
        if (o == null || !o.has("dpus") || !o.get("dpus").isJsonArray()) {
            // FM always lists "dpus", empty without a DPU: anything else is no answer, not "no DPU"
            throw new IOException("list the DPU VFs of " + server + ": ONES's reply has no \"dpus\" list: " + abbreviate(r.body));
        }
        int dpus = 0;
        for (JsonElement dpu : o.getAsJsonArray("dpus")) {
            dpus++;
            if (!dpu.isJsonObject()) {
                throw new IOException("list the DPU VFs of " + server + ": ONES listed a DPU that is not an object: " + abbreviate(r.body));
            }
            JsonElement list = dpu.getAsJsonObject().get("vfInterfaces");
            if (list != null && list.isJsonArray()) {
                for (JsonElement vf : list.getAsJsonArray()) {
                    if (vf.isJsonObject()) {
                        vfs.add(vf.getAsJsonObject());
                    }
                }
            }
        }
        if (requireVfs && dpus > 0 && vfs.isEmpty()) {
            throw new IOException("server " + server + " has a DPU but ONES lists no VFs on it: the tenant cannot get one");
        }
        return vfs;
    }

    /** Gives the tenant one VF on the server's DPU, unless it has one already. */
    void assignDpuVf(final String fabric, final String server, final String tenant) throws IOException {
        List<JsonObject> vfs = dpuVfs(fabric, server, true);
        if (vfs.isEmpty()) {
            return;        // no DPU: the leaf carries the tenant (trunked by the server ADD)
        }
        JsonObject free = null;
        for (JsonObject vf : vfs) {
            if ("provisioned".equalsIgnoreCase(str(vf, "status")) && tenant.equals(str(vf, "tenantName"))) {
                LOG.info("ONES tenant {} already has DPU VF {} ({}) on {}", tenant, str(vf, "ifName"), str(vf, "serverIf"), server);
                return;
            }
            if (free == null && "free".equalsIgnoreCase(str(vf, "status"))) {
                free = vf;
            }
        }
        if (free == null) {
            throw new IOException("server " + server + " has no free DPU VF for ONES tenant " + tenant
                    + " (each tenant on a hypervisor needs its own VF)");
        }
        assignVf(fabric, server, tenant, free);
    }

    /**
     * Gives the tenant back the VFs it was released from, those exact ones: its hypervisor is wired
     * to them, so another free VF would not carry its traffic. A VF the tenant still holds (its
     * release never happened) is left as it is.
     */
    void restoreDpuVfs(final String fabric, final String server, final String tenant, final List<String> ifNames) throws IOException {
        List<JsonObject> listed = dpuVfs(fabric, server, false);
        List<String> taken = new ArrayList<>();
        for (String ifName : ifNames) {
            JsonObject vf = null;
            for (JsonObject v : listed) {
                if (ifName.equals(str(v, "ifName"))) {
                    vf = v;
                }
            }
            if (vf != null && "provisioned".equalsIgnoreCase(str(vf, "status")) && tenant.equals(str(vf, "tenantName"))) {
                continue;
            }
            if (vf == null || !"free".equalsIgnoreCase(str(vf, "status"))) {
                taken.add(ifName);
                continue;
            }
            assignVf(fabric, server, tenant, vf);
        }
        if (!taken.isEmpty()) {
            throw new IOException("DPU VFs " + taken + " of " + server + " are gone or were taken meanwhile, so ONES tenant " + tenant
                    + " cannot get them back");
        }
    }

    private void assignVf(final String fabric, final String server, final String tenant, final JsonObject free) throws IOException {
        String what = "assign DPU VF " + str(free, "ifName") + " (" + str(free, "serverIf") + ") of " + server + " to ONES tenant " + tenant;
        JsonObject body = new JsonObject();
        body.addProperty("tenantName", tenant);
        HttpPost post = new HttpPost(fmUrl + "/fabrics/" + fabric + "/servers/" + server + "/vf-interfaces/" + str(free, "ifName") + "/assign");
        post.setEntity(new StringEntity(body.toString(), "UTF-8"));
        Reply r = call(post, false);
        if (vfsManagedByOnes(r)) {
            LOG.info("{}: ONES assigns the VFs of {} itself", what, server);
            return;
        }
        if (!r.ok() && r.status != 207) {    // 207: VF assigned, the host IP step (unused here) reported a problem
            throw new IOException(what + ": ONES returned HTTP " + r.status + ": " + abbreviate(r.body));
        }
        LOG.info("{}: HTTP {}", what, r.status);
    }

    /**
     * Returns every VF the tenant holds on the server's DPU.
     * @param released gets the name of each VF this call released or tried to (its answer may be
     *        lost), so a failure later on can give the tenant those same VFs back
     */
    void releaseDpuVfs(final String fabric, final String server, final String tenant, final List<String> released) throws IOException {
        for (JsonObject vf : dpuVfs(fabric, server, false)) {
            if ("provisioned".equalsIgnoreCase(str(vf, "status")) && tenant.equals(str(vf, "tenantName"))) {
                String ifName = str(vf, "ifName");
                String what = "release DPU VF " + ifName + " of " + server + " from ONES tenant " + tenant;
                released.add(ifName);
                Reply r = call(new HttpDelete(fmUrl + "/fabrics/" + fabric + "/servers/" + server + "/vf-interfaces/" + ifName + "/assign"), false);
                if (vfsManagedByOnes(r)) {
                    LOG.info("{}: ONES releases the VFs of {} itself, with the server", what, server);
                    released.remove(ifName);
                    return;
                }
                if (!r.ok() && r.status != 404) {
                    throw new IOException(what + ": ONES returned HTTP " + r.status + ": " + abbreviate(r.body));
                }
                LOG.info("{}: HTTP {}", what, r.status);
            }
        }
    }

    /**
     * PATCH a tenant's servers. "shared" means ONES trunks the tenant's VLAN on the server's leaf
     * port next to other tenants' (a hypervisor carries many guest networks) instead of giving the
     * port to this tenant alone.
     * ONES refuses to ADD a server already in the tenant (409 SERVER_ALREADY_ALLOCATED_TO_TENANT) and
     * to DELETE one that is not (400 GPU_NOT_ALLOCATED): for a single server that is what was asked,
     * so it succeeds, which makes undoing an uncertain change safe to repeat. For several servers the
     * refusal does not say which, so each is sent on its own.
     * @param accepted set when ONES took the request or may have (its answer was lost), whether or
     *        not its operation then finished; left unset only when ONES refused it or never got it
     */
    private Answer patchServers(final Command cmd, final String fabric, final String tenant, final String operation,
            final List<String> serverNames, final boolean shared, final boolean[] accepted) {
        String what = operation + (shared ? " shared" : " dedicated") + " servers " + serverNames + " on ONES tenant " + tenant;
        try {
            JsonObject body = new JsonObject();
            body.addProperty("operation", operation);
            JsonArray servers = new JsonArray();
            for (String serverName : serverNames) {
                JsonObject server = new JsonObject();
                server.addProperty("serverName", serverName);
                server.addProperty("shared", shared);
                servers.add(server);
            }
            body.add("servers", servers);
            HttpPatch patch = new HttpPatch(fmUrl + "/fabrics/" + fabric + "/tenants/" + tenant);
            patch.setEntity(new StringEntity(body.toString(), "UTF-8"));
            Reply r;
            try {
                r = call(patch, true);
            } catch (IOException e) {
                if (!mayHaveReachedOnes(e)) {
                    throw e;
                }
                accepted[0] = true;
                throw new IOException(what + ": no answer from ONES, which may have taken it: " + e.getMessage(), e);
            }
            if (!r.ok()) {
                if (alreadyDone(operation, r)) {
                    if (serverNames.size() == 1) {
                        LOG.info("{}: already done ({})", what, abbreviate(r.body));
                        return new Answer(cmd, true, r.body);
                    }
                    for (String serverName : serverNames) {
                        Answer one = patchServers(cmd, fabric, tenant, operation, java.util.Collections.singletonList(serverName), shared, accepted);
                        if (!one.getResult()) {
                            return one;
                        }
                    }
                    return new Answer(cmd, true, null);
                }
                throw new IOException(what + ": ONES returned HTTP " + r.status + ": " + abbreviate(r.body));
            }
            accepted[0] = true;
            awaitOperation(r, what);
            return new Answer(cmd, true, r.body);
        } catch (Exception e) {
            LOG.error("Failed to {}: {}", what, e.getMessage());
            return new Answer(cmd, e);
        }
    }

    // ---------------------------------------------------------------- JSON helpers

    /**
     * On a fabric ONES controls with DPUs, ONES assigns and releases a server's VFs itself with the
     * server's ADD and DELETE, and refuses doing it by hand (409 VF_MANAGED_BY_GPU_ALLOCATION).
     */
    static boolean vfsManagedByOnes(final Reply r) {
        if (r.status != 409) {
            return false;
        }
        JsonElement root = parse(r.body);
        JsonObject o = root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
        JsonObject error = o != null && o.has("error") && o.get("error").isJsonObject() ? o.getAsJsonObject("error") : null;
        return "VF_MANAGED_BY_GPU_ALLOCATION".equals(error != null ? str(error, "code") : str(o, "code"));
    }

    /** ONES refused the PATCH because its servers are already as asked: in the tenant for ADD, out of it for DELETE. */
    static boolean alreadyDone(final String operation, final Reply r) {
        JsonElement root = parse(r.body);
        JsonObject o = root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
        JsonObject error = o != null && o.has("error") && o.get("error").isJsonObject() ? o.getAsJsonObject("error") : null;
        String code = error != null ? str(error, "code") : str(o, "code");
        // a server or tenant ONES no longer has is out of the tenant too: refusing that would keep a
        // network whose server left the fabric (or whose tenant was deleted in ONES) from ever being deleted
        return "ADD".equals(operation) && r.status == 409 && "SERVER_ALREADY_ALLOCATED_TO_TENANT".equals(code)
                || "DELETE".equals(operation) && r.status == 400 && "GPU_NOT_ALLOCATED".equals(code)
                || "DELETE".equals(operation) && r.status == 404 && ("SERVER_NOT_FOUND".equals(code) || "TENANT_NOT_FOUND".equals(code));
    }

    /** An FM envelope that reports a failure: "success": false, "status": "error", or an "error" object. */
    /** FM's envelope for a change it made: {"status": "success", ...}, or {"success": true, ...} from older builds. */
    static boolean saysSucceeded(final JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            return false;
        }
        JsonObject o = root.getAsJsonObject();
        JsonElement success = o.get("success");
        if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()) {
            return success.getAsBoolean();
        }
        JsonElement status = o.get("status");
        return status != null && status.isJsonPrimitive() && "success".equalsIgnoreCase(status.getAsString());
    }

    static boolean saysFailed(final JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            return false;
        }
        JsonObject o = root.getAsJsonObject();
        JsonElement success = o.get("success");
        if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean() && !success.getAsBoolean()) {
            return true;
        }
        String status = o.has("status") && o.get("status").isJsonPrimitive() ? o.get("status").getAsString() : null;
        return "error".equalsIgnoreCase(status) || "failed".equalsIgnoreCase(status) || "failure".equalsIgnoreCase(status)
                || o.has("error") && o.get("error").isJsonObject();
    }

    static JsonElement parse(final String body) {
        try {
            return JsonParser.parseString(body);
        } catch (Exception e) {
            return null;
        }
    }

    /** obj[field] as an object, decoding it first if FM sent it as a JSON-encoded string. */
    static JsonObject asObject(final JsonElement root, final String field) {
        if (root == null || !root.isJsonObject()) {
            return null;
        }
        JsonElement e = root.getAsJsonObject().get(field);
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            e = parse(e.getAsString());
        }
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    static String str(final JsonObject o, final String field) {
        return o != null && o.has(field) && !o.get(field).isJsonNull() ? o.get(field).getAsString() : null;
    }

    static Integer integer(final JsonObject o, final String field) {
        return o != null && o.has(field) && !o.get(field).isJsonNull() ? o.get(field).getAsInt() : null;
    }

    static String stripPrefix(final String cidr) {
        if (cidr == null) {
            return null;
        }
        int slash = cidr.indexOf('/');
        return slash >= 0 ? cidr.substring(0, slash) : cidr;
    }

    private static String abbreviate(final String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
