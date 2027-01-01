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

package org.apache.cloudstack.utils.process;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class ProcessRunnerTest {

    @InjectMocks
    ProcessRunner processRunner = new ProcessRunner(Mockito.mock(ExecutorService.class));

    private int countSubstringOccurrences(String mainString, String subString) {
        int count = 0;
        int index = 0;
        while ((index = mainString.indexOf(subString, index)) != -1) {
            count++;
            index += subString.length();
        }
        return count;
    }

    private List<String> ipmitoolCommand(String ipmitoolPath, String password) {
        return Arrays.asList(ipmitoolPath, "-H", "host", "-p", "1234", "-U", "Admin", "-P", password, "chassis", "power", "status");
    }

    @Test
    public void testRemoveCommandSensitiveInfoForLoggingIpmi() {
        String password = "R@ndomP@ss";
        String log = processRunner.removeCommandSensitiveInfoForLogging(ipmitoolCommand("/usr/bin/ipmitool", password));
        Assert.assertFalse(log.contains(password));
        Assert.assertTrue(log.contains("-P *****"));

        List<String> command1 = new ArrayList<>(ipmitoolCommand("/usr/bin/ipmitool", password));
        command1.addAll(Arrays.asList("-D", password));
        log = processRunner.removeCommandSensitiveInfoForLogging(command1);
        Assert.assertEquals(1, countSubstringOccurrences(log, password));
    }

    @Test
    public void testRemoveCommandSensitiveInfoForLoggingIpmiPathWithoutIpmitool() {
        String password = "R@ndomP@ss";
        String log = processRunner.removeCommandSensitiveInfoForLogging(ipmitoolCommand("/opt/bmc/bin/impit00l", password));
        Assert.assertFalse(log.contains(password));
        Assert.assertTrue(log.contains("-P *****"));
    }

    @Test
    public void testRemoveCommandSensitiveInfoForLoggingIpmiPasswordWithSpaces() {
        String password = "first second  third";
        String log = processRunner.removeCommandSensitiveInfoForLogging(ipmitoolCommand("/usr/bin/ipmitool", password));
        Assert.assertFalse(log.contains("first"));
        Assert.assertFalse(log.contains("second"));
        Assert.assertFalse(log.contains("third"));
        Assert.assertTrue(log.contains("-P ***** chassis power status"));
    }

    @Test
    public void testRemoveCommandSensitiveInfoForLoggingIpmiPasswordCommand() {
        String userId = "3";
        String newPassword = "Sup3r Secr3t!";
        List<String> command = Arrays.asList("/usr/bin/ipmitool", "user", "set", "password", userId, newPassword);
        String log = processRunner.removeCommandSensitiveInfoForLogging(command);

        Assert.assertFalse(log.contains("Sup3r"));
        Assert.assertFalse(log.contains("Secr3t!"));
        Assert.assertEquals("/usr/bin/ipmitool user set password ***** *****", log);
    }
}
