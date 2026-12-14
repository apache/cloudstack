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
package org.apache.cloudstack.oauth2;

import com.cloud.domain.Domain;
import com.cloud.utils.component.PluggableService;
import org.apache.cloudstack.api.auth.PluggableAPIAuthenticator;
import org.apache.cloudstack.auth.UserOAuth2Authenticator;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.oauth2.api.command.RegisterOAuthProviderCmd;
import org.apache.cloudstack.oauth2.api.command.UpdateOAuthProviderCmd;
import org.apache.cloudstack.oauth2.vo.OauthProviderVO;

import java.util.List;
import java.util.Map;

public interface OAuth2AuthManager extends PluggableAPIAuthenticator, PluggableService {
    String GLOBAL_DOMAIN_FILTER = "-1";
    Long GLOBAL_DOMAIN_ID = -1L;

    public static ConfigKey<Boolean> OAuth2IsPluginEnabled = new ConfigKey<Boolean>("Advanced", Boolean.class, "oauth2.enabled", "false",
            "Indicates whether OAuth plugin is enabled or not. This can be configured at domain level.", true, ConfigKey.Scope.Domain)
            .withStrictScope();
    public static final ConfigKey<String> OAuth2Plugins = new ConfigKey<String>("Advanced", String.class, "oauth2.plugins", "google,github",
            "List of OAuth plugins", true);
    public static final ConfigKey<String> OAuth2PluginsExclude = new ConfigKey<String>("Advanced", String.class, "oauth2.plugins.exclude", "",
            "List of OAuth plugins which are excluded", true);
    public static final ConfigKey<Boolean> OIDCRequireVerifiedEmail = new ConfigKey<Boolean>("Advanced", Boolean.class, "oauth2.oidc.require.verified.email", "true",
            "For the generic OIDC provider, require the id_token to assert a verified email (email_verified=true) before the address is used to identify a CloudStack account. " +
            "When set to false for a trusted identity provider that does not send the claim (such as Microsoft Entra ID), an id_token without the claim is accepted, " +
            "but one that explicitly marks the email as not verified is always rejected. This can be configured at domain level.", true, ConfigKey.Scope.Domain);

    public static final ConfigKey<Boolean> OIDCRequireHttps = new ConfigKey<Boolean>("Advanced", Boolean.class, "oauth2.oidc.require.https", "true",
            "For the generic OIDC provider, require the issuer, token and JWKS endpoints to use https (loopback addresses are always allowed). " +
            "Keep this enabled in production so the client secret is never sent in cleartext and a tampered discovery document cannot redirect the " +
            "management server to a plain http target. Set to false only for a trusted lab identity provider served over http.", true, ConfigKey.Scope.Global);

    /**
     * Lists user OAuth2 provider plugins
     * @return list of providers
     */
    List<UserOAuth2Authenticator> listUserOAuth2AuthenticationProviders();

    /**
     * Finds user OAuth2 provider by name
     * @param providerName name of the provider
     * @return OAuth2 provider
     */
    UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(final String providerName);

    /**
     * Finds the user OAuth2 provider serving the named registration within a domain scope. A name
     * that matches no provider plugin is resolved through the type of its registration, so that a
     * generic provider can serve registrations under administrator chosen names.
     * @param providerName name of the registration
     * @param domainId domain id, or null for global
     * @return OAuth2 provider
     */
    UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(final String providerName, final Long domainId);

    String verifySecretCodeAndFetchEmail(String code, String provider, Long domainId);

    String verifySecretCodeAndFetchEmail(String code, String provider, Long domainId, String nonce);

    void assertRegistrationEnabled(String provider, Long domainId);

    OauthProviderVO registerOauthProvider(RegisterOAuthProviderCmd cmd);

    List<OauthProviderVO> listOauthProviders(String provider, String uuid, Long domainId);

    boolean deleteOauthProvider(Long id);

    OauthProviderVO updateOauthProvider(UpdateOAuthProviderCmd cmd);

    Long resolveDomainId(Map<String, Object[]> params);

    /**
     * Resolves whether the OAuth plugin is enabled for the given domain scope.
     * A null domain or the ROOT domain is treated as the global scope, since the
     * ROOT domain has no domain-level override and inherits the global value;
     * any other domain is checked strictly at its own domain scope (no inheritance).
     * @param domainId domain id, or null for global
     * @return true if OAuth is enabled for that scope
     */
    static boolean isPluginEnabledForDomain(Long domainId) {
        if (domainId == null || domainId == Domain.ROOT_DOMAIN) {
            return Boolean.TRUE.equals(OAuth2IsPluginEnabled.value());
        }
        return Boolean.TRUE.equals(OAuth2IsPluginEnabled.valueInScope(ConfigKey.Scope.Domain, domainId, true));
    }
}
