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

import java.util.List;

import org.apache.cloudstack.acl.ApiKeyPairPermissionVO;
import org.apache.cloudstack.acl.ApiKeyPairVO;
import org.apache.cloudstack.acl.RoleService;
import org.apache.cloudstack.acl.dao.ApiKeyPairDao;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.UpdateKubernetesClusterCmd;
import org.apache.cloudstack.context.CallContext;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountService;
import com.cloud.user.User;
import com.cloud.user.UserAccount;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;

@RunWith(MockitoJUnitRunner.Silent.class)
public class KubernetesClusterApiKeyTest {

    private static final long CLUSTER_ID = 1L;
    private static final long ACCOUNT_ID = 2L;
    private static final long USER_ID = 3L;
    private static final String DETAIL = KubernetesClusterManagerImpl.SERVICE_API_KEY_PAIR_ID;

    @Mock
    KubernetesClusterDao kubernetesClusterDao;
    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    ApiKeyPairDao apiKeyPairDao;
    @Mock
    AccountService accountService;
    @Mock
    AccountManager accountManager;
    @Mock
    RoleService roleService;
    @Mock
    KubernetesClusterVO cluster;
    @Mock
    UpdateKubernetesClusterCmd cmd;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl manager;

    private GlobalLock lock;
    private MockedStatic<GlobalLock> globalLockMock;

    private final ApiKeyPairVO sharedKey = keyPair(10L, "Active key pair");
    private final ApiKeyPairVO clusterKey = keyPair(11L, "CKS-uuid");
    private final ApiKeyPairVO newKey = keyPair(12L, "CKS-uuid");
    private final ApiKeyPairVO userKey = keyPair(13L, "registered by the user");

    private static ApiKeyPairVO keyPair(long id, String name) {
        ApiKeyPairVO keyPair = Mockito.mock(ApiKeyPairVO.class);
        Mockito.when(keyPair.getId()).thenReturn(id);
        Mockito.when(keyPair.getName()).thenReturn(name);
        Mockito.when(keyPair.getApiKey()).thenReturn("api" + id);
        Mockito.when(keyPair.getSecretKey()).thenReturn("secret" + id);
        return keyPair;
    }

    @Before
    public void setUp() {
        EntityManager entityManager = Mockito.mock(EntityManager.class);
        Mockito.when(entityManager.findById(Mockito.eq(User.class), Mockito.anyLong())).thenReturn(Mockito.mock(User.class));
        Mockito.when(entityManager.findById(Mockito.eq(Account.class), Mockito.anyLong())).thenReturn(Mockito.mock(Account.class));
        CallContext.init(entityManager);
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
        lock = Mockito.mock(GlobalLock.class);
        Mockito.when(lock.lock(Mockito.anyInt())).thenReturn(true);
        globalLockMock = Mockito.mockStatic(GlobalLock.class);
        globalLockMock.when(() -> GlobalLock.getInternLock(Mockito.anyString())).thenReturn(lock);
        // The clusters' key pairs have rules, the others are unrestricted
        for (long id : new long[]{11L, 12L}) {
            Mockito.doReturn(List.of(new ApiKeyPairPermissionVO())).when(accountService).getAllExplicitKeyPairPermissions(id);
        }
        Mockito.when(roleService.isEnabled()).thenReturn(true);
        Mockito.when(cluster.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(cluster.getUuid()).thenReturn("uuid");
        Mockito.when(cluster.getAccountId()).thenReturn(ACCOUNT_ID);
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(cluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.CloudManaged);
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(cluster);
        Mockito.when(kubernetesClusterDao.listForCleanupByAccount(ACCOUNT_ID)).thenReturn(List.of(cluster));
        Account account = Mockito.mock(Account.class);
        Mockito.when(account.getAccountName()).thenReturn("acc");
        Mockito.when(account.getType()).thenReturn(Account.Type.NORMAL);
        Mockito.when(accountService.getActiveAccountById(ACCOUNT_ID)).thenReturn(account);
        UserAccount user = Mockito.mock(UserAccount.class);
        Mockito.when(user.getId()).thenReturn(USER_ID);
        Mockito.when(accountService.getActiveUserAccount(Mockito.eq("acc-kubeadmin"), Mockito.anyLong())).thenReturn(user);
        Mockito.when(accountService.createApiKeyPairWithAllowedApis(Mockito.eq(USER_ID), Mockito.eq("CKS-uuid"), Mockito.anyString(),
                Mockito.eq(KubernetesClusterApiKeyPermissions.ALLOWED_APIS))).thenReturn(newKey);
        Mockito.doAnswer(i -> {
            setClusterKey(i.getArgument(0), i.getArgument(2));
            return null;
        }).when(kubernetesClusterDetailsDao).addDetail(Mockito.anyLong(), Mockito.eq(DETAIL), Mockito.anyString(), Mockito.eq(false));
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(cmd.isRotateApiKey()).thenReturn(true);
        Mockito.doNothing().when(manager).replaceKeysInCluster(Mockito.any(), Mockito.any());
    }

    @After
    public void tearDown() {
        globalLockMock.close();
        CallContext.unregister();
    }

    private void setClusterKey(long clusterId, String keyPairId) {
        Mockito.when(kubernetesClusterDetailsDao.findDetail(clusterId, DETAIL))
                .thenReturn(new KubernetesClusterDetailsVO(clusterId, DETAIL, keyPairId, false));
    }

    private void setUserKeys(ApiKeyPairVO... keyPairs) {
        Mockito.when(apiKeyPairDao.listByUserId(USER_ID)).thenReturn(List.of(keyPairs));
    }

    @Test
    public void allowedApisAreResolvedNames() {
        List<String> apis = KubernetesClusterApiKeyPermissions.ALLOWED_APIS;
        Assert.assertTrue(apis.containsAll(List.of("listCapabilities", "createLoadBalancerRule", "createVolume", "scaleKubernetesCluster")));
        Assert.assertFalse(apis.contains("deployVirtualMachine"));
        Assert.assertFalse(apis.contains("registerUserKeys"));
        Assert.assertTrue(apis.stream().noneMatch(api -> api.contains(".") || api.contains("*")));
    }

    @Test
    public void projectRoleAllowsAllTheComponentApis() {
        List<Class<?>> roleApis = KubernetesClusterManagerImpl.PROJECT_KUBERNETES_ACCOUNT_ROLE_ALLOWED_APIS;
        Assert.assertTrue(roleApis.containsAll(KubernetesClusterApiKeyPermissions.CLOUD_PROVIDER_APIS));
        Assert.assertTrue(roleApis.containsAll(KubernetesClusterApiKeyPermissions.CSI_DRIVER_APIS));
        Assert.assertTrue(roleApis.containsAll(KubernetesClusterApiKeyPermissions.CLUSTER_AUTOSCALER_APIS));
    }

    @Test
    public void newClusterGetsItsOwnKeyEvenIfSharedKeyExists() {
        setUserKeys(sharedKey);
        Assert.assertArrayEquals(new String[]{"api12", "secret12"}, manager.getServiceUserKeys(cluster, false));
        Mockito.verify(kubernetesClusterDetailsDao).addDetail(CLUSTER_ID, DETAIL, "12", false);
    }

    @Test
    public void newClusterKeyAllowsAllApisWithoutDynamicRoles() {
        Mockito.when(roleService.isEnabled()).thenReturn(false);
        Mockito.when(accountService.createApiKeyPairWithAllowedApis(USER_ID, "CKS-uuid", "API key pair of Kubernetes cluster null",
                List.of("*"))).thenReturn(newKey);
        Assert.assertArrayEquals(new String[]{"api12", "secret12"}, manager.getServiceUserKeys(cluster, false));
    }

    @Test
    public void existingClusterKeepsSharedKeyAndIgnoresOtherClustersKeys() {
        setUserKeys(clusterKey, sharedKey);
        Assert.assertArrayEquals(new String[]{"api10", "secret10"}, manager.getServiceUserKeys(cluster, true));
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).addDetail(Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    public void clusterWithOwnKeyUsesIt() {
        setClusterKey(CLUSTER_ID, "11");
        Mockito.when(apiKeyPairDao.findById(11L)).thenReturn(clusterKey);
        Assert.assertArrayEquals(new String[]{"api11", "secret11"}, manager.getServiceUserKeys(cluster, true));
    }

    @Test
    public void rotateDeletesOldAndSharedKeysButNotUserKeys() {
        setClusterKey(CLUSTER_ID, "11");
        setUserKeys(userKey, newKey, clusterKey, sharedKey);
        Assert.assertTrue(manager.updateKubernetesCluster(cmd));
        Mockito.verify(manager).replaceKeysInCluster(cluster, newKey);
        Mockito.verify(accountService).deleteApiKey(clusterKey);
        Mockito.verify(accountService).deleteApiKey(sharedKey);
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(newKey);
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(userKey);
    }

    @Test
    public void rotateKeepsSharedKeyUsedByAnotherCluster() {
        KubernetesClusterVO other = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(other.getId()).thenReturn(5L);
        Mockito.when(kubernetesClusterDao.listForCleanupByAccount(ACCOUNT_ID)).thenReturn(List.of(cluster, other));
        setUserKeys(newKey, sharedKey);
        Assert.assertTrue(manager.updateKubernetesCluster(cmd));
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(sharedKey);
    }

    @Test
    public void failedRotationKeepsAllKeys() {
        setUserKeys(newKey, clusterKey, sharedKey);
        Mockito.doThrow(new CloudRuntimeException("ssh")).when(manager).replaceKeysInCluster(Mockito.any(), Mockito.any());
        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesCluster(cmd));
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(Mockito.any(ApiKeyPairVO.class));
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).addDetail(Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    public void concurrentRotationIsRejected() {
        Mockito.when(lock.lock(Mockito.anyInt())).thenReturn(false);
        Assert.assertThrows(CloudRuntimeException.class, () -> manager.updateKubernetesCluster(cmd));
        Mockito.verify(manager, Mockito.never()).replaceKeysInCluster(Mockito.any(), Mockito.any());
        Mockito.verify(lock, Mockito.never()).unlock();
        Mockito.verify(lock).releaseRef();
    }

    @Test
    public void rotateIsRejectedForUnsupportedClusters() {
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Stopped);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd));
        Mockito.when(cluster.getState()).thenReturn(KubernetesCluster.State.Running);
        Mockito.when(cluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.ExternalManaged);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd));
        Mockito.when(cluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.CloudManaged);
        Mockito.when(cmd.isRotateApiKey()).thenReturn(false);
        Assert.assertThrows(InvalidParameterValueException.class, () -> manager.updateKubernetesCluster(cmd));
    }

    @Test
    public void destroyDeletesOnlyTheClusterKeys() {
        setUserKeys(clusterKey, sharedKey, userKey);
        manager.deleteClusterApiKeysOnDestroy(cluster);
        Mockito.verify(accountService).deleteApiKey(clusterKey);
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(sharedKey);
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(userKey);
    }
}
