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
package com.cloud.user;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.acl.apikeypair.ApiKeyPair;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ResponseGenerator;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.command.admin.user.ListUserKeysCmd;
import org.apache.cloudstack.api.response.ApiKeyPairResponse;
import org.apache.cloudstack.auth.UserTwoFactorAuthenticator;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigDepot;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.framework.config.impl.ConfigurationVO;
import org.apache.cloudstack.framework.config.impl.ConfigDepotImpl;
import org.apache.cloudstack.resourcedetail.UserDetailVO;
import org.apache.cloudstack.resourcedetail.dao.UserDetailsDao;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.api.ApiServer;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.exception.CloudTwoFactorAuthenticationException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.UserAccountDao;
import com.cloud.user.dao.UserDao;

@RunWith(MockitoJUnitRunner.Silent.class)
public class AccountManagerImplApi2faTest {
    private static final long USER_ID = 5L;
    private static final long DOMAIN_ID = 3L;
    private static final long OWNER_DOMAIN_ID = 4L;
    private static final String CODE = "123456";
    private static final String LIST_KEY = AccountManagerImpl.user2faRequiredApis.key();
    private static final String SHOW_ONCE_KEY = AccountManagerImpl.userSecretKeyShowOnce.key();

    @Mock
    private ConfigurationDao _configDao;
    @Mock
    private ConfigDepot configDepot;
    @Mock
    private DataCenterDao _dcDao;
    @Mock
    private UserAccountDao userAccountDao;
    @Mock
    private UserDetailsDao _userDetailsDao;
    @Mock
    private UserDao _userDao;
    @Mock
    private AccountDao _accountDao;
    @InjectMocks
    private AccountManagerImpl accountManager = new AccountManagerImpl();

    @Mock
    private ConfigDepotImpl valueDepot;
    @Mock
    private UserTwoFactorAuthenticator authenticator;

    private final UserAccountVO caller = new UserAccountVO();
    private Object originalDepot;
    private Map<String, UserTwoFactorAuthenticator> originalProviders;

    @Before
    public void setUp() throws Exception {
        originalDepot = ReflectionTestUtils.getField(ConfigKey.class, "s_depot");
        ReflectionTestUtils.setField(ConfigKey.class, "s_depot", valueDepot);
        originalProviders = AccountManagerImpl.userTwoFactorAuthenticationProvidersMap;
        AccountManagerImpl.userTwoFactorAuthenticationProvidersMap = Map.of("totp", authenticator);

        setList(AccountManagerImpl.user2faRequiredApis.defaultValue());
        setShowOnce("false");

        caller.setId(USER_ID);
        caller.setUser2faEnabled(true);
        caller.setUser2faProvider("totp");
        caller.setKeyFor2fa("key");
        Mockito.when(userAccountDao.findById(USER_ID)).thenReturn(caller);
        Mockito.doThrow(new CloudTwoFactorAuthenticationException("invalid")).when(authenticator)
                .check2FA(Mockito.argThat(c -> !CODE.equals(c)), Mockito.any());

        Account account = Mockito.mock(Account.class);
        Mockito.when(account.getDomainId()).thenReturn(DOMAIN_ID);
        User user = Mockito.mock(User.class);
        Mockito.when(user.getId()).thenReturn(USER_ID);
        CallContext.register(user, account);
    }

    @After
    public void tearDown() {
        CallContext.unregister();
        ReflectionTestUtils.setField(ConfigKey.class, "s_depot", originalDepot);
        AccountManagerImpl.userTwoFactorAuthenticationProvidersMap = originalProviders;
    }

    private void setList(String value) {
        Mockito.when(valueDepot.getConfigStringValue(Mockito.eq(LIST_KEY), Mockito.any(), Mockito.any())).thenReturn(value);
    }

    private void setShowOnce(String value) {
        Mockito.when(valueDepot.getConfigStringValue(Mockito.eq(SHOW_ONCE_KEY), Mockito.any(), Mockito.any())).thenReturn(value);
    }

    private Map<String, String> params(String... keyValues) {
        Map<String, String> params = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            params.put(keyValues[i], keyValues[i + 1]);
        }
        return params;
    }

    private void assertRejected(ApiErrorCode errorCode, String command, String... keyValues) {
        ServerApiException e = Assert.assertThrows(ServerApiException.class,
                () -> accountManager.verifyTwoFactorAuthenticationForApi(command, params(keyValues)));
        Assert.assertEquals(errorCode, e.getErrorCode());
    }

    private void assertAccepted(String command, String... keyValues) {
        accountManager.verifyTwoFactorAuthenticationForApi(command, params(keyValues));
    }

    @Test
    public void listedApiNeedsValidCode() {
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "registerUserKeys");
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "registerUserKeys", "codefor2fa", "000000");
        assertAccepted("registerUserKeys", "codefor2fa", CODE);
        assertAccepted("listVirtualMachines");
    }

    @Test
    public void keySignedCallNeedsCode() {
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "registerUserKeys", "apikey", "key", "signature", "signature");
    }

    @Test
    public void codeIsAlwaysRemovedFromParams() {
        Map<String, String> params = params("CodeFor2FA", CODE, "id", "1");
        accountManager.verifyTwoFactorAuthenticationForApi("updateHostPassword", params);
        Assert.assertEquals(Map.of("id", "1"), params);

        setList("");
        params = params("codefor2fa", CODE);
        accountManager.verifyTwoFactorAuthenticationForApi("deployVirtualMachine", params);
        Assert.assertTrue(params.isEmpty());
    }

    @Test
    public void emptyListDisablesAllChecks() {
        setList("");
        assertAccepted("registerUserKeys");
        assertAccepted("setupUserTwoFactorAuthentication", "enable", "false");
        assertAccepted("updateConfiguration", "name", LIST_KEY);
        Assert.assertTrue(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
    }

    @Test
    public void callerWithout2faIsNotAffected() {
        caller.setUser2faEnabled(false);
        assertAccepted("registerUserKeys");
        Assert.assertTrue(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
    }

    @Test
    public void callerNotEnrolledIsRefused() {
        caller.setKeyFor2fa(null);
        assertRejected(ApiErrorCode.ACCOUNT_ERROR, "registerUserKeys", "codefor2fa", CODE);
    }

    @Test
    public void disabling2faNeedsCodeOnlyOnceVerified() {
        UserDetailVO detail = new UserDetailVO(USER_ID, UserDetailVO.Setup2FADetail, UserAccountVO.Setup2FAstatus.VERIFIED.name());
        Mockito.when(_userDetailsDao.findDetail(USER_ID, UserDetailVO.Setup2FADetail)).thenReturn(detail);
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "setupUserTwoFactorAuthentication", "enable", "false");
        assertAccepted("setupUserTwoFactorAuthentication", "enable", "true");

        detail.setValue(UserAccountVO.Setup2FAstatus.ENABLED.name());
        assertAccepted("setupUserTwoFactorAuthentication", "enable", "false");
    }

    @Test
    public void updateUserNeedsCodeOnlyForKeys() {
        assertAccepted("updateUser", "firstname", "name");
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "updateUser", "UserApiKey", "a", "usersecretkey", "b");
    }

    @Test
    public void changingTheSettingsNeedsCode() {
        ConfigurationVO config = Mockito.mock(ConfigurationVO.class);
        Mockito.when(config.getName()).thenReturn(LIST_KEY);
        Mockito.when(_configDao.findByName("USER.2fa.required.apis ")).thenReturn(config);
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "updateConfiguration", "name", "USER.2fa.required.apis ");
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "resetConfiguration", "name", SHOW_ONCE_KEY);
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "updateConfiguration", "name", "other", "NAME", LIST_KEY);
        assertAccepted("updateConfiguration", "name", "other");
    }

    @Test
    public void failedAttemptsAreLimited() {
        for (int i = 0; i < AccountManagerImpl.MAX_API_2FA_ATTEMPTS; i++) {
            assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "registerUserKeys", "codefor2fa", "000000");
        }
        assertRejected(ApiErrorCode.ACCOUNT_ERROR, "registerUserKeys", "codefor2fa", CODE);
    }

    @Test
    public void validCodeResetsFailedAttempts() {
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < AccountManagerImpl.MAX_API_2FA_ATTEMPTS - 1; i++) {
                assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "registerUserKeys", "codefor2fa", "000000");
            }
            assertAccepted("registerUserKeys", "codefor2fa", CODE);
        }
    }

    @Test
    public void secretKeyViewNeedsCode() {
        assertAccepted("listUserKeys");
        Assert.assertFalse(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "listUserKeys", "codefor2fa", "000000");
        assertRejected(ApiErrorCode.TWO_FACTOR_CODE_REQUIRED, "getUserKeys", "id", "uuid");
        assertAccepted("listUserKeys", "codefor2fa", CODE);
        Assert.assertTrue(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
    }

    @Test
    public void secretKeyShownOnceIsNeverReturnedAgain() {
        setShowOnce("true");
        UserVO owner = Mockito.mock(UserVO.class);
        Mockito.when(owner.getAccountId()).thenReturn(7L);
        AccountVO ownerAccount = Mockito.mock(AccountVO.class);
        Mockito.when(ownerAccount.getDomainId()).thenReturn(OWNER_DOMAIN_ID);
        Mockito.when(_userDao.findByUuid("uuid")).thenReturn(owner);
        Mockito.when(_accountDao.findById(7L)).thenReturn(ownerAccount);

        assertAccepted("getUserKeys", "id", "uuid");
        Assert.assertFalse(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
        assertAccepted("getUserKeys", "id", "uuid", "codefor2fa", CODE);
        Assert.assertFalse(accountManager.isSecretKeyViewAllowed(OWNER_DOMAIN_ID));
    }

    private ApiKeyPairResponse listKeyPair() {
        ApiKeyPair keyPair = Mockito.mock(ApiKeyPair.class);
        Mockito.when(keyPair.getDomainId()).thenReturn(OWNER_DOMAIN_ID);
        ApiKeyPairResponse response = new ApiKeyPairResponse();
        response.setSecretKey("secret");
        ListUserKeysCmd cmd = new ListUserKeysCmd();
        cmd._responseGenerator = Mockito.mock(ResponseGenerator.class);
        Mockito.when(cmd._responseGenerator.createKeyPairResponse(keyPair)).thenReturn(response);
        List<ApiKeyPairResponse> responses = new ArrayList<>();
        ReflectionTestUtils.invokeMethod(accountManager, "addKeypairResponse", keyPair, responses, cmd);
        return responses.get(0);
    }

    @Test
    public void listedKeyPairTellsWhetherSecretKeyIsViewable() {
        ApiKeyPairResponse response = listKeyPair();
        Assert.assertNull(response.getSecretKey());
        Assert.assertTrue(response.getSecretKeyViewable());

        assertAccepted("listUserKeys", "codefor2fa", CODE);
        response = listKeyPair();
        Assert.assertEquals("secret", response.getSecretKey());
        Assert.assertTrue(response.getSecretKeyViewable());

        setShowOnce("true");
        response = listKeyPair();
        Assert.assertNull(response.getSecretKey());
        Assert.assertFalse(response.getSecretKeyViewable());
    }

    @Test
    public void listIsEmptiedOnlyForExistingInstallations() {
        accountManager.disableUser2faRequiredApisForExistingInstallations();
        Mockito.verifyNoInteractions(_configDao);

        Mockito.when(configDepot.isNewConfig(AccountManagerImpl.user2faRequiredApis)).thenReturn(true);
        Mockito.when(_dcDao.listAll(Mockito.any())).thenReturn(Collections.emptyList());
        accountManager.disableUser2faRequiredApisForExistingInstallations();
        Mockito.verifyNoInteractions(_configDao);

        Mockito.when(_dcDao.listAll(Mockito.any())).thenReturn(List.of(Mockito.mock(DataCenterVO.class)));
        accountManager.disableUser2faRequiredApisForExistingInstallations();
        Mockito.verify(_configDao).update(LIST_KEY, "Hidden", "");
    }

    @Test
    public void unknownApisAreRejectedInTheSetting() {
        try (MockedStatic<ApiServer> apiServer = Mockito.mockStatic(ApiServer.class)) {
            apiServer.when(() -> ApiServer.isDispatchableApi("registeruserkeys")).thenReturn(true);
            AccountManagerImpl.validateUser2faRequiredApis(" registerUserKeys, ");
            AccountManagerImpl.validateUser2faRequiredApis("");
            Assert.assertThrows(InvalidParameterValueException.class,
                    () -> AccountManagerImpl.validateUser2faRequiredApis("registerUserKeys,login"));
        }
    }
}
