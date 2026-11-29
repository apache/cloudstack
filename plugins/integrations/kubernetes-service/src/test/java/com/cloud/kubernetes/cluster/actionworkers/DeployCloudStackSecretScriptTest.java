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
package com.cloud.kubernetes.cluster.actionworkers;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * Runs the deploy-cloudstack-secret script with a kubectl that keeps the secret in a file.
 */
public class DeployCloudStackSecretScriptTest {

    private static final String NEW_CONFIG = "[Global]\napi-url = http://new:8080/client/api\napi-key = new-api-key\nsecret-key = new-secret-key\n";
    private static final String STUB_KUBECTL = "#!/bin/bash\n" +
            "dir=$(dirname \"$0\")\n" +
            "echo \"$*\" >> \"$dir/calls\"\n" +
            "case \"$*\" in\n" +
            "*'get secret'*) [ ! -e \"$dir/get-fails\" ] || exit 1\n" +
            "    [ -e \"$dir/secret\" ] || exit 0\n" +
            "    case \"$*\" in *jsonpath*) base64 < \"$dir/secret\" | tr -d '\\n' ;; *) echo secret/cloudstack-secret ;; esac ;;\n" +
            "*' get '*) w=\"$*\"; w=${w##* get }; w=${w%% *}\n" +
            "    ! grep -qx \"$w\" \"$dir/workloads\" 2>/dev/null || echo \"$w\" ;;\n" +
            "*create*) cat ;;\n" +
            "*apply*) cat > \"$dir/secret\" ;;\n" +
            "esac\n";

    private Path dir;
    private File script;

    /**
     * The script runs from a directory under target rather than the system temporary directory, which may not allow
     * running files.
     */
    @Before
    public void setUp() throws IOException {
        Assume.assumeTrue(new File("/bin/bash").canExecute());
        dir = Files.createTempDirectory(Paths.get("target"), "deploy-cloudstack-secret");
        File kubectl = dir.resolve("kubectl").toFile();
        FileUtils.writeStringToFile(kubectl, STUB_KUBECTL, StandardCharsets.UTF_8);
        Assert.assertTrue(kubectl.setExecutable(true));
        try (InputStream in = getClass().getResourceAsStream("/script/deploy-cloudstack-secret")) {
            String source = IOUtils.toString(in, StandardCharsets.UTF_8);
            script = dir.resolve("deploy-cloudstack-secret").toFile();
            FileUtils.writeStringToFile(script, source.replace("/opt/bin/kubectl", kubectl.getPath()), StandardCharsets.UTF_8);
        }
        Assert.assertTrue(script.setExecutable(true));
    }

    @After
    public void tearDown() throws IOException {
        if (dir != null) {
            FileUtils.deleteDirectory(dir.toFile());
        }
    }

    private void setSecret(String config) throws IOException {
        FileUtils.writeStringToFile(dir.resolve("secret").toFile(), config, StandardCharsets.UTF_8);
    }

    private String getSecret() throws IOException {
        return FileUtils.readFileToString(dir.resolve("secret").toFile(), StandardCharsets.UTF_8);
    }

    private String run(String... args) throws Exception {
        File input = dir.resolve("input").toFile();
        FileUtils.writeStringToFile(input, NEW_CONFIG, StandardCharsets.UTF_8);
        String[] command = new String[args.length + 1];
        command[0] = script.getPath();
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command).redirectInput(input).redirectErrorStream(true).start();
        String output = IOUtils.toString(process.getInputStream(), StandardCharsets.UTF_8);
        return process.waitFor() + "\n" + output;
    }

    private void assertKeysNotInKubectlArguments() throws IOException {
        String calls = FileUtils.readFileToString(dir.resolve("calls").toFile(), StandardCharsets.UTF_8);
        Assert.assertFalse(calls.contains("new-api-key"));
        Assert.assertFalse(calls.contains("new-secret-key"));
    }

    @Test
    public void testRestartReplacesOnlyKeysOfExistingSecret() throws Exception {
        setSecret("[Global]\napi-url = https://mgmt:8443/client/api?a=b\napi-key = old-api-key\n" +
                "secret-key = old-secret-key\nproject-id = 4d3c\nssl-no-verify = true\n; a comment = with spaces\n");

        Assert.assertEquals("0\ncloudstack-secret stored\nCloudStack components restarted\n", run("--restart"));

        Assert.assertEquals("[Global]\napi-url = https://mgmt:8443/client/api?a=b\napi-key = new-api-key\n" +
                "secret-key = new-secret-key\nproject-id = 4d3c\nssl-no-verify = true\n; a comment = with spaces\n", getSecret());
        assertKeysNotInKubectlArguments();
    }

    @Test
    public void testRestartAddsKeysMissingFromExistingSecret() throws Exception {
        setSecret("[Global]\napi-url = https://mgmt:8443/client/api\nssl-no-verify = true\n");

        run("--restart");

        Assert.assertEquals("[Global]\napi-key = new-api-key\nsecret-key = new-secret-key\n" +
                "api-url = https://mgmt:8443/client/api\nssl-no-verify = true\n", getSecret());
    }

    @Test
    public void testRestartReplacesKeysWhateverTheirCase() throws Exception {
        setSecret("[global]\nAPI-Key = old-api-key\nSecret-Key = old-secret-key\n");

        run("--restart");

        Assert.assertEquals("[global]\napi-key = new-api-key\nsecret-key = new-secret-key\n", getSecret());
    }

    @Test
    public void testRestartStoresConfigWhenSecretIsMissing() throws Exception {
        Assert.assertEquals("0\ncloudstack-secret stored\nCloudStack components restarted\n", run("--restart"));

        Assert.assertEquals(NEW_CONFIG, getSecret());
        assertKeysNotInKubectlArguments();
    }

    @Test
    public void testRestartLeavesSecretWhenItCannotBeRead() throws Exception {
        String config = "[Global]\napi-key = old-api-key\nsecret-key = old-secret-key\n";
        setSecret(config);
        Assert.assertTrue(dir.resolve("get-fails").toFile().createNewFile());

        String output = run("--restart");

        Assert.assertFalse(output.startsWith("0\n"));
        Assert.assertFalse(output.contains("cloudstack-secret stored"));
        Assert.assertEquals(config, getSecret());
    }

    @Test
    public void testRestartRestartsTheProviderWhateverItsKind() throws Exception {
        FileUtils.writeStringToFile(dir.resolve("workloads").toFile(), "daemonset/cloud-controller-manager\ndeployment/cloudstack-csi-controller\n",
                StandardCharsets.UTF_8);

        Assert.assertEquals("0\ncloudstack-secret stored\nCloudStack components restarted\n", run("--restart"));

        String calls = FileUtils.readFileToString(dir.resolve("calls").toFile(), StandardCharsets.UTF_8);
        Assert.assertTrue(calls, calls.contains("rollout restart daemonset/cloud-controller-manager\n"));
        Assert.assertTrue(calls, calls.contains("rollout status daemonset/cloud-controller-manager --timeout=15m\n"));
        Assert.assertTrue(calls, calls.contains("rollout restart deployment/cloudstack-csi-controller\n"));
        Assert.assertFalse(calls, calls.contains("rollout restart deployment/cloud-controller-manager"));
    }

    @Test
    public void testWithoutRestartLeavesExistingSecret() throws Exception {
        String config = "[Global]\napi-key = old-api-key\nsecret-key = old-secret-key\nssl-no-verify = true\n";
        setSecret(config);

        Assert.assertEquals("0\ncloudstack-secret exists\n", run());

        Assert.assertEquals(config, getSecret());
    }

    @Test
    public void testWithoutRestartStoresConfigWhenSecretIsMissing() throws Exception {
        Assert.assertEquals("0\ncloudstack-secret stored\n", run());

        Assert.assertEquals(NEW_CONFIG, getSecret());
    }
}
