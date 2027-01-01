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
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.userdata.UserDataManager;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;

/**
 * The worker user data of an add-node: its size is checked before the cluster is taken.
 */
@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterAddWorkerUserDataTest {

    private static final long NETWORK_ID = 7L;
    private static final String CONTROL_NODE_IP = "10.1.1.5";
    private static final String JOIN_TOKEN = "tok123.abcdefghij012345";
    private static final String JOIN_CA_CERT_HASH = "sha256:" + "ab".repeat(32);

    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private NetworkDao networkDao;
    @Mock
    private NetworkVO network;
    @Mock
    private IpAddress publicIp;

    private KubernetesClusterAddWorker worker;
    private String template;

    @Before
    public void setUp() throws Exception {
        Mockito.lenient().when(kubernetesCluster.getName()).thenReturn("k8s");
        Mockito.lenient().when(kubernetesCluster.getNetworkId()).thenReturn(NETWORK_ID);
        worker = Mockito.spy(new KubernetesClusterAddWorker(kubernetesCluster, clusterManager));
        worker.networkDao = networkDao;
        worker.templateDao = Mockito.mock(VMTemplateDao.class);
        worker.configurationDao = Mockito.mock(ConfigurationDao.class);
        worker.kubernetesClusterDetailsDao = Mockito.mock(KubernetesClusterDetailsDao.class);
        worker.kubernetesSupportedVersionDao = Mockito.mock(KubernetesSupportedVersionDao.class);
        VMTemplateVO clusterTemplate = Mockito.mock(VMTemplateVO.class);
        Mockito.lenient().when(clusterTemplate.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);
        worker.clusterTemplate = clusterTemplate;
        Mockito.lenient().when(worker.configurationDao.getValue("ssh.publickey")).thenReturn("ssh-rsa AAAAB3NzaC1yc2E management");
        Mockito.lenient().when(worker.kubernetesClusterDetailsDao.listDetails(Mockito.anyLong())).thenReturn(Collections.emptyList());
        Mockito.lenient().when(networkDao.findById(NETWORK_ID)).thenReturn(network);
        Mockito.lenient().doNothing().when(worker).init();
        Mockito.lenient().doReturn(publicIp).when(worker).getPublicIp(network);
        Mockito.lenient().doReturn(CONTROL_NODE_IP).when(worker).getControlVmPrivateIp();
        template = IOUtils.toString(getClass().getResourceAsStream("/conf/k8s-node.yml"), StandardCharsets.UTF_8);
    }

    /**
     * Lets an add run past the state change, the free-port check and the token, so that a check made only after
     * them is caught by the verifications rather than by an unstubbed call.
     */
    private void stubStepsAfterTheSizeCheck() {
        Mockito.lenient().doReturn(true).when(worker).transitToOperationState(Mockito.any());
        Mockito.lenient().doReturn(KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT).when(worker).getFreeNodeSshPort(network, publicIp);
        Mockito.lenient().doAnswer(invocation -> {
            worker.joinToken = JOIN_TOKEN;
            worker.joinCaCertHash = JOIN_CA_CERT_HASH;
            return null;
        }).when(worker).createJoinToken(Mockito.anyLong());
        Mockito.lenient().doReturn(CONTROL_NODE_IP).when(worker).getNodeJoinIp();
        Mockito.lenient().doNothing().when(worker).deleteJoinToken();
        Mockito.lenient().doNothing().when(worker).attachCksIsoForNodesAdditionToCluster(Mockito.anyList(), Mockito.anyLong(), Mockito.anyBoolean());
    }

    @Test
    public void testOversizedAddIsRefusedBeforeTheClusterIsTaken() throws IOException {
        String oversized = template + "  - echo " + RandomStringUtils.randomAlphanumeric(30000) + "\n";
        Mockito.doReturn(oversized).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        stubStepsAfterTheSizeCheck();

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.addNodesToCluster(List.of(1L), false, false));

        Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("User data for worker node of Kubernetes cluster k8s is "));
        Mockito.verify(worker, Mockito.never()).transitToOperationState(Mockito.any());
        Mockito.verify(worker, Mockito.never()).stateTransitTo(Mockito.anyLong(), Mockito.any());
        Mockito.verify(worker, Mockito.never()).createJoinToken(Mockito.anyLong());
        Mockito.verify(worker, Mockito.never()).attachCksIsoForNodesAdditionToCluster(Mockito.anyList(), Mockito.anyLong(), Mockito.anyBoolean());
    }

    @Test
    public void testAddChecksThePlaceholderUserDataFirstAndRendersTheRealOneBeforeTheIsoAttach() throws IOException {
        Mockito.doReturn(template).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        stubStepsAfterTheSizeCheck();
        Mockito.doThrow(new CloudRuntimeException("stop")).when(worker).attachCksIsoForNodesAdditionToCluster(Mockito.anyList(), Mockito.anyLong(), Mockito.anyBoolean());

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.addNodesToCluster(List.of(1L), false, false));

        Assert.assertEquals("stop", e.getMessage());
        InOrder inOrder = Mockito.inOrder(worker);
        inOrder.verify(worker).getNodeUserData(Mockito.anyString(), Mockito.eq(CONTROL_NODE_IP),
                Mockito.eq(KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER), Mockito.eq(KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER));
        inOrder.verify(worker).transitToOperationState(KubernetesCluster.Event.AddNodeRequested);
        inOrder.verify(worker).createJoinToken(Mockito.anyLong());
        inOrder.verify(worker).getNodeUserData(Mockito.anyString(), Mockito.eq(CONTROL_NODE_IP), Mockito.eq(JOIN_TOKEN), Mockito.eq(JOIN_CA_CERT_HASH));
        inOrder.verify(worker).attachCksIsoForNodesAdditionToCluster(List.of(1L), 0L, false);
    }

    /**
     * With the placeholder user data at the limit, a node that joins on a longer IP than the control node's is over
     * it. That is only found once the cluster is taken and the token exists; the token is then deleted.
     */
    @Test
    public void testAddChecksTheRealUserDataWhenTheNodeJoinsOnAnotherIp() throws IOException {
        Mockito.doReturn(template).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        String placeholderUserData = worker.getNodeUserData(worker.getNodeConfig(false), CONTROL_NODE_IP,
                KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER, KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER);
        int size = Base64.decodeBase64(placeholderUserData).length;
        int maxSize = UserDataManager.VM_USERDATA_MAX_LENGTH.value() / 4 * 3;
        String atTheLimit = template + "  - echo " + "a".repeat(maxSize - size - "  - echo \n".length()) + "\n";
        Mockito.doReturn(atTheLimit).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        stubStepsAfterTheSizeCheck();
        Mockito.doReturn("192.168.100.200").when(worker).getNodeJoinIp();

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, () -> worker.addNodesToCluster(List.of(1L), false, false));

        Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("User data for worker node of Kubernetes cluster k8s is "));
        InOrder inOrder = Mockito.inOrder(worker);
        inOrder.verify(worker).getNodeUserData(Mockito.anyString(), Mockito.eq(CONTROL_NODE_IP),
                Mockito.eq(KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER), Mockito.eq(KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER));
        inOrder.verify(worker).transitToOperationState(KubernetesCluster.Event.AddNodeRequested);
        inOrder.verify(worker).createJoinToken(Mockito.anyLong());
        inOrder.verify(worker).getNodeUserData(Mockito.anyString(), Mockito.eq("192.168.100.200"), Mockito.eq(JOIN_TOKEN), Mockito.eq(JOIN_CA_CERT_HASH));
        inOrder.verify(worker).deleteJoinToken();
        Mockito.verify(worker, Mockito.never()).attachCksIsoForNodesAdditionToCluster(Mockito.anyList(), Mockito.anyLong(), Mockito.anyBoolean());
    }

    /**
     * The placeholders are taken from a join command as kubeadm prints it, whose token and hash have fixed lengths.
     */
    @Test
    public void testPlaceholdersHaveTheFormatOfAJoinCommand() {
        Pair<String, String> parsed = KubernetesClusterUtil.parseJoinCommand(String.format("kubeadm join %s:6443 --token %s --discovery-token-ca-cert-hash %s",
                CONTROL_NODE_IP, KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER, KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER));

        Assert.assertNotNull(parsed);
        Assert.assertEquals(KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER, parsed.first());
        Assert.assertEquals(KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER, parsed.second());
    }

    @Test
    public void testPlaceholderAndRealUserDataHaveTheSameLength() throws Exception {
        Mockito.doReturn(template).when(worker).readK8sConfigFile("/conf/k8s-node.yml");
        String nodeConfig = worker.getNodeConfig(false);
        int placeholderLength = worker.getNodeUserData(nodeConfig, CONTROL_NODE_IP,
                KubernetesClusterAddWorker.JOIN_TOKEN_PLACEHOLDER, KubernetesClusterAddWorker.JOIN_CA_CERT_HASH_PLACEHOLDER).length();
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);

        for (int i = 0; i < 10; i++) {
            String token = KubernetesClusterUtil.generateBootstrapToken();
            String caCertHash = KubernetesClusterUtil.getCaCertHash(rsa.generateKeyPair().getPublic());
            String base64UserData = worker.getNodeUserData(nodeConfig, CONTROL_NODE_IP, token, caCertHash);

            Assert.assertEquals(placeholderLength, base64UserData.length());
            String cloudConfig = new String(Base64.decodeBase64(base64UserData), StandardCharsets.UTF_8);
            Assert.assertTrue(cloudConfig.contains(String.format("kubeadm join %s:6443 --token %s --discovery-token-ca-cert-hash %s", CONTROL_NODE_IP, token, caCertHash)));
        }
    }
}
