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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.inject.Inject;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.auth.UserOAuth2Authenticator;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.oauth2.api.command.DeleteOAuthProviderCmd;
import org.apache.cloudstack.oauth2.api.command.ListOAuthProvidersCmd;
import org.apache.cloudstack.oauth2.api.command.OauthLoginAPIAuthenticatorCmd;
import org.apache.cloudstack.oauth2.api.command.RegisterOAuthProviderCmd;
import org.apache.cloudstack.oauth2.api.command.UpdateOAuthProviderCmd;
import org.apache.cloudstack.oauth2.api.command.VerifyOAuthCodeAndGetUserCmd;
import org.apache.cloudstack.oauth2.dao.OauthProviderDao;
import org.apache.cloudstack.oauth2.oidc.GenericOIDCOAuth2Provider;
import org.apache.cloudstack.oauth2.vo.OauthProviderVO;
import org.apache.commons.lang3.StringUtils;

import org.apache.commons.lang3.ArrayUtils;

import com.cloud.domain.Domain;
import com.cloud.domain.DomainVO;
import com.cloud.exception.CloudAuthenticationException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.DomainManager;
import com.cloud.user.DomainService;
import com.cloud.utils.component.Manager;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.framework.messagebus.MessageBus;

public class OAuth2AuthManagerImpl extends ManagerBase implements OAuth2AuthManager, Manager, Configurable {

    @Inject
    protected OauthProviderDao _oauthProviderDao;

    @Inject
    private DomainService _domainService;

    @Inject
    private MessageBus _messageBus;

    protected static Map<String, UserOAuth2Authenticator> userOAuth2AuthenticationProvidersMap = new HashMap<>();

    private List<UserOAuth2Authenticator> userOAuth2AuthenticationProviders;

    @Override
    public List<Class<?>> getAuthCommands() {
        List<Class<?>> cmdList = new ArrayList<>();
        cmdList.add(OauthLoginAPIAuthenticatorCmd.class);
        cmdList.add(ListOAuthProvidersCmd.class);
        cmdList.add(VerifyOAuthCodeAndGetUserCmd.class);
        return cmdList;
    }

    @Override
    public boolean start() {
        initializeUserOAuth2AuthenticationProvidersMap();
        addDomainRemovalListener();
        logger.info("OAUTH plugin loaded");
        return true;
    }

    private void addDomainRemovalListener() {
        _messageBus.subscribe(DomainManager.MESSAGE_PRE_REMOVE_DOMAIN_EVENT, (senderAddress, subject, args) -> {
            try {
                long domainId = ((DomainVO) args).getId();
                List<OauthProviderVO> providers = _oauthProviderDao.listByDomain(domainId);
                for (OauthProviderVO provider : providers) {
                    _oauthProviderDao.expunge(provider.getId());
                    logger.debug("Removed OAuth provider {} for deleted domain {}", provider.getProvider(), domainId);
                }
            } catch (Exception e) {
                logger.error("Failed to remove OAuth providers for deleted domain", e);
            }
        });
    }

    protected boolean isOAuthPluginEnabled(Long domainId) {
        return OAuth2AuthManager.isPluginEnabledForDomain(domainId);
    }

    @Override
    public boolean stop() {
        return false;
    }

    @Override
    public List<Class<?>> getCommands() {
        List<Class<?>> cmdList = new ArrayList<>();
        cmdList.add(RegisterOAuthProviderCmd.class);
        cmdList.add(DeleteOAuthProviderCmd.class);
        cmdList.add(UpdateOAuthProviderCmd.class);

        return cmdList;
    }

    @Override
    public List<UserOAuth2Authenticator> listUserOAuth2AuthenticationProviders() {
        return userOAuth2AuthenticationProviders;
    }

    @Override
    public UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(String providerName) {
        return getUserOAuth2AuthenticationProvider(providerName, null);
    }

    @Override
    public UserOAuth2Authenticator getUserOAuth2AuthenticationProvider(String providerName, Long domainId) {
        if (StringUtils.isEmpty(providerName)) {
            throw new CloudRuntimeException("OAuth2 authentication provider name is empty");
        }
        UserOAuth2Authenticator authenticator = userOAuth2AuthenticationProvidersMap.get(providerName.toLowerCase());
        if (authenticator == null) {
            authenticator = findAuthenticatorByRegisteredType(providerName, domainId);
        }
        if (authenticator == null) {
            throw new CloudRuntimeException(String.format("Failed to find OAuth2 authentication provider by the name: %s.", providerName));
        }
        return authenticator;
    }

    protected UserOAuth2Authenticator findAuthenticatorByRegisteredType(String providerName, Long domainId) {
        OauthProviderVO registration = _oauthProviderDao.findByProviderAndDomainWithGlobalFallback(providerName, domainId);
        if (registration == null || StringUtils.isBlank(registration.getType())) {
            return null;
        }
        return userOAuth2AuthenticationProvidersMap.get(registration.getType().toLowerCase());
    }

    public List<UserOAuth2Authenticator> getUserOAuth2AuthenticationProviders() {
        return userOAuth2AuthenticationProviders;
    }

    public void setUserOAuth2AuthenticationProviders(final List<UserOAuth2Authenticator> userOAuth2AuthenticationProviders) {
        this.userOAuth2AuthenticationProviders = userOAuth2AuthenticationProviders;
    }

    protected void initializeUserOAuth2AuthenticationProvidersMap() {
        if (userOAuth2AuthenticationProviders != null) {
            for (final UserOAuth2Authenticator userOAuth2Authenticator : userOAuth2AuthenticationProviders) {
                userOAuth2AuthenticationProvidersMap.put(userOAuth2Authenticator.getName().toLowerCase(), userOAuth2Authenticator);
            }
        }
    }

    @Override
    public String verifySecretCodeAndFetchEmail(String code, String provider, Long domainId) {
        return verifySecretCodeAndFetchEmail(code, provider, domainId, null);
    }

    @Override
    public String verifySecretCodeAndFetchEmail(String code, String provider, Long domainId, String nonce) {
        assertRegistrationEnabled(provider, domainId);
        UserOAuth2Authenticator authenticator = getUserOAuth2AuthenticationProvider(provider, domainId);
        return authenticator.verifySecretCodeAndFetchEmail(code, domainId, provider, nonce);
    }

    @Override
    public void assertRegistrationEnabled(String provider, Long domainId) {
        OauthProviderVO registration = _oauthProviderDao.findByProviderAndDomainWithGlobalFallback(provider, domainId);
        if (registration == null) {
            throw new CloudAuthenticationException(String.format("%s provider is not registered", provider));
        }
        if (!registration.isEnabled()) {
            throw new CloudAuthenticationException(String.format("%s provider is disabled", provider));
        }
    }

    @Override
    public OauthProviderVO registerOauthProvider(RegisterOAuthProviderCmd cmd) {
        String description = cmd.getDescription();
        String provider = cmd.getProvider();
        String clientId = StringUtils.trim(cmd.getClientId());
        String redirectUri = StringUtils.trim(cmd.getRedirectUri());
        String secretKey = StringUtils.trim(cmd.getSecretKey());
        Long domainId = normalizeGlobalScope(resolveDomainIdFromIdOrPath(cmd.getDomainId(), cmd.getDomainPath()));
        String authorizeUrl = StringUtils.trim(cmd.getAuthorizeUrl());
        String tokenUrl = StringUtils.trim(cmd.getTokenUrl());
        Boolean enabled = cmd.getEnabled();
        String type = StringUtils.trim(cmd.getType());
        String issuerUrl = StringUtils.trim(cmd.getIssuerUrl());

        if (!isOAuthPluginEnabled(domainId)) {
            throw new CloudRuntimeException("OAuth is not enabled, please enable to register");
        }

        if (StringUtils.isNotBlank(type) && !GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE.equalsIgnoreCase(type)) {
            throw new InvalidParameterValueException(String.format("Unsupported provider type %s, the only supported type is %s",
                    type, GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE));
        }

        if (StringUtils.isNotBlank(type) && !userOAuth2AuthenticationProvidersMap.containsKey(type.toLowerCase())) {
            throw new CloudRuntimeException(String.format("No OAuth2 provider plugin is available for the type %s", type));
        }

        if (StringUtils.isBlank(type) && GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE.equalsIgnoreCase(provider)) {
            throw new InvalidParameterValueException(String.format(
                    "The name %s is reserved; register an OpenID Connect provider with type %s, an issuer URL and a name of your choice",
                    provider, GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE));
        }

        if (StringUtils.isNotBlank(type) && userOAuth2AuthenticationProvidersMap.containsKey(provider.toLowerCase())) {
            throw new CloudRuntimeException(String.format(
                    "The name %s is reserved by a built-in OAuth2 provider, so the type would be ignored; use a different name for an OIDC registration", provider));
        }

        // Check for existing provider with same name and domain
        OauthProviderVO providerVO = _oauthProviderDao.findByProviderAndDomain(provider, domainId);
        if (providerVO != null) {
            if (domainId == null) {
                throw new CloudRuntimeException(String.format("Global provider with the name %s is already registered", provider));
            } else {
                throw new CloudRuntimeException(String.format("Provider with the name %s is already registered for domain %d", provider, domainId));
            }
        }

        if (StringUtils.isNotBlank(type)) {
            validateOidcIssuer(issuerUrl);
            if (StringUtils.isBlank(authorizeUrl)) {
                authorizeUrl = userOAuth2AuthenticationProvidersMap.get(type.toLowerCase()).discoverAuthorizeEndpoint(issuerUrl);
            }
        }

        return saveOauthProvider(provider, description, clientId, secretKey, redirectUri, authorizeUrl, tokenUrl, domainId, type, issuerUrl, enabled);
    }

    @Override
    public List<OauthProviderVO> listOauthProviders(String provider, String uuid, Long domainId) {
        List<OauthProviderVO> providers;
        if (uuid != null) {
            providers = singleOrEmpty(_oauthProviderDao.findByUuid(uuid));
        } else if (StringUtils.isNotBlank(provider) && domainId != null) {
            providers = singleOrEmpty(_oauthProviderDao.findByProviderAndDomain(provider, domainId));
        } else if (StringUtils.isNotBlank(provider)) {
            providers = singleOrEmpty(_oauthProviderDao.findByProviderAndDomain(provider, null));
        } else if (domainId != null) {
            providers = _oauthProviderDao.listByDomainIncludingGlobal(domainId);
        } else {
            providers = _oauthProviderDao.listAll();
        }
        return providers;
    }

    private List<OauthProviderVO> singleOrEmpty(OauthProviderVO provider) {
        List<OauthProviderVO> providers = new ArrayList<>();
        if (provider != null) {
            providers.add(provider);
        }
        return providers;
    }

    @Override
    public OauthProviderVO updateOauthProvider(UpdateOAuthProviderCmd cmd) {
        Long id = cmd.getId();
        String description = cmd.getDescription();
        String clientId = StringUtils.trim(cmd.getClientId());
        String redirectUri = StringUtils.trim(cmd.getRedirectUri());
        String secretKey = StringUtils.trim(cmd.getSecretKey());
        String authorizeUrl = StringUtils.trim(cmd.getAuthorizeUrl());
        String tokenUrl = StringUtils.trim(cmd.getTokenUrl());
        String issuerUrl = StringUtils.trim(cmd.getIssuerUrl());
        Boolean enabled = cmd.getEnabled();

        OauthProviderVO providerVO = _oauthProviderDao.findById(id);
        if (providerVO == null) {
            throw new CloudRuntimeException("Provider with the given id is not there");
        }

        Long targetDomainId = providerVO.getDomainId();
        if (cmd.getDomainId() != null || StringUtils.isNotEmpty(cmd.getDomainPath())) {
            Long resolved = resolveDomainIdFromIdOrPath(cmd.getDomainId(), cmd.getDomainPath());
            if (resolved == null) {
                throw new CloudRuntimeException("Unable to resolve the supplied domain. Provide a valid domain id or path.");
            }
            resolved = normalizeGlobalScope(resolved);
            if (!Objects.equals(resolved, providerVO.getDomainId())) {
                OauthProviderVO existing = _oauthProviderDao.findByProviderAndDomain(providerVO.getProvider(), resolved);
                if (existing != null) {
                    throw new CloudRuntimeException(String.format(
                            "Provider with the name %s is already registered for domain %s", providerVO.getProvider(),
                            resolved == null ? "ROOT (global)" : resolved));
                }
            }
            targetDomainId = resolved;
        }

        if (StringUtils.isNotEmpty(issuerUrl) && GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE.equalsIgnoreCase(providerVO.getType())) {
            validateOidcIssuer(issuerUrl);
            if (StringUtils.isEmpty(authorizeUrl)) {
                authorizeUrl = userOAuth2AuthenticationProvidersMap.get(GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE).discoverAuthorizeEndpoint(issuerUrl);
            }
        }

        if (Boolean.TRUE.equals(enabled) && !isOAuthPluginEnabled(targetDomainId)) {
            throw new CloudRuntimeException(String.format(
                    "OAuth plugin is not enabled %s. Enable oauth2.enabled at that scope before enabling this provider.",
                    targetDomainId == null ? "globally" : "for this domain"));
        }

        if (StringUtils.isNotEmpty(description)) {
            providerVO.setDescription(description);
        }
        if (StringUtils.isNotEmpty(clientId)) {
            providerVO.setClientId(clientId);
        }
        if (StringUtils.isNotEmpty(redirectUri)) {
            providerVO.setRedirectUri(redirectUri);
        }
        if (StringUtils.isNotEmpty(secretKey)) {
            providerVO.setSecretKey(secretKey);
        }
        if (StringUtils.isNotEmpty(authorizeUrl)) {
            providerVO.setAuthorizeUrl(authorizeUrl);
        }
        if (StringUtils.isNotEmpty(tokenUrl)) {
            providerVO.setTokenUrl(tokenUrl);
        }
        if (StringUtils.isNotEmpty(issuerUrl)) {
            providerVO.setIssuerUrl(issuerUrl);
        }
        if (enabled != null) {
            providerVO.setEnabled(enabled);
        }
        providerVO.setDomainId(targetDomainId);

        _oauthProviderDao.update(id, providerVO);

        return _oauthProviderDao.findById(id);
    }

    protected void validateOidcIssuer(String issuerUrl) {
        UserOAuth2Authenticator oidc = userOAuth2AuthenticationProvidersMap.get(GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE);
        if (oidc == null) {
            throw new CloudRuntimeException("The OpenID Connect provider plugin is not available");
        }
        try {
            oidc.validateIssuer(issuerUrl);
        } catch (CloudRuntimeException e) {
            throw new InvalidParameterValueException("The issuer URL could not be validated: " + e.getMessage());
        }
    }

    private OauthProviderVO saveOauthProvider(String provider, String description, String clientId, String secretKey, String redirectUri, String authorizeUrl,
            String tokenUrl, Long domainId, String type, String issuerUrl, Boolean enabled) {
        final OauthProviderVO oauthProviderVO = new OauthProviderVO();

        oauthProviderVO.setProvider(provider);
        oauthProviderVO.setDescription(description);
        oauthProviderVO.setClientId(clientId);
        oauthProviderVO.setSecretKey(secretKey);
        oauthProviderVO.setRedirectUri(redirectUri);
        oauthProviderVO.setDomainId(domainId);
        oauthProviderVO.setAuthorizeUrl(authorizeUrl);
        oauthProviderVO.setTokenUrl(tokenUrl);
        oauthProviderVO.setType(StringUtils.lowerCase(type));
        oauthProviderVO.setIssuerUrl(issuerUrl);
        // If enabled is null, default to true (enabled), NPE safeguard for Boolean unboxing
        oauthProviderVO.setEnabled(enabled == null || enabled);

        _oauthProviderDao.persist(oauthProviderVO);

        return oauthProviderVO;
    }

    @Override
    public boolean deleteOauthProvider(Long id) {
        return _oauthProviderDao.expunge(id);
    }

    @Override
    public Long resolveDomainId(Map<String, Object[]> params) {
        final String[] domainIdArray = (String[])params.get(ApiConstants.DOMAIN_ID);
        if (ArrayUtils.isNotEmpty(domainIdArray)) {
            String domainUuid = domainIdArray[0];
            if (GLOBAL_DOMAIN_FILTER.equals(domainUuid)) {
                return GLOBAL_DOMAIN_ID;
            }
            Domain domain = _domainService.getDomain(domainUuid);
            if (Objects.nonNull(domain)) {
                return domain.getId();
            }
        }
        final String[] domainArray = (String[])params.get(ApiConstants.DOMAIN);
        if (ArrayUtils.isNotEmpty(domainArray)) {
            String path = normalizeDomainPath(domainArray[0]);
            if (StringUtils.isNotEmpty(path)) {
                Domain domain = _domainService.findDomainByIdOrPath(null, path);
                if (Objects.nonNull(domain)) {
                    return domain.getId();
                }
            }
        }
        return null;
    }

    protected Long resolveDomainIdFromIdOrPath(Long domainId, String domainPath) {
        if (domainId != null) {
            return domainId;
        }
        String path = normalizeDomainPath(domainPath);
        if (StringUtils.isNotEmpty(path)) {
            Domain domain = _domainService.findDomainByIdOrPath(null, path);
            if (Objects.nonNull(domain)) {
                return domain.getId();
            }
        }
        return null;
    }

    // The ROOT domain is the top of the tree, so a provider scoped to it is equivalent
    // to a global provider; treat it as global so the global oauth2.enabled config applies.
    protected Long normalizeGlobalScope(Long domainId) {
        return (domainId != null && Domain.ROOT_DOMAIN == domainId) ? null : domainId;
    }

    protected String normalizeDomainPath(String path) {
        if (StringUtils.isEmpty(path)) {
            return null;
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        if (!path.endsWith("/")) {
            path += "/";
        }
        return path;
    }

    @Override
    public String getConfigComponentName() {
        return "OAUTH2-PLUGIN";
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {OAuth2IsPluginEnabled, OAuth2Plugins, OAuth2PluginsExclude, OIDCRequireVerifiedEmail,
                OIDCRequireHttps};
    }
}
