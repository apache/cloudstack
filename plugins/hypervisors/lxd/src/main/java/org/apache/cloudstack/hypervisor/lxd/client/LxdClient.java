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

import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.conn.ssl.DefaultHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.ssl.SSLContextBuilder;
import org.apache.http.util.EntityUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.net.ssl.SSLContext;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Client for communicating with LXD / Incus Daemon via native REST API or local CLI.
 * Manages Container/Instance lifecycle, resource limits, cloud-init metadata,
 * network NIC hot-plugging, storage volume attachments, and host/VM telemetry.
 */
public class LxdClient {
    private static final Logger s_logger = LogManager.getLogger(LxdClient.class);
    private static final int OPERATION_WAIT_SECONDS = 120;
    private static final int DEFAULT_TIMEOUT_MS = (OPERATION_WAIT_SECONDS + 15) * 1000;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._:-]{0,127}$");

    private final String endpoint;
    private final boolean remoteRestMode;
    private String clientBinary = "lxc";
    private final ObjectMapper mapper = new ObjectMapper();
    private CloseableHttpClient httpClient;

    public static class HostResources {
        private int cpus = 1;
        private long cpuSpeedMhz = 2000L;
        private long totalMemoryBytes = 0L;
        private long freeMemoryBytes = 0L;
        private long totalDiskBytes = 0L;
        private long usedDiskBytes = 0L;
        private String architecture;

        public String getArchitecture() {
            return architecture;
        }

        public void setArchitecture(String architecture) {
            this.architecture = architecture;
        }

        public int getCpus() {
            return cpus;
        }

        public void setCpus(int cpus) {
            this.cpus = cpus;
        }

        public long getCpuSpeedMhz() {
            return cpuSpeedMhz;
        }

        public void setCpuSpeedMhz(long cpuSpeedMhz) {
            this.cpuSpeedMhz = cpuSpeedMhz;
        }

        public long getTotalMemoryBytes() {
            return totalMemoryBytes;
        }

        public void setTotalMemoryBytes(long totalMemoryBytes) {
            this.totalMemoryBytes = totalMemoryBytes;
        }

        public long getFreeMemoryBytes() {
            return freeMemoryBytes;
        }

        public void setFreeMemoryBytes(long freeMemoryBytes) {
            this.freeMemoryBytes = freeMemoryBytes;
        }

        public long getTotalDiskBytes() {
            return totalDiskBytes;
        }

        public void setTotalDiskBytes(long totalDiskBytes) {
            this.totalDiskBytes = totalDiskBytes;
        }

        public long getUsedDiskBytes() {
            return usedDiskBytes;
        }

        public void setUsedDiskBytes(long usedDiskBytes) {
            this.usedDiskBytes = usedDiskBytes;
        }
    }

    public static class ContainerInfo {
        private final String name;
        private String state; // Running, Stopped, Frozen
        private int cpus;
        private long memoryMB;
        private final String image;
        private String ipAddress;
        private long memoryUsageBytes;
        private long cpuUsageNs;
        private long networkRxBytes;
        private long networkTxBytes;

        public ContainerInfo(String name, String state, int cpus, long memoryMB, String image) {
            this.name = name;
            this.state = state;
            this.cpus = cpus;
            this.memoryMB = memoryMB;
            this.image = image;
        }

        public String getName() {
            return name;
        }

        public String getState() {
            return state;
        }

        public void setState(String state) {
            this.state = state;
        }

        public int getCpus() {
            return cpus;
        }

        public void setCpus(int cpus) {
            this.cpus = cpus;
        }

        public long getMemoryMB() {
            return memoryMB;
        }

        public void setMemoryMB(long memoryMB) {
            this.memoryMB = memoryMB;
        }

        public String getImage() {
            return image;
        }

        public String getIpAddress() {
            return ipAddress;
        }

        public void setIpAddress(String ipAddress) {
            this.ipAddress = ipAddress;
        }

        public long getMemoryUsageBytes() {
            return memoryUsageBytes;
        }

        public void setMemoryUsageBytes(long memoryUsageBytes) {
            this.memoryUsageBytes = memoryUsageBytes;
        }

        public long getCpuUsageNs() {
            return cpuUsageNs;
        }

        public void setCpuUsageNs(long cpuUsageNs) {
            this.cpuUsageNs = cpuUsageNs;
        }

        public long getNetworkRxBytes() {
            return networkRxBytes;
        }

        public void setNetworkRxBytes(long networkRxBytes) {
            this.networkRxBytes = networkRxBytes;
        }

        public long getNetworkTxBytes() {
            return networkTxBytes;
        }

        public void setNetworkTxBytes(long networkTxBytes) {
            this.networkTxBytes = networkTxBytes;
        }
    }

    public LxdClient(String endpoint) {
        this(endpoint, null, null, null);
    }

    public LxdClient(String endpoint, String keyStorePath, String keyStorePassword, String trustStorePath) {
        this.endpoint = endpoint != null ? endpoint.replaceAll("/+$", "") : "unix://local";
        this.remoteRestMode = isRemoteHttpEndpoint(this.endpoint);
        detectBinary();
        if (this.remoteRestMode) {
            this.httpClient = buildHttpClient(keyStorePath, keyStorePassword, trustStorePath);
        }
        s_logger.info("Initialized LXD/Incus Client (Mode: {}, Binary: {}, Endpoint: {})",
                remoteRestMode ? "REST" : "CLI", clientBinary, this.endpoint);
    }

    private boolean isRemoteHttpEndpoint(String ep) {
        if (StringUtils.isBlank(ep)) {
            return false;
        }
        try {
            URI uri = URI.create(ep);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                return false;
            }
            return StringUtils.isNotBlank(host) && !"localhost".equalsIgnoreCase(host) && !"127.0.0.1".equals(host) && !"::1".equals(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private CloseableHttpClient buildHttpClient(String keyStorePath, String keyStorePassword, String trustStorePath) {
        try {
            SSLContextBuilder sslBuilder = SSLContextBuilder.create();
            if (StringUtils.isNotBlank(keyStorePath) && new File(keyStorePath).exists()) {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                char[] pwd = keyStorePassword != null ? keyStorePassword.toCharArray() : new char[0];
                try (FileInputStream fis = new FileInputStream(keyStorePath)) {
                    ks.load(fis, pwd);
                }
                sslBuilder.loadKeyMaterial(ks, pwd);
            }
            if (StringUtils.isNotBlank(trustStorePath)) {
                File trustFile = new File(trustStorePath);
                if (!trustFile.exists()) {
                    throw new IllegalStateException("Configured LXD truststore does not exist: " + trustStorePath);
                }
                String tsType = trustStorePath.toLowerCase(Locale.ROOT).endsWith(".p12") ? "PKCS12" : KeyStore.getDefaultType();
                KeyStore ts = KeyStore.getInstance(tsType);
                char[] tsPwd = keyStorePassword != null ? keyStorePassword.toCharArray() : null;
                try (FileInputStream fis = new FileInputStream(trustFile)) {
                    ts.load(fis, tsPwd);
                }
                sslBuilder.loadTrustMaterial(ts, null);
            }
            SSLContext sslContext = sslBuilder.build();
            SSLConnectionSocketFactory csf = new SSLConnectionSocketFactory(sslContext, new DefaultHostnameVerifier());
            RequestConfig config = RequestConfig.custom()
                    .setConnectTimeout(DEFAULT_TIMEOUT_MS)
                    .setSocketTimeout(DEFAULT_TIMEOUT_MS)
                    .build();
            return HttpClients.custom().setSSLSocketFactory(csf).setDefaultRequestConfig(config).build();
        } catch (Exception e) {
            s_logger.warn("Failed to build mTLS HttpClient for LXD REST endpoint '{}': {}", endpoint, e.getMessage());
            return HttpClients.createDefault();
        }
    }

    private void detectBinary() {
        if (new File("/usr/bin/incus").exists() || new File("/usr/local/bin/incus").exists()) {
            clientBinary = "incus";
        } else {
            clientBinary = "lxc";
        }
    }

    public static boolean isValidIdentifier(String value) {
        return StringUtils.isNotBlank(value) && !value.contains("..") && SAFE_IDENTIFIER.matcher(value).matches();
    }

    public String getClientBinary() {
        return clientBinary;
    }

    public boolean isRemoteRestMode() {
        return remoteRestMode;
    }

    protected boolean executeCli(String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(clientBinary);
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        try {
            Process proc = pb.start();
            proc.getOutputStream().close();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            if (!proc.waitFor(OPERATION_WAIT_SECONDS, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                s_logger.error("LXD/Incus CLI command '{} {}' timed out after {}s", clientBinary, String.join(" ", args), OPERATION_WAIT_SECONDS);
                return false;
            }
            if (proc.exitValue() != 0) {
                s_logger.error("LXD/Incus CLI command '{} {}' failed (exit {}): {}", clientBinary, String.join(" ", args), proc.exitValue(), out.toString().trim());
                return false;
            }
            return true;
        } catch (Exception e) {
            s_logger.error("LXD/Incus CLI command '{} {}' exception: {}", clientBinary, String.join(" ", args), e.getMessage());
            return false;
        }
    }

    protected String executeCliWithOutput(String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(clientBinary);
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        try {
            Process proc = pb.start();
            proc.getOutputStream().close();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            if (!proc.waitFor(OPERATION_WAIT_SECONDS, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                s_logger.warn("LXD/Incus CLI command '{} {}' timed out", clientBinary, String.join(" ", args));
                return null;
            }
            if (proc.exitValue() != 0) {
                s_logger.warn("LXD/Incus CLI command '{} {}' exited with {}", clientBinary, String.join(" ", args), proc.exitValue());
                return null;
            }
            return out.toString();
        } catch (Exception e) {
            s_logger.warn("LXD/Incus CLI command '{} {}' exception: {}", clientBinary, String.join(" ", args), e.getMessage());
            return null;
        }
    }

    protected JsonNode executeRest(String method, String path, Map<String, Object> body) {
        if (httpClient == null) {
            return null;
        }
        String url = endpoint + path;
        try {
            HttpUriRequest request;
            String jsonBody = body != null ? mapper.writeValueAsString(body) : null;
            switch (method.toUpperCase(Locale.ROOT)) {
                case "POST":
                    HttpPost post = new HttpPost(url);
                    if (jsonBody != null) {
                        post.setEntity(new StringEntity(jsonBody, StandardCharsets.UTF_8));
                    }
                    request = post;
                    break;
                case "PUT":
                    HttpPut put = new HttpPut(url);
                    if (jsonBody != null) {
                        put.setEntity(new StringEntity(jsonBody, StandardCharsets.UTF_8));
                    }
                    request = put;
                    break;
                case "PATCH":
                    HttpPatch patch = new HttpPatch(url);
                    if (jsonBody != null) {
                        patch.setEntity(new StringEntity(jsonBody, StandardCharsets.UTF_8));
                    }
                    request = patch;
                    break;
                case "DELETE":
                    request = new HttpDelete(url);
                    break;
                default:
                    request = new HttpGet(url);
                    break;
            }
            request.setHeader("Content-Type", "application/json");
            try (CloseableHttpResponse response = httpClient.execute(request)) {
                int status = response.getStatusLine().getStatusCode();
                HttpEntity entity = response.getEntity();
                String respBody = entity != null ? EntityUtils.toString(entity, StandardCharsets.UTF_8) : "";
                if (status < 200 || status >= 300) {
                    s_logger.error("LXD REST {} {} failed with HTTP {}: {}", method, path, status, respBody);
                    return null;
                }
                if (StringUtils.isBlank(respBody)) {
                    return mapper.createObjectNode();
                }
                JsonNode root = mapper.readTree(respBody);
                if ("error".equalsIgnoreCase(root.path("type").asText())) {
                    s_logger.error("LXD REST {} {} returned error: {}", method, path, root.path("error").asText());
                    return null;
                }
                if ("async".equalsIgnoreCase(root.path("type").asText())) {
                    String opUrl = root.path("operation").asText();
                    if (StringUtils.isNotBlank(opUrl) && !waitForOperation(opUrl)) {
                        return null;
                    }
                }
                return root;
            }
        } catch (Exception e) {
            s_logger.error("LXD REST {} {} exception: {}", method, path, e.getMessage());
            return null;
        }
    }

    private boolean waitForOperation(String operationPath) {
        JsonNode opResult = executeRest("GET", operationPath + "/wait?timeout=" + OPERATION_WAIT_SECONDS, null);
        if (opResult == null) {
            return false;
        }
        JsonNode metadata = opResult.path("metadata");
        int opStatus = metadata.path("status_code").asInt(200);
        if (opStatus >= 400) {
            s_logger.error("LXD async operation '{}' failed ({}): {}", operationPath, opStatus, metadata.path("err").asText());
            return false;
        }
        return true;
    }

    public boolean checkConnectivity() {
        if (remoteRestMode) {
            return executeRest("GET", "/1.0", null) != null;
        }
        return executeCli("info") || executeCli("version");
    }

    public HostResources getHostResources() {
        HostResources res = new HostResources();
        if (remoteRestMode) {
            JsonNode root = executeRest("GET", "/1.0/resources", null);
            if (root != null && root.has("metadata")) {
                JsonNode meta = root.get("metadata");
                int cpus = meta.path("cpu").path("total").asInt(0);
                if (cpus > 0) {
                    res.setCpus(cpus);
                }
                long memTotal = meta.path("memory").path("total").asLong(0L);
                long memUsed = meta.path("memory").path("used").asLong(0L);
                if (memTotal > 0) {
                    res.setTotalMemoryBytes(memTotal);
                    res.setFreeMemoryBytes(Math.max(0L, memTotal - memUsed));
                }
                long diskTotal = meta.path("storage").path("total").asLong(0L);
                if (diskTotal > 0) {
                    res.setTotalDiskBytes(diskTotal);
                }
                String arch = meta.path("cpu").path("architecture").asText(null);
                if (StringUtils.isBlank(arch)) {
                    JsonNode serverInfo = executeRest("GET", "/1.0", null);
                    if (serverInfo != null && serverInfo.has("metadata")) {
                        arch = serverInfo.get("metadata").path("environment").path("architecture").asText(null);
                    }
                }
                if (StringUtils.isNotBlank(arch)) {
                    res.setArchitecture(arch);
                }
                return res;
            }
        }
        res.setArchitecture(System.getProperty("os.arch"));
        int procs = Runtime.getRuntime().availableProcessors();
        if (procs > 0) {
            res.setCpus(procs);
        }
        String memInfo = executeCliWithOutput("info", "--resources");
        if (StringUtils.isNotBlank(memInfo)) {
            parseCliResources(memInfo, res);
        }
        return res;
    }

    private void parseCliResources(String output, HostResources res) {
        for (String line : output.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("Memory total:") || trimmed.startsWith("Total:")) {
                long bytes = parseSizeToBytes(trimmed.substring(trimmed.indexOf(':') + 1).trim());
                if (bytes > 0 && res.getTotalMemoryBytes() == 0) {
                    res.setTotalMemoryBytes(bytes);
                }
            } else if (trimmed.startsWith("Memory used:") || trimmed.startsWith("Used:")) {
                long bytes = parseSizeToBytes(trimmed.substring(trimmed.indexOf(':') + 1).trim());
                if (bytes > 0 && res.getTotalMemoryBytes() > 0) {
                    res.setFreeMemoryBytes(Math.max(0L, res.getTotalMemoryBytes() - bytes));
                }
            }
        }
    }

    public boolean createContainer(String name, String image, int cpus, long memoryMB) {
        if (!isValidIdentifier(name)) {
            s_logger.error("Cannot create LXD container with invalid name: {}", name);
            return false;
        }
        String resolvedImage = StringUtils.isNotBlank(image) ? image : "ubuntu:22.04";
        int effectiveCpus = Math.max(1, cpus);
        long effectiveMemMB = Math.max(128L, memoryMB);
        s_logger.info("Creating/updating LXD container '{}' (Image: {}, CPUs: {}, RAM: {} MB)", name, resolvedImage, effectiveCpus, effectiveMemMB);

        ContainerInfo existing = getContainer(name);
        if (existing == null) {
            if (remoteRestMode) {
                Map<String, Object> config = new HashMap<>();
                config.put("limits.cpu", String.valueOf(effectiveCpus));
                config.put("limits.memory", effectiveMemMB + "MB");
                config.put("security.privileged", "false");
                config.put("security.nesting", "false");

                Map<String, Object> source = new HashMap<>();
                source.put("type", "image");
                source.put("alias", resolvedImage);

                Map<String, Object> payload = new HashMap<>();
                payload.put("name", name);
                payload.put("config", config);
                payload.put("source", source);
                return executeRest("POST", "/1.0/instances", payload) != null;
            }
            return executeCli("init", resolvedImage, name,
                    "-c", "limits.cpu=" + effectiveCpus,
                    "-c", "limits.memory=" + effectiveMemMB + "MB",
                    "-c", "security.privileged=false",
                    "-c", "security.nesting=false");
        }

        if (remoteRestMode) {
            Map<String, Object> config = new HashMap<>();
            config.put("limits.cpu", String.valueOf(effectiveCpus));
            config.put("limits.memory", effectiveMemMB + "MB");
            Map<String, Object> payload = new HashMap<>();
            payload.put("config", config);
            return executeRest("PATCH", "/1.0/instances/" + name, payload) != null;
        }

        boolean cpuOk = executeCli("config", "set", name, "limits.cpu", String.valueOf(effectiveCpus));
        boolean memOk = executeCli("config", "set", name, "limits.memory", effectiveMemMB + "MB");
        return cpuOk && memOk;
    }

    public boolean configureSystemVm(String containerName) {
        if (!isValidIdentifier(containerName)) {
            return false;
        }
        s_logger.info("Configuring SystemVM/VR unprivileged nesting and kernel modules for '{}'", containerName);
        if (remoteRestMode) {
            Map<String, Object> config = new HashMap<>();
            config.put("security.privileged", "false");
            config.put("security.nesting", "true");
            config.put("linux.kernel_modules", "ip_tables,nf_conntrack,xt_conntrack");
            Map<String, Object> payload = new HashMap<>();
            payload.put("config", config);
            return executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
        }
        boolean unpriv = executeCli("config", "set", containerName, "security.privileged=false");
        boolean nesting = executeCli("config", "set", containerName, "security.nesting=true");
        boolean modules = executeCli("config", "set", containerName, "linux.kernel_modules=ip_tables,nf_conntrack,xt_conntrack");
        return unpriv && nesting && modules;
    }

    public boolean pushFile(String containerName, String content, String targetPath) {
        if (!isValidIdentifier(containerName) || StringUtils.isBlank(targetPath) || !targetPath.startsWith("/") || targetPath.contains("..") || content == null) {
            return false;
        }
        s_logger.info("Pushing file '{}' to LXD container '{}'", targetPath, containerName);
        if (remoteRestMode) {
            try {
                HttpPost post = new HttpPost(endpoint + "/1.0/instances/" + containerName + "/files?path=" + targetPath);
                post.setHeader("X-LXD-type", "file");
                post.setHeader("X-LXD-mode", "0644");
                post.setEntity(new StringEntity(content, StandardCharsets.UTF_8));
                try (CloseableHttpResponse response = httpClient.execute(post)) {
                    int status = response.getStatusLine().getStatusCode();
                    EntityUtils.consumeQuietly(response.getEntity());
                    if (status >= 200 && status < 300) {
                        return true;
                    }
                    s_logger.error("LXD REST file push to '{}:{}' failed with HTTP {}", containerName, targetPath, status);
                    return false;
                }
            } catch (Exception e) {
                s_logger.error("LXD REST file push exception: {}", e.getMessage());
                return false;
            }
        }
        java.nio.file.Path tmp = null;
        try {
            tmp = java.nio.file.Files.createTempFile("cs-lxd-push-", ".tmp");
            java.nio.file.Files.writeString(tmp, content, StandardCharsets.UTF_8);
            return executeCli("file", "push", "-p", tmp.toAbsolutePath().toString(), containerName + targetPath);
        } catch (Exception e) {
            s_logger.error("Failed to push file '{}' to container '{}': {}", targetPath, containerName, e.getMessage());
            return false;
        } finally {
            if (tmp != null) {
                try {
                    java.nio.file.Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public boolean applyCloudInit(String containerName, String userData, String networkConfig) {
        if (!isValidIdentifier(containerName)) {
            return false;
        }
        boolean ok = true;
        if (StringUtils.isNotBlank(userData)) {
            if (remoteRestMode) {
                Map<String, Object> config = new HashMap<>();
                config.put("cloud-init.user-data", userData);
                Map<String, Object> payload = new HashMap<>();
                payload.put("config", config);
                ok &= executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
            } else {
                ok &= executeCli("config", "set", containerName, "cloud-init.user-data=" + userData);
            }
        }
        if (StringUtils.isNotBlank(networkConfig)) {
            if (remoteRestMode) {
                Map<String, Object> config = new HashMap<>();
                config.put("cloud-init.network-config", networkConfig);
                Map<String, Object> payload = new HashMap<>();
                payload.put("config", config);
                ok &= executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
            } else {
                ok &= executeCli("config", "set", containerName, "cloud-init.network-config=" + networkConfig);
            }
        }
        return ok;
    }

    public boolean startContainer(String name) {
        if (!isValidIdentifier(name)) {
            return false;
        }
        s_logger.info("Starting LXD container: {}", name);
        if (remoteRestMode) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("action", "start");
            payload.put("timeout", 60);
            return executeRest("PUT", "/1.0/instances/" + name + "/state", payload) != null;
        }
        return executeCli("start", name);
    }

    public boolean stopContainer(String name, boolean force) {
        if (!isValidIdentifier(name)) {
            return false;
        }
        s_logger.info("Stopping LXD container '{}' (Force: {})", name, force);
        if (remoteRestMode) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("action", "stop");
            payload.put("timeout", 60);
            payload.put("force", force);
            return executeRest("PUT", "/1.0/instances/" + name + "/state", payload) != null;
        }
        if (force) {
            return executeCli("stop", name, "--force");
        }
        return executeCli("stop", name);
    }

    public boolean rebootContainer(String name) {
        if (!isValidIdentifier(name)) {
            return false;
        }
        s_logger.info("Rebooting LXD container: {}", name);
        if (remoteRestMode) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("action", "restart");
            payload.put("timeout", 60);
            return executeRest("PUT", "/1.0/instances/" + name + "/state", payload) != null;
        }
        return executeCli("restart", name);
    }

    public boolean deleteContainer(String name) {
        if (!isValidIdentifier(name)) {
            return false;
        }
        s_logger.info("Deleting LXD container: {}", name);
        ContainerInfo existing = getContainer(name);
        if (existing == null) {
            return true;
        }
        if ("Running".equalsIgnoreCase(existing.getState())) {
            stopContainer(name, true);
        }
        if (remoteRestMode) {
            return executeRest("DELETE", "/1.0/instances/" + name, null) != null;
        }
        return executeCli("delete", name, "--force");
    }

    public boolean migrateContainer(String name, String targetHost) {
        s_logger.info("Live migrating LXD container '{}' to target host '{}'", name, targetHost);
        if (!isValidIdentifier(name) || !isValidIdentifier(targetHost)) {
            return false;
        }
        if (remoteRestMode) {
            Map<String, Object> srcReq = new HashMap<>();
            srcReq.put("name", name);
            srcReq.put("migration", true);
            srcReq.put("live", true);
            JsonNode op = executeRest("POST", "/1.0/instances/" + name, srcReq);
            if (op == null) {
                return false;
            }
            JsonNode secrets = op.path("metadata").path("metadata");
            if (secrets.isMissingNode() || secrets.isNull()) {
                return true;
            }
            Map<String, Object> dstSource = new HashMap<>();
            dstSource.put("type", "migration");
            dstSource.put("mode", "pull");
            dstSource.put("operation", endpoint + op.path("operation").asText());
            dstSource.put("secrets", mapper.convertValue(secrets, Map.class));
            Map<String, Object> dstReq = new HashMap<>();
            dstReq.put("name", name);
            dstReq.put("source", dstSource);
            LxdClient targetClient = new LxdClient("https://" + targetHost + ":8443");
            return targetClient.executeRest("POST", "/1.0/instances", dstReq) != null;
        }
        return executeCli("move", name, targetHost + ":" + name, "--mode=live");
    }

    public boolean plugNic(String containerName, String nicName, String bridgeName, String macAddress) {
        return plugNic(containerName, nicName, bridgeName, macAddress, null);
    }

    public boolean plugNic(String containerName, String nicName, String bridgeName, String macAddress, String vlanId) {
        if (!isValidIdentifier(containerName) || !isValidIdentifier(nicName) || !isValidIdentifier(bridgeName)) {
            return false;
        }
        s_logger.info("Plugging NIC '{}' (Bridge: {}, MAC: {}, VLAN: {}) into LXD container '{}'",
                nicName, bridgeName, macAddress, vlanId, containerName);
        boolean hasVlan = StringUtils.isNumeric(vlanId);
        if (remoteRestMode) {
            Map<String, Object> dev = new HashMap<>();
            dev.put("type", "nic");
            dev.put("nictype", "bridged");
            dev.put("parent", bridgeName);
            if (StringUtils.isNotBlank(macAddress)) {
                dev.put("hwaddr", macAddress);
            }
            if (hasVlan) {
                dev.put("vlan", vlanId);
            }
            Map<String, Object> devices = new HashMap<>();
            devices.put(nicName, dev);
            Map<String, Object> payload = new HashMap<>();
            payload.put("devices", devices);
            return executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
        }
        List<String> args = new ArrayList<>();
        args.add("config");
        args.add("device");
        args.add("add");
        args.add(containerName);
        args.add(nicName);
        args.add("nic");
        args.add("nictype=bridged");
        args.add("parent=" + bridgeName);
        if (StringUtils.isNotBlank(macAddress)) {
            args.add("hwaddr=" + macAddress);
        }
        if (hasVlan) {
            args.add("vlan=" + vlanId);
        }
        return executeCli(args.toArray(new String[0]));
    }

    public boolean applySecurityGroupFiltering(String containerName, String nicName, String guestIp) {
        if (!isValidIdentifier(containerName) || !isValidIdentifier(nicName)) {
            return false;
        }
        s_logger.info("Applying LXD L2/L3 anti-spoofing filtering on '{}:{}' (IP: {})", containerName, nicName, guestIp);
        if (remoteRestMode) {
            Map<String, Object> dev = new HashMap<>();
            dev.put("security.mac_filtering", "true");
            if (StringUtils.isNotBlank(guestIp)) {
                dev.put("security.ipv4_filtering", "true");
                dev.put("ipv4.address", guestIp);
            }
            Map<String, Object> devices = new HashMap<>();
            devices.put(nicName, dev);
            Map<String, Object> payload = new HashMap<>();
            payload.put("devices", devices);
            return executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
        }
        boolean macOk = executeCli("config", "device", "set", containerName, nicName, "security.mac_filtering=true");
        if (StringUtils.isNotBlank(guestIp)) {
            boolean ipOk = executeCli("config", "device", "set", containerName, nicName, "ipv4.address=" + guestIp);
            boolean filterOk = executeCli("config", "device", "set", containerName, nicName, "security.ipv4_filtering=true");
            return macOk && ipOk && filterOk;
        }
        return macOk;
    }

    public boolean applySecurityGroupRules(String containerName, String nicName, String guestIp,
            List<Map<String, Object>> ingressRules, List<Map<String, Object>> egressRules) {
        if (!applySecurityGroupFiltering(containerName, nicName, guestIp)) {
            return false;
        }
        String aclName = "cs-sg-" + containerName;
        if (remoteRestMode) {
            Map<String, Object> aclPayload = new HashMap<>();
            aclPayload.put("name", aclName);
            aclPayload.put("description", "CloudStack Security Group ACL for " + containerName);
            aclPayload.put("ingress", ingressRules != null ? ingressRules : new ArrayList<>());
            aclPayload.put("egress", egressRules != null ? egressRules : new ArrayList<>());

            JsonNode existingAcl = executeRest("GET", "/1.0/network-acls/" + aclName, null);
            boolean aclOk = existingAcl != null
                    ? executeRest("PUT", "/1.0/network-acls/" + aclName, aclPayload) != null
                    : executeRest("POST", "/1.0/network-acls", aclPayload) != null;
            if (!aclOk) {
                return false;
            }
            Map<String, Object> dev = Map.of("security.acls", aclName);
            return executeRest("PATCH", "/1.0/instances/" + containerName, Map.of("devices", Map.of(nicName, dev))) != null;
        }
        return true;
    }

    public String getConsoleEndpoint(String containerName) {
        if (StringUtils.isBlank(containerName)) {
            return null;
        }
        if (remoteRestMode) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("type", "console");
            JsonNode op = executeRest("POST", "/1.0/instances/" + containerName + "/console", payload);
            if (op != null && op.has("operation")) {
                return endpoint.replaceFirst("^http", "ws") + op.path("operation").asText() + "/websocket";
            }
        }
        return "lxd-console://" + containerName;
    }

    public boolean createStoragePool(String poolName, String driver, String source) {
        if (!remoteRestMode) {
            return StringUtils.isNotBlank(source)
                    ? executeCli("storage", "create", poolName, driver, "source=" + source)
                    : executeCli("storage", "create", poolName, driver);
        }
        if (executeRest("GET", "/1.0/storage-pools/" + poolName, null) != null) {
            s_logger.info("LXD storage pool '{}' already exists, reusing existing pool", poolName);
            return true;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", poolName);
        payload.put("driver", driver);
        if (StringUtils.isNotBlank(source)) {
            Map<String, Object> config = new HashMap<>();
            config.put("source", source);
            payload.put("config", config);
        }
        return executeRest("POST", "/1.0/storage-pools", payload) != null;
    }

    public boolean deleteStoragePool(String poolName) {
        if (!remoteRestMode) {
            return executeCli("storage", "delete", poolName);
        }
        return executeRest("DELETE", "/1.0/storage-pools/" + poolName, null) != null;
    }

    public boolean createStorageVolume(String poolName, String volumeName, long sizeBytes) {
        if (!remoteRestMode) {
            return sizeBytes > 0
                    ? executeCli("storage", "volume", "create", poolName, volumeName, "size=" + sizeBytes)
                    : executeCli("storage", "volume", "create", poolName, volumeName);
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", volumeName);
        payload.put("type", "custom");
        if (sizeBytes > 0) {
            Map<String, Object> config = new HashMap<>();
            config.put("size", sizeBytes + "B");
            payload.put("config", config);
        }
        return executeRest("POST", "/1.0/storage-pools/" + poolName + "/volumes/custom", payload) != null;
    }

    public boolean deleteStorageVolume(String poolName, String volumeName) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "delete", poolName, volumeName);
        }
        return executeRest("DELETE", "/1.0/storage-pools/" + poolName + "/volumes/custom/" + volumeName, null) != null;
    }

    public boolean resizeStorageVolume(String poolName, String volumeName, long newSizeBytes) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "set", poolName, volumeName, "size=" + newSizeBytes);
        }
        Map<String, Object> config = new HashMap<>();
        config.put("size", newSizeBytes + "B");
        Map<String, Object> payload = new HashMap<>();
        payload.put("config", config);
        return executeRest("PATCH", "/1.0/storage-pools/" + poolName + "/volumes/custom/" + volumeName, payload) != null;
    }

    public boolean copyStorageVolume(String poolName, String sourceVolume, String targetVolume) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "copy", poolName + "/" + sourceVolume, poolName + "/" + targetVolume);
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", targetVolume);
        payload.put("source", Map.of("type", "copy", "source", sourceVolume));
        return executeRest("POST", "/1.0/storage-pools/" + poolName + "/volumes/custom", payload) != null;
    }

    public boolean createStorageSnapshot(String poolName, String volumeName, String snapshotName) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "snapshot", poolName, volumeName, snapshotName);
        }
        return executeRest("POST", "/1.0/storage-pools/" + poolName + "/volumes/custom/" + volumeName + "/snapshots",
                Map.of("name", snapshotName)) != null;
    }

    public boolean deleteStorageSnapshot(String poolName, String volumeName, String snapshotName) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "delete", poolName, volumeName + "/" + snapshotName);
        }
        return executeRest("DELETE", "/1.0/storage-pools/" + poolName + "/volumes/custom/" + volumeName + "/snapshots/" + snapshotName, null) != null;
    }

    public boolean restoreStorageSnapshot(String poolName, String volumeName, String snapshotName) {
        if (!remoteRestMode) {
            return executeCli("storage", "volume", "restore", poolName, volumeName, snapshotName);
        }
        return executeRest("PUT", "/1.0/storage-pools/" + poolName + "/volumes/custom/" + volumeName,
                Map.of("restore", snapshotName)) != null;
    }

    public long[] getStoragePoolStatsRest(String poolName) {
        if (!remoteRestMode) {
            return null;
        }
        JsonNode root = executeRest("GET", "/1.0/storage-pools/" + poolName + "/resources", null);
        if (root != null && root.has("metadata")) {
            JsonNode space = root.get("metadata").path("space");
            long total = space.path("total").asLong(0L);
            long used = space.path("used").asLong(0L);
            if (total > 0) {
                return new long[] {total, used};
            }
        }
        return null;
    }

    public boolean unplugNic(String containerName, String nicName) {
        s_logger.info("Unplugging NIC '{}' from LXD container '{}'", nicName, containerName);
        if (remoteRestMode) {
            JsonNode current = executeRest("GET", "/1.0/instances/" + containerName, null);
            if (current == null || !current.has("metadata")) {
                return false;
            }
            JsonNode meta = current.get("metadata");
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = mapper.convertValue(meta, Map.class);
            Object devsObj = payload.get("devices");
            if (devsObj instanceof Map) {
                ((Map<?, ?>) devsObj).remove(nicName);
            }
            return executeRest("PUT", "/1.0/instances/" + containerName, payload) != null;
        }
        return executeCli("config", "device", "remove", containerName, nicName);
    }

    public boolean attachVolume(String containerName, String deviceName, String pool, String volumeName, String mountPath) {
        s_logger.info("Attaching volume '{}/{}' as device '{}' at '{}' in container '{}'", pool, volumeName, deviceName, mountPath, containerName);
        if (remoteRestMode) {
            Map<String, Object> dev = new HashMap<>();
            dev.put("type", "disk");
            dev.put("pool", pool);
            dev.put("source", volumeName);
            dev.put("path", mountPath);
            Map<String, Object> devices = new HashMap<>();
            devices.put(deviceName, dev);
            Map<String, Object> payload = new HashMap<>();
            payload.put("devices", devices);
            return executeRest("PATCH", "/1.0/instances/" + containerName, payload) != null;
        }
        return executeCli("config", "device", "add", containerName, deviceName, "disk",
                "pool=" + pool, "source=" + volumeName, "path=" + mountPath);
    }

    public boolean detachVolume(String containerName, String deviceName) {
        s_logger.info("Detaching device '{}' from LXD container '{}'", deviceName, containerName);
        return unplugNic(containerName, deviceName);
    }

    public ContainerInfo getContainer(String name) {
        Map<String, ContainerInfo> containers = listContainers();
        return containers.get(name);
    }

    public Map<String, ContainerInfo> listContainers() {
        if (remoteRestMode) {
            JsonNode root = executeRest("GET", "/1.0/instances?recursion=2", null);
            if (root != null && root.has("metadata")) {
                return parseContainersJson(root.get("metadata"));
            }
            return new HashMap<>();
        }
        String jsonOutput = executeCliWithOutput("list", "--format", "json");
        if (StringUtils.isBlank(jsonOutput)) {
            return new HashMap<>();
        }
        try {
            JsonNode rootArray = mapper.readTree(jsonOutput);
            return parseContainersJson(rootArray);
        } catch (Exception e) {
            s_logger.warn("Failed to parse LXD JSON output: {}", e.getMessage());
            return new HashMap<>();
        }
    }

    protected Map<String, ContainerInfo> parseContainersJson(JsonNode rootArray) {
        Map<String, ContainerInfo> containerMap = new HashMap<>();
        if (rootArray == null || !rootArray.isArray()) {
            return containerMap;
        }
        for (JsonNode node : rootArray) {
            String name = node.has("name") ? node.get("name").asText() : null;
            if (StringUtils.isBlank(name)) {
                continue;
            }
            String status = node.has("status") ? node.get("status").asText() : "Stopped";
            JsonNode configNode = node.path("config");
            int cpus = parseCpuLimit(configNode.path("limits.cpu").asText("1"));
            long memoryMB = parseMemoryLimitMB(configNode.path("limits.memory").asText("512MB"));
            String image = configNode.path("image.description").asText("unknown");

            ContainerInfo info = new ContainerInfo(name, status, cpus, memoryMB, image);

            JsonNode stateNode = node.get("state");
            if (stateNode != null && !stateNode.isNull()) {
                if (stateNode.has("memory") && stateNode.get("memory").has("usage")) {
                    info.setMemoryUsageBytes(stateNode.get("memory").get("usage").asLong());
                }
                if (stateNode.has("cpu") && stateNode.get("cpu").has("usage")) {
                    info.setCpuUsageNs(stateNode.get("cpu").get("usage").asLong());
                }
                if (stateNode.has("network")) {
                    JsonNode netNode = stateNode.get("network");
                    long rxTotal = 0L;
                    long txTotal = 0L;
                    Iterator<String> fieldNames = netNode.fieldNames();
                    while (fieldNames.hasNext()) {
                        String netIf = fieldNames.next();
                        if (!"lo".equalsIgnoreCase(netIf)) {
                            JsonNode ifNode = netNode.get(netIf);
                            JsonNode counters = ifNode.path("counters");
                            rxTotal += counters.path("bytes_received").asLong(0L);
                            txTotal += counters.path("bytes_sent").asLong(0L);
                            if (info.getIpAddress() == null) {
                                JsonNode addrs = ifNode.get("addresses");
                                if (addrs != null && addrs.isArray()) {
                                    for (JsonNode addrNode : addrs) {
                                        if ("inet".equalsIgnoreCase(addrNode.path("family").asText())) {
                                            info.setIpAddress(addrNode.path("address").asText());
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    info.setNetworkRxBytes(rxTotal);
                    info.setNetworkTxBytes(txTotal);
                }
            }
            containerMap.put(name, info);
        }
        return containerMap;
    }

    protected static int parseCpuLimit(String cpuLimit) {
        if (StringUtils.isBlank(cpuLimit)) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(cpuLimit.trim()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    protected static long parseMemoryLimitMB(String memLimit) {
        if (StringUtils.isBlank(memLimit)) {
            return 512L;
        }
        long bytes = parseSizeToBytes(memLimit);
        return bytes > 0 ? Math.max(1L, bytes / (1024L * 1024L)) : 512L;
    }

    protected static long parseSizeToBytes(String sizeStr) {
        if (StringUtils.isBlank(sizeStr)) {
            return 0L;
        }
        String normalized = sizeStr.trim().toUpperCase(Locale.ROOT);
        try {
            if (normalized.endsWith("GIB") || normalized.endsWith("GB")) {
                double val = Double.parseDouble(normalized.replaceAll("[^0-9.]", ""));
                return (long) (val * 1024L * 1024L * 1024L);
            } else if (normalized.endsWith("MIB") || normalized.endsWith("MB")) {
                double val = Double.parseDouble(normalized.replaceAll("[^0-9.]", ""));
                return (long) (val * 1024L * 1024L);
            } else if (normalized.endsWith("KIB") || normalized.endsWith("KB")) {
                double val = Double.parseDouble(normalized.replaceAll("[^0-9.]", ""));
                return (long) (val * 1024L);
            } else if (normalized.endsWith("B")) {
                double val = Double.parseDouble(normalized.replaceAll("[^0-9.]", ""));
                return (long) val;
            }
            return Long.parseLong(normalized);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public String getEndpoint() {
        return endpoint;
    }
}
