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

package com.cloud.utils.crypt;

import java.util.Properties;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.beans.factory.BeanInitializationException;

import com.cloud.utils.db.DbProperties;

public class EncryptablePropertyPlaceholderConfigurerTest {

    private static final String SECRET_KEY = "managementkey";
    private static final String PROPERTY_NAME = "password";
    private static final String ENCRYPTED_VALUE = "ENC(iYVsCZXiGiC6SzZLMNBvBL93hoUpntxkuRjyaqC8L+JYKXw=)";

    private final EncryptablePropertyPlaceholderConfigurer configurer = new EncryptablePropertyPlaceholderConfigurer();

    @After
    public void tearDown() {
        EncryptionSecretKeyChecker.resetEncryptor();
    }

    private static String encryptWith(String version, String key, String plain) {
        return "ENC(" + new CloudStackEncryptor(key, version, EncryptablePropertyPlaceholderConfigurerTest.class).encrypt(plain) + ")";
    }

    private void assertFailsWithoutLeakingValue(String value) {
        try {
            configurer.convertProperty(PROPERTY_NAME, value);
            Assert.fail("expected a BeanInitializationException");
        } catch (BeanInitializationException e) {
            Assert.assertTrue(e.getMessage().contains("[" + PROPERTY_NAME + "]"));
            Assert.assertFalse(e.getMessage().contains(value.trim()));
            Assert.assertNull(e.getCause());
        }
    }

    @Test
    public void convertPropertyDecryptsWrappedValueWhenEncryptionEnabled() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);

        Assert.assertEquals("encthis", configurer.convertProperty(PROPERTY_NAME, ENCRYPTED_VALUE));
    }

    @Test
    public void convertPropertyTrimsSurroundingWhitespaceBeforeDecrypting() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);

        Assert.assertEquals("encthis", configurer.convertProperty(PROPERTY_NAME, "  " + ENCRYPTED_VALUE + "  "));
    }

    @Test
    public void convertPropertyDecryptsLegacyValueWhenThatIsTheFormatInUse() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);

        Assert.assertEquals("guest", configurer.convertProperty(PROPERTY_NAME, encryptWith("v1", SECRET_KEY, "guest")));
    }

    @Test
    public void convertPropertyRejectsLegacyValueWhenNewFormatIsInUse() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);
        configurer.convertProperty("username", encryptWith("v2", SECRET_KEY, "guest"));

        assertFailsWithoutLeakingValue(encryptWith("v1", SECRET_KEY, "guest"));
    }

    @Test
    public void convertPropertyRejectsValueEncryptedWithAnotherKey() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);

        assertFailsWithoutLeakingValue(encryptWith("v2", "anotherkey", "guest"));
    }

    @Test
    public void convertPropertyRejectsWrappedValueWhenEncryptionNotConfigured() {
        try (MockedStatic<DbProperties> dbProperties = Mockito.mockStatic(DbProperties.class)) {
            dbProperties.when(DbProperties::getDbProperties).thenReturn(new Properties());

            assertFailsWithoutLeakingValue(ENCRYPTED_VALUE);
            dbProperties.verify(DbProperties::getDbProperties);
        }
    }

    @Test
    public void convertPropertyLoadsSecretKeyWhenNotYetInitialized() {
        try (MockedStatic<DbProperties> dbProperties = Mockito.mockStatic(DbProperties.class)) {
            dbProperties.when(DbProperties::getDbProperties).then(invocation -> {
                EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);
                return new Properties();
            });

            Assert.assertEquals("encthis", configurer.convertProperty(PROPERTY_NAME, ENCRYPTED_VALUE));
        }
    }

    @Test
    public void convertPropertyPassesThroughPlainValues() {
        try (MockedStatic<DbProperties> dbProperties = Mockito.mockStatic(DbProperties.class)) {
            Assert.assertEquals("guest", configurer.convertProperty(PROPERTY_NAME, "guest"));
            dbProperties.verifyNoInteractions();
        }
    }

    @Test
    public void convertPropertyHandlesNull() {
        EncryptionSecretKeyChecker.initEncryptor(SECRET_KEY);

        Assert.assertNull(configurer.convertProperty(PROPERTY_NAME, null));
    }
}
