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
import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.ca.CAManager;
import org.apache.cloudstack.framework.ca.Certificate;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.utils.security.CertUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;

@RunWith(MockitoJUnitRunner.class)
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

    private static final long CLUSTER_ID = 1L;
    private static final String CONTROL_NODE_IP = "10.1.1.10";
    private static final String SERVER_IP = "203.0.113.10";

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    private CAManager caManager;
    @Mock
    private ConfigurationDao configurationDao;
    @Mock
    private KubernetesSupportedVersion kubernetesVersion;

    private KubernetesClusterStartWorker worker;

    @Before
    public void setUp() throws Exception {
        worker = Mockito.spy(new KubernetesClusterStartWorker(kubernetesCluster, clusterManager));
        worker.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        worker.caManager = caManager;
        worker.configurationDao = configurationDao;
        Mockito.when(kubernetesCluster.getId()).thenReturn(CLUSTER_ID);
    }

    private void mockExtraSans(String value) {
        KubernetesClusterDetailsVO detail = new KubernetesClusterDetailsVO(CLUSTER_ID, ApiConstants.API_SERVER_SANS, value, true);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(CLUSTER_ID, ApiConstants.API_SERVER_SANS)).thenReturn(detail);
    }

    private String renderControlNodeConfig() throws Exception {
        Mockito.doReturn(worker.readResourceFile("conf/k8s-control-node.yml")).when(worker).readK8sConfigFile("/conf/k8s-control-node.yml");
        Mockito.doReturn(kubernetesVersion).when(worker).getKubernetesClusterVersion();
        Mockito.when(kubernetesVersion.getSemanticVersion()).thenReturn("1.33.1");
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("3f2b9c1e-7a4d-4e8f-9b6a-0c1d2e3f4a5b");
        Mockito.when(caManager.issueCertificate(ArgumentMatchers.isNull(), ArgumentMatchers.anyList(), ArgumentMatchers.anyList(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.isNull())).thenReturn(Mockito.mock(Certificate.class));
        try (MockedStatic<CertUtils> certUtils = Mockito.mockStatic(CertUtils.class)) {
            certUtils.when(() -> CertUtils.x509CertificateToPem(ArgumentMatchers.any())).thenReturn("cert");
            certUtils.when(() -> CertUtils.privateKeyToPem(ArgumentMatchers.any())).thenReturn("key");
            certUtils.when(() -> CertUtils.x509CertificatesToPem(ArgumentMatchers.any())).thenReturn("ca");
            return worker.getKubernetesControlNodeConfig(CONTROL_NODE_IP, SERVER_IP, Collections.emptyList(), "control",
                    true, false, false, false).first();
        }
    }

    @Test
    public void testGetApiServerCertSansIsServerIpWithoutExtraSans() {
        Assert.assertEquals(List.of(SERVER_IP), worker.getApiServerCertSans(SERVER_IP));
    }

    @Test
    public void testGetApiServerCertSansAppendsExtraSans() {
        mockExtraSans("k8s.example.com,198.51.100.7");
        Assert.assertEquals(List.of(SERVER_IP, "k8s.example.com", "198.51.100.7"), worker.getApiServerCertSans(SERVER_IP));
    }

    @Test
    public void testControlNodeConfigHasExtraSansInInitArgsAndKubeadmConfig() throws Exception {
        mockExtraSans("k8s.example.com,198.51.100.7");

        String config = renderControlNodeConfig();

        Assert.assertTrue(config.contains("--apiserver-cert-extra-sans=203.0.113.10,k8s.example.com,198.51.100.7 "));
        Assert.assertTrue(config.contains("        certSANs:\n"
                + "        - \"203.0.113.10\"\n"
                + "        - \"k8s.example.com\"\n"
                + "        - \"198.51.100.7\"\n"
                + "      controlPlaneEndpoint: 203.0.113.10:6443\n"));
    }

    @Test
    public void testControlNodeConfigHasOnlyServerIpWithoutExtraSans() throws Exception {
        String config = renderControlNodeConfig();

        Assert.assertTrue(config.contains("--apiserver-cert-extra-sans=203.0.113.10 "));
        Assert.assertTrue(config.contains("        certSANs:\n"
                + "        - \"203.0.113.10\"\n"
                + "      controlPlaneEndpoint: 203.0.113.10:6443\n"));
    }
}
