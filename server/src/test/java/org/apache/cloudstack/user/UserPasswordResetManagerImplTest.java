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
package org.apache.cloudstack.user;

import com.cloud.user.AccountManager;
import com.cloud.user.UserAccount;
import com.cloud.user.UserVO;
import com.cloud.user.dao.UserDao;
import com.cloud.utils.Pair;
import com.cloud.utils.server.ServerProperties;

import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.gui.theme.GuiThemeJoinVO;
import org.apache.cloudstack.gui.theme.dao.GuiThemeJoinDao;
import org.apache.cloudstack.resourcedetail.UserDetailVO;
import org.apache.cloudstack.resourcedetail.dao.UserDetailsDao;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.apache.cloudstack.config.ApiServiceConfiguration.ManagementServerAddresses;
import static org.apache.cloudstack.resourcedetail.UserDetailVO.PasswordResetToken;
import static org.apache.cloudstack.resourcedetail.UserDetailVO.PasswordResetTokenExpiryDate;

@RunWith(MockitoJUnitRunner.class)
public class UserPasswordResetManagerImplTest {
    @Spy
    @InjectMocks
    UserPasswordResetManagerImpl passwordReset;

    @Mock
    private UserDetailsDao userDetailsDao;

    @Mock
    AccountManager accountManager;

    @Mock
    UserDao userDao;

    @Mock
    GuiThemeJoinDao guiThemeJoinDao;

    @Test
    public void getResetLinkDomainTestThemeMatchShouldOverrideConfiguredDomain() {
        String themeDomain = "portal.example.test";
        String configuredUrl = "https://portal.example.test:9443/client";
        GuiThemeJoinVO guiTheme = mockThemeWithCommonNames(themeDomain);
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName(themeDomain)).thenReturn(Collections.singletonList(guiTheme));

        String resetLinkDomain = passwordReset.getResetLinkDomain(themeDomain, configuredUrl);

        Assert.assertEquals(themeDomain, resetLinkDomain);
    }

    @Test
    public void getResetLinkDomainTestNoThemeMatchShouldReturnConfiguredDomain() {
        String configuredUrl = "https://portal.example.test:9443/client";
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("unconfigured.example")).thenReturn(Collections.emptyList());

        String resetLinkDomain = passwordReset.getResetLinkDomain("unconfigured.example", configuredUrl);

        Assert.assertEquals(configuredUrl, resetLinkDomain);
    }

    @Test
    public void getResetLinkDomainTestPortShouldBeKeptButNotUsedInThemeLookup() {
        GuiThemeJoinVO guiTheme = mockThemeWithCommonNames("portal.example.test");
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("portal.example.test")).thenReturn(Collections.singletonList(guiTheme));

        String resetLinkDomain = passwordReset.getResetLinkDomain("portal.example.test:8443", null);

        Assert.assertEquals("portal.example.test:8443", resetLinkDomain);
        Mockito.verify(guiThemeJoinDao).listNonRemovedGuiThemesByCommonName("portal.example.test");
    }

    @Test
    public void getResetLinkDomainTestExactNameShouldReturnThemeCommonName() {
        GuiThemeJoinVO guiTheme = mockThemeWithCommonNames("other.example.test,Portal.Example.Test");
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("portal.example.test")).thenReturn(Collections.singletonList(guiTheme));

        Assert.assertEquals("Portal.Example.Test:8443", passwordReset.getResetLinkDomain("portal.example.test:8443", null));
        Assert.assertEquals("Portal.Example.Test", passwordReset.getResetLinkDomain("portal.example.test", null));
    }

    @Test
    public void getResetLinkDomainTestWildcardNameShouldReturnRequestAuthority() {
        GuiThemeJoinVO guiTheme = mockThemeWithCommonNames("*.example.test");
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("a.example.test")).thenReturn(Collections.singletonList(guiTheme));

        Assert.assertEquals("a.example.test:8443", passwordReset.getResetLinkDomain("a.example.test:8443", null));
    }

    @Test
    public void getResetLinkDomainTestThemesWithoutNamesShouldReturnConfiguredDomain() {
        String configuredUrl = "https://portal.example.test:9443";
        GuiThemeJoinVO themeWithNullCommonNames = mockThemeWithCommonNames(null);
        GuiThemeJoinVO themeWithBlankCommonNames = mockThemeWithCommonNames("");
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("evil.example.test"))
                .thenReturn(Arrays.asList(themeWithNullCommonNames, themeWithBlankCommonNames));

        Assert.assertEquals(configuredUrl, passwordReset.getResetLinkDomain("evil.example.test:8443", configuredUrl));
    }

    @Test
    public void getResetLinkDomainTestExactNameInLaterThemeShouldReturnThemeCommonName() {
        GuiThemeJoinVO wildcardTheme = mockThemeWithCommonNames("*.example.test");
        GuiThemeJoinVO exactTheme = mockThemeWithCommonNames("other.example.test,Portal.Example.Test");
        Mockito.when(guiThemeJoinDao.listNonRemovedGuiThemesByCommonName("portal.example.test"))
                .thenReturn(Arrays.asList(wildcardTheme, exactTheme));

        Assert.assertEquals("Portal.Example.Test:8443", passwordReset.getResetLinkDomain("portal.example.test:8443", null));
    }

    @Test
    public void getResetLinkDomainTestBareIPv6ShouldReturnConfiguredDomain() {
        String configuredUrl = "https://portal.example.test:9443";

        Assert.assertNull(passwordReset.sanitizeRequestAuthority("2001:db8::1"));
        Assert.assertEquals(configuredUrl, passwordReset.getResetLinkDomain("2001:db8::1", configuredUrl));
        Mockito.verifyNoInteractions(guiThemeJoinDao);
    }

    @Test
    public void getResetLinkDomainTestInvalidAuthorityShouldReturnConfiguredDomain() {
        String configuredUrl = "https://portal.example.test:9443";
        String[] invalidAuthorities = {"portal.example.test:80@evil.com", "evil.com/.example.test", "portal.example.test:abc",
                "portal.example.test:65536", "portal.example.test:", "portal example.test",
                "user@portal.example.test", "portal.example.test:8443:1", "[::1", "[::1]x", ":8080"};

        for (String authority : invalidAuthorities) {
            Assert.assertEquals(authority, configuredUrl, passwordReset.getResetLinkDomain(authority, configuredUrl));
        }

        Mockito.verifyNoInteractions(guiThemeJoinDao);
    }

    @Test
    public void sanitizeRequestAuthorityTestShouldReturnValidAuthorityOrNull() {
        Assert.assertEquals("portal.example.test", passwordReset.sanitizeRequestAuthority("portal.example.test"));
        Assert.assertEquals("portal.example.test:8443", passwordReset.sanitizeRequestAuthority("portal.example.test:8443"));
        Assert.assertEquals("10.0.0.1:8080", passwordReset.sanitizeRequestAuthority("10.0.0.1:8080"));
        Assert.assertEquals("[::1]:8080", passwordReset.sanitizeRequestAuthority("[::1]:8080"));
        Assert.assertEquals("[::1]", passwordReset.sanitizeRequestAuthority("[::1]"));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority(null));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority(""));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority("a@b"));
    }

    @Test
    public void sanitizeRequestAuthorityTestHostAndPortEdgeCases() {
        Assert.assertEquals("Portal.Example.Test", passwordReset.sanitizeRequestAuthority("Portal.Example.Test"));
        Assert.assertEquals("portal.example.test:65535", passwordReset.sanitizeRequestAuthority("portal.example.test:65535"));
        Assert.assertEquals("portal.example.test:0", passwordReset.sanitizeRequestAuthority("portal.example.test:0"));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority("portal.example.test."));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority("-portal.example.test"));
        Assert.assertNull(passwordReset.sanitizeRequestAuthority("portal.example.test:65536"));
    }

    @Test
    public void parseAuthorityTestShouldSplitHostAndPort() {
        assertHostAndPort("portal.example.test", null, passwordReset.parseAuthority("portal.example.test"));
        assertHostAndPort("portal.example.test", "8443", passwordReset.parseAuthority("portal.example.test:8443"));
        assertHostAndPort("portal.example.test", "", passwordReset.parseAuthority("portal.example.test:"));
        assertHostAndPort("10.0.0.1", "8080", passwordReset.parseAuthority("10.0.0.1:8080"));
        assertHostAndPort("::1", "8080", passwordReset.parseAuthority("[::1]:8080"));
        assertHostAndPort("::1", null, passwordReset.parseAuthority("[::1]"));
        assertHostAndPort("[::1", null, passwordReset.parseAuthority("[::1"));
        assertHostAndPort("[::1]x", null, passwordReset.parseAuthority("[::1]x"));
        assertHostAndPort("a:b:c", null, passwordReset.parseAuthority("a:b:c"));
        assertHostAndPort(":8080", null, passwordReset.parseAuthority(":8080"));
    }

    @Test
    public void appendServerPortIfMissingTestHttpsDisabledShouldAppendHttpPort() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(false, 8080)) {
            Assert.assertEquals("mgmt.example.test:8080", passwordReset.appendServerPortIfMissing("mgmt.example.test"));
            Assert.assertEquals("10.0.0.5:8080", passwordReset.appendServerPortIfMissing("10.0.0.5"));
            Assert.assertEquals("mgmt.example.test:9090", passwordReset.appendServerPortIfMissing("mgmt.example.test:9090"));
            Assert.assertEquals("10.0.0.5:9090", passwordReset.appendServerPortIfMissing("10.0.0.5:9090"));
            Assert.assertEquals("[::1]:8080", passwordReset.appendServerPortIfMissing("[::1]"));
            Assert.assertEquals("[::1]:9090", passwordReset.appendServerPortIfMissing("[::1]:9090"));
            Assert.assertEquals("[2001:db8::1]:8080", passwordReset.appendServerPortIfMissing("2001:db8::1"));
        }
    }

    @Test
    public void appendServerPortIfMissingTestHttpsEnabledShouldAppendHttpsPort() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(true, 8443)) {
            Assert.assertEquals("mgmt.example.test:8443", passwordReset.appendServerPortIfMissing("mgmt.example.test"));
            Assert.assertEquals("[2001:db8::1]:8443", passwordReset.appendServerPortIfMissing("2001:db8::1"));
        }
    }

    @Test
    public void getResetLinkDomainTestNoThemeNorConfigShouldReturnManagementAddressWithPort() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(false, 8080)) {
            Assert.assertEquals(ManagementServerAddresses.value().split(",")[0].trim() + ":8080", passwordReset.getResetLinkDomain(null, ""));
        }
    }

    @Test
    public void formatResetLinkDomainTestHttpsDisabledShouldAddHttpScheme() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(false, 8080)) {
            Assert.assertEquals("http://portal.example.test:8080", passwordReset.formatResetLinkDomain("portal.example.test:8080"));
        }
    }

    @Test
    public void formatResetLinkDomainTestHostnameStartingWithHttpShouldAddScheme() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(false, 8080)) {
            Assert.assertEquals("http://httpd.example.com", passwordReset.formatResetLinkDomain("httpd.example.com"));
            Assert.assertEquals("http://httpd.example.com:8080", passwordReset.formatResetLinkDomain("httpd.example.com:8080"));
        }
    }

    @Test
    public void formatResetLinkDomainTestHttpsEnabledShouldAddHttpsScheme() {
        try (MockedStatic<ServerProperties> ignored = mockServerProperties(true, 8443)) {
            Assert.assertEquals("https://portal.example.test:8443", passwordReset.formatResetLinkDomain("portal.example.test:8443"));
        }
    }

    @Test
    public void formatResetLinkDomainTestShouldKeepSchemeAndTrimTrailingSlashes() {
        Assert.assertEquals("https://portal.example.test:9443", passwordReset.formatResetLinkDomain("https://portal.example.test:9443/"));
        Assert.assertEquals("http://portal.example.test", passwordReset.formatResetLinkDomain("http://portal.example.test///"));
    }

    @Test
    public void testGetMessageBody() {
        ConfigKey<String> passwordResetMailTemplate = Mockito.mock(ConfigKey.class);
        UserPasswordResetManagerImpl.PasswordResetMailTemplate = passwordResetMailTemplate;
        Mockito.when(passwordResetMailTemplate.value()).thenReturn("Hello {{username}}!\n" +
                "You have requested to reset your password. Please click the following link to reset your password:\n" +
                "{{{resetLink}}}\n" +
                "If you did not request a password reset, please ignore this email.\n" +
                "\n" +
                "Regards,\n" +
                "The CloudStack Team");

        UserAccount userAccount = Mockito.mock(UserAccount.class);
        Mockito.when(userAccount.getUsername()).thenReturn("test_user");

        String messageBody = passwordReset.getMessageBody(userAccount, "reset_token", "reset_link");
        String expectedMessageBody = "Hello test_user!\n" +
                "You have requested to reset your password. Please click the following link to reset your password:\n" +
                "reset_link\n" +
                "If you did not request a password reset, please ignore this email.\n" +
                "\n" +
                "Regards,\n" +
                "The CloudStack Team";
        Assert.assertEquals("Message body doesn't match", expectedMessageBody, messageBody);
    }

    @Test
    public void testValidateAndResetPassword() {
        UserAccount userAccount = Mockito.mock(UserAccount.class);
        Mockito.when(userAccount.getId()).thenReturn(1L);
        Mockito.when(userAccount.getUsername()).thenReturn("test_user");

        Mockito.doNothing().when(passwordReset).resetPassword(userAccount, "new_password");

        UserDetailVO resetTokenDetail = Mockito.mock(UserDetailVO.class);
        UserDetailVO resetTokenExpiryDate = Mockito.mock(UserDetailVO.class);
        Mockito.when(userDetailsDao.findDetail(1L, PasswordResetToken)).thenReturn(resetTokenDetail);
        Mockito.when(userDetailsDao.findDetail(1L, PasswordResetTokenExpiryDate)).thenReturn(resetTokenExpiryDate);
        Mockito.when(resetTokenExpiryDate.getValue()).thenReturn(String.valueOf(System.currentTimeMillis() - 5 * 60 * 1000));

        try {
            passwordReset.validateAndResetPassword(userAccount, "reset_token", "new_password");
            Assert.fail("Should have thrown exception");
        } catch (ServerApiException e) {
            Assert.assertEquals("No reset token found for user test_user", e.getMessage());
        }

        Mockito.when(resetTokenDetail.getValue()).thenReturn("reset_token_XXX");

        try {
            passwordReset.validateAndResetPassword(userAccount, "reset_token", "new_password");
            Assert.fail("Should have thrown exception");
        } catch (ServerApiException e) {
            Assert.assertEquals("Invalid reset token for user test_user", e.getMessage());
        }

        Mockito.when(resetTokenDetail.getValue()).thenReturn("reset_token");

        try {
            passwordReset.validateAndResetPassword(userAccount, "reset_token", "new_password");
            Assert.fail("Should have thrown exception");
        } catch (ServerApiException e) {
            Assert.assertEquals("Reset token has expired for user test_user", e.getMessage());
        }

        Mockito.when(resetTokenExpiryDate.getValue()).thenReturn(String.valueOf(System.currentTimeMillis() + 5 * 60 * 1000));

        Assert.assertTrue(passwordReset.validateAndResetPassword(userAccount, "reset_token", "new_password"));
        Mockito.verify(passwordReset, Mockito.times(1)).resetPassword(userAccount, "new_password");
    }

    @Test
    public void testValidateExistingTokenFirstRequest() {
        UserAccount userAccount = Mockito.mock(UserAccount.class);
        Mockito.when(userAccount.getId()).thenReturn(1L);
        Mockito.when(userDetailsDao.listDetailsKeyPairs(1L)).thenReturn(Collections.emptyMap());

        Assert.assertTrue(passwordReset.validateExistingToken(userAccount));
    }

    @Test
    public void testValidateExistingTokenSecondRequestExpired() {
        UserAccount userAccount = Mockito.mock(UserAccount.class);
        Mockito.when(userAccount.getId()).thenReturn(1L);
        Mockito.when(userDetailsDao.listDetailsKeyPairs(1L)).thenReturn(Map.of(
                PasswordResetToken, "reset_token",
                PasswordResetTokenExpiryDate, String.valueOf(System.currentTimeMillis() - 5 * 60 * 1000)));

        Assert.assertTrue(passwordReset.validateExistingToken(userAccount));
    }


    @Test
    public void testValidateExistingTokenSecondRequestUnexpired() {
        UserAccount userAccount = Mockito.mock(UserAccount.class);
        Mockito.when(userAccount.getId()).thenReturn(1L);
        Mockito.when(userDetailsDao.listDetailsKeyPairs(1L)).thenReturn(Map.of(
                PasswordResetToken, "reset_token",
                PasswordResetTokenExpiryDate, String.valueOf(System.currentTimeMillis() + 5 * 60 * 1000)));

        Assert.assertFalse(passwordReset.validateExistingToken(userAccount));
    }

    @Test
    public void testResetPassword() {
        UserAccount userAccount = Mockito.mock(UserAccount.class);
        UserVO userVO = Mockito.mock(UserVO.class);
        long userId = 1L;
        String newPassword = "newPassword";
        Mockito.when(userAccount.getId()).thenReturn(userId);
        Mockito.when(userDao.getUser(userId)).thenReturn(userVO);
        passwordReset.resetPassword(userAccount, newPassword);
        Mockito.verify(userDao).getUser(userId);
        Mockito.verify(accountManager).validateUserPasswordAndUpdateIfNeeded(newPassword, userVO, "", true);
        Mockito.verify(userDetailsDao).removeDetail(userId, PasswordResetToken);
        Mockito.verify(userDetailsDao).removeDetail(userId, PasswordResetTokenExpiryDate);
        Mockito.verify(userDetailsDao).removeDetail(userId, UserDetailVO.PasswordChangeRequired);
        Mockito.verify(userDao).persist(userVO);
    }

    private GuiThemeJoinVO mockThemeWithCommonNames(String commonNames) {
        GuiThemeJoinVO guiTheme = Mockito.mock(GuiThemeJoinVO.class);
        Mockito.when(guiTheme.getCommonNames()).thenReturn(commonNames);
        return guiTheme;
    }

    private void assertHostAndPort(String expectedHost, String expectedPort, Pair<String, String> hostAndPort) {
        Assert.assertEquals(expectedHost, hostAndPort.first());
        Assert.assertEquals(expectedPort, hostAndPort.second());
    }

    private MockedStatic<ServerProperties> mockServerProperties(boolean httpsEnabled, int port) {
        MockedStatic<ServerProperties> serverProperties = Mockito.mockStatic(ServerProperties.class, Mockito.withSettings().strictness(Strictness.LENIENT));
        serverProperties.when(ServerProperties::isHttpsEnabled).thenReturn(httpsEnabled);
        if (httpsEnabled) {
            serverProperties.when(ServerProperties::getHttpsPort).thenReturn(port);
        } else {
            serverProperties.when(ServerProperties::getHttpPort).thenReturn(port);
        }
        return serverProperties;
    }
}
