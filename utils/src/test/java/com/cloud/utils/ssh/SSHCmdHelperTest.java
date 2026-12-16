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

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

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
}
