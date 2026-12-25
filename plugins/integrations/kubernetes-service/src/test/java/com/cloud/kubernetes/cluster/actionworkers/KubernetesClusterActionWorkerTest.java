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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.commons.io.FileUtils;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterActionWorkerTest {

    @Mock
    KubernetesClusterDao kubernetesClusterDao;

    @Mock
    KubernetesClusterVmMapDao kubernetesClusterVmMapDao;

    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;

    @Mock
    KubernetesSupportedVersionDao kubernetesSupportedVersionDao;

    @Mock
    KubernetesClusterManagerImpl kubernetesClusterManager;

    @Mock
    IPAddressDao ipAddressDao;

    KubernetesClusterActionWorker actionWorker = null;

    final static Long DEFAULT_ID = 1L;

    @Before
    public void setUp() throws Exception {
        kubernetesClusterManager.kubernetesClusterDao = kubernetesClusterDao;
        kubernetesClusterManager.kubernetesSupportedVersionDao = kubernetesSupportedVersionDao;
        kubernetesClusterManager.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        kubernetesClusterManager.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        KubernetesCluster kubernetesCluster = Mockito.mock(KubernetesCluster.class);
        Mockito.when(kubernetesCluster.getId()).thenReturn(DEFAULT_ID);
        actionWorker = new KubernetesClusterActionWorker(kubernetesCluster, kubernetesClusterManager);
        actionWorker.ipAddressDao = ipAddressDao;
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullDetail() {
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(Mockito.mock(Network.class));
        Assert.assertNull(result);
    }

    private String mockClusterPublicIpDetail(boolean isNull) {
        String uuid = isNull ? null : UUID.randomUUID().toString();
        KubernetesClusterDetailsVO detailsVO = new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.PUBLIC_IP_ID, uuid, false);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(DEFAULT_ID, ApiConstants.PUBLIC_IP_ID)).thenReturn(detailsVO);
        return uuid;
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullDetailValue() {
        mockClusterPublicIpDetail(true);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(Mockito.mock(Network.class));
        Assert.assertNull(result);
    }

    private Network mockNetworkForGetVpcTierKubernetesPublicIpTest() {
        Network network = Mockito.mock(Network.class);
        Mockito.when(network.getVpcId()).thenReturn(DEFAULT_ID);
        return network;
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpNullVpc() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNull(result);
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpDifferentVpc() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getVpcId()).thenReturn(2L);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNull(result);
    }

    @Test
    public void testGetVpcTierKubernetesPublicIpValid() {
        String uuid = mockClusterPublicIpDetail(false);
        IPAddressVO address = Mockito.mock(IPAddressVO.class);
        Mockito.when(address.getVpcId()).thenReturn(DEFAULT_ID);
        Mockito.when(ipAddressDao.findByUuid(uuid)).thenReturn(address);
        IpAddress result = actionWorker.getVpcTierKubernetesPublicIp(mockNetworkForGetVpcTierKubernetesPublicIpTest());
        Assert.assertNotNull(result);
    }

    @Test
    public void testUpdateKubeConfigWithRegistryDetailsRunsSetupAfterContainerdConfig() throws IOException {
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(Arrays.asList(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, "user", true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, "pass", false),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, "http://registry.example:5000", true)));
        for (String template : Arrays.asList("k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml")) {
            String config = actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/" + template));
            Assert.assertTrue(template, config.contains("  - sed -i 's/SystemdCgroup = false/SystemdCgroup = true/g' /etc/containerd/config.toml\n" +
                    "  - bash -x /opt/bin/setup-containerd\n"));
            Assert.assertTrue(template, config.contains("url='http://registry.example:5000'"));
            Assert.assertTrue(template, config.contains("\"dXNlcjpwYXNz\" >> \"$config_new\""));
        }
    }

    private static String getSetupContainerdScript(String config) {
        int start = config.indexOf("\n", config.indexOf("    content: |", config.indexOf("  - path: /opt/bin/setup-containerd"))) + 1;
        StringBuilder script = new StringBuilder();
        for (String line : config.substring(start).split("\n", -1)) {
            if (!line.isEmpty() && !line.startsWith("      ")) {
                break;
            }
            script.append(line.isEmpty() ? "" : line.substring(6)).append("\n");
        }
        return script.toString();
    }

    private static void runScript(File script, File dir) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("bash", "-e", script.getPath()).redirectErrorStream(true);
        builder.environment().put("PATH", new File(dir, "bin").getPath() + File.pathSeparator + System.getenv("PATH"));
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Assert.assertTrue(output, process.waitFor(60, TimeUnit.SECONDS));
        Assert.assertEquals(output, 0, process.exitValue());
    }

    @Test
    public void testSetupContainerdReplacesExistingRegistryAuth() throws IOException, InterruptedException {
        Assume.assumeTrue(new File("/bin/bash").canExecute());
        Mockito.when(kubernetesClusterDetailsDao.listDetails(DEFAULT_ID)).thenReturn(Arrays.asList(
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_USER_NAME, "user", true),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_PASSWORD, "pass", false),
                new KubernetesClusterDetailsVO(DEFAULT_ID, ApiConstants.DOCKER_REGISTRY_URL, "http://registry.example:5000", true)));
        String v2 = "version = 2\n\n[plugins]\n  [plugins.\"io.containerd.grpc.v1.cri\"]\n    [plugins.\"io.containerd.grpc.v1.cri\".registry]\n      config_path = \"\"\n\n" +
                "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".auth]\n  username = \"old-user\"\n  password = \"old-pass\"\n\n" +
                "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".tls]\n  insecure_skip_verify = true\n";
        String v3 = "version = 3\n\n[plugins]\n  [plugins.'io.containerd.cri.v1.images']\n    [plugins.'io.containerd.cri.v1.images'.registry]\n      config_path = ''\n\n" +
                "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.auth]\n  auth = \"b2xkLXVzZXI6b2xkLXBhc3M=\"\n\n" +
                "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.tls]\n  insecure_skip_verify = true\n";
        String v2Auth = "[plugins.\"io.containerd.grpc.v1.cri\".registry.configs.\"registry.example:5000\".auth]\n  auth = \"dXNlcjpwYXNz\"\n";
        String v3Auth = "[plugins.'io.containerd.cri.v1.images'.registry.configs.'registry.example:5000'.auth]\n  auth = \"dXNlcjpwYXNz\"\n";
        for (String template : Arrays.asList("k8s-node.yml", "k8s-control-node.yml", "k8s-control-node-add.yml")) {
            String script = getSetupContainerdScript(actionWorker.updateKubeConfigWithRegistryDetails(actionWorker.readResourceFile("conf/" + template)));
            for (String[] existing : new String[][] {{v2, v2Auth}, {v3, v3Auth}}) {
                File dir = Files.createTempDirectory("setup-containerd").toFile();
                try {
                    File bin = new File(dir, "bin");
                    Assert.assertTrue(bin.mkdir());
                    File systemctl = new File(bin, "systemctl");
                    Files.writeString(systemctl.toPath(), "#!/bin/sh\nexit 0\n");
                    Assert.assertTrue(systemctl.setExecutable(true));
                    File config = new File(dir, "config.toml");
                    Files.writeString(config.toPath(), existing[0]);
                    File scriptFile = new File(dir, "setup-containerd");
                    Files.writeString(scriptFile.toPath(), script.replace("/etc/containerd", dir.getPath()));

                    runScript(scriptFile, dir);
                    runScript(scriptFile, dir);

                    String result = Files.readString(config.toPath());
                    Assert.assertFalse(template + "\n" + result, result.contains("old-"));
                    Assert.assertFalse(template + "\n" + result, result.contains("b2xkLXVzZXI6b2xkLXBhc3M="));
                    Assert.assertEquals(template + "\n" + result, result.indexOf(".auth]"), result.lastIndexOf(".auth]"));
                    Assert.assertTrue(template + "\n" + result, result.endsWith(existing[1]));
                    Assert.assertTrue(template + "\n" + result, result.contains("registry.example:5000'.tls]\n  insecure_skip_verify = true\n")
                            || result.contains("registry.example:5000\".tls]\n  insecure_skip_verify = true\n"));
                    Assert.assertTrue(template + "\n" + result, result.contains("config_path = \"" + dir.getPath() + "/certs.d\""));
                } finally {
                    FileUtils.deleteQuietly(dir);
                }
            }
        }
    }
}
