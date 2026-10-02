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
package org.apache.cloudstack.auth;

import com.cloud.utils.component.Adapter;
import com.cloud.utils.exception.CloudRuntimeException;

public interface UserOAuth2Authenticator extends Adapter {
    /**
     * Returns the unique name of the provider
     * @return returns provider name
     */
    String getName();

    /**
     * Returns description about the OAuth2 provider plugin
     * @return returns description
     */
    String getDescription();

    /**
     * Verifies if the logged in user is
     * @return returns true if its valid user
     */
    boolean verifyUser(String email, String secretCode);

    /**
     * Verifies the code provided by provider and fetches email
     * @return returns email
     */
    String verifySecretCodeAndFetchEmail(String secretCode);

    /**
     * Verifies if the logged in user is valid for a specific domain
     * @return true if it's a valid user, otherwise false
     */
    boolean verifyUser(String email, String secretCode, Long domainId);

    /**
     * Verifies the secret code provided by provider and fetches email for a specific domain
     * @return email for the specified domain
     */
    String verifySecretCodeAndFetchEmail(String secretCode, Long domainId);

    /**
     * Verifies the user against the registration identified by providerName. Implementations that
     * serve a single registration ignore the name; implementations shared by several registrations
     * use it to select the one to authenticate against.
     * @return true if it's a valid user, otherwise false
     */
    default boolean verifyUser(String email, String secretCode, Long domainId, String providerName) {
        return verifyUser(email, secretCode, domainId);
    }

    /**
     * Verifies the secret code against the registration identified by providerName and fetches email.
     * @return email for the specified registration
     */
    default String verifySecretCodeAndFetchEmail(String secretCode, Long domainId, String providerName) {
        return verifySecretCodeAndFetchEmail(secretCode, domainId);
    }

    /**
     * Verifies the secret code against the registration identified by providerName and fetches email,
     * additionally binding the id_token to the nonce sent in the authorization request. Implementations
     * that do not support a nonce ignore it.
     * @return email for the specified registration
     */
    default String verifySecretCodeAndFetchEmail(String secretCode, Long domainId, String providerName, String nonce) {
        return verifySecretCodeAndFetchEmail(secretCode, domainId, providerName);
    }

    /**
     * Resolves the authorization endpoint for the registration whose issuer URL is given, so the UI can
     * redirect without reading the discovery document from the browser. Implementations that do not use
     * discovery return null.
     * @return the authorization endpoint, or null
     */
    default String discoverAuthorizeEndpoint(String issuerUrl) {
        return null;
    }

    /**
     * Fetches email using the accessToken
     * @return returns email
     */
    String getUserEmailAddress() throws CloudRuntimeException;

    /**
     * Validate an issuer URL at provider registration so a misconfigured issuer is rejected at register
     * time instead of silently failing at the first login. Providers that need no pre-flight validation
     * leave this as a no-op.
     */
    default void validateIssuer(String issuerUrl) {
    }
}
