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

import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.config.PropertyPlaceholderConfigurer;

import com.cloud.utils.db.DbProperties;
import com.cloud.utils.exception.CloudRuntimeException;

/**
 * Spring bean that resolves property placeholders, decrypting any value wrapped as
 * {@code ENC(...)} with the management server's own secret key, via
 * {@link EncryptionSecretKeyChecker} (the same mechanism already used to encrypt
 * {@code db.properties}). Values that are not wrapped are passed through unchanged.
 *
 * This replaces {@code org.jasypt.spring3.properties.EncryptablePropertyPlaceholderConfigurer}
 * (from the jasypt-spring3 artifact), which is not on the classpath and is incompatible with
 * Spring 5, so beans referencing it fail with a ClassNotFoundException. Unlike that class, this
 * one needs no separate {@code StringEncryptor}/algorithm bean wired in: declare it as
 * <pre>{@code
 * <bean id="propertyConfigurer" class="com.cloud.utils.crypt.EncryptablePropertyPlaceholderConfigurer">
 *     <property name="location" value="classpath:/cred.properties" />
 * </bean>
 * }</pre>
 * and it reuses whichever secret key the management server was configured with (file/env/web,
 * see {@code password.encryption.type} in db.properties).
 *
 * The encryptor is shared with {@code db.properties} and keeps using the encryption format
 * (V1 or V2) that decrypted the first value, so {@code ENC(...)} values must use the same
 * format as {@code db.properties}. A value that cannot be decrypted, or an {@code ENC(...)}
 * value while encryption is not enabled on the management server, fails the context with a
 * {@link BeanInitializationException} naming the property. The undecrypted value is never
 * handed to the bean, and neither the value nor the decryption error is put in the message.
 */
public class EncryptablePropertyPlaceholderConfigurer extends PropertyPlaceholderConfigurer {

    private static final String ENC_PREFIX = "ENC(";
    private static final String ENC_SUFFIX = ")";

    @Override
    protected String convertProperty(String propertyName, String propertyValue) {
        if (!isEncrypted(propertyValue)) {
            return propertyValue;
        }
        if (!ensureEncryptionEnabled()) {
            throw new BeanInitializationException(String.format("Property [%s] is encrypted, but encryption is not enabled on the management server " +
                    "(see password.encryption.type in db.properties).", propertyName));
        }
        try {
            return decrypt(propertyValue);
        } catch (CloudRuntimeException e) {
            throw new BeanInitializationException(String.format("Failed to decrypt property [%s]. Check that it is encrypted with the management server's " +
                    "secret key and in the same format (V1 or V2) as the encrypted values in db.properties.", propertyName));
        }
    }

    private static boolean isEncrypted(String value) {
        if (value == null) {
            return false;
        }
        String trimmedValue = value.trim();
        return trimmedValue.startsWith(ENC_PREFIX) && trimmedValue.endsWith(ENC_SUFFIX);
    }

    /**
     * The secret key is loaded along with db.properties, so load those if no DAO has done that yet.
     */
    private static boolean ensureEncryptionEnabled() {
        if (!EncryptionSecretKeyChecker.useEncryption()) {
            DbProperties.getDbProperties();
        }
        return EncryptionSecretKeyChecker.useEncryption();
    }

    private static String decrypt(String value) {
        return EncryptionSecretKeyChecker.decryptPropertyIfNeeded(value.trim());
    }
}
