/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.cloudstack.oauth2.api.command;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloud.exception.CloudAuthenticationException;
import com.cloud.utils.exception.CloudRuntimeException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.apache.cloudstack.api.ApiServerService;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.auth.PluggableAPIAuthenticator;
import org.apache.cloudstack.oauth2.OAuth2AuthManager;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class VerifyOAuthCodeAndGetUserCmdTest {

    private VerifyOAuthCodeAndGetUserCmd cmd;
    private OAuth2AuthManager oauth2mgr;
    private ApiServerService apiServer;
    private HttpSession session;
    private InetAddress remoteAddress;
    private StringBuilder auditTrailSb;
    private HttpServletRequest req;
    private HttpServletResponse resp;

    @Before
    public void setUp() {
        cmd = new VerifyOAuthCodeAndGetUserCmd();
        oauth2mgr = mock(OAuth2AuthManager.class);
        session = mock(HttpSession.class);
        remoteAddress = mock(InetAddress.class);
        auditTrailSb = new StringBuilder();
        req = mock(HttpServletRequest.class);
        resp = mock(HttpServletResponse.class);
        cmd._oauth2mgr = oauth2mgr;
        apiServer = mock(ApiServerService.class);
        when(apiServer.getSerializedApiError(anyInt(), anyString(), any(), anyString()))
                .thenAnswer(invocation -> "{\"errortext\":\"" + invocation.getArgument(1) + "\"}");
        cmd._apiServer = apiServer;
    }

    @Test
    public void testAuthenticate() {
        final String[] secretcodeArray = new String[] { "secretcode" };
        final String[] providerArray = new String[] { "provider" };
        final String responseType = "json";

        Map<String, Object[]> params = new HashMap<>();
        params.put("secretcode", secretcodeArray);
        params.put("provider", providerArray);

        when(oauth2mgr.resolveDomainId(any())).thenReturn(null);
        when(oauth2mgr.verifySecretCodeAndFetchEmail(eq("secretcode"), eq("provider"), any(), any())).thenReturn("test@example.com");

        String response = cmd.authenticate("command", params, session, remoteAddress, responseType, auditTrailSb, req, resp);

        Assert.assertNotNull(response);
        Assert.assertTrue(response.contains("test@example.com"));
    }

    @Test(expected = ServerApiException.class)
    public void testAuthenticateWithInvalidCode() throws Exception {
        final String[] secretcodeArray = new String[] { "invalidcode" };
        final String[] providerArray = new String[] { "provider" };
        final String responseType = "json";

        Map<String, Object[]> params = new HashMap<>();
        params.put("secretcode", secretcodeArray);
        params.put("provider", providerArray);

        when(oauth2mgr.resolveDomainId(any())).thenReturn(null);
        when(oauth2mgr.verifySecretCodeAndFetchEmail(eq("invalidcode"), eq("provider"), any(), any())).thenReturn(null);

        cmd.authenticate("command", params, session, remoteAddress, responseType, auditTrailSb, req, resp);
    }

    @Test
    public void testSetAuthenticators() {
        VerifyOAuthCodeAndGetUserCmd cmd = new VerifyOAuthCodeAndGetUserCmd();
        OAuth2AuthManager oauth2mgr = mock(OAuth2AuthManager.class);
        List<PluggableAPIAuthenticator> authenticators = new ArrayList<>();
        authenticators.add(mock(PluggableAPIAuthenticator.class));
        authenticators.add(oauth2mgr);
        authenticators.add(null);
        try {
            cmd.setAuthenticators(authenticators);
        } catch (AssertionError e) {
            // ComponentContext is not available in unit test environment
        }
        Assert.assertEquals(oauth2mgr, cmd._oauth2mgr);
    }

    @Test
    public void testAuthenticatePassesTheNonce() {
        Map<String, Object[]> params = new HashMap<>();
        params.put("secretcode", new String[] { "secretcode" });
        params.put("provider", new String[] { "provider" });
        params.put("nonce", new String[] { "nonce-1" });
        when(oauth2mgr.resolveDomainId(any())).thenReturn(null);
        when(oauth2mgr.verifySecretCodeAndFetchEmail(eq("secretcode"), eq("provider"), any(), eq("nonce-1"))).thenReturn("test@example.com");

        String response = cmd.authenticate("command", params, session, remoteAddress, "json", auditTrailSb, req, resp);

        Assert.assertTrue(response.contains("test@example.com"));
    }

    private Map<String, Object[]> verifyParams() {
        Map<String, Object[]> params = new HashMap<>();
        params.put("secretcode", new String[] { "code" });
        params.put("provider", new String[] { "provider" });
        params.put("nonce", new String[] { "nonce-1" });
        return params;
    }

    @Test
    public void testAuthenticateHidesInternalErrorsFromTheCaller() {
        when(oauth2mgr.resolveDomainId(any())).thenReturn(null);
        when(oauth2mgr.verifySecretCodeAndFetchEmail(eq("code"), eq("provider"), any(), eq("nonce-1"))).thenThrow(
                new CloudRuntimeException("The discovery document at http://10.1.1.1:8180/realms/x names a different issuer"));

        try {
            cmd.authenticate("command", verifyParams(), session, remoteAddress, "json", auditTrailSb, req, resp);
            Assert.fail("expected a ServerApiException");
        } catch (ServerApiException e) {
            Assert.assertEquals("{\"errortext\":\"Unable to verify the code provided\"}", e.getDescription());
        }
    }

    @Test
    public void testAuthenticateReturnsTheAuthenticationFailureReason() {
        when(oauth2mgr.resolveDomainId(any())).thenReturn(null);
        when(oauth2mgr.verifySecretCodeAndFetchEmail(eq("code"), eq("provider"), any(), eq("nonce-1"))).thenThrow(
                new CloudAuthenticationException("provider provider is disabled"));

        try {
            cmd.authenticate("command", verifyParams(), session, remoteAddress, "json", auditTrailSb, req, resp);
            Assert.fail("expected a ServerApiException");
        } catch (ServerApiException e) {
            Assert.assertEquals("{\"errortext\":\"provider provider is disabled\"}", e.getDescription());
        }
    }
}
