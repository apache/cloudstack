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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Test;

public class KubernetesClusterStartWorkerTest {

    @Test
    public void testGetKubeadmApiVersion() {
        Assert.assertEquals("kubeadm.k8s.io/v1beta3", KubernetesClusterStartWorker.getKubeadmApiVersion("1.30.14"));
        Assert.assertEquals("kubeadm.k8s.io/v1beta4", KubernetesClusterStartWorker.getKubeadmApiVersion("1.31.0"));
        Assert.assertEquals("kubeadm.k8s.io/v1beta4", KubernetesClusterStartWorker.getKubeadmApiVersion("1.35.2"));
    }

    private static String renderControlNodeConfig(String kubernetesVersion) throws IOException {
        try (InputStream in = KubernetesClusterStartWorkerTest.class.getResourceAsStream("/conf/k8s-control-node.yml")) {
            return KubernetesClusterStartWorker.fillKubeadmConfig(new String(in.readAllBytes(), StandardCharsets.UTF_8), kubernetesVersion);
        }
    }

    private static String clusterConfiguration(String config) {
        String kubeadmConfig = StringUtils.substringAfter(config, "path: /etc/kubernetes/kubeadm-config.yaml");
        return StringUtils.substringBetween(kubeadmConfig, "kind: ClusterConfiguration", "---");
    }

    @Test
    public void testFillKubeadmConfigPinsClusterVersion() throws IOException {
        String config = renderControlNodeConfig("1.35.4");
        Assert.assertTrue(clusterConfiguration(config).contains("\n      kubernetesVersion: v1.35.4\n"));
        Assert.assertTrue(config.contains("apiVersion: kubeadm.k8s.io/v1beta4\n      kind: ClusterConfiguration"));
        Assert.assertFalse(config.contains("{{ k8s.kubernetes.version }}"));
        Assert.assertFalse(config.contains("{{ k8s.kubeadm.api.version }}"));
        Assert.assertTrue(clusterConfiguration(renderControlNodeConfig("1.30.14")).contains("\n      kubernetesVersion: v1.30.14\n"));
    }
}
