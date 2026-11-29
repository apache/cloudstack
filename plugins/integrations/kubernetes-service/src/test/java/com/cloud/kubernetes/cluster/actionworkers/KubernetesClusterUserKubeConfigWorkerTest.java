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
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.cloudstack.utils.security.CertUtils;
import org.apache.commons.codec.binary.Base64;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.ssh.SshHelper;
import com.google.gson.Gson;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterUserKubeConfigWorkerTest {

    private static final String CLUSTER_KUBECONFIG = "apiVersion: v1\n" +
            "clusters:\n" +
            "- cluster:\n" +
            "    certificate-authority-data: Q0FEQVRB\n" +
            "    server: https://203.0.113.10:6443\n" +
            "  name: kubernetes\n" +
            "users:\n" +
            "- name: kubernetes-admin\n" +
            "  user:\n" +
            "    client-certificate-data: QURNSU5DRVJU\n" +
            "    client-key-data: QURNSU5LRVk=\n";
    private static final String CERTIFICATE_PEM = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";
    private static final Pattern MANIFEST = Pattern.compile("echo (\\S+) \\| base64 -d");

    @Mock
    KubernetesClusterManagerImpl kubernetesClusterManager;
    @Mock
    KubernetesCluster kubernetesCluster;
    @Mock
    User user;
    @Mock
    Account account;

    KubernetesClusterUserKubeConfigWorker worker;
    KeyPair caKeyPair;

    @Before
    public void setUp() throws Exception {
        Mockito.when(user.getUuid()).thenReturn("1b2c3d4e-0000-0000-0000-000000000001");
        Mockito.when(account.getUuid()).thenReturn("5f6a7b8c-0000-0000-0000-000000000002");
        Mockito.lenient().when(kubernetesCluster.getUuid()).thenReturn("9a8b7c6d-0000-0000-0000-000000000003");
        worker = Mockito.spy(new KubernetesClusterUserKubeConfigWorker(kubernetesCluster, kubernetesClusterManager));
        caKeyPair = CertUtils.generateRandomKeyPair(2048);
    }

    /** Stands in for the control node: signs the request found in the command with a test CA. */
    private ArgumentCaptor<String> signOnControlNode() {
        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        Mockito.doAnswer(invocation -> {
            PKCS10CertificationRequest csr = parseCsr(csrPem(invocation.getArgument(0)));
            X509Certificate certificate = CertUtils.generateV3Certificate(null, caKeyPair,
                    new JcaPKCS10CertificationRequest(csr).getPublicKey(), csr.getSubject().toString(), "SHA256withRSA", 1, null, null);
            return CertUtils.x509CertificateToPem(certificate);
        }).when(worker).signCertificate(command.capture());
        return command;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> csrObject(String command) {
        Matcher matcher = MANIFEST.matcher(command);
        Assert.assertTrue(matcher.find());
        Map<String, Object> list = new Gson().fromJson(new String(Base64.decodeBase64(matcher.group(1)), StandardCharsets.UTF_8), Map.class);
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("items");
        return items.stream().filter(i -> "CertificateSigningRequest".equals(i.get("kind"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static String csrPem(String command) {
        Map<String, Object> spec = (Map<String, Object>) csrObject(command).get("spec");
        return new String(Base64.decodeBase64((String) spec.get("request")), StandardCharsets.UTF_8);
    }

    private static PKCS10CertificationRequest parseCsr(String pem) throws Exception {
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            return (PKCS10CertificationRequest) parser.readObject();
        }
    }

    private static List<String> values(X500Name name, org.bouncycastle.asn1.ASN1ObjectIdentifier type) {
        return Arrays.stream(name.getRDNs(type)).map(RDN::getFirst).map(a -> IETFUtils.valueToString(a.getValue())).collect(Collectors.toList());
    }

    private static String field(String kubeConfig, String name) {
        Matcher matcher = Pattern.compile(name + ":\\s*(\\S+)").matcher(kubeConfig);
        Assert.assertTrue(name + " missing", matcher.find());
        return matcher.group(1);
    }

    private static String decodedField(String kubeConfig, String name) {
        return new String(Base64.decodeBase64(field(kubeConfig, name)), StandardCharsets.UTF_8);
    }

    @Test
    public void testIssueKubeConfigNamesTheUserAndPutsAdminsInTheClusterAdminGroup() throws Exception {
        ArgumentCaptor<String> command = signOnControlNode();

        worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, true, 3600L);

        X500Name subject = parseCsr(csrPem(command.getValue())).getSubject();
        Assert.assertEquals(List.of("cloudstack:user:1b2c3d4e-0000-0000-0000-000000000001"), values(subject, BCStyle.CN));
        Assert.assertEquals(List.of(KubernetesClusterUserKubeConfigWorker.CLUSTER_ADMINS_GROUP, "cloudstack:account:5f6a7b8c-0000-0000-0000-000000000002"),
                values(subject, BCStyle.O));
    }

    @Test
    public void testIssueKubeConfigPutsOtherCallersInTheViewersGroup() throws Exception {
        ArgumentCaptor<String> command = signOnControlNode();

        worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, false, 3600L);

        List<String> groups = values(parseCsr(csrPem(command.getValue())).getSubject(), BCStyle.O);
        Assert.assertTrue(groups.contains(KubernetesClusterUserKubeConfigWorker.VIEWERS_GROUP));
        Assert.assertFalse(groups.contains(KubernetesClusterUserKubeConfigWorker.CLUSTER_ADMINS_GROUP));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testIssueKubeConfigAsksForTheConfiguredValidityFromTheClientSigner() {
        ArgumentCaptor<String> command = signOnControlNode();

        worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, true, 7200L);

        Map<String, Object> spec = (Map<String, Object>) csrObject(command.getValue()).get("spec");
        Assert.assertEquals("kubernetes.io/kube-apiserver-client", spec.get("signerName"));
        Assert.assertEquals(7200.0, spec.get("expirationSeconds"));
        Assert.assertEquals(List.of("client auth"), spec.get("usages"));
    }

    @Test
    public void testIssueKubeConfigKeepsThePrivateKeyOffTheControlNodeCommand() throws Exception {
        ArgumentCaptor<String> command = signOnControlNode();

        String kubeConfig = worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, true, 3600L);

        String privateKeyPem = decodedField(kubeConfig, "client-key-data");
        String keyBody = privateKeyPem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        String sent = command.getValue() + new String(Base64.decodeBase64(MANIFEST.matcher(command.getValue()).results().findFirst().orElseThrow().group(1)), StandardCharsets.UTF_8);
        Assert.assertFalse(sent.contains("PRIVATE KEY"));
        Assert.assertFalse(sent.contains(keyBody.substring(0, 64)));
    }

    @Test
    public void testIssueKubeConfigReturnsTheKeyOfTheSignedCertificateAndTheClusterEndpoint() throws Exception {
        signOnControlNode();

        String kubeConfig = worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, true, 3600L);

        X509Certificate certificate = CertUtils.pemToX509Certificates(decodedField(kubeConfig, "client-certificate-data")).get(0);
        PrivateKey privateKey = CertUtils.pemToPrivateKey(decodedField(kubeConfig, "client-key-data"));
        java.security.Signature signer = java.security.Signature.getInstance("SHA256withRSA");
        signer.initSign(privateKey);
        signer.update(new byte[]{1, 2, 3});
        byte[] signature = signer.sign();
        signer.initVerify(certificate.getPublicKey());
        signer.update(new byte[]{1, 2, 3});
        Assert.assertTrue(signer.verify(signature));
        Assert.assertEquals("Q0FEQVRB", field(kubeConfig, "certificate-authority-data"));
        Assert.assertEquals("https://203.0.113.10:6443", field(kubeConfig, "server"));
        Assert.assertFalse(kubeConfig.contains("QURNSU5LRVk="));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testIssueKubeConfigNamesEntriesAfterTheClusterAndTheRequestNotAfterTheUser() {
        ArgumentCaptor<String> command = signOnControlNode();

        String kubeConfig = worker.issueKubeConfig(CLUSTER_KUBECONFIG, user, account, true, 3600L);

        Assert.assertEquals("cloudstack-9a8b7c6d-0000-0000-0000-000000000003", field(kubeConfig, "current-context"));
        Assert.assertFalse(kubeConfig.contains("1b2c3d4e"));
        Map<String, Object> metadata = (Map<String, Object>) csrObject(command.getValue()).get("metadata");
        Assert.assertTrue(((String) metadata.get("name")).matches("cloudstack-[0-9a-f-]{36}"));
        Assert.assertFalse(command.getValue().contains("1b2c3d4e"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBuildManifestBindsTheGroupsToClusterAdminAndView() {
        Map<String, Object> list = new Gson().fromJson(KubernetesClusterUserKubeConfigWorker.buildManifest("csr", "pem", 3600L), Map.class);

        Map<String, String> bindings = ((List<Map<String, Object>>) list.get("items")).stream()
                .filter(i -> "ClusterRoleBinding".equals(i.get("kind")))
                .collect(Collectors.toMap(
                        i -> (String) ((List<Map<String, Object>>) i.get("subjects")).get(0).get("name"),
                        i -> (String) ((Map<String, Object>) i.get("roleRef")).get("name")));
        Assert.assertEquals(Map.of(KubernetesClusterUserKubeConfigWorker.CLUSTER_ADMINS_GROUP, "cluster-admin",
                KubernetesClusterUserKubeConfigWorker.VIEWERS_GROUP, "view"), bindings);
    }

    @Test
    public void testBuildSignCommandDeletesTheRequestAndFailsWithoutACertificate() {
        String command = KubernetesClusterUserKubeConfigWorker.buildSignCommand("cloudstack-u-1", "{}");

        Assert.assertTrue(command.contains("apply --server-side"));
        Assert.assertTrue(command.contains("certificate approve cloudstack-u-1"));
        Assert.assertTrue(command.contains("done; sudo /opt/bin/kubectl delete csr cloudstack-u-1 --ignore-not-found"));
        Assert.assertTrue(command.endsWith("[ -n \"$c\" ] && echo \"certificate: $c\""));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testBuildKubeConfigRefusesAStoredKubeConfigWithoutServer() {
        KubernetesClusterUserKubeConfigWorker.buildKubeConfig("certificate-authority-data: Q0E=\n", "u", "cert", "key");
    }

    private void stubControlNodeAccess() {
        Mockito.doReturn(new File("id_rsa")).when(worker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn(new Pair<>("203.0.113.10", 2222)).when(worker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn("cloud").when(worker).getControlNodeLoginUser();
    }

    @Test
    public void testSignCertificateFindsTheCertificateAmongStderrOutput() {
        stubControlNodeAccess();
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(File.class),
                    Mockito.isNull(), Mockito.eq("cmd"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenReturn(new Pair<>(true, "Warning: stderr without a newline" + "certificate: " +
                            Base64.encodeBase64String(CERTIFICATE_PEM.getBytes(StandardCharsets.UTF_8)) + "\nsudo: unable to resolve host control-1\n"));

            Assert.assertEquals(CERTIFICATE_PEM, worker.signCertificate("cmd"));
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testSignCertificateRefusesOutputThatIsNotACertificate() {
        stubControlNodeAccess();
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(File.class),
                    Mockito.isNull(), Mockito.eq("cmd"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenReturn(new Pair<>(true, "certificate: bm90IGEgY2VydA==\n"));

            worker.signCertificate("cmd");
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testSignCertificateFailsWhenTheControlNodeDoesNotSign() {
        stubControlNodeAccess();
        try (MockedStatic<SshHelper> ssh = Mockito.mockStatic(SshHelper.class)) {
            ssh.when(() -> SshHelper.sshExecute(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(File.class),
                    Mockito.isNull(), Mockito.eq("cmd"), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenReturn(new Pair<>(false, "error: no certificate"));

            worker.signCertificate("cmd");
        }
    }
}
