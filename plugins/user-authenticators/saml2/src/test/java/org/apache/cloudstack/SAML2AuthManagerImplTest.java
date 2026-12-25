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

package org.apache.cloudstack;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.security.keystore.KeystoreDao;
import org.apache.cloudstack.resourcedetail.UserDetailVO;
import org.apache.cloudstack.resourcedetail.dao.UserDetailsDao;
import org.apache.cloudstack.saml.SAML2AuthManager;
import org.apache.cloudstack.saml.SAML2AuthManagerImpl;
import org.apache.cloudstack.saml.SAMLTokenDao;
import org.apache.cloudstack.saml.SAMLTokenVO;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.user.DomainManager;
import com.cloud.user.User;
import com.cloud.user.UserVO;
import com.cloud.user.dao.UserDao;

import junit.framework.TestCase;

@RunWith(MockitoJUnitRunner.class)
public class SAML2AuthManagerImplTest extends TestCase {
    @Mock
    private KeystoreDao ksDao;

    @Mock
    private SAMLTokenDao samlTokenDao;

    @Mock
    private UserDao userDao;

    @Mock
    private UserDetailsDao userDetailsDao;

    @Mock
    DomainManager domainMgr;

    SAML2AuthManagerImpl saml2AuthManager;

    @Override
    @Before
    public void setUp() throws NoSuchFieldException, IllegalAccessException {
        saml2AuthManager = Mockito.spy(new SAML2AuthManagerImpl());

        Field ksDaoField = SAML2AuthManagerImpl.class.getDeclaredField("_ksDao");
        ksDaoField.setAccessible(true);
        ksDaoField.set(saml2AuthManager, ksDao);

        Field samlTokenDaoField = SAML2AuthManagerImpl.class.getDeclaredField("_samlTokenDao");
        samlTokenDaoField.setAccessible(true);
        samlTokenDaoField.set(saml2AuthManager, samlTokenDao);

        Field userDaoField = SAML2AuthManagerImpl.class.getDeclaredField("_userDao");
        userDaoField.setAccessible(true);
        userDaoField.set(saml2AuthManager, userDao);

        Field userDetailsDaoField = SAML2AuthManagerImpl.class.getDeclaredField("userDetailsDao");
        userDetailsDaoField.setAccessible(true);
        userDetailsDaoField.set(saml2AuthManager, userDetailsDao);

        Field domainMgrField = SAML2AuthManagerImpl.class.getDeclaredField("_domainMgr");
        domainMgrField.setAccessible(true);
        domainMgrField.set(saml2AuthManager, domainMgr);

        // enable the plugin
        Mockito.doReturn(true).when(saml2AuthManager).isSAMLPluginEnabled();
    }

    @After
    public void tearDown() {
        resetConfigKeyValue(SAML2AuthManager.EnableLoginAfterSAMLDisable);
    }

    private static <T> void setConfigKeyValue(ConfigKey<T> configKey, T value) {
        try {
            Field valueField = ConfigKey.class.getDeclaredField("_value");
            valueField.setAccessible(true);
            valueField.set(configKey, value);

            Field dynamicField = ConfigKey.class.getDeclaredField("_isDynamic");
            dynamicField.setAccessible(true);
            dynamicField.setBoolean(configKey, false);
        } catch (IllegalAccessException | NoSuchFieldException e) {
            throw new RuntimeException("Failed to set ConfigKey value", e);
        }
    }

    private static void resetConfigKeyValue(ConfigKey<?> configKey) {
        try {
            Field valueField = ConfigKey.class.getDeclaredField("_value");
            valueField.setAccessible(true);
            valueField.set(configKey, null);

            Field dynamicField = ConfigKey.class.getDeclaredField("_isDynamic");
            dynamicField.setAccessible(true);
            dynamicField.setBoolean(configKey, true);
        } catch (IllegalAccessException | NoSuchFieldException e) {
            throw new RuntimeException("Failed to reset ConfigKey value", e);
        }
    }

    @Test
    public void testIsUserAuthorized() {
        final String entityID = "some IDP ID";

        // Test unauthorized user
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.UNKNOWN);
        user.setExternalEntity(entityID);
        Mockito.when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        assertFalse(saml2AuthManager.isUserAuthorized(user.getId(), "someID"));

        // Test authorized user with wrong IDP
        user.setSource(User.Source.SAML2);
        Mockito.when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        assertFalse(saml2AuthManager.isUserAuthorized(user.getId(), "someID"));

        // Test authorized user with wrong IDP
        user.setSource(User.Source.SAML2);
        Mockito.when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        assertTrue(saml2AuthManager.isUserAuthorized(user.getId(), entityID));
    }

    @Test
    public void testAuthorizeUser() {
        // Test invalid user
        Mockito.when(userDao.getUser(Mockito.anyLong())).thenReturn(null);
        assertFalse(saml2AuthManager.authorizeUser(1L, "someID", true));

        // Test valid user
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        Mockito.when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        assertTrue(saml2AuthManager.authorizeUser(1L, "someID", true));
        Mockito.verify(userDao, Mockito.atLeastOnce()).update(Mockito.anyLong(), Mockito.any(user.getClass()));
    }

    @Test
    public void testAuthorizeUserStoresPreSamlSourceOnEnable() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.LDAP);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        saml2AuthManager.authorizeUser(200L, "someID", true);

        verify(userDetailsDao).addDetail(200L, "PreSamlSource", "LDAP", false);
        assertEquals(User.Source.SAML2, user.getSource());
    }

    @Test
    public void testAuthorizeUserDoesNotStorePreSamlSourceWhenAlreadySaml() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.SAML2);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        saml2AuthManager.authorizeUser(200L, "someID", true);

        verify(userDetailsDao, never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
    }

    @Test
    public void testAuthorizeUserEnableWithNullSourceSkipsStore() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(null);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        assertTrue(saml2AuthManager.authorizeUser(200L, "someID", true));

        verify(userDetailsDao, never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
        assertEquals(User.Source.SAML2, user.getSource());
    }

    @Test
    public void testAuthorizeUserEnableSkipsStoreWhenAlreadyDisabled() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.SAML2DISABLED);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        saml2AuthManager.authorizeUser(200L, "someID", true);

        verify(userDetailsDao, never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
        assertEquals(User.Source.SAML2, user.getSource());
    }

    @Test
    public void testAuthorizeUserDisableReturnsFalseWhenUserNotCurrentlySaml() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.LDAP);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        assertFalse(saml2AuthManager.authorizeUser(200L, "someID", false));

        assertEquals(User.Source.LDAP, user.getSource());
        Mockito.verify(userDao, never()).update(Mockito.anyLong(), Mockito.any(UserVO.class));
    }

    // With enable.login.with.disabled.saml left at its default (false), disabling SAML must still
    // block login via SAML2DISABLED, regardless of any PreSamlSource recorded.
    @Test
    public void testAuthorizeUserDisableSetsSaml2DisabledWhenFlagOff() {
        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.SAML2);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);

        assertTrue(saml2AuthManager.authorizeUser(200L, "someID", false));

        assertEquals(User.Source.SAML2DISABLED, user.getSource());
        verify(userDetailsDao, never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void testAuthorizeUserDisableRestoresPreSamlSourceWhenFlagOn() {
        setConfigKeyValue(SAML2AuthManager.EnableLoginAfterSAMLDisable, true);

        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.SAML2);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(new UserDetailVO(200L, "PreSamlSource", "LDAP"));

        assertTrue(saml2AuthManager.authorizeUser(200L, "someID", false));

        assertEquals(User.Source.LDAP, user.getSource());
        Mockito.verify(userDao, Mockito.atLeastOnce()).update(Mockito.anyLong(), Mockito.any(UserVO.class));
    }

    @Test
    public void testAuthorizeUserDisableFallsBackToUnknownWhenFlagOnButNothingStored() {
        setConfigKeyValue(SAML2AuthManager.EnableLoginAfterSAMLDisable, true);

        UserVO user = new UserVO(200L);
        user.setUsername("someuser");
        user.setSource(User.Source.SAML2);
        when(userDao.getUser(Mockito.anyLong())).thenReturn(user);
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(null);

        assertTrue(saml2AuthManager.authorizeUser(200L, "someID", false));

        assertEquals(User.Source.UNKNOWN, user.getSource());
    }

    @Test
    public void testGetPreSamlSourceRestoresStoredSource() throws Exception {
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(new UserDetailVO(200L, "PreSamlSource", "LDAP"));

        assertEquals(User.Source.LDAP, invokeGetPreSamlSource(200L));
    }

    @Test
    public void testGetPreSamlSourceDefaultsToUnknownWhenNothingStored() throws Exception {
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(null);

        assertEquals(User.Source.UNKNOWN, invokeGetPreSamlSource(200L));
    }

    @Test
    public void testGetPreSamlSourceDefaultsToUnknownOnGarbageValue() throws Exception {
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(new UserDetailVO(200L, "PreSamlSource", "not-a-real-source"));

        assertEquals(User.Source.UNKNOWN, invokeGetPreSamlSource(200L));
    }

    @Test
    public void testGetPreSamlSourceDefaultsToUnknownWhenStoredSourceIsSaml2() throws Exception {
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(new UserDetailVO(200L, "PreSamlSource", "SAML2"));

        assertEquals(User.Source.UNKNOWN, invokeGetPreSamlSource(200L));
    }

    @Test
    public void testGetPreSamlSourceDefaultsToUnknownWhenStoredSourceIsSaml2Disabled() throws Exception {
        when(userDetailsDao.findDetail(200L, "PreSamlSource")).thenReturn(new UserDetailVO(200L, "PreSamlSource", "SAML2DISABLED"));

        assertEquals(User.Source.UNKNOWN, invokeGetPreSamlSource(200L));
    }

    private User.Source invokeGetPreSamlSource(long userId) throws Exception {
        Method method = SAML2AuthManagerImpl.class.getDeclaredMethod("getPreSamlSource", long.class);
        method.setAccessible(true);
        return (User.Source) method.invoke(saml2AuthManager, userId);
    }

    @Test
    public void testSaveToken() {
        // duplicate token test
        Mockito.when(samlTokenDao.findByUuid(Mockito.anyString())).thenReturn(new SAMLTokenVO());
        saml2AuthManager.saveToken("someAuthnID", null, "https://idp.bhaisaab.org/profile/shibboleth");
        Mockito.verify(samlTokenDao, Mockito.times(0)).persist(Mockito.any(SAMLTokenVO.class));

        // valid test
        Mockito.when(samlTokenDao.findByUuid(Mockito.anyString())).thenReturn(null);
        saml2AuthManager.saveToken("someAuthnID", null, "https://idp.bhaisaab.org/profile/shibboleth");
        Mockito.verify(samlTokenDao, Mockito.times(1)).persist(Mockito.any(SAMLTokenVO.class));
    }

    @Test
    public void testGetToken() {
        SAMLTokenVO randomToken = new SAMLTokenVO("uuid", 1L, "someIDPDI");
        Mockito.when(samlTokenDao.findByUuid(Mockito.anyString())).thenReturn(randomToken);
        assertEquals(saml2AuthManager.getToken("someAuthnID"), randomToken);
    }

    @Test
    public void testExpireToken() {
        saml2AuthManager.expireTokens();
        Mockito.verify(samlTokenDao, Mockito.atLeast(1)).expireTokens();
    }

    @Test
    public void testPluginEnabled() {
        assertTrue(saml2AuthManager.isSAMLPluginEnabled());
    }

    @Test
    public void testPluginComponentName() {
        assertEquals(saml2AuthManager.getConfigComponentName(), "SAML2-PLUGIN");
    }

    @Test
    public void testGetCommands() {
        // Plugin enabled
        assertTrue(saml2AuthManager.getCommands().size() > 0);
        assertTrue(saml2AuthManager.getAuthCommands().size() > 0);

        // Plugin disabled
        Mockito.doReturn(false).when(saml2AuthManager).isSAMLPluginEnabled();
        assertTrue(saml2AuthManager.getCommands().size() == 0);
        assertTrue(saml2AuthManager.getAuthCommands().size() == 0);
        // Re-enable the plugin
        Mockito.lenient().doReturn(true).when(saml2AuthManager).isSAMLPluginEnabled();
    }

    @Test
    public void testConfigKeys() {
        assertTrue(saml2AuthManager.getConfigKeys().length > 0);
    }
}
