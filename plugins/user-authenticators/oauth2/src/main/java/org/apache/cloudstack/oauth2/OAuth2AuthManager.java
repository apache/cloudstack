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
    public static final ConfigKey<String> OAuth2Plugins = new ConfigKey<String>("Advanced", String.class, "oauth2.plugins", "google,github,keycloak",
            "Comma separated allow-list of OAuth2 providers that can be used for login. Providers not in this list are not shown and cannot be used. Leave empty to allow all providers.", true);
    public static final ConfigKey<String> OAuth2PluginsExclude = new ConfigKey<String>("Advanced", String.class, "oauth2.plugins.exclude", "",
            "List of OAuth plugins which are excluded. Can also be set at the domain level to exclude further providers on top of whatever the global list already excludes.",
            true, ConfigKey.Scope.Domain).withStrictScope();

    /**
     * Lists user OAuth2 provider plugins
     * @return list of providers
     */
    List<UserOAuth2Authenticator> listUserOAuth2AuthenticationProviders();

    /**
     * Finds user OAuth2 provider by name. Equivalent to {@link #getUserOAuth2AuthenticationProvider(String, Long)}
     * with a null domainId, so only the global oauth2.plugins.exclude list applies.
     * @param providerName name of the provider
     * @return OAuth2 provider
     */
    UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(final String providerName);

    /**
     * Finds user OAuth2 provider by name, rejecting it if it's excluded either globally or for the given domain.
     * @param providerName name of the provider
     * @param domainId domain the login attempt is scoped to, or null for the global scope
     * @return OAuth2 provider
     */
    UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(final String providerName, final Long domainId);

    /**
     * Checks if a provider is excluded by oauth2.plugins.exclude, either globally or for the given domain.
     * @param providerName name of the provider
     * @param domainId domain to check, or null for the global scope only
     * @return true if the provider is excluded
     */
    boolean isProviderExcluded(String providerName, Long domainId);

    String verifySecretCodeAndFetchEmail(String code, String provider, Long domainId);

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
