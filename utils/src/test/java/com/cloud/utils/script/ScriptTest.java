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
package com.cloud.utils.script;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.utils.Pair;

@RunWith(MockitoJUnitRunner.class)
public class ScriptTest {

    @Test
    public void testExecutePipedCommandsSingle() {
        String keyword = "Hello World!";
        List<String[]> commands = new ArrayList<>();
        commands.add(new String[]{"echo", keyword});
        Pair<Integer, String> result = Script.executePipedCommands(commands, 0);
        Assert.assertNotNull("Result should not be null", result);
        Assert.assertEquals(0, result.first().intValue());
        String output = result.second().trim();
        Assert.assertTrue(StringUtils.isNotEmpty(output));
        Assert.assertEquals(keyword, output);
    }

    @Test
    public void testExecutePipedCommandsMultiple() {
        String keyword = "Hello";
        List<String[]> commands = Arrays.asList(
                new String[]{"echo", String.format("%s\n World", keyword)},
                new String[]{"grep", keyword}
        );
        Pair<Integer, String> result = Script.executePipedCommands(commands, 0);
        Assert.assertNotNull("Result should not be null", result);
        Assert.assertEquals(0, result.first().intValue());
        String output = result.second().trim();
        Assert.assertTrue(StringUtils.isNotEmpty(output));
        Assert.assertEquals(keyword, output);
    }

    @Test
    public void testExecutePipedCommandsTimeout() {
        List<String[]> commands = new ArrayList<>();
        commands.add(new String[]{"sh", "-c", "sleep 10"});
        Pair<Integer, String> result = Script.executePipedCommands(commands, TimeUnit.SECONDS.toMillis(1));
        Assert.assertNotNull("Result should not be null", result);
        Assert.assertEquals(-1, result.first().intValue());
        Assert.assertEquals(Script.ERR_TIMEOUT, result.second());
    }

    @Test
    public void testGetExecutableAbsolutePath() {
        if (System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        String result = Script.getExecutableAbsolutePath("ls");
        Assert.assertTrue(List.of("/usr/bin/ls", "/bin/ls").contains(result));
    }

    @Test
    public void testBuildCommandLineWithSensitiveData() {
        Script script = new Script("test.sh");
        script.add("normal-arg");
        script.addSensitive("sensitive-arg");
        String commandLine = script.toString();
        Assert.assertEquals("test.sh normal-arg ****** ", commandLine);
    }

    @Test
    public void testBuildCommandLineWithMultipleSensitiveData() {
        Script script = new Script("test.sh");
        script.add("normal-arg");
        script.addSensitive("sensitive-arg1");
        script.add("another-normal-arg");
        script.addSensitive("sensitive-arg2");
        String commandLine = script.toString();
        Assert.assertEquals("test.sh normal-arg ****** another-normal-arg ****** ", commandLine);
    }

    @Test
    public void testBuildCommandLineWithLegacyPasswordOption() {
        Script script = new Script("test.sh");
        script.add("-y");
        script.add("legacy-password");
        String commandLine = script.toString();
        Assert.assertEquals("test.sh -y ****** ", commandLine);
    }

    private static final String CEPH_KEY = "AQBfake+key/ForUnitTests0000000000000000==";
    private static final String RBD_URI = "rbd:cloudstack/vol-1:mon_host=10.0.0.1:auth_client_required=cephx:id=cloudstack:key=" + CEPH_KEY
            + ":rbd_default_format=2";
    private static final String MASKED_RBD_URI = "rbd:cloudstack/vol-1:mon_host=10.0.0.1:auth_client_required=cephx:id=cloudstack:key=******"
            + ":rbd_default_format=2";

    @Test
    public void testBuildCommandLineMasksCephKeyInRbdUri() {
        Script script = new Script("qemu-img");
        script.add("convert", "-O", "raw", "/mnt/template.qcow2", RBD_URI);
        Assert.assertEquals("qemu-img convert -O raw /mnt/template.qcow2 " + MASKED_RBD_URI + " ", script.toString());
    }

    @Test
    public void testBuildCommandLineMasksCephKeyInImageOpts() {
        Script script = new Script("qemu-img");
        script.add("convert", "--image-opts", "driver=qcow2,file.filename=" + RBD_URI, "/mnt/template.qcow2");
        Assert.assertEquals("qemu-img convert --image-opts driver=qcow2,file.filename=" + MASKED_RBD_URI + " /mnt/template.qcow2 ",
                script.toString());
    }

    @Test
    public void testBuildCommandLineMasksEveryCephKeyInOneArgument() {
        Script script = new Script("nasbackup.sh");
        script.add("-d", "/mnt/vol-0," + RBD_URI + "," + RBD_URI);
        Assert.assertEquals("nasbackup.sh -d /mnt/vol-0," + MASKED_RBD_URI + "," + MASKED_RBD_URI + " ", script.toString());
    }

    @Test
    public void testBuildCommandLineMasksUrlUserInfoPassword() {
        Script script = new Script("/bin/bash");
        script.add("-c", "qemu-img info rbd://cloudstack:" + CEPH_KEY + "@10.0.0.1/pool/vol-1");
        Assert.assertEquals("/bin/bash -c qemu-img info rbd://cloudstack:******@10.0.0.1/pool/vol-1 ", script.toString());
    }

    @Test
    public void testBuildCommandLineMasksCephKeyInRbdCliCommand() {
        Script script = new Script("/bin/bash");
        script.add("-c", "rbd du cloudstack/vol-1@snap --format json --id cloudstack --key " + CEPH_KEY + " 2>/dev/null");
        Assert.assertEquals("/bin/bash -c rbd du cloudstack/vol-1@snap --format json --id cloudstack --key ****** 2>/dev/null ",
                script.toString());
    }

    @Test
    public void testExecuteMasksCephKeyInErrorOutput() {
        if (System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        Script script = new Script("/bin/sh");
        script.add("-c", "echo \"qemu-img: " + RBD_URI + ": error rbd create: Permission denied\" >&2; exit 1");
        String error = script.execute();
        Assert.assertEquals("qemu-img: " + MASKED_RBD_URI + ": error rbd create: Permission denied", error);
    }

    @Test
    public void testExecuteIgnoreExitValueMasksCephKeyInErrorOutput() {
        if (System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        Script script = new Script("/bin/sh");
        script.add("-c", "exit 1");
        String error = script.executeIgnoreExitValue(new OutputInterpreter() {
            @Override
            public String interpret(BufferedReader reader) {
                return null;
            }

            @Override
            public String processError(BufferedReader reader) {
                return "qemu-img: " + RBD_URI + ": error";
            }
        }, 2);
        Assert.assertEquals("qemu-img: " + MASKED_RBD_URI + ": error", error);
    }
}
