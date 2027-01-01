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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;
import org.mockito.Mockito;

import com.trilead.ssh2.ChannelCondition;
import com.trilead.ssh2.Connection;
import com.trilead.ssh2.Session;

public class SSHCmdHelperTest {

    private static final String PASSWORD = "S3cr3t+Pa$$word";

    @Test
    public void getCmdForLoggingMasksPasswordBeforeKeystoreFileName() {
        String cmd = "sudo /usr/share/cloudstack-common/scripts/util/keystore-cert-import /etc/cloudstack/agent/agent.properties " + PASSWORD
                + " /etc/cloudstack/agent/cloud.jks ssh /etc/cloudstack/agent/cloud.crt \"CERT\"";

        String logged = SSHCmdHelper.getCmdForLogging(cmd, Collections.singletonList(PASSWORD));

        assertFalse(logged.contains(PASSWORD));
        assertEquals("sudo /usr/share/cloudstack-common/scripts/util/keystore-cert-import /etc/cloudstack/agent/agent.properties ****** /etc/cloudstack/agent/",
                logged);
    }

    @Test
    public void getCmdForLoggingMasksValuesWithoutKeystoreFileName() {
        String cmd = "python /usr/bin/script.py admin " + PASSWORD + " 10.0.0.1";

        assertEquals("python /usr/bin/script.py admin ****** 10.0.0.1", SSHCmdHelper.getCmdForLogging(cmd, Arrays.asList(PASSWORD, null, "")));
    }

    @Test
    public void getCmdForLoggingWithoutSensitiveValuesKeepsTruncation() {
        String cmd = "sudo keystore-setup /etc/cloudstack/agent/agent.properties /etc/cloudstack/agent/cloud.jks secret 365";

        assertEquals("sudo keystore-setup /etc/cloudstack/agent/agent.properties /etc/cloudstack/agent/",
                SSHCmdHelper.getCmdForLogging(cmd, Collections.emptyList()));
    }

    @Test
    public void maskSensitiveValuesHandlesNulls() {
        assertNull(SSHCmdHelper.maskSensitiveValues(null, Collections.singletonList(PASSWORD)));
        assertEquals("text", SSHCmdHelper.maskSensitiveValues("text", null));
        assertEquals("error: ******", SSHCmdHelper.maskSensitiveValues("error: " + PASSWORD, Collections.singletonList(PASSWORD)));
    }

    @Test
    public void sshExecuteCmdOneShotMasksSensitiveValuesInExceptionMessage() throws IOException {
        Connection connection = Mockito.mock(Connection.class);
        Mockito.when(connection.openSession()).thenThrow(new IOException("cannot run command with " + PASSWORD));

        try {
            SSHCmdHelper.sshExecuteCmdOneShot(connection, "keystore-setup " + PASSWORD, Collections.singletonList(PASSWORD));
            fail("an SshException was expected");
        } catch (SshException e) {
            assertFalse(e.getMessage().contains(PASSWORD));
            assertTrue(e.getMessage().contains("******"));
        }
    }

    @Test
    public void sshExecuteCmdWithResultRetriesAndReturnsFailureWhenSessionCannotBeOpened() throws IOException {
        Connection connection = Mockito.mock(Connection.class);
        Mockito.when(connection.openSession()).thenThrow(new IOException("cannot open session"));

        SSHCmdHelper.SSHCmdResult result = SSHCmdHelper.sshExecuteCmdWithResult(connection, "keystore-setup " + PASSWORD, Collections.singletonList(PASSWORD));

        assertFalse(result.isSuccess());
        assertEquals(-1, result.getReturnCode());
        Mockito.verify(connection, Mockito.times(3)).openSession();
    }

    @Test
    public void sshExecuteCmdOneShotReturnsOutputAndExitStatus() throws Exception {
        Connection connection = Mockito.mock(Connection.class);
        Session session = Mockito.mock(Session.class);
        Mockito.when(connection.openSession()).thenReturn(session);
        Mockito.when(session.getStdout()).thenReturn(new ByteArrayInputStream(("stored " + PASSWORD).getBytes(StandardCharsets.UTF_8)));
        Mockito.when(session.getStderr()).thenReturn(new ByteArrayInputStream("warning".getBytes(StandardCharsets.UTF_8)));
        Mockito.when(session.waitForCondition(Mockito.anyInt(), Mockito.anyLong())).thenReturn(ChannelCondition.EOF | ChannelCondition.EXIT_STATUS);
        Mockito.when(session.getExitStatus()).thenReturn(0);
        String cmd = "keystore-setup " + PASSWORD;

        SSHCmdHelper.SSHCmdResult result = SSHCmdHelper.sshExecuteCmdOneShot(connection, cmd, Collections.singletonList(PASSWORD));

        assertTrue(result.isSuccess());
        assertEquals("stored " + PASSWORD, result.getStdOut());
        assertEquals("warning", result.getStdErr());
        Mockito.verify(session).execCommand(cmd);
        Mockito.verify(session).close();
    }
}
