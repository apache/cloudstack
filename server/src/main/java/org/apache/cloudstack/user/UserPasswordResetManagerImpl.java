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
import com.cloud.utils.StringUtils;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.net.NetUtils;
import com.cloud.utils.server.ServerProperties;
import com.github.mustachejava.DefaultMustacheFactory;
import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheFactory;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.gui.theme.GuiThemeJoinVO;
import org.apache.cloudstack.gui.theme.dao.GuiThemeJoinDao;
import org.apache.cloudstack.resourcedetail.UserDetailVO;
import org.apache.cloudstack.resourcedetail.dao.UserDetailsDao;
import org.apache.cloudstack.utils.mailing.MailAddress;
import org.apache.cloudstack.utils.mailing.SMTPMailProperties;
import org.apache.cloudstack.utils.mailing.SMTPMailSender;

import javax.inject.Inject;
import javax.naming.ConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.apache.cloudstack.config.ApiServiceConfiguration.ManagementServerAddresses;
import static org.apache.cloudstack.resourcedetail.UserDetailVO.PasswordChangeRequired;
import static org.apache.cloudstack.resourcedetail.UserDetailVO.PasswordResetToken;
import static org.apache.cloudstack.resourcedetail.UserDetailVO.PasswordResetTokenExpiryDate;

public class UserPasswordResetManagerImpl extends ManagerBase implements UserPasswordResetManager, Configurable {

    @Inject
    private AccountManager accountManager;

    @Inject
    private UserDetailsDao userDetailsDao;

    @Inject
    private UserDao userDao;

    @Inject
    private GuiThemeJoinDao guiThemeJoinDao;

    private SMTPMailSender mailSender;

    public static ConfigKey<String> PasswordResetMailTemplate =
            new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED, String.class,
            "user.password.reset.mail.template", "Hello {{username}}!\n" +
            "You have requested to reset your password. Please click the following link to reset your password:\n" +
            "{{{resetLink}}}\n" +
            "If you did not request a password reset, please ignore this email.\n" +
            "\n" +
            "Regards,\n" +
            "The CloudStack Team",
            "Password reset mail template. This uses mustache template engine. Available " +
                    "variables are: username, firstName, lastName, resetLink, token",
            true,
            ConfigKey.Scope.Global);

    @Override
    public String getConfigComponentName() {
        return UserPasswordResetManagerImpl.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{
                UserPasswordResetEnabled,
                UserPasswordResetTtl,
                UserPasswordResetEmailSender,
                UserPasswordResetSMTPHost,
                UserPasswordResetSMTPPort,
                UserPasswordResetSMTPUseAuth,
                UserPasswordResetSMTPUseStartTLS,
                UserPasswordResetSMTPEnabledSecurityProtocols,
                UserPasswordResetSMTPUsername,
                UserPasswordResetSMTPPassword,
                UserPasswordResetDomainURL,
                PasswordResetMailTemplate
        };
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        String smtpHost = UserPasswordResetSMTPHost.value();
        Integer smtpPort = UserPasswordResetSMTPPort.value();
        Boolean useAuth = UserPasswordResetSMTPUseAuth.value();
        String username = UserPasswordResetSMTPUsername.value();
        String password = UserPasswordResetSMTPPassword.value();
        Boolean useStartTLS = UserPasswordResetSMTPUseStartTLS.value();
        String enabledSecurityProtocols = UserPasswordResetSMTPEnabledSecurityProtocols.value();

        if (!StringUtils.isEmpty(smtpHost) && smtpPort != null && smtpPort > 0) {
            String namespace = "password.reset.smtp";

            Map<String, String> configs = new HashMap<>();

            configs.put(getKey(namespace, SMTPMailSender.CONFIG_HOST), smtpHost);
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_PORT), smtpPort.toString());
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_USE_AUTH), useAuth.toString());
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_USERNAME), username);
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_PASSWORD), password);
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_USE_STARTTLS), useStartTLS.toString());
            configs.put(getKey(namespace, SMTPMailSender.CONFIG_ENABLED_SECURITY_PROTOCOLS), enabledSecurityProtocols);

            mailSender = new SMTPMailSender(configs, namespace);
        }
        return true;
    }

    private String getKey(String namespace, String config) {
        return String.format("%s.%s", namespace, config);
    }


    protected boolean validateExistingToken(UserAccount userAccount) {

        Map<String, String> details = userDetailsDao.listDetailsKeyPairs(userAccount.getId());

        String resetToken = details.get(PasswordResetToken);
        String resetTokenExpiryTimeString = details.getOrDefault(PasswordResetTokenExpiryDate, "0");


        if (StringUtils.isNotEmpty(resetToken) && StringUtils.isNotEmpty(resetTokenExpiryTimeString)) {
            final Date resetTokenExpiryTime = new Date(Long.parseLong(resetTokenExpiryTimeString));
            final Date currentTime = new Date();
            if (currentTime.after(resetTokenExpiryTime)) {
                return true;
            }
        } else if (StringUtils.isEmpty(resetToken)) {
            return true;
        }
        return false;
    }

    public void setResetTokenAndSend(UserAccount userAccount) {
        if (mailSender == null) {
            logger.debug("Failed to reset token and send email. SMTP mail sender is not configured.");
            throw new ServerApiException(ApiErrorCode.INTERNAL_ERROR,
                    "Failed to reset token and send email. SMTP mail sender is not configured");
        }

        if (!validateExistingToken(userAccount)) {
            logger.debug(String.format(
                    "Failed to reset token and send email. Password reset token is already set for user %s in " +
                            "domain id: %s with account %s and email %s",
                    userAccount.getUsername(), userAccount.getDomainId(),
                    userAccount.getAccountName(), userAccount.getEmail()));
            return;
        }

        final String resetToken = UUID.randomUUID().toString();
        final Date resetTokenExpiryTime = new Date(System.currentTimeMillis() + UserPasswordResetTtl.value() * 60 * 1000);

        userDetailsDao.addDetail(userAccount.getId(), PasswordResetToken, resetToken, false);
        userDetailsDao.addDetail(userAccount.getId(), PasswordResetTokenExpiryDate, String.valueOf(resetTokenExpiryTime.getTime()), false);

        final String email = userAccount.getEmail();
        final String username = userAccount.getUsername();
        final String subject = "Password Reset Request";

        String requestAuthority = CallContext.current().getRequestAuthority();
        String resetLinkDomain = getResetLinkDomain(requestAuthority);
        String formattedResetLinkDomain = formatResetLinkDomain(resetLinkDomain);
        String resetLink = String.format("%s/client/#/user/resetPassword?username=%s&token=%s",
                formattedResetLinkDomain, username, resetToken);
        String content = getMessageBody(userAccount, resetToken, resetLink);

        SMTPMailProperties mailProperties = new SMTPMailProperties();

        mailProperties.setSender(new MailAddress(UserPasswordResetEmailSender.value()));
        mailProperties.setSubject(subject);
        mailProperties.setContent(content);
        mailProperties.setContentType("text/html; charset=utf-8");

        Set<MailAddress> addresses = new HashSet<>();

        addresses.add(new MailAddress(email));

        mailProperties.setRecipients(addresses);

        mailSender.sendMail(mailProperties);
        logger.debug("User password reset email for user {} account id: {} domain id: {} sent to {} with token expiry at {}",
                userAccount, userAccount.getAccountId(), userAccount.getDomainId(), email, resetTokenExpiryTime);
    }

    private String getResetLinkDomain(String requestAuthority) {
        return getResetLinkDomain(requestAuthority, UserPasswordResetDomainURL.value());
    }

    protected String getResetLinkDomain(String requestAuthority, String configurationDomain) {
        String validAuthority = sanitizeRequestAuthority(requestAuthority);

        if (validAuthority != null) {
            Pair<String, String> hostAndPort = parseAuthority(validAuthority);
            String requestHost = hostAndPort.first();
            logger.debug("Searching for GUI theme with common name that matches the request's domain: [{}]", requestHost);
            List<GuiThemeJoinVO> guiThemes = guiThemeJoinDao.listNonRemovedGuiThemesByCommonName(requestHost).stream()
                    .filter(guiTheme -> StringUtils.isNotBlank(guiTheme.getCommonNames()))
                    .collect(Collectors.toList());

            if (!guiThemes.isEmpty()) {
                logger.debug("Found a GUI theme that matches domain {}; using its domain for password reset link.", validAuthority);
                return getThemeCommonNameWithRequestPort(guiThemes, hostAndPort, validAuthority);
            } else {
                logger.debug("No GUI theme was found with a common name that matches the request's domain.");
            }
        }

        if (StringUtils.isNotBlank(configurationDomain)) {
            logger.debug("Defaulting reset link's domain to the [{}] configuration value: [{}].", UserPasswordResetDomainURL.key(), configurationDomain);
            return configurationDomain;
        }

        logger.debug("Using the first address in the [{}] configuration for the reset password email domain because the [{}] configuration is not defined.", ManagementServerAddresses.key(), UserPasswordResetDomainURL.key());
        return appendServerPortIfMissing(ManagementServerAddresses.value().split(",")[0].trim());
    }

    protected String getThemeCommonNameWithRequestPort(List<GuiThemeJoinVO> guiThemes, Pair<String, String> requestHostAndPort, String validAuthority) {
        String requestHost = requestHostAndPort.first();
        String port = requestHostAndPort.second() == null ? "" : ":" + requestHostAndPort.second();

        for (GuiThemeJoinVO guiTheme : guiThemes) {
            for (String commonName : guiTheme.getCommonNames().split(",")) {
                if (commonName.trim().equalsIgnoreCase(requestHost)) {
                    return commonName.trim() + port;
                }
            }
        }

        return validAuthority;
    }

    protected String sanitizeRequestAuthority(String authority) {
        if (StringUtils.isBlank(authority)) {
            return null;
        }

        Pair<String, String> hostAndPort = parseAuthority(authority);
        String host = hostAndPort.first();
        String port = hostAndPort.second();

        boolean isValidHost = authority.startsWith("[") ? NetUtils.isValidIp6(host) : NetUtils.verifyDomainName(host);
        boolean isValidPort = port == null || NetUtils.isValidPort(port);

        if (!isValidHost || !isValidPort) {
            return null;
        }

        return authority;
    }

    protected Pair<String, String> parseAuthority(String authority) {
        if (authority.startsWith("[")) {
            int closingBracketIndex = authority.indexOf(']');
            if (closingBracketIndex <= 0) {
                return new Pair<>(authority, null);
            }

            String host = authority.substring(1, closingBracketIndex);
            String remainder = authority.substring(closingBracketIndex + 1);

            if (remainder.isEmpty()) {
                return new Pair<>(host, null);
            }

            return remainder.startsWith(":") ? new Pair<>(host, remainder.substring(1)) : new Pair<>(authority, null);
        }

        int firstColon = authority.indexOf(':');
        if (firstColon > 0 && firstColon == authority.lastIndexOf(':')) {
            String host = authority.substring(0, firstColon);
            String port = authority.substring(firstColon + 1);

            return new Pair<>(host, port);
        }

        return new Pair<>(authority, null);
    }

    protected String appendServerPortIfMissing(String address) {
        int port = ServerProperties.isHttpsEnabled() ? ServerProperties.getHttpsPort() : ServerProperties.getHttpPort();

        if (address.startsWith("[")) {
            return address.contains("]:") ? address : address + ":" + port;
        }

        int colons = address.length() - address.replace(":", "").length();
        if (colons == 1) {
            return address;
        }

        if (colons > 1) {
            return "[" + address + "]:" + port;
        }

        return address + ":" + port;
    }

    protected String formatResetLinkDomain(String resetLinkDomain) {
        if (!resetLinkDomain.startsWith("http://") && !resetLinkDomain.startsWith("https://")) {
            String protocol = ServerProperties.isHttpsEnabled() ? "https" : "http";
            resetLinkDomain = protocol + "://" + resetLinkDomain;
        }

        return resetLinkDomain.replaceAll("/+$", "");
    }

    @Override
    public boolean validateAndResetPassword(UserAccount user, String token, String password) {
        UserDetailVO resetTokenDetail = userDetailsDao.findDetail(user.getId(), PasswordResetToken);
        UserDetailVO resetTokenExpiryDate = userDetailsDao.findDetail(user.getId(), PasswordResetTokenExpiryDate);

        if (resetTokenDetail == null || resetTokenExpiryDate == null) {
            logger.debug("Failed to reset password. No reset token found for user {} account" +
                    " id: {} domain id: {}", user, user.getAccountId(), user.getDomainId());
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, String.format("No reset token found for user %s", user.getUsername()));
        }

        Date resetTokenExpiryTime = new Date(Long.parseLong(resetTokenExpiryDate.getValue()));

        Date now = new Date();
        String resetToken = resetTokenDetail.getValue();
        if (StringUtils.isEmpty(resetToken)) {
            logger.debug("Failed to reset password. No reset token found for user {} account" +
                    " id: {} domain id: {}", user, user.getAccountId(), user.getDomainId());
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, String.format("No reset token found for user %s", user.getUsername()));
        }
        if (!resetToken.equals(token)) {
            logger.debug("Failed to reset password. Invalid reset token for user {} " +
                    "account id: {} domain id: {}", user, user.getAccountId(), user.getDomainId());
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, String.format("Invalid reset token for user %s", user.getUsername()));
        }
        if (now.after(resetTokenExpiryTime)) {
            logger.debug("Failed to reset password. Reset token has expired for user {} " +
                    "account id: {} domain id: {}", user, user.getAccountId(), user.getDomainId());
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, String.format("Reset token has expired for user %s", user.getUsername()));
        }

        resetPassword(user, password);
        logger.debug("Password reset successful for user {} account id: {} domain id: {}", user, user.getAccountId(), user.getDomainId());
        return true;
    }


    void resetPassword(UserAccount userAccount, String password) {
        UserVO user = userDao.getUser(userAccount.getId());

        accountManager.validateUserPasswordAndUpdateIfNeeded(password, user, "", true);

        userDetailsDao.removeDetail(userAccount.getId(), PasswordResetToken);
        userDetailsDao.removeDetail(userAccount.getId(), PasswordResetTokenExpiryDate);
        // remove password change required if user reset password
        userDetailsDao.removeDetail(userAccount.getId(), PasswordChangeRequired);

        userDao.persist(user);
    }

    String getMessageBody(UserAccount userAccount, String token, String resetLink) {
        MustacheFactory mf = new DefaultMustacheFactory();
        Mustache mustache = mf.compile(new StringReader(PasswordResetMailTemplate.value()), "password.reset.mail");
        StringWriter writer = new StringWriter();

        PasswordResetMail values = new PasswordResetMail(userAccount.getUsername(), userAccount.getFirstname(), userAccount.getLastname(), resetLink, token);

        try {
            mustache.execute(writer, values).flush();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return writer.toString();

    }

    static class PasswordResetMail {
        private String username;
        private String firstName;
        private String lastName;
        private String resetLink;
        private String token;


        public PasswordResetMail(String username, String firstName, String lastName, String resetLink, String token) {
            this.username = username;
            this.firstName = firstName;
            this.lastName = lastName;
            this.resetLink = resetLink;
            this.token = token;
        }

        public String getUsername() {
            return username;
        }

        public String getFirstName() {
            return firstName;
        }

        public String getLastName() {
            return lastName;
        }

        public String getResetLink() {
            return resetLink;
        }

        public String getToken() {
            return token;
        }
    }
}
