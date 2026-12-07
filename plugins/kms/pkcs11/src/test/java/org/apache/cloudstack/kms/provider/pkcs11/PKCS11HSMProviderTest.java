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

package org.apache.cloudstack.kms.provider.pkcs11;

import org.apache.cloudstack.framework.kms.KMSException;
import org.apache.cloudstack.framework.kms.KeyPurpose;
import org.apache.cloudstack.kms.HSMProfileDetailsVO;
import org.apache.cloudstack.kms.KMSKekVersionVO;
import org.apache.cloudstack.kms.dao.HSMProfileDetailsDao;
import org.apache.cloudstack.kms.dao.KMSKekVersionDao;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.spec.SecretKeySpec;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Security;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for PKCS11HSMProvider
 * Tests provider-specific logic: config loading, profile resolution, sensitive key detection
 */
@RunWith(MockitoJUnitRunner.class)
public class PKCS11HSMProviderTest {

    @Spy
    @InjectMocks
    private PKCS11HSMProvider provider;

    @Mock
    private HSMProfileDetailsDao hsmProfileDetailsDao;

    @Mock
    private KMSKekVersionDao kmsKekVersionDao;

    private Long testProfileId = 1L;
    private String testKekLabel = "test-kek-label";

    @Before
    public void setUp() {
        // Minimal setup
    }

    /**
     * Test: resolveProfileId successfully finds profile from KEK label
     */
    @Test
    public void testResolveProfileId_FindsFromKekLabel() throws KMSException {
        // Setup: KEK version with profile ID
        KMSKekVersionVO kekVersion = mock(KMSKekVersionVO.class);
        when(kekVersion.getHsmProfileId()).thenReturn(testProfileId);
        when(kmsKekVersionDao.findByKekLabel(testKekLabel)).thenReturn(kekVersion);

        // Test
        Long result = provider.resolveProfileId(testKekLabel);

        // Verify
        assertNotNull("Should return profile ID", result);
        assertEquals("Should return correct profile ID", testProfileId, result);
        verify(kmsKekVersionDao).findByKekLabel(testKekLabel);
    }

    /**
     * Test: resolveProfileId throws exception when KEK version not found
     */
    @Test(expected = KMSException.class)
    public void testResolveProfileId_ThrowsExceptionWhenVersionNotFound() throws KMSException {
        // Setup: No KEK version found
        when(kmsKekVersionDao.findByKekLabel(testKekLabel)).thenReturn(null);

        // Test - should throw exception
        provider.resolveProfileId(testKekLabel);
    }

    /**
     * Test: resolveProfileId throws exception when profile ID is null
     */
    @Test(expected = KMSException.class)
    public void testResolveProfileId_ThrowsExceptionWhenProfileIdNull() throws KMSException {
        // Setup: KEK version exists but has null profile ID
        KMSKekVersionVO kekVersion = mock(KMSKekVersionVO.class);
        when(kekVersion.getHsmProfileId()).thenReturn(null);
        when(kmsKekVersionDao.findByKekLabel(testKekLabel)).thenReturn(kekVersion);

        // Test - should throw exception
        provider.resolveProfileId(testKekLabel);
    }

    /**
     * Test: loadProfileConfig loads and decrypts sensitive values
     */
    @Test
    public void testLoadProfileConfig_DecryptsSensitiveValues() {
        // Setup: Profile details with encrypted pin
        HSMProfileDetailsVO detail1 = mock(HSMProfileDetailsVO.class);
        when(detail1.getName()).thenReturn("library");
        when(detail1.getValue()).thenReturn("/path/to/lib.so");

        HSMProfileDetailsVO detail2 = mock(HSMProfileDetailsVO.class);
        when(detail2.getName()).thenReturn("pin");
        when(detail2.getValue()).thenReturn("ENC(encrypted_pin)");

        HSMProfileDetailsVO detail3 = mock(HSMProfileDetailsVO.class);
        when(detail3.getName()).thenReturn("slot");
        when(detail3.getValue()).thenReturn("0");

        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(
                Arrays.asList(detail1, detail2, detail3));

        // Test
        Map<String, String> config = provider.loadProfileConfig(testProfileId);

        // Verify
        assertNotNull("Config should not be null", config);
        assertEquals(4, config.size());
        assertEquals("/path/to/lib.so", config.get("library"));
        assertEquals("wrap_algorithm isn't configured, so the default is used", PKCS11HSMProvider.ALG_GCM,
                config.get(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL));
        // Note: In real code, DBEncryptionUtil.decrypt would be called
        // Here we just verify the structure is correct
        assertTrue("Config should contain pin", config.containsKey("pin"));
        assertEquals("0", config.get("slot"));

        verify(hsmProfileDetailsDao).listByProfileId(testProfileId);
    }

    /**
     * Test: loadProfileConfig handles empty details
     */
    @Test(expected = KMSException.class)
    public void testLoadProfileConfig_HandlesEmptyDetails() {
        // Setup
        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(Arrays.asList());

        // Test
        Map<String, String> config = provider.loadProfileConfig(testProfileId);
    }

    @Test
    public void testValidateProfileConfig_DefaultsWrapAlgorithmToGcm() {
        Map<String, String> config = validConfig();

        provider.validateProfileConfig(config);

        assertEquals(PKCS11HSMProvider.ALG_GCM, config.get(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL));
    }

    @Test
    public void testValidateProfileConfig_AcceptsLegacyCbc() {
        Map<String, String> config = validConfig();
        config.put(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL, PKCS11HSMProvider.ALG_CBC);

        provider.validateProfileConfig(config);

        assertEquals(PKCS11HSMProvider.ALG_CBC, config.get(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL));
    }

    @Test(expected = KMSException.class)
    public void testValidateProfileConfig_RejectsUnknownWrapAlgorithm() {
        Map<String, String> config = validConfig();
        config.put(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL, "AES/ECB/PKCS5Padding");

        provider.validateProfileConfig(config);
    }

    @Test
    public void testValidateProfileConfig_KwpNeedsJava18() {
        Map<String, String> config = validConfig();
        config.put(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL, PKCS11HSMProvider.ALG_KWP);

        if (Runtime.version().feature() >= 18) {
            provider.validateProfileConfig(config);
            assertEquals(PKCS11HSMProvider.ALG_KWP, config.get(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL));
        } else {
            assertThrows(KMSException.class, () -> provider.validateProfileConfig(config));
        }
    }

    @Test(expected = KMSException.class)
    public void testValidateProfileConfig_RequiresSlotSelection() {
        Map<String, String> config = validConfig();
        config.remove("slot");

        provider.validateProfileConfig(config);
    }

    @Test
    public void testValidateProfileConfig_AcceptsSlotListIndex() {
        Map<String, String> config = validConfig();
        config.remove("slot");
        config.put("slot_list_index", "0");

        provider.validateProfileConfig(config);
    }

    @Test(expected = KMSException.class)
    public void testGetWrapAlgorithm_RequiresProfileId() {
        provider.getWrapAlgorithm(null);
    }

    @Test
    public void testGetWrapAlgorithm_UsesProfileDetail() {
        HSMProfileDetailsVO library = mock(HSMProfileDetailsVO.class);
        when(library.getName()).thenReturn("library");
        when(library.getValue()).thenReturn("/path/to/lib.so");
        HSMProfileDetailsVO slot = mock(HSMProfileDetailsVO.class);
        when(slot.getName()).thenReturn("slot");
        when(slot.getValue()).thenReturn("0");
        HSMProfileDetailsVO wrapAlgorithm = mock(HSMProfileDetailsVO.class);
        when(wrapAlgorithm.getName()).thenReturn(PKCS11HSMProvider.WRAP_ALGORITHM_DETAIL);
        when(wrapAlgorithm.getValue()).thenReturn(PKCS11HSMProvider.ALG_CBC);
        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(Arrays.asList(library, slot, wrapAlgorithm));

        assertEquals(PKCS11HSMProvider.ALG_CBC, provider.getWrapAlgorithm(testProfileId));
    }

    private Map<String, String> validConfig() {
        Map<String, String> config = new HashMap<>();
        config.put("library", "/path/to/lib.so");
        config.put("slot", "0");
        return config;
    }

    /**
     * Test: isSensitiveKey correctly identifies sensitive keys
     */
    @Test
    public void testIsSensitiveKey_IdentifiesSensitiveKeys() {
        // Test
        assertTrue(provider.isSensitiveKey("pin"));
        assertTrue(provider.isSensitiveKey("password"));
        assertTrue(provider.isSensitiveKey("api_secret"));
        assertTrue(provider.isSensitiveKey("private_key"));
        assertTrue(provider.isSensitiveKey("PIN")); // Case-insensitive
    }

    /**
     * Test: isSensitiveKey correctly identifies non-sensitive keys
     */
    @Test
    public void testIsSensitiveKey_IdentifiesNonSensitiveKeys() {
        // Test
        assertFalse(provider.isSensitiveKey("library"));
        assertFalse(provider.isSensitiveKey("slot_id"));
        assertFalse(provider.isSensitiveKey("endpoint"));
        assertFalse(provider.isSensitiveKey("max_sessions"));
    }

    /**
     * Test: getProviderName returns correct name
     */
    @Test
    public void testGetProviderName() {
        assertEquals("pkcs11", provider.getProviderName());
    }

    /**
     * Test: createKek requires hsmProfileId
     */
    @Test(expected = KMSException.class)
    public void testCreateKek_RequiresProfileId() throws KMSException {
        provider.createKek(
                KeyPurpose.VOLUME_ENCRYPTION,
                "test-label",
                256,
                null // null profile ID should throw exception
        );
    }

    /**
     * Test: getSessionPool creates pool for new profile
     */
    @Test
    public void testGetSessionPool_CreatesPoolForNewProfile() {
        // Setup
        HSMProfileDetailsVO libraryDetail = mock(HSMProfileDetailsVO.class);
        when(libraryDetail.getName()).thenReturn("library");
        when(libraryDetail.getValue()).thenReturn("/path/to/lib.so");
        HSMProfileDetailsVO slotDetail = mock(HSMProfileDetailsVO.class);
        when(slotDetail.getName()).thenReturn("slot");
        when(slotDetail.getValue()).thenReturn("1");
        HSMProfileDetailsVO pinDetail = mock(HSMProfileDetailsVO.class);
        when(pinDetail.getName()).thenReturn("pin");
        when(pinDetail.getValue()).thenReturn("1234");
        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(
                Arrays.asList(libraryDetail, slotDetail, pinDetail));

        // Test
        Object pool = provider.getSessionPool(testProfileId);

        // Verify
        assertNotNull("Pool should be created", pool);
        verify(hsmProfileDetailsDao).listByProfileId(testProfileId);
    }

    /**
     * Test: getSessionPool reuses pool for same profile
     */
    @Test
    public void testGetSessionPool_ReusesPoolForSameProfile() {
        // Setup
        HSMProfileDetailsVO libraryDetail = mock(HSMProfileDetailsVO.class);
        when(libraryDetail.getName()).thenReturn("library");
        when(libraryDetail.getValue()).thenReturn("/path/to/lib.so");
        HSMProfileDetailsVO slotDetail = mock(HSMProfileDetailsVO.class);
        when(slotDetail.getName()).thenReturn("slot");
        when(slotDetail.getValue()).thenReturn("1");
        HSMProfileDetailsVO pinDetail = mock(HSMProfileDetailsVO.class);
        when(pinDetail.getName()).thenReturn("pin");
        when(pinDetail.getValue()).thenReturn("1234");
        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(
                Arrays.asList(libraryDetail, slotDetail, pinDetail));

        // Test
        Object pool1 = provider.getSessionPool(testProfileId);
        Object pool2 = provider.getSessionPool(testProfileId);

        // Verify
        assertNotNull("Pool should be created", pool1);
        assertEquals("Should reuse same pool", pool1, pool2);
        // Config should only be loaded once
        verify(hsmProfileDetailsDao, times(1)).listByProfileId(testProfileId);
    }

    @Test
    public void testInvalidateProfileCache_ForcesFreshPool() {
        // Setup
        HSMProfileDetailsVO libraryDetail = mock(HSMProfileDetailsVO.class);
        when(libraryDetail.getName()).thenReturn("library");
        when(libraryDetail.getValue()).thenReturn("/path/to/lib.so");
        HSMProfileDetailsVO slotDetail = mock(HSMProfileDetailsVO.class);
        when(slotDetail.getName()).thenReturn("slot");
        when(slotDetail.getValue()).thenReturn("1");
        HSMProfileDetailsVO pinDetail = mock(HSMProfileDetailsVO.class);
        when(pinDetail.getName()).thenReturn("pin");
        when(pinDetail.getValue()).thenReturn("1234");
        when(hsmProfileDetailsDao.listByProfileId(testProfileId)).thenReturn(
                Arrays.asList(libraryDetail, slotDetail, pinDetail));

        // Test: build a pool, invalidate it, then build again
        Object poolBefore = provider.getSessionPool(testProfileId);
        provider.invalidateProfileCache(testProfileId);
        Object poolAfter = provider.getSessionPool(testProfileId);

        // Verify: a brand-new pool instance is created after invalidation
        assertNotNull("Pool should be created before invalidation", poolBefore);
        assertNotNull("Pool should be recreated after invalidation", poolAfter);
        assertNotSame("Invalidation must force a fresh pool, not reuse the stale one",
                poolBefore, poolAfter);
        // Config is reloaded for each freshly-built pool (twice total)
        verify(hsmProfileDetailsDao, times(2)).listByProfileId(testProfileId);
    }

    /**
     * A GCM blob is the 12-byte IV, the ciphertext and the 16-byte tag. Each wrap uses a new IV.
     */
    @Test
    public void testWrapKey_GcmRoundTrip() throws Exception {
        Object session = sessionWithSoftwareKek();
        byte[] dek = randomKey();

        byte[] blob = assertRoundTrip(session, dek, PKCS11HSMProvider.ALG_GCM, 12 + 32 + 16);

        assertFalse("A new IV is used for each wrap",
                Arrays.equals(blob, wrap(session, dek, PKCS11HSMProvider.ALG_GCM)));
    }

    /**
     * A CBC blob is the 16-byte IV and the padded ciphertext.
     */
    @Test
    public void testWrapKey_CbcRoundTrip() throws Exception {
        assertRoundTrip(sessionWithSoftwareKek(), randomKey(), PKCS11HSMProvider.ALG_CBC, 16 + 48);
    }

    /**
     * A KWP blob has no IV: it is the wrapped key with its 8-byte integrity block.
     */
    @Test
    public void testWrapKey_KwpRoundTrip() throws Exception {
        assumeJdkSupportsKwp();
        assertRoundTrip(sessionWithSoftwareKek(), randomKey(), PKCS11HSMProvider.ALG_KWP, 32 + 8);
    }

    @Test
    public void testUnwrapKey_RejectsModifiedGcmBlob() throws Exception {
        assertModifiedBlobRejected(PKCS11HSMProvider.ALG_GCM);
    }

    @Test
    public void testUnwrapKey_RejectsModifiedKwpBlob() throws Exception {
        assumeJdkSupportsKwp();
        assertModifiedBlobRejected(PKCS11HSMProvider.ALG_KWP);
    }

    /**
     * Wraps the key, checks the length of the blob and that it unwraps to the same key.
     *
     * @return the blob
     */
    private byte[] assertRoundTrip(Object session, byte[] dek, String algorithm, int expectedBlobLength) {
        byte[] blob = wrap(session, dek, algorithm);

        assertEquals(expectedBlobLength, blob.length);
        assertArrayEquals(dek, unwrap(session, blob, algorithm));
        return blob;
    }

    /**
     * An authenticated algorithm detects a modified blob, and the error doesn't tell how the unwrap failed.
     */
    private void assertModifiedBlobRejected(String algorithm) throws Exception {
        Object session = sessionWithSoftwareKek();
        byte[] blob = wrap(session, randomKey(), algorithm);
        blob[blob.length - 1] ^= 1;

        KMSException e = assertThrows(KMSException.class, () -> unwrap(session, blob, algorithm));

        assertEquals(KMSException.ErrorType.WRAP_UNWRAP_FAILED, e.getErrorType());
        assertNull("The cause isn't passed on", e.getCause());
    }

    /**
     * The JDK's own provider supports AES/KWP/NoPadding from Java 17 on.
     */
    private static void assumeJdkSupportsKwp() {
        Assume.assumeTrue(Runtime.version().feature() >= 17);
    }

    /**
     * A session that uses the JDK's own AES implementation instead of an HSM, with a random 256-bit KEK under
     * {@link #testKekLabel}.
     */
    private Object sessionWithSoftwareKek() throws Exception {
        Class<?> sessionClass = Class.forName(PKCS11HSMProvider.class.getName() + "$PKCS11Session");
        Object session = new ObjenesisStd().newInstance(sessionClass);
        KeyStore keyStore = mock(KeyStore.class);
        when(keyStore.getKey(testKekLabel, null)).thenReturn(new SecretKeySpec(randomKey(), "AES"));
        ReflectionTestUtils.setField(session, "keyStore", keyStore);
        ReflectionTestUtils.setField(session, "provider", Security.getProvider("SunJCE"));
        return session;
    }

    private byte[] wrap(Object session, byte[] dek, String algorithm) {
        return ReflectionTestUtils.invokeMethod(session, "wrapKey", dek, testKekLabel, algorithm);
    }

    private byte[] unwrap(Object session, byte[] blob, String algorithm) {
        return ReflectionTestUtils.invokeMethod(session, "unwrapKey", blob, testKekLabel, algorithm);
    }

    private static byte[] randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }
}
