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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.userdata.UserDataManager;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.utils.exception.CloudRuntimeException;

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

    KubernetesCluster kubernetesCluster;

    KubernetesClusterActionWorker actionWorker = null;

    final static Long DEFAULT_ID = 1L;

    @Before
    public void setUp() throws Exception {
        kubernetesClusterManager.kubernetesClusterDao = kubernetesClusterDao;
        kubernetesClusterManager.kubernetesSupportedVersionDao = kubernetesSupportedVersionDao;
        kubernetesClusterManager.kubernetesClusterDetailsDao = kubernetesClusterDetailsDao;
        kubernetesClusterManager.kubernetesClusterVmMapDao = kubernetesClusterVmMapDao;
        kubernetesCluster = Mockito.mock(KubernetesCluster.class);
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
    public void testValidateNodeUserDataLengthUnderLimit() {
        actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', UserDataManager.VM_USERDATA_MAX_LENGTH.value() - 1), KubernetesClusterNodeType.CONTROL);
    }

    @Test
    public void testValidateNodeUserDataLengthAtLimit() {
        actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', UserDataManager.VM_USERDATA_MAX_LENGTH.value()), KubernetesClusterNodeType.WORKER);
    }

    @Test
    public void testValidateNodeUserDataLengthOverLimit() {
        Mockito.when(kubernetesCluster.getName()).thenReturn("test-cluster");
        int limit = UserDataManager.VM_USERDATA_MAX_LENGTH.value();
        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class, () ->
                actionWorker.validateNodeUserDataLength(StringUtils.repeat('a', limit + 1), KubernetesClusterNodeType.ETCD));
        Assert.assertEquals(String.format("User data for etcd node of Kubernetes cluster test-cluster is %d bytes after base64 encoding, over vm.userdata.max.length (%d). Raise vm.userdata.max.length.",
                limit + 1, limit), e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowKeepsInvalidParameterMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Provisioning failed", null, null, new InvalidParameterValueException("User data is too big")));
        Assert.assertEquals("Provisioning failed: User data is too big", e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowDropsOtherCauseMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Provisioning failed", null, null, new CloudRuntimeException("internal detail")));
        Assert.assertEquals("Provisioning failed", e.getMessage());
    }

    @Test
    public void testLogTransitStateAndThrowDoesNotRepeatCauseMessage() {
        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () ->
                actionWorker.logTransitStateAndThrow(Level.ERROR, "Scaling failed due to bad offering", null, null, new InvalidParameterValueException("bad offering")));
        Assert.assertEquals("Scaling failed due to bad offering", e.getMessage());
    }

    private static final String SCRIPT = "#!/bin/bash -e\n\nif [[ -f /home/cloud/success ]]; then\n  exit 0\nfi\n" +
            StringUtils.repeat("echo \"Waiting for the binaries\"; sleep 5\n", 20);

    private static String literalBlock(String value) {
        return "      " + value.replace("\n", "\n      ").replace("      \n", "\n").stripTrailing() + "\n";
    }

    private static String gunzipBase64(String value) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.decodeBase64(value)))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void testCompressWriteFilesContentEncodesScript() throws IOException {
        String config = "#cloud-config\nwrite_files:\n  - path: /opt/bin/setup\n    permissions: '0700'\n    content: |\n" +
                literalBlock(SCRIPT) + "\n\n  - path: /etc/conf.d/nfs\n    content: |\n      OPTS=\"\"\n    owner: root:root\n\nruncmd:\n  - /opt/bin/setup\n";

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        String[] lines = compressed.split("\n");
        Assert.assertEquals("    permissions: '0700'", lines[3]);
        Assert.assertEquals("    encoding: gz+b64", lines[4]);
        Assert.assertTrue(lines[5].startsWith("    content: "));
        Assert.assertEquals(SCRIPT, gunzipBase64(lines[5].substring("    content: ".length())));
        Assert.assertTrue(compressed.endsWith("  - path: /etc/conf.d/nfs\n    content: |\n      OPTS=\"\"\n    owner: root:root\n\nruncmd:\n  - /opt/bin/setup\n"));
        Assert.assertTrue(compressed.length() < config.length() / 2);
    }

    @Test
    public void testCompressWriteFilesContentKeepsIndentationBeyondTheBlocks() throws IOException {
        String value = "[Service]\n  ExecStart=/opt/bin/deploy\n\n  Restart=on-failure\n" + StringUtils.repeat("# comment\n", 40);
        String config = "write_files:\n  - path: /etc/systemd/system/x.service\n    content: |\n" + literalBlock(value);

        String[] lines = KubernetesClusterActionWorker.compressWriteFilesContent(config).split("\n");

        Assert.assertEquals(value, gunzipBase64(lines[3].substring("    content: ".length())));
    }

    @Test
    public void testCompressWriteFilesContentLeavesJinjaForCloudInit() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT + "url={{registry.url}}\n");
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEntryWithEncoding() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    encoding: b64\n    content: |\n" +
                literalBlock(StringUtils.repeat("IyEvYmluL2Jhc2gK\n", 40));
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEntryWithEncodingAsFirstKey() {
        String config = "write_files:\n  - encoding: b64\n    path: /opt/bin/setup\n    content: |\n" +
                literalBlock(StringUtils.repeat("IyEvYmluL2Jhc2gK\n", 40));
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    private static String block(String value, int indent) {
        String pad = " ".repeat(indent);
        return pad + value.replace("\n", "\n" + pad).replace(pad + "\n", "\n").stripTrailing() + "\n";
    }

    @Test
    public void testCompressWriteFilesContentLeavesBlocksWithCarriageReturnsOrWhitespaceLines() {
        String withCr = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT).replace("\n", "\r\n");
        String withSpaces = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT) + "        \n";
        Assert.assertEquals(withCr, KubernetesClusterActionWorker.compressWriteFilesContent(withCr));
        Assert.assertEquals(withSpaces, KubernetesClusterActionWorker.compressWriteFilesContent(withSpaces));
    }

    @Test
    public void testCompressWriteFilesContentLeavesEverythingOutsideWriteFiles() {
        // a runcmd script that writes YAML holds a "content: |" line of its own; another module's content key too
        String script = "cat > /etc/x.yaml <<EOF\ncontent: |\n" + block(SCRIPT, 2) + "EOF\n";
        String before = "#cloud-config\nruncmd:\n  - |\n" + block(script, 4) + "other_module:\n  content: |\n" + block(SCRIPT, 4);
        String config = before + "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT);

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        Assert.assertTrue(compressed.startsWith(before + "write_files:\n  - path: /opt/bin/setup\n    encoding: gz+b64\n"));
    }

    @Test
    public void testCompressWriteFilesContentLeavesOtherBlockScalarsInWriteFiles() {
        String other = "  - path: /opt/bin/setup\n    description: |\n      content: |\n" + block(SCRIPT, 8);
        String config = "write_files:\n" + other + "    content: |\n" + literalBlock(SCRIPT);

        String compressed = KubernetesClusterActionWorker.compressWriteFilesContent(config);

        Assert.assertTrue(compressed.startsWith("write_files:\n" + other + "    encoding: gz+b64\n"));
        Assert.assertEquals(1, StringUtils.countMatches(compressed, "encoding: gz+b64"));
    }

    @Test
    public void testCompressWriteFilesContentLeavesContentThatDoesNotShrink() {
        String config = "write_files:\n  - path: /etc/conf.d/nfs\n    content: |\n      OPTS_RPC_MOUNTD=\"\"\n";
        Assert.assertEquals(config, KubernetesClusterActionWorker.compressWriteFilesContent(config));
    }

    @Test
    public void testEncodeNodeUserData() {
        String config = "write_files:\n  - path: /opt/bin/setup\n    content: |\n" + literalBlock(SCRIPT);
        Assert.assertEquals(KubernetesClusterActionWorker.compressWriteFilesContent(config),
                new String(Base64.decodeBase64(KubernetesClusterActionWorker.encodeNodeUserData(config)), StandardCharsets.UTF_8));
    }
}
