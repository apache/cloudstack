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

package com.cloud.utils.ssh;

import com.trilead.ssh2.ChannelCondition;
import com.trilead.ssh2.Session;
import org.apache.cloudstack.utils.security.KeyStoreUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public class SSHCmdHelper {
    protected static Logger LOGGER = LogManager.getLogger(SSHCmdHelper.class);
    private static final int DEFAULT_CONNECT_TIMEOUT = 180000;
    private static final int DEFAULT_KEX_TIMEOUT = 60000;
    private static final String MASK = "******";

    public static class SSHCmdResult {
        private int returnCode = -1;
        private String stdOut;
        private String stdErr;

        public SSHCmdResult(final int returnCode, final String stdOut, final String stdErr) {
            this.returnCode = returnCode;
            this.stdOut = stdOut;
            this.stdErr = stdErr;
        }

        @Override
        public String toString() {
            return String.format("SSH cmd result: return code=%d, stdout=%s, stderr=%s",
                    getReturnCode(), getStdOut().split("-----BEGIN")[0], getStdErr());
        }

        public boolean isSuccess() {
            return returnCode == 0;
        }

        public int getReturnCode() {
            return returnCode;
        }

        public void setReturnCode(int returnCode) {
            this.returnCode = returnCode;
        }

        public String getStdOut() {
            return stdOut;
        }

        public String getStdErr() {
            return stdErr;
        }
    }

    public static com.trilead.ssh2.Connection acquireAuthorizedConnection(String ip, String username, String password) {
        return acquireAuthorizedConnection(ip, 22, username, password);
    }

    public static com.trilead.ssh2.Connection acquireAuthorizedConnection(String ip, int port, String username, String password) {
        return acquireAuthorizedConnection(ip, port, username, password, null);
    }

    public static boolean acquireAuthorizedConnectionWithPublicKey(final com.trilead.ssh2.Connection sshConnection, final String username, final String privateKey) {
        if (StringUtils.isNotBlank(privateKey)) {
            try {
                if (!sshConnection.authenticateWithPublicKey(username, privateKey.toCharArray(), null)) {
                    LOGGER.warn("Failed to authenticate with SSH key");
                    return false;
                }
                return true;
            } catch (IOException e) {
                LOGGER.warn("An exception occurred when authenticate with SSH key");
                return false;
            }
        }
        return false;
    }

    public static com.trilead.ssh2.Connection acquireAuthorizedConnection(String ip, int port, String username, String password, String privateKey) {
        com.trilead.ssh2.Connection sshConnection = new com.trilead.ssh2.Connection(ip, port);
        try {
            sshConnection.connect(null, DEFAULT_CONNECT_TIMEOUT, DEFAULT_KEX_TIMEOUT);
            if (acquireAuthorizedConnectionWithPublicKey(sshConnection, username, privateKey)) {
                return sshConnection;
            };
            sshConnection = new com.trilead.ssh2.Connection(ip, port);
            sshConnection.connect(null, DEFAULT_CONNECT_TIMEOUT, DEFAULT_KEX_TIMEOUT);
            if (!sshConnection.authenticateWithPassword(username, password)) {
                String[] methods = sshConnection.getRemainingAuthMethods(username);
                StringBuffer mStr = new StringBuffer();
                for (int i = 0; i < methods.length; i++) {
                    mStr.append(methods[i]);
                }
                LOGGER.warn("SSH authorizes failed, support authorized methods are " + mStr);
                return null;
            }
            return sshConnection;
        } catch (IOException e) {
            LOGGER.warn("Get SSH connection failed", e);
            return null;
        }
    }

    public static void releaseSshConnection(com.trilead.ssh2.Connection sshConnection) {
        if (sshConnection != null) {
            sshConnection.close();
        }
    }

    public static boolean sshExecuteCmd(com.trilead.ssh2.Connection sshConnection, String cmd, int nTimes) {
        for (int i = 0; i < nTimes; i++) {
            try {
                final SSHCmdResult result = sshExecuteCmdOneShot(sshConnection, cmd);
                if (result.isSuccess()) {
                    return true;
                }
            } catch (SshException ignored) {
                continue;
            }
        }
        return false;
    }

    public static SSHCmdResult sshExecuteCmdWithResult(com.trilead.ssh2.Connection sshConnection, String cmd, int nTimes) {
        return sshExecuteCmdWithResult(sshConnection, cmd, Collections.emptyList(), nTimes);
    }

    public static SSHCmdResult sshExecuteCmdWithResult(com.trilead.ssh2.Connection sshConnection, String cmd, List<String> sensitiveValues, int nTimes) {
        for (int i = 0; i < nTimes; i++) {
            try {
                final SSHCmdResult result = sshExecuteCmdOneShot(sshConnection, cmd, sensitiveValues);
                if (result.isSuccess()) {
                    return result;
                }
            } catch (SshException ignored) {
                continue;
            }
        }
        return new SSHCmdResult(-1, null, null);
    }

    public static boolean sshExecuteCmd(com.trilead.ssh2.Connection sshConnection, String cmd) {
        return sshExecuteCmd(sshConnection, cmd, 3);
    }

    public static SSHCmdResult sshExecuteCmdWithResult(com.trilead.ssh2.Connection sshConnection, String cmd) {
        return sshExecuteCmdWithResult(sshConnection, cmd, 3);
    }

    /**
     * Executes {@code cmd} up to three times, like {@link #sshExecuteCmdWithResult(com.trilead.ssh2.Connection, String)},
     * but replaces every occurrence of the given {@code sensitiveValues} (passwords, private keys, ...) when the
     * command or its output is logged.
     */
    public static SSHCmdResult sshExecuteCmdWithResult(com.trilead.ssh2.Connection sshConnection, String cmd, List<String> sensitiveValues) {
        return sshExecuteCmdWithResult(sshConnection, cmd, sensitiveValues, 3);
    }

    public static SSHCmdResult sshExecuteCmdOneShot(com.trilead.ssh2.Connection sshConnection, String cmd) throws SshException {
        return sshExecuteCmdOneShot(sshConnection, cmd, Collections.emptyList());
    }

    /**
     * Masks the {@code sensitiveValues} in {@code text}, so that it can be logged.
     */
    protected static String maskSensitiveValues(String text, List<String> sensitiveValues) {
        if (text == null || sensitiveValues == null) {
            return text;
        }
        String masked = text;
        for (String value : sensitiveValues) {
            if (StringUtils.isNotEmpty(value)) {
                masked = masked.replace(value, MASK);
            }
        }
        return masked;
    }

    /**
     * Returns the part of {@code cmd} that may be logged: the {@code sensitiveValues} are masked and everything from the
     * keystore file name on (certificates and keys passed to the keystore scripts) is left out.
     */
    protected static String getCmdForLogging(String cmd, List<String> sensitiveValues) {
        return maskSensitiveValues(cmd, sensitiveValues).split(Pattern.quote(KeyStoreUtils.KS_FILENAME))[0];
    }

    public static SSHCmdResult sshExecuteCmdOneShot(com.trilead.ssh2.Connection sshConnection, String cmd, List<String> sensitiveValues) throws SshException {
        final String cmdForLogging = getCmdForLogging(cmd, sensitiveValues);
        LOGGER.debug("Executing cmd: {}", cmdForLogging);
        Session sshSession = null;
        try {
            sshSession = sshConnection.openSession();
            // There is a bug in Trilead library, wait a second before
            // starting a shell and executing commands, from http://spci.st.ewi.tudelft.nl/chiron/xref/nl/tudelft/swerl/util/SSHConnection.html
            Thread.sleep(1000);

            if (sshSession == null) {
                throw new SshException("Cannot open SSH session");
            }

            sshSession.execCommand(cmd);

            final SSHCmdResult result = readCommandResult(sshSession);
            if (!StringUtils.isAllEmpty(result.getStdOut(), result.getStdErr())) {
                LOGGER.debug("SSH command: {}\nSSH command output:{}\n{}", () -> cmdForLogging,
                        () -> maskSensitiveValues(result.getStdOut().split("-----BEGIN")[0], sensitiveValues),
                        () -> maskSensitiveValues(result.getStdErr(), sensitiveValues));
            }

            waitForExitStatus(sshSession, result);
            return result;
        } catch (Exception e) {
            LOGGER.debug("SSH execution of [{}] failed: {}", cmdForLogging, maskSensitiveValues(e.toString(), sensitiveValues));
            throw new SshException("SSH execution failed " + maskSensitiveValues(e.getMessage(), sensitiveValues));
        } finally {
            if (sshSession != null)
                sshSession.close();
        }
    }

    /**
     * Reads stdout and stderr of the command running in {@code sshSession} until it exits or closes its output.
     * The return code of the result is left at -1, see {@link #waitForExitStatus(Session, SSHCmdResult)}.
     */
    private static SSHCmdResult readCommandResult(Session sshSession) throws IOException, SshException, InterruptedException {
        InputStream stdout = sshSession.getStdout();
        InputStream stderr = sshSession.getStderr();
        if (stdout == null || stderr == null) {
            throw new SshException("stdout or stderr of SSH session is null");
        }

        byte[] buffer = new byte[8192];
        StringBuilder sbStdoutResult = new StringBuilder();
        StringBuilder sbStdErrResult = new StringBuilder();

        while ((stdout.available() > 0 || stderr.available() > 0) || waitForOutput(sshSession)) {
            readAvailable(stdout, buffer, sbStdoutResult);
            readAvailable(stderr, buffer, sbStdErrResult);
        }
        return new SSHCmdResult(-1, sbStdoutResult.toString(), sbStdErrResult.toString());
    }

    /**
     * Waits for the command running in {@code sshSession} to produce output, exit or close its output.
     *
     * @return whether there may be more output to read
     */
    private static boolean waitForOutput(Session sshSession) throws SshException, InterruptedException {
        int conditions = sshSession.waitForCondition(ChannelCondition.STDOUT_DATA
                | ChannelCondition.STDERR_DATA | ChannelCondition.EOF | ChannelCondition.EXIT_STATUS,
                120000);

        if ((conditions & ChannelCondition.TIMEOUT) != 0) {
            String msg = "Timed out in waiting SSH execution result";
            LOGGER.error(msg);
            throw new SshException(msg);
        }

        boolean finished = (conditions & (ChannelCondition.EXIT_STATUS | ChannelCondition.EOF)) != 0;
        boolean hasData = (conditions & (ChannelCondition.STDOUT_DATA | ChannelCondition.STDERR_DATA)) != 0;
        return !finished || hasData;
    }

    private static void readAvailable(InputStream stream, byte[] buffer, StringBuilder result) throws IOException {
        while (stream.available() > 0) {
            int currentReadBytes = stream.read(buffer);
            result.append(new String(buffer, 0, currentReadBytes));
        }
    }

    /**
     * Sets the return code of {@code result} to the exit status of the command, waiting up to a second for its
     * delivery, which might get delayed.
     */
    private static void waitForExitStatus(Session sshSession, SSHCmdResult result) throws InterruptedException {
        for (int i = 0; i < 10; i++) {
            Integer status = sshSession.getExitStatus();
            if (status != null) {
                result.setReturnCode(status);
                return;
            }
            Thread.sleep(100);
        }
    }
}
