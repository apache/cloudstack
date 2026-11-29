/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package com.cloud.kubernetes.cluster;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.cloudstack.acl.ApiKeyPairVO;
import org.apache.cloudstack.acl.RolePermissionEntity;
import org.apache.cloudstack.acl.RoleService;
import org.apache.cloudstack.acl.apikeypair.ApiKeyPair;
import org.apache.cloudstack.acl.dao.ApiKeyPairDao;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.command.admin.user.RegisterUserKeysCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.RotateKubernetesClusterKeysCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterActionWorker;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountService;
import com.cloud.user.User;
import com.cloud.user.UserAccount;
import com.cloud.utils.exception.CloudRuntimeException;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterManagerImplKeyPairTest {

    private static final long CLUSTER_ID = 10L;
    private static final long ROLE_ID = 4L;
    private static final String STORED = KubernetesClusterActionWorker.SECRET_STORED + "\n";
    private static final String RESTARTED = STORED + KubernetesClusterActionWorker.COMPONENTS_RESTARTED + "\n";

    @Mock
    KubernetesClusterDao kubernetesClusterDao;
    @Mock
    KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Mock
    AccountService accountService;
    @Mock
    AccountManager accountManager;
    @Mock
    RoleService roleService;
    @Mock
    ApiKeyPairDao apiKeyPairDao;

    @Spy
    @InjectMocks
    KubernetesClusterManagerImpl kubernetesClusterManager;

    @Mock
    KubernetesClusterVO kubernetesCluster;
    @Mock
    Account serviceAccount;

    @Before
    public void setUp() throws Exception {
        Field enabled = ConfigKey.class.getDeclaredField("_defaultValue");
        enabled.setAccessible(true);
        enabled.set(KubernetesClusterService.KubernetesServiceEnabled, "true");
        Mockito.when(kubernetesCluster.getId()).thenReturn(CLUSTER_ID);
    }

    private void mockRoleAllowingAllBut(String... deniedApis) {
        Mockito.when(serviceAccount.getRoleId()).thenReturn(ROLE_ID);
        RolePermissionEntity allow = Mockito.mock(RolePermissionEntity.class);
        Mockito.when(allow.getPermission()).thenReturn(RolePermissionEntity.Permission.ALLOW);
        Map<String, RolePermissionEntity> permissions = new HashMap<>();
        for (Class<?> api : KubernetesClusterManagerImpl.CLUSTER_KEY_PAIR_ALLOWED_APIS) {
            permissions.put(BaseCmd.getCommandNameByClass(api), allow);
        }
        for (Class<?> api : KubernetesClusterManagerImpl.CSI_KEY_PAIR_ALLOWED_APIS) {
            permissions.put(BaseCmd.getCommandNameByClass(api), allow);
        }
        for (String api : deniedApis) {
            permissions.remove(api);
        }
        Mockito.when(roleService.getRoleRulesAndPermissions(Mockito.any())).thenReturn(permissions);
    }

    private ApiKeyPair mockKeyPair(long id) {
        ApiKeyPair keyPair = Mockito.mock(ApiKeyPair.class);
        Mockito.lenient().when(keyPair.getId()).thenReturn(id);
        Mockito.lenient().when(keyPair.getApiKey()).thenReturn("api-" + id);
        Mockito.lenient().when(keyPair.getSecretKey()).thenReturn("secret-" + id);
        return keyPair;
    }

    private ApiKeyPair mockCurrentKeyPair(long id) {
        ApiKeyPair keyPair = mockKeyPair(id);
        Mockito.when(kubernetesClusterDetailsDao.findDetail(CLUSTER_ID, KubernetesClusterManagerImpl.KEY_PAIR_ID_DETAIL))
                .thenReturn(new KubernetesClusterDetailsVO(CLUSTER_ID, KubernetesClusterManagerImpl.KEY_PAIR_ID_DETAIL, String.valueOf(id), false));
        Mockito.when(accountService.getKeyPairById(id)).thenReturn(keyPair);
        return keyPair;
    }

    private RotateKubernetesClusterKeysCmd mockRotateCmd(KubernetesCluster.State state) {
        RotateKubernetesClusterKeysCmd cmd = Mockito.mock(RotateKubernetesClusterKeysCmd.class);
        Mockito.when(cmd.getId()).thenReturn(CLUSTER_ID);
        Mockito.when(cmd.getActualCommandName()).thenReturn(BaseCmd.getCommandNameByClass(RotateKubernetesClusterKeysCmd.class));
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(kubernetesCluster);
        Mockito.when(kubernetesCluster.getClusterType()).thenReturn(KubernetesCluster.ClusterType.CloudManaged);
        Mockito.when(kubernetesCluster.getState()).thenReturn(state);
        return cmd;
    }

    private void rotate(RotateKubernetesClusterKeysCmd cmd) {
        try (MockedStatic<CallContext> callContext = Mockito.mockStatic(CallContext.class)) {
            callContext.when(CallContext::current).thenReturn(Mockito.mock(CallContext.class));
            kubernetesClusterManager.rotateKubernetesClusterKeys(cmd);
        }
    }

    @Test
    public void testKeyPairAllowedApisLeaveOutVolumeApisWithoutCsi() {
        mockRoleAllowingAllBut();
        List<String> apis = kubernetesClusterManager.getKeyPairAllowedApis(kubernetesCluster, serviceAccount);
        Assert.assertTrue(apis.containsAll(List.of("createLoadBalancerRule", "listKubernetesClusters", "scaleKubernetesCluster", "queryAsyncJobResult")));
        Assert.assertEquals(KubernetesClusterManagerImpl.CLUSTER_KEY_PAIR_ALLOWED_APIS.size(), apis.size());
        Assert.assertFalse(apis.contains("createVolume"));
        Assert.assertFalse(apis.contains("listZones"));
    }

    @Test
    public void testKeyPairAllowedApisIncludeVolumeApisWithCsi() {
        mockRoleAllowingAllBut();
        Mockito.when(kubernetesCluster.isCsiEnabled()).thenReturn(true);
        List<String> apis = kubernetesClusterManager.getKeyPairAllowedApis(kubernetesCluster, serviceAccount);
        Assert.assertTrue(apis.containsAll(List.of("createVolume", "attachVolume", "createSnapshot", "listZones", "createLoadBalancerRule")));
    }

    @Test
    public void testKeyPairAllowedApisLeaveOutApisTheRoleDoesNotAllow() {
        mockRoleAllowingAllBut("listCapabilities", "createLBStickinessPolicy");
        List<String> apis = kubernetesClusterManager.getKeyPairAllowedApis(kubernetesCluster, serviceAccount);
        Assert.assertFalse(apis.contains("listCapabilities"));
        Assert.assertFalse(apis.contains("createLBStickinessPolicy"));
        Assert.assertTrue(apis.contains("createLoadBalancerRule"));
    }

    @Test(expected = CloudRuntimeException.class)
    public void testKeyPairAllowedApisRefuseRoleAllowingNone() {
        Mockito.when(serviceAccount.getRoleId()).thenReturn(ROLE_ID);
        Mockito.when(roleService.getRoleRulesAndPermissions(Mockito.any())).thenReturn(Map.of());
        kubernetesClusterManager.getKeyPairAllowedApis(kubernetesCluster, serviceAccount);
    }

    @Test
    public void testCreateKubernetesClusterKeyPairNamesItAfterClusterAndAllowsOnlyListedApis() {
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("cluster-uuid");
        Mockito.when(kubernetesCluster.getAccountId()).thenReturn(2L);
        Mockito.when(accountService.getActiveAccountById(2L)).thenReturn(serviceAccount);
        Mockito.when(serviceAccount.getType()).thenReturn(Account.Type.NORMAL);
        Mockito.doReturn(7L).when(kubernetesClusterManager).getServiceUserId(serviceAccount, false);
        Mockito.doReturn(List.of("listVirtualMachines", "createLoadBalancerRule")).when(kubernetesClusterManager)
                .getKeyPairAllowedApis(kubernetesCluster, serviceAccount);
        ApiKeyPair keyPair = mockKeyPair(5L);
        ArgumentCaptor<RegisterUserKeysCmd> cmd = ArgumentCaptor.forClass(RegisterUserKeysCmd.class);
        Mockito.when(accountService.createApiKeyAndSecretKey(cmd.capture())).thenReturn(keyPair);

        try (MockedStatic<CallContext> callContext = Mockito.mockStatic(CallContext.class)) {
            Assert.assertEquals(keyPair, kubernetesClusterManager.createKubernetesClusterKeyPair(kubernetesCluster));
            callContext.verify(() -> CallContext.register(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM));
        }

        Assert.assertEquals("cks-cluster-uuid", cmd.getValue().getName());
        Assert.assertEquals(Long.valueOf(7L), cmd.getValue().getUserId());
        Mockito.when(roleService.getRolePermission("ALLOW")).thenReturn(RolePermissionEntity.Permission.ALLOW);
        List<Map<String, Object>> rules = cmd.getValue().getRules();
        Assert.assertEquals(Set.of("listVirtualMachines", "createLoadBalancerRule"), rules.stream()
                .map(rule -> rule.get(ApiConstants.RULE).toString()).collect(Collectors.toSet()));
        Assert.assertTrue(rules.stream().allMatch(rule -> rule.get(ApiConstants.PERMISSION) == RolePermissionEntity.Permission.ALLOW));
    }

    @Test
    public void testRotateRecordsNewKeyPairAndDeletesTheOtherKeyPairsOfCluster() {
        RotateKubernetesClusterKeysCmd cmd = mockRotateCmd(KubernetesCluster.State.Running);
        ApiKeyPair newKeyPair = mockKeyPair(6L);
        Mockito.doReturn(newKeyPair).when(kubernetesClusterManager).createKubernetesClusterKeyPair(kubernetesCluster);
        Mockito.doReturn(RESTARTED).when(kubernetesClusterManager).updateCloudStackSecret(kubernetesCluster, newKeyPair);
        Mockito.doNothing().when(kubernetesClusterManager).deleteKubernetesClusterKeyPairs(kubernetesCluster, newKeyPair);

        rotate(cmd);

        Mockito.verify(kubernetesClusterDetailsDao).addDetail(CLUSTER_ID, KubernetesClusterManagerImpl.KEY_PAIR_ID_DETAIL, "6", false);
        Mockito.verify(kubernetesClusterManager).deleteKubernetesClusterKeyPairs(kubernetesCluster, newKeyPair);
    }

    @Test
    public void testRotateKeepsEveryKeyPairWhenSecretIsNotStored() {
        RotateKubernetesClusterKeysCmd cmd = mockRotateCmd(KubernetesCluster.State.Running);
        ApiKeyPair newKeyPair = mockKeyPair(6L);
        Mockito.doReturn(newKeyPair).when(kubernetesClusterManager).createKubernetesClusterKeyPair(kubernetesCluster);
        Mockito.doReturn(null).when(kubernetesClusterManager).updateCloudStackSecret(kubernetesCluster, newKeyPair);

        Assert.assertThrows(CloudRuntimeException.class, () -> rotate(cmd));

        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
        Mockito.verify(kubernetesClusterManager, Mockito.never()).deleteKubernetesClusterKeyPairs(Mockito.any(), Mockito.any());
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(Mockito.any(ApiKeyPair.class));
    }

    @Test
    public void testRotateRecordsNewKeyPairButKeepsPreviousOnesWhenComponentDoesNotRestart() {
        RotateKubernetesClusterKeysCmd cmd = mockRotateCmd(KubernetesCluster.State.Running);
        ApiKeyPair newKeyPair = mockKeyPair(6L);
        Mockito.doReturn(newKeyPair).when(kubernetesClusterManager).createKubernetesClusterKeyPair(kubernetesCluster);
        Mockito.doReturn(STORED + "Unable to restart deployment/cloud-controller-manager\n").when(kubernetesClusterManager)
                .updateCloudStackSecret(kubernetesCluster, newKeyPair);

        Assert.assertThrows(CloudRuntimeException.class, () -> rotate(cmd));

        Mockito.verify(kubernetesClusterDetailsDao).addDetail(CLUSTER_ID, KubernetesClusterManagerImpl.KEY_PAIR_ID_DETAIL, "6", false);
        Mockito.verify(kubernetesClusterManager, Mockito.never()).deleteKubernetesClusterKeyPairs(Mockito.any(), Mockito.any());
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(Mockito.any(ApiKeyPair.class));
    }

    @Test
    public void testRotateDeletesNewKeyPairOfClusterBeingDeleted() {
        RotateKubernetesClusterKeysCmd cmd = mockRotateCmd(KubernetesCluster.State.Running);
        ApiKeyPair newKeyPair = mockKeyPair(6L);
        KubernetesClusterVO destroying = Mockito.mock(KubernetesClusterVO.class);
        Mockito.when(destroying.getState()).thenReturn(KubernetesCluster.State.Destroying);
        Mockito.when(kubernetesClusterDao.findById(CLUSTER_ID)).thenReturn(kubernetesCluster, destroying);
        Mockito.doReturn(newKeyPair).when(kubernetesClusterManager).createKubernetesClusterKeyPair(kubernetesCluster);

        Assert.assertThrows(CloudRuntimeException.class, () -> rotate(cmd));

        Mockito.verify(accountService).deleteApiKey(newKeyPair);
        Mockito.verify(kubernetesClusterManager, Mockito.never()).updateCloudStackSecret(Mockito.any(), Mockito.any());
        Mockito.verify(kubernetesClusterDetailsDao, Mockito.never()).addDetail(Mockito.anyLong(), Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean());
    }

    private UserAccount mockServiceUser(String username, long accountId) {
        Mockito.when(serviceAccount.getDomainId()).thenReturn(1L);
        UserAccount user = Mockito.mock(UserAccount.class);
        Mockito.lenient().when(user.getId()).thenReturn(7L);
        Mockito.when(user.getAccountId()).thenReturn(accountId);
        Mockito.when(accountService.getActiveUserAccount(username, 1L)).thenReturn(user);
        return user;
    }

    @Test
    public void testGetServiceUserIdOfAccountNamedLikeProjectServiceAccountIsItsKubeadminUser() {
        Mockito.when(serviceAccount.getAccountName()).thenReturn("kubeadmin-1234abcd");
        Mockito.when(serviceAccount.getId()).thenReturn(2L);
        mockServiceUser("kubeadmin-1234abcd-kubeadmin", 2L);

        Assert.assertEquals(7L, kubernetesClusterManager.getServiceUserId(serviceAccount, false));
    }

    @Test
    public void testGetServiceUserIdOfProjectIsUserNamedAsItsServiceAccount() {
        Mockito.when(serviceAccount.getAccountName()).thenReturn("kubeadmin-1234abcd");
        Mockito.when(serviceAccount.getId()).thenReturn(3L);
        mockServiceUser("kubeadmin-1234abcd", 3L);

        Assert.assertEquals(7L, kubernetesClusterManager.getServiceUserId(serviceAccount, true));
    }

    @Test
    public void testGetServiceUserIdRefusesUserOfAnotherAccount() {
        Mockito.when(serviceAccount.getAccountName()).thenReturn("alice");
        Mockito.when(serviceAccount.getId()).thenReturn(2L);
        mockServiceUser("alice-kubeadmin", 9L);

        Assert.assertThrows(CloudRuntimeException.class, () -> kubernetesClusterManager.getServiceUserId(serviceAccount, false));
    }

    @Test
    public void testRotateRefusesClusterThatIsNotRunning() {
        RotateKubernetesClusterKeysCmd cmd = mockRotateCmd(KubernetesCluster.State.Stopped);

        Assert.assertThrows(InvalidParameterValueException.class, () -> rotate(cmd));

        Mockito.verify(kubernetesClusterManager, Mockito.never()).createKubernetesClusterKeyPair(Mockito.any());
    }

    private ApiKeyPairVO mockKeyPairVO(long id) {
        ApiKeyPairVO keyPair = Mockito.mock(ApiKeyPairVO.class);
        Mockito.when(keyPair.getId()).thenReturn(id);
        return keyPair;
    }

    @Test
    public void testDeleteKubernetesClusterKeyPairsDeletesKeyPairsNamedAfterClusterButTheOneKept() {
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("cluster-uuid");
        ApiKeyPairVO previous = mockKeyPairVO(5L);
        ApiKeyPairVO kept = mockKeyPairVO(6L);
        Mockito.when(apiKeyPairDao.listByName("cks-cluster-uuid")).thenReturn(List.of(previous, kept));

        kubernetesClusterManager.deleteKubernetesClusterKeyPairs(kubernetesCluster, mockKeyPair(6L));

        Mockito.verify(accountService).deleteApiKey(previous);
        Mockito.verify(accountService, Mockito.never()).deleteApiKey(kept);
    }

    @Test
    public void testDeleteKubernetesClusterKeyPairsWithoutOneToKeepDeletesAllOfCluster() {
        Mockito.when(kubernetesCluster.getUuid()).thenReturn("cluster-uuid");
        ApiKeyPairVO keyPair = Mockito.mock(ApiKeyPairVO.class);
        Mockito.when(apiKeyPairDao.listByName("cks-cluster-uuid")).thenReturn(List.of(keyPair));

        kubernetesClusterManager.deleteKubernetesClusterKeyPairs(kubernetesCluster, null);

        Mockito.verify(accountService).deleteApiKey(keyPair);
    }

    @Test
    public void testCreateKubernetesClusterKeysReusesKeyPairOfEarlierStart() {
        mockCurrentKeyPair(5L);

        Assert.assertArrayEquals(new String[]{"api-5", "secret-5"}, kubernetesClusterManager.createKubernetesClusterKeys(kubernetesCluster));

        Mockito.verify(kubernetesClusterManager, Mockito.never()).createKubernetesClusterKeyPair(Mockito.any());
    }
}
