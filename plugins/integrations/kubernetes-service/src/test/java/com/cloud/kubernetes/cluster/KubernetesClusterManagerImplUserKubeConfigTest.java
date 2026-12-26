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

package com.cloud.kubernetes.cluster;

import java.lang.reflect.Field;
import java.util.Map;

import org.apache.cloudstack.api.command.user.kubernetes.cluster.GetKubernetesClusterConfigCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.commons.codec.binary.Base64;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.PermissionDeniedException;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import com.cloud.utils.exception.CloudRuntimeException;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterManagerImplUserKubeConfigTest {

    private static final long CLUSTER_ID = 1L;
    private static final long CALLER_ID = 7L;
    private static final String ADMIN_KUBECONFIG = "admin kubeconfig";

    @Mock
    KubernetesClusterDao kubernetesClusterDao;
    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    KubernetesSupportedVersionDao kubernetesSupportedVersionDao;
    @Mock
    AccountManager accountManager;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl kubernetesClusterManager;

    @Mock
    KubernetesClusterVO cluster;
    @Mock
    GetKubernetesClusterConfigCmd cmd;
    Account caller;
    User callingUser;

    @Before
    public void setUp() throws Exception {
        caller = Mockito.mock(Account.class);
        Mockito.when(caller.getId()).thenReturn(CALLER_ID);
        callingUser = Mockito.mock(User.class);
        CallContext.register(callingUser, caller);
        setDefault(KubernetesClusterService.KubernetesServiceEnabled, "true");
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigEnabled, "true");
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(Mockito.anyLong(), Mockito.eq("kubeConfigData")))
                .thenReturn(new KubernetesClusterDetailsVO(CLUSTER_ID, "kubeConfigData", Base64.encodeBase64String(ADMIN_KUBECONFIG.getBytes()), false));
    }

    @After
    public void tearDown() throws Exception {
        CallContext.unregister();
        setDefault(KubernetesClusterService.KubernetesServiceEnabled, "false");
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigEnabled, "false");
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigValidity, "24");
    }

    private static void setDefault(ConfigKey<?> configKey, String value) throws Exception {
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(configKey, value);
    }

    private void callerMayScale(boolean mayScale, String apiKey) {
        Mockito.when(cmd.getFullUrlParams()).thenReturn(apiKey == null ? Map.of() : Map.of("apiKey", apiKey));
        if (!mayScale) {
            Mockito.doThrow(PermissionDeniedException.class).when(accountManager).checkApiAccess(callingUser, "scaleKubernetesCluster", apiKey);
        }
    }

    private void stubIssue() {
        Mockito.doReturn("user kubeconfig").when(kubernetesClusterManager)
                .issueUserKubeConfig(Mockito.eq(cluster), Mockito.eq(ADMIN_KUBECONFIG), Mockito.eq(caller), Mockito.anyBoolean());
    }

    @Test
    public void testGetConfigReturnsTheAdminKubeConfigWhenUserKubeConfigsAreOff() throws Exception {
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigEnabled, "false");

        Assert.assertEquals(ADMIN_KUBECONFIG, kubernetesClusterManager.getKubernetesClusterConfig(cmd).getConfigData());
        Mockito.verify(kubernetesClusterManager, Mockito.never()).issueUserKubeConfig(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    public void testGetConfigReturnsTheAdminKubeConfigToARootAdminWhoMayScale() {
        callerMayScale(true, null);
        Mockito.when(accountManager.isRootAdmin(CALLER_ID)).thenReturn(true);

        Assert.assertEquals(ADMIN_KUBECONFIG, kubernetesClusterManager.getKubernetesClusterConfig(cmd).getConfigData());
    }

    @Test
    public void testGetConfigIssuesAClusterAdminKubeConfigToAUserWhoMayScale() {
        callerMayScale(true, null);
        stubIssue();

        Assert.assertEquals("user kubeconfig", kubernetesClusterManager.getKubernetesClusterConfig(cmd).getConfigData());
        Mockito.verify(kubernetesClusterManager).issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, true);
    }

    @Test
    public void testGetConfigIssuesAViewKubeConfigToAReadOnlyRootAdmin() {
        callerMayScale(false, null);
        Mockito.lenient().when(accountManager.isRootAdmin(CALLER_ID)).thenReturn(true);
        stubIssue();

        Assert.assertEquals("user kubeconfig", kubernetesClusterManager.getKubernetesClusterConfig(cmd).getConfigData());
        Mockito.verify(kubernetesClusterManager).issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, false);
    }

    @Test
    public void testGetConfigChecksScaleAgainstTheCallersApiKey() {
        callerMayScale(false, "scoped-key");
        stubIssue();

        kubernetesClusterManager.getKubernetesClusterConfig(cmd);

        Mockito.verify(kubernetesClusterManager).issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, false);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testIssueUserKubeConfigRefusesAValidityBelowOneHour() throws Exception {
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigValidity, "0");

        kubernetesClusterManager.issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, true);
    }

    @Test(expected = CloudRuntimeException.class)
    public void testIssueUserKubeConfigRefusesAValidityAboveOneYear() throws Exception {
        setDefault(KubernetesClusterService.KubernetesClusterUserKubeConfigValidity, "8761");

        kubernetesClusterManager.issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, true);
    }

    @Test
    public void testIssueUserKubeConfigRefusesKubernetesOlderThan122() {
        KubernetesSupportedVersionVO version = Mockito.mock(KubernetesSupportedVersionVO.class);
        Mockito.when(version.getSemanticVersion()).thenReturn("1.21.14");
        Mockito.when(kubernetesSupportedVersionDao.findById(Mockito.anyLong())).thenReturn(version);

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class,
                () -> kubernetesClusterManager.issueUserKubeConfig(cluster, ADMIN_KUBECONFIG, caller, true));
        Assert.assertTrue(e.getMessage().contains("1.22.0"));
    }
}
