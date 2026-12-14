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
package org.apache.cloudstack.oauth2.oidc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.cloudstack.oauth2.dao.OauthProviderDao;
import org.apache.cloudstack.oauth2.dao.OauthVerifiedCodeDao;
import org.apache.cloudstack.oauth2.vo.OauthProviderVO;
import org.apache.cloudstack.oauth2.vo.OauthVerifiedCodeVO;
import org.apache.cxf.rs.security.jose.jwa.SignatureAlgorithm;
import org.apache.cxf.rs.security.jose.jwk.JsonWebKey;
import org.apache.cxf.rs.security.jose.jwk.JsonWebKeys;
import org.apache.cxf.rs.security.jose.jwk.JwkUtils;
import org.apache.cxf.rs.security.jose.jws.JwsHeaders;
import org.apache.cxf.rs.security.jose.jws.JwsJwtCompactProducer;
import org.apache.cxf.rs.security.jose.jws.JwsUtils;
import org.apache.cxf.rs.security.jose.jwt.JwtClaims;
import org.apache.http.StatusLine;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import com.cloud.exception.CloudAuthenticationException;
import com.cloud.utils.exception.CloudRuntimeException;

public class GenericOIDCOAuth2ProviderTest {

    private static final String REGISTRATION = "corp-idp";
    private static final String ISSUER = "https://idp.example.com";
    private static final String CLIENT_ID = "test-client";

    @Mock
    private OauthProviderDao oauthProviderDao;

    @Mock
    private CloseableHttpClient httpClient;

    @Mock
    private OauthVerifiedCodeDao verifiedCodeDao;

    private final Map<String, OauthVerifiedCodeVO> verifiedCodes = new HashMap<>();

    private GenericOIDCOAuth2Provider provider;

    private OauthProviderVO registration;

    private AutoCloseable closeable;

    @Before
    public void setUp() {
        closeable = MockitoAnnotations.openMocks(this);

        provider = Mockito.spy(new GenericOIDCOAuth2Provider(httpClient));
        provider.oauthProviderDao = oauthProviderDao;
        provider.verifiedCodeDao = verifiedCodeDao;
        AtomicReference<OauthVerifiedCodeVO> lastFound = new AtomicReference<>();
        when(verifiedCodeDao.persist(any(OauthVerifiedCodeVO.class))).thenAnswer(invocation -> {
            OauthVerifiedCodeVO code = invocation.getArgument(0);
            verifiedCodes.put(code.getCodeHash(), code);
            return code;
        });
        when(verifiedCodeDao.findByCodeHash(anyString())).thenAnswer(invocation -> {
            lastFound.set(verifiedCodes.get((String) invocation.getArgument(0)));
            return lastFound.get();
        });
        when(verifiedCodeDao.expunge(anyLong())).thenAnswer(invocation ->
                lastFound.get() != null && verifiedCodes.remove(lastFound.get().getCodeHash()) != null);

        registration = new OauthProviderVO();
        registration.setProvider(REGISTRATION);
        registration.setType(GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE);
        registration.setClientId(CLIENT_ID);
        registration.setSecretKey("test-secret");
        registration.setRedirectUri("http://localhost/redirect");
        registration.setIssuerUrl(ISSUER);
    }

    @After
    public void tearDown() throws Exception {
        closeable.close();
    }

    private String idToken(String issuer, String audience, String email, long expiresInSeconds) {
        String header = "{\"alg\":\"RS256\",\"kid\":\"key-1\"}";
        String payload = "{"
                + "\"iss\":\"" + issuer + "\","
                + "\"aud\":[\"" + audience + "\"],"
                + "\"email_verified\":true,"
                + (email == null ? "" : "\"email\":\"" + email + "\",")
                + "\"exp\":" + (System.currentTimeMillis() / 1000L + expiresInSeconds) + ","
                + "\"sub\":\"12345\""
                + "}";
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".signature";
    }

    private GenericOIDCOAuth2Provider.OIDCMetadata metadata() {
        return new GenericOIDCOAuth2Provider.OIDCMetadata(ISSUER, ISSUER + "/authorize", ISSUER + "/token", ISSUER + "/jwks");
    }

    @Test
    public void testNameIsTheProviderType() {
        assertEquals(GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE, provider.getName());
        assertNull(provider.getUserEmailAddress());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testVerifyUserWithoutRegistrationNameIsRejected() {
        provider.verifyUser("user@example.com", "code");
    }

    @Test(expected = CloudRuntimeException.class)
    public void testVerifySecretCodeWithoutRegistrationNameIsRejected() {
        provider.verifySecretCodeAndFetchEmail("code");
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testBlankRegistrationNameIsRejected() {
        provider.findRegistration(" ", null);
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testUnregisteredProviderIsRejected() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(null);
        provider.findRegistration(REGISTRATION, null);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testRegistrationWithoutIssuerIsRejected() {
        registration.setIssuerUrl(null);
        registration.setAuthorizeUrl(ISSUER + "/authorize");
        registration.setTokenUrl(ISSUER + "/token");
        provider.getMetadata(registration);
    }

    @Test
    public void testDiscoveryReadsTheEndpoints() {
        String document = "{"
                + "\"issuer\":\"" + ISSUER + "\","
                + "\"authorization_endpoint\":\"" + ISSUER + "/authorize\","
                + "\"token_endpoint\":\"" + ISSUER + "/token\","
                + "\"jwks_uri\":\"" + ISSUER + "/jwks\"}";
        doReturn(document).when(provider).httpGet(eq(ISSUER + "/.well-known/openid-configuration"), anyString());

        GenericOIDCOAuth2Provider.OIDCMetadata metadata = provider.discover(ISSUER);

        assertEquals(ISSUER, metadata.getIssuer());
        assertEquals(ISSUER + "/token", metadata.getTokenEndpoint());
        assertEquals(ISSUER + "/jwks", metadata.getJwksUri());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDiscoveryWithoutTokenEndpointIsRejected() {
        doReturn("{\"issuer\":\"" + ISSUER + "\"}").when(provider).httpGet(anyString(), anyString());
        provider.discover(ISSUER);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDiscoveryWithoutJwksIsRejected() {
        doReturn("{\"issuer\":\"" + ISSUER + "\",\"token_endpoint\":\"" + ISSUER + "/token\"}")
                .when(provider).httpGet(anyString(), anyString());
        provider.discover(ISSUER);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDiscoveryWithoutAuthorizationEndpointIsRejected() {
        doReturn("{\"issuer\":\"" + ISSUER + "\",\"token_endpoint\":\"" + ISSUER + "/token\",\"jwks_uri\":\"" + ISSUER + "/jwks\"}")
                .when(provider).httpGet(anyString(), anyString());
        provider.discover(ISSUER);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDiscoveryNamingAnotherIssuerIsRejected() {
        doReturn("{\"issuer\":\"https://attacker.example.com\",\"authorization_endpoint\":\"" + ISSUER + "/authorize\",\"token_endpoint\":\"" + ISSUER + "/token\","
                + "\"jwks_uri\":\"" + ISSUER + "/jwks\"}").when(provider).httpGet(anyString(), anyString());
        provider.discover(ISSUER);
    }

    private KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private String signedIdToken(KeyPair keys, String keyId, String email) {
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(ISSUER);
        claims.setAudiences(Collections.singletonList(CLIENT_ID));
        claims.setSubject("12345");
        claims.setExpiryTime(System.currentTimeMillis() / 1000L + 3600);
        claims.setClaim("email", email);
        claims.setClaim("email_verified", true);
        JwsHeaders headers = new JwsHeaders(SignatureAlgorithm.RS256);
        headers.setKeyId(keyId);
        return new JwsJwtCompactProducer(headers, claims)
                .signWith(JwsUtils.getPrivateKeySignatureProvider(keys.getPrivate(), SignatureAlgorithm.RS256));
    }

    private void publishKey(KeyPair keys, String keyId) {
        JsonWebKey key = JwkUtils.fromRSAPublicKey((RSAPublicKey) keys.getPublic(), "RS256");
        key.setKeyId(keyId);
        doReturn(JwkUtils.jwkSetToJson(new JsonWebKeys(key))).when(provider).httpGet(eq(ISSUER + "/jwks"), anyString());
    }

    @Test
    public void testGenuinelySignedTokenIsAccepted() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");

        assertEquals("user@example.com",
                provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com"), registration, metadata()));
    }

    @Test
    public void testKeyWithoutAlgorithmFallsBackToTheTokenHeader() throws Exception {
        KeyPair keys = rsaKeyPair();
        JsonWebKey key = JwkUtils.fromRSAPublicKey((RSAPublicKey) keys.getPublic(), "RS256");
        key.setAlgorithm(null);
        key.setKeyId("key-1");
        doReturn(JwkUtils.jwkSetToJson(new JsonWebKeys(key))).when(provider).httpGet(eq(ISSUER + "/jwks"), anyString());

        assertEquals("user@example.com",
                provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com"), registration, metadata()));
    }

    @Test
    public void testSigningKeysAreCachedAcrossVerifications() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");

        provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com"), registration, metadata());
        provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com"), registration, metadata());

        verify(provider, times(1)).httpGet(eq(ISSUER + "/jwks"), anyString());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testUnverifiedEmailIsRejected() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(ISSUER);
        claims.setAudiences(Collections.singletonList(CLIENT_ID));
        claims.setSubject("12345");
        claims.setExpiryTime(System.currentTimeMillis() / 1000L + 3600);
        claims.setClaim("email", "user@example.com");
        claims.setClaim("email_verified", false);
        JwsHeaders headers = new JwsHeaders(SignatureAlgorithm.RS256);
        headers.setKeyId("key-1");
        String token = new JwsJwtCompactProducer(headers, claims)
                .signWith(JwsUtils.getPrivateKeySignatureProvider(keys.getPrivate(), SignatureAlgorithm.RS256));

        provider.validateAndExtractEmail(token, registration, metadata());
    }

    @Test
    public void testMatchingNonceIsAccepted() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");

        assertEquals("user@example.com",
                provider.validateAndExtractEmail(signedTokenWithNonce(keys, "n-123"), registration, metadata(), "n-123"));
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testMismatchedNonceIsRejected() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");

        provider.validateAndExtractEmail(signedTokenWithNonce(keys, "n-123"), registration, metadata(), "different");
    }

    private String signedTokenWithNonce(KeyPair keys, String nonce) {
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(ISSUER);
        claims.setAudiences(Collections.singletonList(CLIENT_ID));
        claims.setSubject("12345");
        claims.setExpiryTime(System.currentTimeMillis() / 1000L + 3600);
        claims.setClaim("email", "user@example.com");
        claims.setClaim("email_verified", true);
        claims.setClaim("nonce", nonce);
        JwsHeaders headers = new JwsHeaders(SignatureAlgorithm.RS256);
        headers.setKeyId("key-1");
        return new JwsJwtCompactProducer(headers, claims)
                .signWith(JwsUtils.getPrivateKeySignatureProvider(keys.getPrivate(), SignatureAlgorithm.RS256));
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenWithAlteredClaimsIsRejected() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        String[] parts = signedIdToken(keys, "key-1", "user@example.com").split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("user@example.com", "admin@example.com");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];

        provider.validateAndExtractEmail(tampered, registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenSignedByAnotherKeyIsRejected() throws Exception {
        publishKey(rsaKeyPair(), "key-1");

        provider.validateAndExtractEmail(signedIdToken(rsaKeyPair(), "key-1", "user@example.com"), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenNamingAnUnpublishedKeyIsRejected() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");

        provider.validateAndExtractEmail(signedIdToken(keys, "key-2", "user@example.com"), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testUnsignedTokenIsRejectedWhenNoJwksIsPublished() {
        GenericOIDCOAuth2Provider.OIDCMetadata noJwks =
                new GenericOIDCOAuth2Provider.OIDCMetadata(ISSUER, null, ISSUER + "/token", null);
        provider.validateAndExtractEmail(idToken(ISSUER, CLIENT_ID, "user@example.com", 3600), registration, noJwks);
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testIssuerMismatchIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        provider.validateAndExtractEmail(idToken("https://attacker.example.com", CLIENT_ID, "user@example.com", 3600),
                registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testAudienceMismatchIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        provider.validateAndExtractEmail(idToken(ISSUER, "another-client", "user@example.com", 3600),
                registration, metadata());
    }

    @Test(expected = RuntimeException.class)
    public void testExpiredTokenIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        provider.validateAndExtractEmail(idToken(ISSUER, CLIENT_ID, "user@example.com", -3600),
                registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenWithoutEmailClaimIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        provider.validateAndExtractEmail(idToken(ISSUER, CLIENT_ID, null, 3600), registration, metadata());
    }

    @Test
    public void testValidTokenYieldsTheEmailClaim() {
        doNothing().when(provider).verifySignature(any(), any(), any());

        String email = provider.validateAndExtractEmail(idToken(ISSUER, CLIENT_ID, "user@example.com", 3600),
                registration, metadata());

        assertEquals("user@example.com", email);
    }

    /**
     * The provider is a singleton shared by every login, so it must hold no token state between
     * calls: each call has to exchange the authorization code it was given.
     */
    @Test
    public void testEveryCallExchangesItsOwnAuthorizationCode() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(metadata()).when(provider).getMetadata(registration);
        doReturn("token-for-first").when(provider).exchangeAuthorizationCode(eq("first-code"), any(), any());
        doReturn("token-for-second").when(provider).exchangeAuthorizationCode(eq("second-code"), any(), any());
        doReturn(assertedEmail("first@example.com")).when(provider).validateIdToken(eq("token-for-first"), any(), any(), any(), any());
        doReturn(assertedEmail("second@example.com")).when(provider).validateIdToken(eq("token-for-second"), any(), any(), any(), any());

        assertEquals("first@example.com", provider.verifySecretCodeAndFetchEmail("first-code", null, REGISTRATION, "nonce-1"));
        assertEquals("second@example.com", provider.verifySecretCodeAndFetchEmail("second-code", null, REGISTRATION, "nonce-2"));

        verify(provider, times(1)).exchangeAuthorizationCode(eq("first-code"), any(), any());
        verify(provider, times(1)).exchangeAuthorizationCode(eq("second-code"), any(), any());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testVerifySecretCodeRequiresANonce() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);

        try {
            provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION);
        } finally {
            verify(provider, Mockito.never()).exchangeAuthorizationCode(any(), any(), any());
        }
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testDisabledRegistrationIsRefused() {
        registration.setEnabled(false);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);

        try {
            provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        } finally {
            verify(provider, Mockito.never()).exchangeAuthorizationCode(any(), any(), any());
        }
    }

    @Test
    public void testVerifiedEmailIsStoredForTheLogin() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");

        verify(verifiedCodeDao).removeCreatedBefore(any(Date.class));
        assertEquals(1, verifiedCodes.size());
        OauthVerifiedCodeVO stored = verifiedCodes.values().iterator().next();
        assertEquals("user@example.com", stored.getEmail());
        assertEquals(registration.getId(), stored.getProviderId());
        assertFalse(stored.getCodeHash().contains("code"));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testVerifyUserRejectsAnEmailThatDoesNotMatchTheVerifiedOne() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(assertedEmail("someone-else@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        provider.verifyUser("user@example.com", "code", null, REGISTRATION);
    }

    /**
     * The UI resolves the code with verifyOAuthCodeAndGetUser and then logs in with the same code, and an
     * identity provider accepts an authorization code only once, so the login must not redeem it again.
     * The verified email is kept in the database, so the login can land on another management server.
     */
    @Test
    public void testLoginAfterVerificationDoesNotRedeemTheCodeAgain() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        assertEquals("user@example.com", provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1"));
        assertTrue(provider.verifyUser("user@example.com", "code", null, REGISTRATION));

        verify(provider, times(1)).resolveEmail(registration, "code", "nonce-1", null);
    }

    /**
     * verifyOAuthCodeAndGetUser can resolve the code with no domain while the login that follows lands on a
     * concrete domain. The verified email therefore keys on the resolved registration, not the request domain.
     */
    @Test
    public void testVerifiedEmailIsUsedWhenTheLoginResolvesToADifferentDomainScope() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, 1L)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        assertEquals("user@example.com", provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1"));
        assertTrue(provider.verifyUser("user@example.com", "code", 1L, REGISTRATION));
    }

    @Test
    public void testVerifiedCodeLogsInOnlyOnce() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        assertTrue(provider.verifyUser("user@example.com", "code", null, REGISTRATION));
        try {
            provider.verifyUser("user@example.com", "code", null, REGISTRATION);
            fail("a verified code must log in only once");
        } catch (CloudAuthenticationException expected) {
            verify(provider, times(1)).resolveEmail(any(), any(), any(), any());
        }
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testLoginWithoutAVerifiedCodeIsRefused() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);

        try {
            provider.verifyUser("user@example.com", "never-verified", null, REGISTRATION);
        } finally {
            verify(provider, Mockito.never()).exchangeAuthorizationCode(any(), any(), any());
        }
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testExpiredVerifiedCodeIsRefused() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);
        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        OauthVerifiedCodeVO stored = verifiedCodes.values().iterator().next();
        verifiedCodes.put(stored.getCodeHash(), new OauthVerifiedCodeVO(stored.getCodeHash(), stored.getProviderId(),
                stored.getEmail(), stored.getEmailVerified(), new Date(System.currentTimeMillis() - 600_000L)));

        provider.verifyUser("user@example.com", "code", null, REGISTRATION);
    }

    /**
     * The domain given to verifyOAuthCodeAndGetUser is chosen by an unauthenticated caller, so an email the
     * identity provider did not assert as verified is checked again against the domain of the account that logs in.
     */
    @Test(expected = CloudAuthenticationException.class)
    public void testUnassertedEmailIsRefusedAtLoginWhenTheAccountDomainRequiresVerification() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, 5L)).thenReturn(registration);
        doReturn(new GenericOIDCOAuth2Provider.VerifiedEmail("user@example.com", false)).when(provider).resolveEmail(registration, "code", "nonce-1", null);
        doReturn(true).when(provider).isVerifiedEmailRequired(registration, 5L);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        provider.verifyUser("user@example.com", "code", 5L, REGISTRATION);
    }

    @Test
    public void testUnassertedEmailIsAcceptedAtLoginWhenTheAccountDomainDoesNotRequireVerification() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, 5L)).thenReturn(registration);
        doReturn(new GenericOIDCOAuth2Provider.VerifiedEmail("user@example.com", false)).when(provider).resolveEmail(registration, "code", "nonce-1", null);
        doReturn(false).when(provider).isVerifiedEmailRequired(registration, 5L);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        assertTrue(provider.verifyUser("user@example.com", "code", 5L, REGISTRATION));
    }

    @Test
    public void testAssertedEmailIsAcceptedAtLoginWithoutConsultingTheDomainPolicy() {
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, 5L)).thenReturn(registration);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        assertTrue(provider.verifyUser("user@example.com", "code", 5L, REGISTRATION));
        verify(provider, Mockito.never()).isVerifiedEmailRequired(any(), any());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testVerifiedCodeIsScopedToItsRegistration() {
        OauthProviderVO other = new OauthProviderVO();
        other.setProvider("other-idp");
        other.setType(GenericOIDCOAuth2Provider.OIDC_PROVIDER_TYPE);
        other.setIssuerUrl(ISSUER);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback("other-idp", null)).thenReturn(other);
        doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1");
        provider.verifyUser("user@example.com", "code", null, "other-idp");
    }

    /**
     * Whether an unverified email is accepted is decided by the domain the user logs in to, so a global
     * registration still honours a domain that requires verified emails.
     */
    @Test(expected = CloudAuthenticationException.class)
    public void testVerifiedEmailRequirementFollowsTheLoginDomain() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        doReturn(false).when(provider).isVerifiedEmailRequired(registration, null);
        doReturn(true).when(provider).isVerifiedEmailRequired(registration, 5L);

        provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com", null), registration, metadata(), null, 5L);
    }

    @Test
    public void testHttpsRequirementAppliesToCachedDiscovery() {
        GenericOIDCOAuth2Provider.OIDCMetadata httpMetadata = new GenericOIDCOAuth2Provider.OIDCMetadata(
                "http://idp.example.com", "http://idp.example.com/authorize", "http://idp.example.com/token", "http://idp.example.com/jwks");
        registration.setIssuerUrl("http://idp.example.com");
        doReturn(httpMetadata).when(provider).discover("http://idp.example.com");
        doReturn(false).when(provider).isHttpsRequired();
        assertEquals(httpMetadata, provider.getMetadata(registration));

        doReturn(true).when(provider).isHttpsRequired();
        try {
            provider.getMetadata(registration);
            fail("an http issuer must be refused as soon as https is required");
        } catch (CloudRuntimeException expected) {
            verify(provider, times(1)).discover("http://idp.example.com");
        }
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testVerifyUserRejectsEmptyArguments() {
        provider.verifyUser("", "", null, REGISTRATION);
    }

    /**
     * Some conformant providers, such as Microsoft Entra ID, never send the email_verified claim. The domain
     * can opt out of requiring it, and then a token without the claim is accepted.
     */
    @Test
    public void testAbsentEmailVerifiedIsAcceptedWhenTheDomainDoesNotRequireIt() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        doReturn(false).when(provider).isVerifiedEmailRequired(registration, null);

        assertEquals("user@example.com",
                provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com", null), registration, metadata()));
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testAbsentEmailVerifiedIsRejectedWhenTheDomainRequiresIt() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        doReturn(true).when(provider).isVerifiedEmailRequired(registration, null);

        provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com", null), registration, metadata());
    }

    /**
     * An explicit email_verified=false is the provider telling us the address is not verified, so it is
     * rejected regardless of the domain policy.
     */
    @Test(expected = CloudAuthenticationException.class)
    public void testExplicitlyUnverifiedEmailIsRejectedEvenWhenTheDomainDoesNotRequireVerification() throws Exception {
        KeyPair keys = rsaKeyPair();
        publishKey(keys, "key-1");
        doReturn(false).when(provider).isVerifiedEmailRequired(registration, null);

        provider.validateAndExtractEmail(signedIdToken(keys, "key-1", "user@example.com", false), registration, metadata());
    }

    @Test
    public void testHttpGetDoesNotLeakTheProviderBodyOnFailure() throws Exception {
        CloseableHttpResponse response = Mockito.mock(CloseableHttpResponse.class);
        StatusLine statusLine = Mockito.mock(StatusLine.class);
        when(statusLine.getStatusCode()).thenReturn(500);
        when(response.getStatusLine()).thenReturn(statusLine);
        when(response.getEntity()).thenReturn(new StringEntity("sensitive idp body"));
        when(httpClient.execute(any(HttpGet.class))).thenReturn(response);

        try {
            provider.httpGet(ISSUER + "/jwks", "Unable to read the signing keys from " + ISSUER + "/jwks");
            fail("expected the fetch to fail");
        } catch (CloudRuntimeException e) {
            assertEquals("Unable to read the signing keys from " + ISSUER + "/jwks", e.getMessage());
            assertFalse(e.getMessage().contains("sensitive idp body"));
        }
    }

    private GenericOIDCOAuth2Provider.VerifiedEmail assertedEmail(String email) {
        return new GenericOIDCOAuth2Provider.VerifiedEmail(email, true);
    }

    private long future() {
        return System.currentTimeMillis() / 1000L + 3600;
    }

    private String token(String bodyJson) {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = "{\"alg\":\"RS256\",\"kid\":\"key-1\"}";
        return enc.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                + enc.encodeToString(bodyJson.getBytes(StandardCharsets.UTF_8)) + ".sig";
    }

    @Test
    public void testMultiAudienceWithMatchingAzpIsAccepted() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\",\"other\"],\"azp\":\"" + CLIENT_ID
                + "\",\"email\":\"user@example.com\",\"email_verified\":true,\"exp\":" + future() + "}";
        assertEquals("user@example.com", provider.validateAndExtractEmail(token(body), registration, metadata()));
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testMultiAudienceWithoutAzpIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\",\"other\"],"
                + "\"email\":\"user@example.com\",\"email_verified\":true,\"exp\":" + future() + "}";
        provider.validateAndExtractEmail(token(body), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testAuthorizedPartyForAnotherClientIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\"],\"azp\":\"other\","
                + "\"email\":\"user@example.com\",\"email_verified\":true,\"exp\":" + future() + "}";
        provider.validateAndExtractEmail(token(body), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenWithoutAudienceIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"email\":\"user@example.com\",\"email_verified\":true,\"exp\":" + future() + "}";
        provider.validateAndExtractEmail(token(body), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testNonStringEmailClaimIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\"],\"email\":12345,"
                + "\"email_verified\":true,\"exp\":" + future() + "}";
        provider.validateAndExtractEmail(token(body), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testTokenNotYetValidIsRejected() {
        doNothing().when(provider).verifySignature(any(), any(), any());
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\"],\"email\":\"user@example.com\","
                + "\"email_verified\":true,\"exp\":" + future() + ",\"nbf\":" + (future() + 1000) + "}";
        provider.validateAndExtractEmail(token(body), registration, metadata());
    }

    @Test(expected = CloudAuthenticationException.class)
    public void testHmacAlgorithmIsRejectedEvenWhenTheKeyOmitsItsAlgorithm() throws Exception {
        KeyPair keys = rsaKeyPair();
        JsonWebKey key = JwkUtils.fromRSAPublicKey((RSAPublicKey) keys.getPublic(), "RS256");
        key.setAlgorithm(null);
        key.setKeyId("key-1");
        doReturn(JwkUtils.jwkSetToJson(new JsonWebKeys(key))).when(provider).httpGet(eq(ISSUER + "/jwks"), anyString());
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = "{\"alg\":\"HS256\",\"kid\":\"key-1\"}";
        String body = "{\"iss\":\"" + ISSUER + "\",\"aud\":[\"" + CLIENT_ID + "\"],\"email\":\"user@example.com\","
                + "\"email_verified\":true,\"exp\":" + future() + "}";
        String hmacToken = enc.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                + enc.encodeToString(body.getBytes(StandardCharsets.UTF_8)) + ".sig";

        provider.validateAndExtractEmail(hmacToken, registration, metadata());
    }

    @Test(expected = CloudRuntimeException.class)
    public void testHttpIssuerIsRejectedAtValidation() {
        doReturn(true).when(provider).isHttpsRequired();
        provider.validateIssuer("http://idp.example.com");
    }

    @Test
    public void testHttpIssuerIsAcceptedWhenHttpsIsNotRequired() {
        doReturn(false).when(provider).isHttpsRequired();
        String document = "{\"issuer\":\"http://idp.example.com\",\"authorization_endpoint\":\"http://idp.example.com/authorize\","
                + "\"token_endpoint\":\"http://idp.example.com/token\",\"jwks_uri\":\"http://idp.example.com/jwks\"}";
        doReturn(document).when(provider).httpGet(eq("http://idp.example.com/.well-known/openid-configuration"), anyString());

        provider.validateIssuer("http://idp.example.com");
    }

    @Test
    public void testValidateIssuerAcceptsAReachableHttpsIssuer() {
        String document = "{\"issuer\":\"" + ISSUER + "\",\"authorization_endpoint\":\"" + ISSUER + "/authorize\","
                + "\"token_endpoint\":\"" + ISSUER + "/token\",\"jwks_uri\":\"" + ISSUER + "/jwks\"}";
        doReturn(document).when(provider).httpGet(eq(ISSUER + "/.well-known/openid-configuration"), anyString());

        provider.validateIssuer(ISSUER);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testDiscoveryWithHttpTokenEndpointIsRejected() {
        doReturn(true).when(provider).isHttpsRequired();
        doReturn("{\"issuer\":\"" + ISSUER + "\",\"authorization_endpoint\":\"" + ISSUER + "/authorize\",\"token_endpoint\":\"http://idp.example.com/token\",\"jwks_uri\":\""
                + ISSUER + "/jwks\"}").when(provider).httpGet(anyString(), anyString());
        provider.discover(ISSUER);
    }

    private String signedIdToken(KeyPair keys, String keyId, String email, Boolean emailVerified) {
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(ISSUER);
        claims.setAudiences(Collections.singletonList(CLIENT_ID));
        claims.setSubject("12345");
        claims.setExpiryTime(System.currentTimeMillis() / 1000L + 3600);
        claims.setClaim("email", email);
        if (emailVerified != null) {
            claims.setClaim("email_verified", emailVerified);
        }
        JwsHeaders headers = new JwsHeaders(SignatureAlgorithm.RS256);
        headers.setKeyId(keyId);
        return new JwsJwtCompactProducer(headers, claims)
                .signWith(JwsUtils.getPrivateKeySignatureProvider(keys.getPrivate(), SignatureAlgorithm.RS256));
    }

    @Test
    public void testDiscoverAuthorizeEndpointReadsTheDiscoveryDocument() {
        Mockito.doReturn(metadata()).when(provider).discover(ISSUER);

        assertEquals(ISSUER + "/authorize", provider.discoverAuthorizeEndpoint(" " + ISSUER + " "));
    }

    @Test
    public void testDiscoverAuthorizeEndpointWithoutAnIssuer() {
        assertNull(provider.discoverAuthorizeEndpoint(" "));
        Mockito.verify(provider, Mockito.never()).discover(Mockito.anyString());
    }

    @Test
    public void testVerifySecretCodeAndFetchEmailPassesTheNonce() {
        Mockito.when(oauthProviderDao.findByProviderAndDomainWithGlobalFallback(REGISTRATION, null)).thenReturn(registration);
        Mockito.doReturn(assertedEmail("user@example.com")).when(provider).resolveEmail(registration, "code", "nonce-1", null);

        assertEquals("user@example.com", provider.verifySecretCodeAndFetchEmail("code", null, REGISTRATION, "nonce-1"));
    }
}
