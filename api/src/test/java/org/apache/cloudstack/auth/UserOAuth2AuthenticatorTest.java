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

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

public class UserOAuth2AuthenticatorTest {

    private final UserOAuth2Authenticator authenticator = Mockito.mock(UserOAuth2Authenticator.class, Mockito.CALLS_REAL_METHODS);

    @Test
    public void verifySecretCodeAndFetchEmailWithANonceFallsBackToTheVersionWithoutOne() {
        Mockito.doReturn("user@example.com").when(authenticator).verifySecretCodeAndFetchEmail("code", 1L, "github");

        Assert.assertEquals("user@example.com", authenticator.verifySecretCodeAndFetchEmail("code", 1L, "github", "nonce-1"));
    }

    @Test
    public void discoverAuthorizeEndpointIsNotSupportedByDefault() {
        Assert.assertNull(authenticator.discoverAuthorizeEndpoint("https://idp.example.com"));
    }
}
