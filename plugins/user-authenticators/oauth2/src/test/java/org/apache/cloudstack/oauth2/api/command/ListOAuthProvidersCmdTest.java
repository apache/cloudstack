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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.auth.UserOAuth2Authenticator;
import org.apache.cloudstack.oauth2.OAuth2AuthManager;
import org.apache.cloudstack.oauth2.api.response.OauthProviderResponse;
import org.apache.cloudstack.oauth2.vo.OauthProviderVO;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.cloud.api.ApiDBUtils;
import com.cloud.api.response.ApiResponseSerializer;

public class ListOAuthProvidersCmdTest {

    private ListOAuthProvidersCmd cmd;
    private OAuth2AuthManager oauth2mgr;
    private MockedStatic<OAuth2AuthManager> oauth2MgrStatic;
    private MockedStatic<ApiDBUtils> apiDBUtilsStatic;
    private MockedStatic<ApiResponseSerializer> serializerStatic;

    @Before
    public void setUp() {
        oauth2mgr = mock(OAuth2AuthManager.class);
        cmd = new ListOAuthProvidersCmd();
        cmd._oauth2mgr = oauth2mgr;

        UserOAuth2Authenticator google = mock(UserOAuth2Authenticator.class);
        when(google.getName()).thenReturn("google");
        UserOAuth2Authenticator github = mock(UserOAuth2Authenticator.class);
        when(github.getName()).thenReturn("github");
        when(oauth2mgr.listUserOAuth2AuthenticationProviders()).thenReturn(Arrays.asList(google, github));

        oauth2MgrStatic = mockStatic(OAuth2AuthManager.class);
        oauth2MgrStatic.when(() -> OAuth2AuthManager.isPluginEnabledForDomain(any())).thenReturn(true);
        apiDBUtilsStatic = mockStatic(ApiDBUtils.class);
        apiDBUtilsStatic.when(() -> ApiDBUtils.findDomainById(anyLong())).thenReturn(null);
        serializerStatic = mockStatic(ApiResponseSerializer.class);
        serializerStatic.when(() -> ApiResponseSerializer.toSerializedString(any(), anyString())).thenReturn("");
    }

    @After
    public void tearDown() {
        oauth2MgrStatic.close();
        apiDBUtilsStatic.close();
        serializerStatic.close();
    }

    private OauthProviderVO provider(String name, Long domainId) {
        OauthProviderVO vo = new OauthProviderVO();
        vo.setProvider(name);
        vo.setDomainId(domainId);
        vo.setEnabled(true);
        return vo;
    }

    @SuppressWarnings("unchecked")
    private ListResponse<OauthProviderResponse> runAuthenticate(Map<String, Object[]> params) {
        cmd.authenticate("listOauthProvider", params, null, InetAddress.getLoopbackAddress(), "json",
                new StringBuilder(), null, null);
        return (ListResponse<OauthProviderResponse>) cmd.getResponseObject();
    }

    private boolean isEnabled(ListResponse<OauthProviderResponse> response, String providerName) {
        for (OauthProviderResponse r : response.getResponses()) {
            if (providerName.equals(r.getProvider())) {
                return r.getEnabled();
            }
        }
        throw new AssertionError("provider not in response: " + providerName);
    }

    @Test
    public void testDomainLevelExcludeShowsProviderDisabledForThatDomain() {
        Map<String, Object[]> params = new HashMap<>();
        params.put(ApiConstants.DOMAIN_ID, new String[]{"d1-uuid"});
        when(oauth2mgr.resolveDomainId(params)).thenReturn(5L);
        when(oauth2mgr.listOauthProviders(null, null, 5L))
                .thenReturn(new ArrayList<>(Arrays.asList(provider("google", 5L), provider("github", 5L))));
        when(oauth2mgr.isProviderExcluded("google", 5L)).thenReturn(true);
        when(oauth2mgr.isProviderExcluded("github", 5L)).thenReturn(false);

        ListResponse<OauthProviderResponse> response = runAuthenticate(params);

        assertEquals(2, response.getResponses().size());
        assertFalse(isEnabled(response, "google"));
        assertTrue(isEnabled(response, "github"));
    }

    @Test
    public void testDomainLevelExcludeIsLeftOutOfTotalEnabledCount() {
        Map<String, Object[]> params = new HashMap<>();
        when(oauth2mgr.resolveDomainId(params)).thenReturn(null);
        // a fresh list per call, like the dao, since the command filters the first one in place
        when(oauth2mgr.listOauthProviders(null, null, null)).thenAnswer(invocation -> new ArrayList<>(Arrays.asList(
                provider("google", null), provider("google", 5L), provider("github", 6L))));
        when(oauth2mgr.isProviderExcluded("google", null)).thenReturn(false);
        when(oauth2mgr.isProviderExcluded("google", 5L)).thenReturn(true);
        when(oauth2mgr.isProviderExcluded("github", 6L)).thenReturn(false);

        ListResponse<OauthProviderResponse> response = runAuthenticate(params);

        List<OauthProviderResponse> responses = response.getResponses();
        assertEquals(1, responses.size());
        assertTrue(responses.get(0).getEnabled());
        // the global google plus github in domain 6; google in domain 5 is excluded there
        assertEquals(Integer.valueOf(2), response.getCount());
    }
}
