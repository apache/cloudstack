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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Arrays;

import org.apache.cloudstack.auth.UserOAuth2Authenticator;
import org.apache.cloudstack.oauth2.OAuth2AuthManager;
import org.apache.cloudstack.oauth2.api.response.OauthProviderResponse;
import org.apache.cloudstack.oauth2.vo.OauthProviderVO;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.cloud.api.ApiDBUtils;

public class UpdateOAuthProviderCmdTest {

    private UpdateOAuthProviderCmd cmd;
    private OAuth2AuthManager oauthMgr;
    private MockedStatic<OAuth2AuthManager> oauth2MgrStatic;
    private MockedStatic<ApiDBUtils> apiDBUtilsStatic;

    @Before
    public void setUp() {
        oauthMgr = mock(OAuth2AuthManager.class);
        cmd = new UpdateOAuthProviderCmd();
        cmd._oauthMgr = oauthMgr;

        UserOAuth2Authenticator google = mock(UserOAuth2Authenticator.class);
        when(google.getName()).thenReturn("google");
        when(oauthMgr.listUserOAuth2AuthenticationProviders()).thenReturn(Arrays.asList(google));

        oauth2MgrStatic = mockStatic(OAuth2AuthManager.class);
        oauth2MgrStatic.when(() -> OAuth2AuthManager.isPluginEnabledForDomain(any())).thenReturn(true);
        apiDBUtilsStatic = mockStatic(ApiDBUtils.class);
        apiDBUtilsStatic.when(() -> ApiDBUtils.findDomainById(anyLong())).thenReturn(null);
    }

    @After
    public void tearDown() {
        oauth2MgrStatic.close();
        apiDBUtilsStatic.close();
    }

    private OauthProviderVO updatedProvider() {
        OauthProviderVO vo = new OauthProviderVO();
        vo.setProvider("google");
        vo.setDomainId(5L);
        vo.setEnabled(true);
        return vo;
    }

    @Test
    public void testDomainLevelExcludeShowsUpdatedProviderDisabled() {
        when(oauthMgr.updateOauthProvider(cmd)).thenReturn(updatedProvider());
        when(oauthMgr.isProviderExcluded("google", 5L)).thenReturn(true);

        cmd.execute();

        assertFalse(((OauthProviderResponse) cmd.getResponseObject()).getEnabled());
    }

    @Test
    public void testUpdatedProviderEnabledWhenNotExcluded() {
        when(oauthMgr.updateOauthProvider(cmd)).thenReturn(updatedProvider());
        when(oauthMgr.isProviderExcluded("google", 5L)).thenReturn(false);

        cmd.execute();

        assertTrue(((OauthProviderResponse) cmd.getResponseObject()).getEnabled());
    }
}
