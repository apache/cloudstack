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
package com.cloud.consoleproxy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;


import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketFrame;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Frame;
import org.eclipse.jetty.websocket.api.Frame.Type;

@WebSocket(autoDemand = true)
public class ConsoleProxyNoVNCHandler {

    private static final Logger logger = LogManager.getLogger(ConsoleProxyNoVNCHandler.class);

    private static final String ACTIVITY_SIGNAL = "CLOUDSTACK_ACTIVITY";

    private ConsoleProxyNoVncClient viewer = null;

    public ConsoleProxyNoVNCHandler() {
        super();
    }

    @OnWebSocketOpen
    public void onConnect(final Session session) throws IOException, InterruptedException {
        String queries = session.getUpgradeRequest().getQueryString();
        Map<String, String> queryMap = ConsoleProxyHttpHandlerHelper.getQueryMap(queries);

        String host = queryMap.get("host");
        String portStr = queryMap.get("port");
        String sid = queryMap.get("sid");
        String tag = queryMap.get("tag");
        String ticket = queryMap.get("ticket");
        String displayName = queryMap.get("displayname");
        String ajaxSessionIdStr = queryMap.get("sess");
        String consoleUrl = queryMap.get("consoleurl");
        String consoleHostSession = queryMap.get("sessionref");
        String vmLocale = queryMap.get("locale");
        String hypervHost = queryMap.get("hypervHost");
        String username = queryMap.get("username");
        String password = queryMap.get("password");
        String sourceIP = queryMap.get("sourceIP");
        String websocketUrl = queryMap.get("websocketUrl");
        String sessionUuid = queryMap.get("sessionUuid");
        String clientIp = ((java.net.InetSocketAddress) session.getRemoteSocketAddress()).getAddress().getHostAddress();
        boolean sessionRequiresNewViewer = Boolean.parseBoolean(queryMap.get("sessionRequiresNewViewer"));

        if (tag == null) {
            tag = "";
        }

        int port;
        if (host == null || portStr == null || sid == null) {
            throw new IllegalArgumentException("Missing required console connection parameters");
        }

        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            logger.error("Invalid port value in query string: {}. Expected a number.", portStr, e);
            throw new IllegalArgumentException(e);
        }

        if (ajaxSessionIdStr != null) {
            try {
                Long.parseLong(ajaxSessionIdStr);
            } catch (NumberFormatException e) {
                logger.error("Invalid ajaxSessionId (sess) value in query string: {}. Expected a number.", ajaxSessionIdStr, e);
                throw new IllegalArgumentException(e);
            }
        }

        if (!checkSessionSourceIp(session, sourceIP, clientIp)) {
            return;
        }

        try {
            if (ConsoleProxy.sessionTimeoutMillis > 0) {
                session.setIdleTimeout(java.time.Duration.ofMillis(ConsoleProxy.sessionTimeoutMillis));
                logger.debug("Set noVNC WebSocket idle timeout to {} ms for session UUID {}.",
                        ConsoleProxy.sessionTimeoutMillis, sessionUuid);
            } else {
                logger.debug("Using default noVNC WebSocket idle timeout for session UUID {}.", sessionUuid);
            }

            ConsoleProxyClientParam param = new ConsoleProxyClientParam();
            param.setClientHostAddress(host);
            param.setClientHostPort(port);
            param.setClientHostPassword(sid);
            param.setClientTag(tag);
            param.setTicket(ticket);
            param.setClientDisplayName(displayName);
            param.setClientTunnelUrl(consoleUrl);
            param.setClientTunnelSession(consoleHostSession);
            param.setLocale(vmLocale);
            param.setHypervHost(hypervHost);
            param.setUsername(username);
            param.setPassword(password);
            param.setWebsocketUrl(websocketUrl);
            param.setSessionUuid(sessionUuid);
            param.setSourceIP(sourceIP);
            param.setClientIp(clientIp);
            param.setSessionRequiresNewViewer(sessionRequiresNewViewer);

            if (queryMap.containsKey("extraSecurityToken")) {
                param.setExtraSecurityToken(queryMap.get("extraSecurityToken"));
            }
            if (queryMap.containsKey("extra")) {
                param.setClientProvidedExtraSecurityToken(queryMap.get("extra"));
            }
            viewer = ConsoleProxy.getNoVncViewer(param, ajaxSessionIdStr, session);
            logger.info("Viewer has been created successfully [session UUID: {}, client IP: {}].", sessionUuid, clientIp);
        } catch (Exception e) {
            logger.error("Failed to create viewer [session UUID: {}, client IP: {}].", sessionUuid, clientIp, e);
            return;
        } finally {
            if (viewer == null) {
                session.disconnect();
            }
        }
    }

    private boolean checkSessionSourceIp(final Session session, final String sourceIP, final String sessionSourceIP) throws IOException {
        logger.info("Verifying session source IP {} from WebSocket connection request.", sessionSourceIP);
        if (ConsoleProxy.isSourceIpCheckEnabled && (sessionSourceIP == null || !sessionSourceIP.equals(sourceIP))) {
            logger.warn("Failed to access console as the source IP to request the console is {}.", sourceIP);
            session.disconnect();
            return false;
        }
        logger.debug("Session source IP {} has been verified successfully.", sessionSourceIP);
        return true;
    }

    @OnWebSocketClose
    public void onClose(Session session, int statusCode, String reason) throws IOException, InterruptedException {
        if (viewer != null) {
            viewer.closeClient();
        }
        String sessionSourceIp = getRemoteAddressSafely(session);
        logger.debug("WebSocket session [source IP: {}, status code: {}, reason: {}] closed successfully.", sessionSourceIp, statusCode, reason);
    }

    private String getRemoteAddressSafely(Session session) {
        try {
            return ((java.net.InetSocketAddress) session.getRemoteSocketAddress()).getAddress().getHostAddress();
        } catch (Exception e) {
            logger.debug("Failed to get remote address from WebSocket session", e);
            return "unknown";
        }
    }

    @OnWebSocketFrame
    public void onFrame(Frame f, Callback callback) {
        if (viewer == null) {
            logger.warn("Ignoring WebSocket frame because viewer is not initialized yet.");
            callback.succeed();
            return;
        }

        try {
            if (f.getType() == Type.TEXT) {
                ByteBuffer payload = f.getPayload().slice();
                byte[] data = new byte[payload.remaining()];
                payload.get(data);

                String message = new String(data, StandardCharsets.UTF_8);
                if (ACTIVITY_SIGNAL.equals(message)) {
                    viewer.updateFrontEndActivityTime();
                } else {
                    logger.debug("Ignoring unexpected text WebSocket frame.");
                }
            } else if (f.getType() == Type.BINARY) {
                logger.trace("Sending client [ID: {}] frame of {} bytes.", viewer.getClientId(), f.getPayloadLength());
                viewer.sendClientFrame(f);
            }
            callback.succeed();
        } catch (Exception e) {
            callback.fail(e);
        }
    }

    @OnWebSocketError
    public void onError(Throwable cause) {
        if (viewer != null) {
            logger.error("Error on WebSocket [client ID: {}, session UUID: {}].",
                    viewer.getClientId(), viewer.getSessionUuid(), cause);
        } else {
            logger.error("Error on WebSocket before viewer initialization.", cause);
        }
    }
}
