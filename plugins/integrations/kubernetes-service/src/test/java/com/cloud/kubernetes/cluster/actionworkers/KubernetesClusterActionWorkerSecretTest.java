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
import java.nio.charset.StandardCharsets;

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
import com.cloud.projects.ProjectService;
import com.cloud.projects.ProjectVO;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.Pair;
import com.cloud.utils.ssh.SshHelper;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterActionWorkerSecretTest {

    private static final String API_KEY = "cluster-api-key";
    private static final String SECRET_KEY = "cluster-secret-key";
    private static final String[] KEYS = {API_KEY, SECRET_KEY};

    @Mock
    KubernetesClusterManagerImpl kubernetesClusterManager;
    @Mock
    KubernetesCluster kubernetesCluster;
    @Mock
    AccountDao accountDao;
    @Mock
    ProjectService projectService;

    KubernetesClusterActionWorker actionWorker;

    @Before
    public void setUp() {
        Mockito.when(kubernetesCluster.getAccountId()).thenReturn(2L);
        actionWorker = Mockito.spy(new KubernetesClusterActionWorker(kubernetesCluster, kubernetesClusterManager));
        actionWorker.accountDao = accountDao;
        actionWorker.projectService = projectService;
    }

    private void mockAccount(Account.Type type) {
        AccountVO account = Mockito.mock(AccountVO.class);
        Mockito.when(account.getType()).thenReturn(type);
        Mockito.when(accountDao.findById(2L)).thenReturn(account);
    }

    private void mockControlNode(File keyFile) {
        Mockito.doReturn(keyFile).when(actionWorker).getManagementServerSshPublicKeyFile();
        Mockito.doReturn(new Pair<>("10.0.0.1", 2222)).when(actionWorker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn("cloud").when(actionWorker).getControlNodeLoginUser();
    }

    private ArgumentCaptor<String> mockSecretScript(MockedStatic<SshHelper> sshHelper, boolean success, String output) {
        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        sshHelper.when(() -> SshHelper.sshExecute(Mockito.eq("10.0.0.1"), Mockito.eq(2222), Mockito.eq("cloud"), Mockito.any(),
                Mockito.isNull(), command.capture(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())).thenReturn(new Pair<>(success, output));
        return command;
    }

    @Test
    public void testCreateCloudStackSecretLeavesSecretOfClusterWithoutOwnKeyPair() {
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            Assert.assertTrue(actionWorker.createCloudStackSecret(null));
            sshHelper.verifyNoInteractions();
        }
    }

    @Test
    public void testCreateCloudStackSecretCopiesKeysAsFileAndKeepsThemOffCommandLine() throws Exception {
        mockAccount(Account.Type.NORMAL);
        File keyFile = Mockito.mock(File.class);
        mockControlNode(keyFile);
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            ArgumentCaptor<byte[]> data = ArgumentCaptor.forClass(byte[].class);
            ArgumentCaptor<String> file = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> command = mockSecretScript(sshHelper, true, "cloudstack-secret stored\n");

            Assert.assertTrue(actionWorker.createCloudStackSecret(KEYS));

            sshHelper.verify(() -> SshHelper.scpTo(Mockito.eq("10.0.0.1"), Mockito.eq(2222), Mockito.eq("cloud"), Mockito.eq(keyFile),
                    Mockito.isNull(), Mockito.eq("~/"), data.capture(), file.capture(), Mockito.eq("0600")));
            String config = new String(data.getValue(), StandardCharsets.UTF_8);
            Assert.assertTrue(config.contains("api-key = " + API_KEY + "\n"));
            Assert.assertTrue(config.contains("secret-key = " + SECRET_KEY + "\n"));
            Assert.assertTrue(file.getValue().startsWith("cloud-config-"));
            Assert.assertEquals(String.format("{ rm -f ~/%1$s; sudo /opt/bin//deploy-cloudstack-secret; } < ~/%1$s", file.getValue()), command.getValue());
            Assert.assertFalse(command.getValue().contains(API_KEY));
            Assert.assertFalse(command.getValue().contains(SECRET_KEY));
        }
    }

    @Test
    public void testCreateCloudStackSecretAcceptsExistingSecret() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockSecretScript(sshHelper, true, "cloudstack-secret exists\n");

            Assert.assertTrue(actionWorker.createCloudStackSecret(KEYS));
        }
    }

    @Test
    public void testStoreCloudStackSecretWithRestartAsksScriptToReplaceSecretAndRestartComponents() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            String output = "cloudstack-secret stored\nUnable to restart deployment/cloud-controller-manager\n";
            ArgumentCaptor<String> command = mockSecretScript(sshHelper, false, output);

            Assert.assertEquals(output, actionWorker.storeCloudStackSecret(KEYS, true));

            Assert.assertTrue(command.getValue().matches("\\{ rm -f ~/(cloud-config-[0-9a-f-]{36}); sudo /opt/bin//deploy-cloudstack-secret --restart; } < ~/\\1"));
        }
    }

    @Test
    public void testStoreCloudStackSecretWithRestartDoesNotAcceptExistingSecret() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockSecretScript(sshHelper, true, "cloudstack-secret exists\n");

            Assert.assertNull(actionWorker.storeCloudStackSecret(KEYS, true));
        }
    }

    /**
     * An older script exits successfully without replacing an existing secret.
     */
    @Test
    public void testStoreCloudStackSecretCountsSecretNotStoredWhenScriptDoesNotReportIt() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            mockSecretScript(sshHelper, true, "secret/cloudstack-secret\n");

            Assert.assertNull(actionWorker.storeCloudStackSecret(KEYS, true));
        }
    }

    @Test
    public void testStoreCloudStackSecretRemovesKeysFileWhenScriptDoesNotRun() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
            sshHelper.when(() -> SshHelper.sshExecute(Mockito.eq("10.0.0.1"), Mockito.eq(2222), Mockito.eq("cloud"), Mockito.any(),
                    Mockito.isNull(), command.capture(), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt()))
                    .thenThrow(new RuntimeException("Connection reset")).thenReturn(new Pair<>(true, ""));

            Assert.assertNull(actionWorker.storeCloudStackSecret(KEYS, false));

            Assert.assertTrue(command.getValue().matches("rm -f ~/cloud-config-[0-9a-f-]{36}"));
        }
    }

    @Test
    public void testStoreCloudStackSecretRemovesKeysFileWhenCopyFails() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            ArgumentCaptor<String> file = ArgumentCaptor.forClass(String.class);
            sshHelper.when(() -> SshHelper.scpTo(Mockito.anyString(), Mockito.anyInt(), Mockito.anyString(), Mockito.any(), Mockito.isNull(),
                    Mockito.anyString(), Mockito.any(byte[].class), file.capture(), Mockito.anyString())).thenThrow(new RuntimeException("Connection reset"));
            ArgumentCaptor<String> command = mockSecretScript(sshHelper, true, "");

            Assert.assertNull(actionWorker.storeCloudStackSecret(KEYS, false));

            Assert.assertEquals(String.format("rm -f ~/%s", file.getValue()), command.getValue());
        }
    }

    @Test
    public void testStoreCloudStackSecretLeavesRemovalToScriptThatRan() {
        mockAccount(Account.Type.NORMAL);
        mockControlNode(Mockito.mock(File.class));
        try (MockedStatic<SshHelper> sshHelper = Mockito.mockStatic(SshHelper.class)) {
            ArgumentCaptor<String> command = mockSecretScript(sshHelper, false, "error: the server is currently unable to handle the request");

            Assert.assertNull(actionWorker.storeCloudStackSecret(KEYS, false));

            Assert.assertEquals(1, command.getAllValues().size());
        }
    }

    @Test
    public void testGetCloudConfigAddsProjectOfProjectOwnedCluster() {
        mockAccount(Account.Type.PROJECT);
        ProjectVO project = Mockito.mock(ProjectVO.class);
        Mockito.when(project.getUuid()).thenReturn("project-uuid");
        Mockito.when(projectService.findByProjectAccountId(Mockito.anyLong())).thenReturn(project);

        Assert.assertTrue(actionWorker.getCloudConfig(KEYS).endsWith("project-id = project-uuid\n"));
    }

    @Test
    public void testGetCloudConfigHasNoProjectForAccountOwnedCluster() {
        mockAccount(Account.Type.NORMAL);

        String config = actionWorker.getCloudConfig(KEYS);

        Assert.assertTrue(config.startsWith("[Global]\napi-url = "));
        Assert.assertFalse(config.contains("project-id"));
    }
}
