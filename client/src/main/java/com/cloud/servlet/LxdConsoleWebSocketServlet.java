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

package com.cloud.servlet;

import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.vm.ConsoleSessionVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.ConsoleSessionDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.cloudstack.consoleproxy.ConsoleAccessManager;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.ssl.SSLContextBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WebSocketAdapter;
import org.eclipse.jetty.websocket.servlet.ServletUpgradeRequest;
import org.eclipse.jetty.websocket.servlet.ServletUpgradeResponse;
import org.eclipse.jetty.websocket.servlet.WebSocketCreator;
import org.eclipse.jetty.websocket.servlet.WebSocketServlet;
import org.eclipse.jetty.websocket.servlet.WebSocketServletFactory;
import org.springframework.web.context.support.SpringBeanAutowiringSupport;

import javax.inject.Inject;
import javax.net.ssl.SSLContext;
import javax.servlet.ServletConfig;
import javax.servlet.ServletException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.regex.Pattern;

/**
 * Authenticated WebSocket bridge between the CloudStack console UI and LXD/Incus /1.0/instances/{name}/exec.
 */
public class LxdConsoleWebSocketServlet extends WebSocketServlet {
    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = LogManager.getLogger(LxdConsoleWebSocketServlet.class);
    private static final Pattern SAFE_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$");

    @Inject
    private ConsoleSessionDao consoleSessionDao;
    @Inject
    private VMInstanceDao vmInstanceDao;
    @Inject
    private HostDao hostDao;
    @Inject
    private HostDetailsDao hostDetailsDao;

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
        SpringBeanAutowiringSupport.processInjectionBasedOnServletContext(this, config.getServletContext());
    }

    @Override
    public void configure(WebSocketServletFactory factory) {
        factory.getPolicy().setIdleTimeout(30 * 60 * 1000L);
        factory.setCreator(new WebSocketCreator() {
            @Override
            public Object createWebSocket(ServletUpgradeRequest req, ServletUpgradeResponse resp) {
                return authorizeAndCreateSocket(req, resp);
            }
        });
    }

    private Object authorizeAndCreateSocket(ServletUpgradeRequest req, ServletUpgradeResponse resp) {
        if (!Boolean.TRUE.equals(ConsoleAccessManager.LxdDirectConsoleEnabled.value())) {
            sendForbidden(resp, "Direct LXD WebSocket console is disabled by configuration");
            return null;
        }
        if (consoleSessionDao == null || vmInstanceDao == null || hostDao == null || hostDetailsDao == null) {
            sendForbidden(resp, "Console service is not ready");
            return null;
        }

        if (!isOriginAllowed(req)) {
            sendForbidden(resp, "Cross-origin WebSocket upgrade denied");
            return null;
        }

        List<String> tokens = req.getParameterMap().get("token");
        String token = (tokens != null && !tokens.isEmpty()) ? tokens.get(0) : null;
        if (StringUtils.isBlank(token) || !consoleSessionDao.isSessionAllowed(token)) {
            sendForbidden(resp, "Invalid or expired console session token");
            return null;
        }

        ConsoleSessionVO sessionVo = consoleSessionDao.findByUuid(token);
        if (sessionVo == null || sessionVo.getRemoved() != null) {
            sendForbidden(resp, "Console session not found");
            return null;
        }

        VMInstanceVO vm = vmInstanceDao.findById(sessionVo.getInstanceId());
        HostVO host = hostDao.findById(sessionVo.getHostId());
        if (vm == null || vm.getState() != VirtualMachine.State.Running
                || host == null || !Hypervisor.HypervisorType.LXD.equals(host.getHypervisorType())) {
            sendForbidden(resp, "Target LXD instance is not running");
            return null;
        }

        String instanceName = vm.getInstanceName();
        if (StringUtils.isBlank(instanceName) || !SAFE_NAME_PATTERN.matcher(instanceName).matches()) {
            sendForbidden(resp, "Invalid LXD instance name");
            return null;
        }

        Map<String, String> details = hostDetailsDao.findDetails(host.getId());
        String endpoint = details != null && StringUtils.isNotBlank(details.get("url"))
                ? details.get("url") : "https://" + host.getPrivateIpAddress() + ":8443";
        String keyStore = details != null && StringUtils.isNotBlank(details.get("keystore.path"))
                ? details.get("keystore.path") : System.getProperty("lxd.keystore.path");
        String keyPass = details != null && StringUtils.isNotBlank(details.get("keystore.password"))
                ? details.get("keystore.password") : System.getProperty("lxd.keystore.password");
        String trustStore = details != null && StringUtils.isNotBlank(details.get("truststore.path"))
                ? details.get("truststore.path") : System.getProperty("lxd.truststore.path");

        String clientAddr = StringUtils.isNotBlank(req.getRemoteAddress()) ? req.getRemoteAddress() : "unknown";
        consoleSessionDao.acquireSession(token, clientAddr);
        return new LxdConsoleSocket(token, instanceName, endpoint, keyStore, keyPass, trustStore, consoleSessionDao);
    }

    private boolean isOriginAllowed(ServletUpgradeRequest req) {
        String origin = req.getOrigin();
        if (StringUtils.isBlank(origin)) {
            return true;
        }
        try {
            URI originUri = URI.create(origin);
            String originHost = originUri.getHost();
            String requestHost = req.getHost();
            if (StringUtils.isBlank(originHost) || StringUtils.isBlank(requestHost)) {
                return false;
            }
            return originHost.equalsIgnoreCase(requestHost);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void sendForbidden(ServletUpgradeResponse resp, String reason) {
        LOGGER.warn("Denied LXD console WebSocket upgrade: {}", reason);
        try {
            resp.sendForbidden(reason);
        } catch (IOException e) {
            LOGGER.debug("Failed to send 403 on WebSocket upgrade", e);
        }
    }

    private static final class LxdConsoleSocket extends WebSocketAdapter {
        private static final ObjectMapper MAPPER = new ObjectMapper();
        private final String token;
        private final String instanceName;
        private final String endpoint;
        private final String keyStorePath;
        private final String keyStorePassword;
        private final String trustStorePath;
        private final ConsoleSessionDao consoleSessionDao;
        private volatile WebSocket lxdWebSocket;
        private volatile WebSocket controlWebSocket;

        LxdConsoleSocket(String token, String instanceName, String endpoint,
                String keyStorePath, String keyStorePassword, String trustStorePath,
                ConsoleSessionDao consoleSessionDao) {
            this.token = token;
            this.instanceName = instanceName;
            this.endpoint = endpoint.replaceAll("/+$", "");
            this.keyStorePath = keyStorePath;
            this.keyStorePassword = keyStorePassword;
            this.trustStorePath = trustStorePath;
            this.consoleSessionDao = consoleSessionDao;
        }

        @Override
        public void onWebSocketConnect(Session browserSession) {
            super.onWebSocketConnect(browserSession);
            try {
                SSLContext sslContext = buildSslContext();
                HttpClient client = HttpClient.newBuilder()
                        .sslContext(sslContext)
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();

                String execPayload = MAPPER.writeValueAsString(Map.of(
                        "command", List.of("/bin/sh"),
                        "environment", Map.of("TERM", "xterm-256color"),
                        "interactive", true,
                        "wait-for-websocket", true,
                        "width", 114,
                        "height", 35
                ));
                HttpRequest execReq = HttpRequest.newBuilder()
                        .uri(URI.create(endpoint + "/1.0/instances/" + instanceName + "/exec"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(execPayload))
                        .build();

                HttpResponse<String> execResp = client.send(execReq, HttpResponse.BodyHandlers.ofString());
                if (execResp.statusCode() < 200 || execResp.statusCode() >= 300) {
                    throw new IllegalStateException("LXD exec returned HTTP " + execResp.statusCode() + ": " + execResp.body());
                }

                JsonNode root = MAPPER.readTree(execResp.body());
                JsonNode meta = root.path("metadata");
                String opId = meta.path("id").asText();
                JsonNode fds = meta.path("metadata").path("fds");
                String secret0 = fds.path("0").asText();
                String secretControl = fds.path("control").asText(null);
                if (StringUtils.isBlank(opId) || StringUtils.isBlank(secret0)) {
                    throw new IllegalStateException("Missing operation id or fd0 secret from LXD exec response");
                }

                String wsBase = endpoint.replaceFirst("^https://", "wss://").replaceFirst("^http://", "ws://");
                if (StringUtils.isNotBlank(secretControl)) {
                    URI ctrlUri = URI.create(wsBase + "/1.0/operations/" + opId + "/websocket?secret=" + secretControl);
                    this.controlWebSocket = client.newWebSocketBuilder()
                            .connectTimeout(Duration.ofSeconds(10))
                            .buildAsync(ctrlUri, new WebSocket.Listener() {
                                @Override
                                public void onOpen(WebSocket webSocket) {
                                    webSocket.request(1);
                                }
                            })
                            .join();
                }
                URI wsUri = URI.create(wsBase + "/1.0/operations/" + opId + "/websocket?secret=" + secret0);

                this.lxdWebSocket = client.newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(wsUri, new LxdRelayListener(browserSession))
                        .join();
                LOGGER.info("Connected LXD console WebSocket bridge for instance '{}' (op={})", instanceName, opId);
            } catch (Exception e) {
                LOGGER.error("Failed to attach LXD console for instance '{}': {}", instanceName, e.getMessage(), e);
                try {
                    browserSession.getRemote().sendString("\r\n\u001b[31m[Erro ao conectar ao console LXD: "
                            + e.getMessage() + "]\u001b[0m\r\n");
                } catch (IOException ignored) {
                    // ignore
                }
                browserSession.close();
                consoleSessionDao.removeSession(token);
            }
        }

        @Override
        public void onWebSocketText(String message) {
            WebSocket ws = this.lxdWebSocket;
            if (ws != null && message != null) {
                ws.sendBinary(ByteBuffer.wrap(message.getBytes(StandardCharsets.UTF_8)), true);
            }
        }

        @Override
        public void onWebSocketClose(int statusCode, String reason) {
            super.onWebSocketClose(statusCode, reason);
            cleanup();
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            super.onWebSocketError(cause);
            cleanup();
        }

        private void cleanup() {
            WebSocket ws = this.lxdWebSocket;
            this.lxdWebSocket = null;
            if (ws != null) {
                try {
                    ws.sendClose(WebSocket.NORMAL_CLOSURE, "client closed");
                } catch (Exception ignored) {
                    // ignore
                }
            }
            WebSocket ctrl = this.controlWebSocket;
            this.controlWebSocket = null;
            if (ctrl != null) {
                try {
                    ctrl.sendClose(WebSocket.NORMAL_CLOSURE, "client closed");
                } catch (Exception ignored) {
                    // ignore
                }
            }
            consoleSessionDao.removeSession(token);
        }

        private SSLContext buildSslContext() throws Exception {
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
                String tsType = trustStorePath.toLowerCase(Locale.ROOT).endsWith(".p12")
                        ? "PKCS12" : KeyStore.getDefaultType();
                KeyStore ts = KeyStore.getInstance(tsType);
                char[] tsPwd = keyStorePassword != null ? keyStorePassword.toCharArray() : null;
                try (FileInputStream fis = new FileInputStream(trustFile)) {
                    ts.load(fis, tsPwd);
                }
                sslBuilder.loadTrustMaterial(ts, null);
            }
            return sslBuilder.build();
        }
    }

    private static final class LxdRelayListener implements WebSocket.Listener {
        private final Session browserSession;
        private final ByteArrayOutputStream binaryBuffer = new ByteArrayOutputStream();
        private final StringBuilder textBuffer = new StringBuilder();

        LxdRelayListener(Session browserSession) {
            this.browserSession = browserSession;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            binaryBuffer.write(bytes, 0, bytes.length);
            if (last) {
                String out = binaryBuffer.toString(StandardCharsets.UTF_8);
                binaryBuffer.reset();
                sendToBrowser(out);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            textBuffer.append(data);
            if (last) {
                String out = textBuffer.toString();
                textBuffer.setLength(0);
                sendToBrowser(out);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (browserSession.isOpen()) {
                browserSession.close();
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            LOGGER.debug("LXD WebSocket relay error: {}", error.getMessage());
            if (browserSession.isOpen()) {
                browserSession.close();
            }
        }

        private void sendToBrowser(String text) {
            if (browserSession.isOpen() && StringUtils.isNotEmpty(text)) {
                try {
                    browserSession.getRemote().sendString(text);
                } catch (IOException e) {
                    LOGGER.debug("Failed to forward terminal output to browser", e);
                }
            }
        }
    }
}

