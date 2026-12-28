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
package org.apache.cloudstack.storage.datastore.driver;

import com.amazonaws.services.identitymanagement.AmazonIdentityManagement;
import com.amazonaws.services.identitymanagement.model.AccessKey;
import com.amazonaws.services.identitymanagement.model.AccessKeyMetadata;
import com.amazonaws.services.identitymanagement.model.CreateAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.CreateAccessKeyResult;
import com.amazonaws.services.identitymanagement.model.CreateUserRequest;
import com.amazonaws.services.identitymanagement.model.DeleteAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.DeleteUserPolicyRequest;
import com.amazonaws.services.identitymanagement.model.DeleteUserRequest;
import com.amazonaws.services.identitymanagement.model.EntityAlreadyExistsException;
import com.amazonaws.services.identitymanagement.model.ListAccessKeysRequest;
import com.amazonaws.services.identitymanagement.model.ListAccessKeysResult;
import com.amazonaws.services.identitymanagement.model.ListUserPoliciesRequest;
import com.amazonaws.services.identitymanagement.model.ListUserPoliciesResult;
import com.amazonaws.services.identitymanagement.model.NoSuchEntityException;
import com.amazonaws.services.identitymanagement.model.PutUserPolicyRequest;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.AmazonS3Exception;
import com.amazonaws.services.s3.model.BucketPolicy;
import com.amazonaws.services.s3.model.GetBucketPolicyRequest;
import com.amazonaws.services.s3.model.SetBucketPolicyRequest;
import com.cloud.agent.api.to.BucketCredentialTO;
import com.cloud.agent.api.to.BucketKeyTO;
import com.cloud.agent.api.to.BucketTO;
import com.cloud.storage.BucketVO;
import com.cloud.storage.dao.BucketDao;
import com.cloud.user.AccountDetailVO;
import com.cloud.user.AccountDetailsDao;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.storage.object.ObjectStore;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDetailsDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreVO;
import org.apache.cloudstack.storage.datastore.util.RgwAccountClient;
import org.apache.cloudstack.storage.object.Bucket;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.twonote.rgwadmin4j.RgwAdmin;
import org.twonote.rgwadmin4j.impl.RgwAdminException;
import org.twonote.rgwadmin4j.model.BucketInfo;
import org.twonote.rgwadmin4j.model.S3Credential;
import org.twonote.rgwadmin4j.model.User;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class CephObjectStoreDriverImplTest {

    private static final long STORE_ID = 1L;
    private static final long ACCOUNT_ID = 7L;
    private static final String ACCOUNT_UUID = "7c0e3d2a-account-uuid";
    private static final String BUCKET_UUID = "b0b0b0b0-bucket-uuid";
    private static final String RGW_ACCOUNT_ID = "RGW12345678901234567";

    @Spy
    CephObjectStoreDriverImpl cephObjectStoreDriverImpl = new CephObjectStoreDriverImpl();

    @Mock
    AmazonS3 rgwClient;
    @Mock
    RgwAdmin rgwAdmin;
    @Mock
    RgwAccountClient rgwAccountClient;
    @Mock
    AmazonIdentityManagement iam;
    @Mock
    ObjectStoreDao objectStoreDao;
    @Mock
    ObjectStoreVO objectStoreVO;
    @Mock
    ObjectStoreDetailsDao objectStoreDetailsDao;
    @Mock
    AccountDao accountDao;
    @Mock
    BucketDao bucketDao;
    @Mock
    AccountVO account;
    @Mock
    AccountDetailsDao accountDetailsDao;

    Bucket bucket;
    BucketTO bucketTO;

    @Before
    public void setUp() {
        MockitoAnnotations.initMocks(this);
        cephObjectStoreDriverImpl._storeDao = objectStoreDao;
        cephObjectStoreDriverImpl._storeDetailsDao = objectStoreDetailsDao;
        cephObjectStoreDriverImpl._accountDao = accountDao;
        cephObjectStoreDriverImpl._bucketDao = bucketDao;
        cephObjectStoreDriverImpl._accountDetailsDao = accountDetailsDao;
        bucket = new BucketVO();
        bucket.setName("test-bucket");
        BucketVO bucketVO = new BucketVO();
        bucketVO.setName("test-bucket");
        bucketVO.setUuid(BUCKET_UUID);
        bucketTO = new BucketTO(bucketVO);
        bucketTO.setProviderCredentialId(BUCKET_UUID);
        when(objectStoreVO.getUrl()).thenReturn("http://localhost:8000");
        when(objectStoreDao.findById(any())).thenReturn(objectStoreVO);
        when(account.getUuid()).thenReturn(ACCOUNT_UUID);
        when(account.getAccountName()).thenReturn("tenant");
        when(accountDao.findById(anyLong())).thenReturn(account);
    }

    private Map<String, String> legacyDetails() {
        Map<String, String> details = new HashMap<>();
        details.put("ceph-rgw-accesskey", "abc");
        details.put("ceph-rgw-secretkey", "def");
        return details;
    }

    private static Map<String, String> userCreated() {
        Map<String, String> details = new HashMap<>();
        details.put(key(CephObjectStoreDriverImpl.CEPH_USER_CREATED), "true");
        return details;
    }

    private Map<String, String> legacyDetailsOfThisStore() {
        Map<String, String> details = legacyDetails();
        details.putAll(userCreated());
        return details;
    }

    private static String key(String name) {
        return CephObjectStoreDriverImpl.detailKey(STORE_ID, name);
    }

    private Map<String, String> accountModeDetails() {
        Map<String, String> details = new HashMap<>();
        details.put(key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID), RGW_ACCOUNT_ID);
        details.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY), "root-ak");
        details.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_SECRET_KEY), "root-sk");
        return details;
    }

    private User userWithKey(String accessKey, String secretKey) {
        // the library's model classes are populated by Gson and expose getters only
        S3Credential credential = mock(S3Credential.class);
        when(credential.getAccessKey()).thenReturn(accessKey);
        when(credential.getSecretKey()).thenReturn(secretKey);
        User user = mock(User.class);
        when(user.getS3Credentials()).thenReturn(Collections.singletonList(credential));
        return user;
    }

    @Test
    public void testCreateBucket() throws Exception {
        doReturn(rgwClient).when(cephObjectStoreDriverImpl).getS3Client(anyLong(), anyLong());
        when(accountDetailsDao.findDetails(anyLong())).thenReturn(legacyDetails());
        when(bucketDao.findById(anyLong())).thenReturn(new BucketVO(bucket.getName()));
        Bucket bucketRet = cephObjectStoreDriverImpl.createBucket(bucket, false);
        assertEquals(bucketRet.getName(), bucket.getName());
        assertEquals("abc", bucketRet.getAccessKey());
        verify(rgwClient, times(1)).doesBucketExistV2(anyString());
        verify(rgwClient, times(1)).createBucket(anyString());
    }

    @Test
    public void testDeleteBucket() throws Exception {
        String bucketName = "test-bucket";
        BucketTO bucket = new BucketTO(bucketName);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        boolean success = cephObjectStoreDriverImpl.deleteBucket(bucket, 1L);
        assertTrue(success);
        verify(rgwAdmin, times(1)).removeBucket(anyString());
    }

    private void deleteBucketOwnedBy(String owner, Map<String, String> details) {
        BucketInfo bucketInfo = mock(BucketInfo.class);
        when(bucketInfo.getOwner()).thenReturn(owner);
        when(rgwAdmin.getBucketInfo("test-bucket")).thenReturn(Optional.of(bucketInfo));
        when(accountDao.findByIdIncludingRemoved(anyLong())).thenReturn(account);
        when(accountDetailsDao.findDetails(anyLong())).thenReturn(details);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        assertTrue(cephObjectStoreDriverImpl.deleteBucket(bucketTO, STORE_ID));
    }

    @Test
    public void testDeleteBucketLeavesABucketOfAnotherAccountAlone() {
        deleteBucketOwnedBy("another-account-uuid", legacyDetails());
        deleteBucketOwnedBy("RGW99999999999999999", accountModeDetails());
        verify(rgwAdmin, never()).removeBucket(anyString());
    }

    @Test
    public void testDeleteBucketRemovesTheAccountsOwnBucket() {
        deleteBucketOwnedBy(ACCOUNT_UUID, legacyDetails());
        deleteBucketOwnedBy(RGW_ACCOUNT_ID, accountModeDetails());
        // migrated on the gateway but not recorded yet
        deleteBucketOwnedBy(RgwAccountClient.accountIdFor(ACCOUNT_UUID), legacyDetails());
        verify(rgwAdmin, times(3)).removeBucket("test-bucket");
    }

    @Test
    public void testDeleteBucketStopsWhenTheOwnerCannotBeRead() {
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        when(rgwAdmin.getBucketInfo(anyString())).thenThrow(new RgwAdminException(503, "ServiceUnavailable"));
        try {
            cephObjectStoreDriverImpl.deleteBucket(bucketTO, STORE_ID);
            fail("expected the failed lookup to propagate");
        } catch (CloudRuntimeException expected) {
            verify(rgwAdmin, never()).removeBucket(anyString());
        }
    }

    @Test
    public void testDeleteBucketTreatsMissingBucketAsRemoved() {
        BucketTO bucket = new BucketTO("test-bucket");
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doThrow(new RgwAdminException(404, "NoSuchBucket")).when(rgwAdmin).removeBucket(anyString());
        assertTrue(cephObjectStoreDriverImpl.deleteBucket(bucket, 1L));
    }

    @Test
    public void testDeleteBucketPropagatesOtherErrors() {
        BucketTO bucket = new BucketTO("test-bucket");
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doThrow(new RgwAdminException(403, "AccessDenied")).when(rgwAdmin).removeBucket(anyString());
        try {
            cephObjectStoreDriverImpl.deleteBucket(bucket, 1L);
            fail("expected a non-404 error to propagate");
        } catch (CloudRuntimeException expected) {
            // propagated
        }
    }

    @Test
    public void testCreateUserKeepsAccountModeAccount() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
        verify(cephObjectStoreDriverImpl, never()).getRgwAdminClient(anyLong());
    }

    @Test
    public void testCreateUserKeepsLegacyAccountLegacy() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User legacyUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(legacyUser));
        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
        verify(rgwAdmin, never()).modifyUser(anyString(), any());
        verify(cephObjectStoreDriverImpl, never()).migrateAccountForBucketCredentials(anyLong(), anyLong());
    }

    @Test
    public void testCreateUserKeepsAnExistingLegacyUserWhoseDetailsAreGone() {
        // rotating the account key on another Ceph store removed the shared legacy details
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(userCreated());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        stubRootUserOnGateway(false);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User legacyUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(legacyUser));

        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));

        verify(cephObjectStoreDriverImpl, never()).migrateAccountForBucketCredentials(anyLong(), anyLong());
        verify(accountDetailsDao).update(ACCOUNT_ID, legacyDetailsOfThisStore());
    }

    @Test
    public void testCreateUserRecordsTheKeyOfThisStore() {
        Map<String, String> otherStoresKey = new HashMap<>();
        otherStoresKey.put("ceph-rgw-accesskey", "other-ak");
        otherStoresKey.put("ceph-rgw-secretkey", "other-sk");
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(otherStoresKey);
        BucketVO legacyBucket = new BucketVO("legacy-bucket");
        legacyBucket.setAccessKey("abc");
        legacyBucket.setSecretKey("def");
        when(bucketDao.listByObjectStoreIdAndAccountId(STORE_ID, ACCOUNT_ID)).thenReturn(Collections.singletonList(legacyBucket));
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User legacyUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(legacyUser));

        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));

        verify(accountDetailsDao).update(ACCOUNT_ID, legacyDetailsOfThisStore());
    }

    private void assertForeignUserIsRefused(Map<String, String> details, Runnable call) {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(details);
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User foreignUser = userWithKey("foreign-ak", "foreign-sk");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(foreignUser));
        try {
            call.run();
            fail("expected the user of someone else to be refused");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("did not create for this account"));
        }
        verify(accountDetailsDao, never()).update(anyLong(), any());
        verify(rgwAdmin, never()).modifyUser(anyString(), any());
        verify(rgwAdmin, never()).createUser(anyString());
        verify(rgwAdmin, never()).createUser(anyString(), any());
        verify(rgwAccountClient, never()).createAccount(anyString(), anyString());
    }

    @Test
    public void testCreateUserRefusesAUserOfSomeoneElse() {
        stubRootUserOnGateway(false);
        assertForeignUserIsRefused(new HashMap<>(), () -> cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testCreateUserRefusesAnAccountRootOfSomeoneElse() {
        stubRootUserOnGateway(true);
        assertForeignUserIsRefused(new HashMap<>(), () -> cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testCreateUserNeedsTheSecretToRecogniseItsUser() {
        // the access key is no secret, and an administrator of the account can write these details
        Map<String, String> details = new HashMap<>();
        details.put("ceph-rgw-accesskey", "foreign-ak");
        details.put("ceph-rgw-secretkey", "guess");
        assertForeignUserIsRefused(details, () -> cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testMigrateAccountRefusesAUserOfSomeoneElse() {
        assertForeignUserIsRefused(new HashMap<>(), () -> cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testMigrateAccountRecognisesItsRootKeyFromAnotherStoreOfTheGateway() {
        ObjectStoreVO otherStore = mock(ObjectStoreVO.class);
        when(otherStore.getId()).thenReturn(2L);
        when(objectStoreDao.findByProvider(any())).thenReturn(Collections.singletonList(otherStore));
        Map<String, String> details = new HashMap<>();
        details.put(CephObjectStoreDriverImpl.detailKey(2L, CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY), "root-ak");
        details.put(CephObjectStoreDriverImpl.detailKey(2L, CephObjectStoreDriverImpl.CEPH_ROOT_SECRET_KEY), "secret-root-ak");
        assertEquals("root-ak", adoptedRootKey(details, "operator-ak", "root-ak"));
    }

    @Test
    public void testCreateUserStopsWhenTheUserCannotBeRead() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenThrow(new RgwAdminException(503, "ServiceUnavailable"));
        try {
            cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID);
            fail("expected the failed lookup to propagate");
        } catch (CloudRuntimeException expected) {
            verify(rgwAdmin, never()).createUser(anyString());
        }
        verify(accountDetailsDao, never()).update(anyLong(), any());
    }

    @Test
    public void testCreateUserFinishesAnInterruptedAccountSetup() {
        // the account root exists on the gateway but CloudStack stopped before recording it
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(true).when(cephObjectStoreDriverImpl).migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
        stubRootUserOnGateway(true);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(mock(User.class)));

        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));

        verify(cephObjectStoreDriverImpl).migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
    }

    @Test
    public void testCreateUserNewAccountOnUnsupportedStoreCreatesLegacyUser() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        doReturn(false).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User createdUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.empty()).thenReturn(Optional.of(createdUser));
        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));
        verify(rgwAdmin, times(1)).createUser(ACCOUNT_UUID);
        // recorded first, so that an interrupted setup recognises the user as its own
        InOrder order = inOrder(accountDetailsDao, rgwAdmin);
        order.verify(accountDetailsDao).update(ACCOUNT_ID, userCreated());
        order.verify(rgwAdmin).createUser(ACCOUNT_UUID);
        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        // merged, so the root keys of other stores and unrelated details stay in place
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), captor.capture());
        verify(accountDetailsDao, never()).persist(anyLong(), any());
        assertEquals("abc", captor.getValue().get("ceph-rgw-accesskey"));
        assertFalse(captor.getValue().containsKey(key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID)));
    }

    private void withEncryption(Runnable call) {
        try (MockedStatic<DBEncryptionUtil> encryption = mockStatic(DBEncryptionUtil.class)) {
            encryption.when(() -> DBEncryptionUtil.encrypt(anyString())).thenAnswer(invocation -> "encrypted:" + invocation.getArgument(0));
            encryption.when(() -> DBEncryptionUtil.decrypt(anyString())).thenAnswer(invocation -> invocation.<String>getArgument(0).replace("encrypted:", ""));
            call.run();
        }
    }

    @Test
    public void testCreateUserNewAccountOnSupportedStoreCreatesAccountRoot() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.empty());
        User rootUser = userWithKey("root-ak", "root-sk");
        when(rgwAdmin.createUser(eq(ACCOUNT_UUID), any())).thenReturn(rootUser);

        withEncryption(() -> assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID)));

        ArgumentCaptor<Map<String, String>> userParams = ArgumentCaptor.forClass(Map.class);
        verify(rgwAdmin).createUser(eq(ACCOUNT_UUID), userParams.capture());
        assertEquals(RGW_ACCOUNT_ID, userParams.getValue().get("account-id"));
        // recorded first, so that an interrupted setup recognises the user as its own
        InOrder order = inOrder(accountDetailsDao, rgwAdmin);
        order.verify(accountDetailsDao).update(ACCOUNT_ID, userCreated());
        order.verify(rgwAdmin).createUser(eq(ACCOUNT_UUID), any());
        assertEquals("true", userParams.getValue().get("account-root"));
        // the gateway refuses the request when the name holds a space
        assertFalse(userParams.getValue().containsValue("tenant"));
        verify(rgwAdmin, never()).modifyUser(anyString(), any());
        ArgumentCaptor<Map<String, String>> details = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), details.capture());
        assertEquals(RGW_ACCOUNT_ID, details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID)));
        assertEquals("root-ak", details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
        assertEquals("encrypted:root-sk", details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_SECRET_KEY)));
    }

    @Test
    public void testMigrateAccountAdoptsExistingLegacyUser() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(eq(RgwAccountClient.accountIdFor(ACCOUNT_UUID)), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        User legacyUser = userWithKey("abc", "def");
        User adoptedUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(legacyUser));
        when(rgwAdmin.modifyUser(eq(ACCOUNT_UUID), any())).thenReturn(adoptedUser);

        assertTrue(cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID));

        verify(rgwAccountClient).createAccount(eq(RgwAccountClient.accountIdFor(ACCOUNT_UUID)), eq(ACCOUNT_UUID));
        ArgumentCaptor<Map<String, String>> userParams = ArgumentCaptor.forClass(Map.class);
        verify(rgwAdmin).modifyUser(eq(ACCOUNT_UUID), userParams.capture());
        assertEquals(RGW_ACCOUNT_ID, userParams.getValue().get("account-id"));
        assertEquals("true", userParams.getValue().get("account-root"));
        verify(rgwAdmin, never()).createUser(anyString(), any());
        ArgumentCaptor<Map<String, String>> details = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao).update(eq(ACCOUNT_ID), details.capture());
        assertEquals(RGW_ACCOUNT_ID, details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID)));
        assertEquals("abc", details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
    }

    private String adoptedRootKey(Map<String, String> details, String... gatewayKeys) {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(details);
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        List<S3Credential> credentials = new ArrayList<>();
        for (String gatewayKey : gatewayKeys) {
            S3Credential credential = mock(S3Credential.class);
            when(credential.getAccessKey()).thenReturn(gatewayKey);
            lenient().when(credential.getSecretKey()).thenReturn("secret-" + gatewayKey);
            credentials.add(credential);
        }
        User user = mock(User.class);
        when(user.getS3Credentials()).thenReturn(credentials);
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(user));
        when(rgwAdmin.modifyUser(eq(ACCOUNT_UUID), any())).thenReturn(user);

        cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);

        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao).update(eq(ACCOUNT_ID), written.capture());
        return written.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY));
    }

    @Test
    public void testMigrateAccountRecordsTheKeyCloudStackIssued() {
        Map<String, String> details = legacyDetails();
        details.put("ceph-rgw-secretkey", "secret-abc");
        assertEquals("abc", adoptedRootKey(details, "operator-ak", "abc"));
    }

    @Test
    public void testMigrateAccountFindsTheIssuedKeyOnTheBucketsOfTheStore() {
        // the legacy details describe the account's user on another Ceph store
        BucketVO legacyBucket = new BucketVO("legacy-bucket");
        legacyBucket.setAccessKey("bucket-ak");
        legacyBucket.setSecretKey("secret-bucket-ak");
        when(bucketDao.listByObjectStoreIdAndAccountId(STORE_ID, ACCOUNT_ID)).thenReturn(Collections.singletonList(legacyBucket));
        assertEquals("bucket-ak", adoptedRootKey(legacyDetails(), "operator-ak", "bucket-ak"));
    }

    @Test
    public void testMigrateAccountFallsBackToTheFirstKey() {
        assertEquals("first-ak", adoptedRootKey(userCreated(), "first-ak", "second-ak"));
    }

    @Test
    public void testMigrateAccountIsIdempotent() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        stubRootUserOnGateway(true);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        User rootUser = userWithKey("root-ak", "root-sk");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(rootUser));
        assertTrue(cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID));
        verify(rgwAccountClient, never()).createAccount(anyString(), anyString());
        verify(rgwAdmin, never()).createS3Credential(anyString());
        verify(accountDetailsDao, never()).update(anyLong(), any());
    }

    private Map<String, String> repairedDetails(User onGateway, User afterSetup) {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.ofNullable(onGateway));
        lenient().when(rgwAdmin.modifyUser(eq(ACCOUNT_UUID), any())).thenReturn(afterSetup);
        lenient().when(rgwAdmin.createUser(eq(ACCOUNT_UUID), any())).thenReturn(afterSetup);

        assertTrue(cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID));

        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, atLeastOnce()).update(eq(ACCOUNT_ID), written.capture());
        return written.getValue();
    }

    @Test
    public void testMigrateAccountReplacesALostRootKey() {
        // the only key left was added by an operator, so it is not taken over
        User rootUser = userWithKey("operator-ak", "operator-sk");
        List<S3Credential> afterCreate = new ArrayList<>(rootUser.getS3Credentials());
        afterCreate.addAll(userWithKey("new-ak", "new-sk").getS3Credentials());
        when(rgwAdmin.createS3Credential(ACCOUNT_UUID)).thenReturn(afterCreate);

        assertEquals("new-ak", repairedDetails(rootUser, rootUser).get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
        verify(rgwAdmin, never()).removeS3Credential(anyString(), anyString());
    }

    @Test
    public void testMigrateAccountRecreatesALostRootUser() {
        User newUser = userWithKey("new-ak", "new-sk");
        assertEquals("new-ak", repairedDetails(null, newUser).get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
        verify(rgwAdmin).createUser(eq(ACCOUNT_UUID), any());
    }

    @Test
    public void testMigrateAccountRestoresTheRootOfTheAccountAndKeepsItsKey() {
        // the user and its key are there, but it is no account root
        User plainUser = userWithKey("root-ak", "root-sk");
        assertEquals("root-ak", repairedDetails(plainUser, plainUser).get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
        verify(rgwAdmin).modifyUser(eq(ACCOUNT_UUID), any());
        verify(rgwAdmin, never()).createS3Credential(anyString());
    }

    @Test
    public void testMigrateAccountKeepsTheRecordWhileTheGatewayCannotAnswer() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenThrow(new RgwAdminException(503, "ServiceUnavailable"));
        try {
            cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
            fail("expected the failed lookup to propagate");
        } catch (CloudRuntimeException expected) {
            verify(accountDetailsDao, never()).update(anyLong(), any());
        }
    }

    @Test
    public void testMigrateAccountRefusesUnsupportedStore() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        doReturn(false).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        try {
            cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
            fail("expected failure on a store without account support");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("Squid"));
        }
        verify(accountDetailsDao, never()).update(anyLong(), any());
    }

    @Test
    public void testAccountSupportsBucketCredentialsAnswersFromTheRecordAlone() {
        when(accountDetailsDao.findDetail(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID))).thenReturn(null);
        assertFalse(cephObjectStoreDriverImpl.accountSupportsBucketCredentials(ACCOUNT_ID, STORE_ID));
        when(accountDetailsDao.findDetail(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID))).thenReturn(new AccountDetailVO(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID), RGW_ACCOUNT_ID));
        assertTrue(cephObjectStoreDriverImpl.accountSupportsBucketCredentials(ACCOUNT_ID, STORE_ID));
        // bucket listings ask this per bucket, so a slow or unreachable gateway must not be involved
        verify(cephObjectStoreDriverImpl, never()).getRgwAccountClient(anyLong());
        verify(cephObjectStoreDriverImpl, never()).supportsBucketCredentials(anyLong());
    }

    @Test
    public void testUnsupportedReasonIsPassedThroughForTheAdministrator() {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenReturn("the object store's admin credential is missing the 'accounts' capability");
        assertEquals("the object store's admin credential is missing the 'accounts' capability",
                cephObjectStoreDriverImpl.bucketCredentialsUnsupportedReason(STORE_ID));
    }

    @Test
    public void testUnsupportedReasonSurvivesAnUnreachableGateway() {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenThrow(new CloudRuntimeException("connection refused"));
        assertTrue(cephObjectStoreDriverImpl.bucketCredentialsUnsupportedReason(STORE_ID).contains("could not be reached"));
    }

    @Test
    public void testSupportsBucketCredentialsProbesAndCaches() {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenReturn(null);
        assertTrue(cephObjectStoreDriverImpl.supportsBucketCredentials(STORE_ID));
        assertTrue(cephObjectStoreDriverImpl.supportsBucketCredentials(STORE_ID));
        verify(rgwAccountClient, times(1)).unsupportedReason();
    }

    @Test
    public void testSupportsBucketCredentialsRequiresAccountsCapability() {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenReturn("the object store's admin credential is missing the 'accounts' capability");
        assertFalse(cephObjectStoreDriverImpl.supportsBucketCredentials(STORE_ID));
    }

    @Test
    public void testAccountIdDerivationIsStableAndWellFormed() {
        String id = RgwAccountClient.accountIdFor(ACCOUNT_UUID);
        assertEquals(id, RgwAccountClient.accountIdFor(ACCOUNT_UUID));
        assertTrue(id, id.matches("RGW[0-9]{17}"));
        assertFalse(id.equals(RgwAccountClient.accountIdFor("another-uuid")));
    }

    @Test
    public void testSupportsBucketCredentialsFalseWhenProbeFails() {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenThrow(new CloudRuntimeException("connection refused"));
        assertFalse(cephObjectStoreDriverImpl.supportsBucketCredentials(STORE_ID));
        // the reason comes from the same check, so a dead gateway is waited for once
        assertTrue(cephObjectStoreDriverImpl.bucketCredentialsUnsupportedReason(STORE_ID).contains("connection refused"));
        verify(rgwAccountClient, times(1)).unsupportedReason();
    }

    @Test
    public void testCreateUserAsksAgainAfterTheGatewayWasUnreachable() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        stubRootUserOnGateway(false);
        when(rgwAccountClient.unsupportedReason()).thenThrow(new CloudRuntimeException("connection refused")).thenReturn(null);
        doReturn(true).when(cephObjectStoreDriverImpl).migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        assertFalse(cephObjectStoreDriverImpl.supportsBucketCredentials(STORE_ID));

        assertTrue(cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID));

        verify(cephObjectStoreDriverImpl).migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
    }

    @Test
    public void testCreateUserFailsWhileTheGatewayIsUnreachable() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.unsupportedReason()).thenThrow(new CloudRuntimeException("connection refused"));
        try {
            cephObjectStoreDriverImpl.createUser(ACCOUNT_ID, STORE_ID);
            fail("expected the setup to fail");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("connection refused"));
        }
        verify(cephObjectStoreDriverImpl, never()).getRgwAdminClient(anyLong());
        verify(accountDetailsDao, never()).update(anyLong(), any());
    }

    private void stubBucketPolicyWrite() {
        doReturn(rgwClient).when(cephObjectStoreDriverImpl).getS3Client(anyLong(), anyLong());
        when(accountDetailsDao.findDetails(anyLong())).thenReturn(accountModeDetails());
        lenient().when(rgwClient.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenReturn(new BucketPolicy());
    }

    private String policyAfterCreatingTheCredential(String policyOnGateway) {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        stubBucketPolicyWrite();
        BucketPolicy current = new BucketPolicy();
        current.setPolicyText(policyOnGateway);
        when(rgwClient.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenReturn(current);
        when(iam.createAccessKey(any(CreateAccessKeyRequest.class))).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("AK1").withSecretAccessKey("SK1")));
        cephObjectStoreDriverImpl.createBucketCredential(bucketTO, STORE_ID);
        ArgumentCaptor<SetBucketPolicyRequest> written = ArgumentCaptor.forClass(SetBucketPolicyRequest.class);
        verify(rgwClient).setBucketPolicy(written.capture());
        return written.getValue().getPolicyText();
    }

    private static final String CUSTOMER_STATEMENT = "{\"Sid\":\"customer-deny\",\"Effect\":\"Deny\",\"Principal\":\"*\",\"Action\":\"s3:DeleteObject\",\"Resource\":\"arn:aws:s3:::test-bucket/*\"}";
    private static final String CREDENTIAL_GRANT = "{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":\"arn:aws:iam::" + RGW_ACCOUNT_ID + ":user/" + BUCKET_UUID
            + "\"},\"Action\":[\"s3:*\"],\"Resource\":[\"arn:aws:s3:::test-bucket\",\"arn:aws:s3:::test-bucket/*\"]}";

    @Test
    public void testCreateBucketCredentialKeepsTheCustomersPolicy() {
        assertEquals("{\"Version\":\"2012-10-17\",\"Id\":\"mine\",\"Statement\":[" + CUSTOMER_STATEMENT + "," + CREDENTIAL_GRANT + "]}",
                policyAfterCreatingTheCredential("{\"Version\":\"2012-10-17\",\"Id\":\"mine\",\"Statement\":[" + CUSTOMER_STATEMENT + "]}"));
    }

    @Test
    public void testCreateBucketCredentialKeepsASingleStatementPolicy() {
        assertEquals("{\"Version\":\"2012-10-17\",\"Statement\":[" + CUSTOMER_STATEMENT + "," + CREDENTIAL_GRANT + "]}",
                policyAfterCreatingTheCredential("{\"Version\":\"2012-10-17\",\"Statement\":" + CUSTOMER_STATEMENT + "}"));
    }

    @Test
    public void testCreateBucketCredentialAddsItsGrantOnce() {
        String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[" + CREDENTIAL_GRANT + "]}";
        assertEquals(policy, policyAfterCreatingTheCredential(policy));
    }

    @Test
    public void testCreateBucketCredentialStopsWhenThePolicyCannotBeRead() {
        lenient().doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        stubBucketPolicyWrite();
        when(rgwClient.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(new AmazonS3Exception("unavailable"));
        try {
            cephObjectStoreDriverImpl.createBucketCredential(bucketTO, STORE_ID);
            fail("expected the failed read to propagate");
        } catch (AmazonS3Exception expected) {
            verify(iam, never()).createUser(any(CreateUserRequest.class));
            verify(rgwClient, never()).setBucketPolicy(any(SetBucketPolicyRequest.class));
        }
    }

    @Test
    public void testCreateBucketCredentialCreatesIamUserPolicyKeyAndBucketGrant() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        stubBucketPolicyWrite();
        when(iam.createAccessKey(any(CreateAccessKeyRequest.class))).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("AK1").withSecretAccessKey("SK1")));

        BucketCredentialTO credential = cephObjectStoreDriverImpl.createBucketCredential(bucketTO, STORE_ID);

        assertEquals(BUCKET_UUID, credential.getProviderCredentialId());
        assertEquals(1, credential.getKeys().size());
        assertEquals("AK1", credential.getKeys().get(0).getAccessKey());
        assertEquals("SK1", credential.getKeys().get(0).getSecretKey());
        verify(iam).createUser(new CreateUserRequest(BUCKET_UUID));
        ArgumentCaptor<PutUserPolicyRequest> policy = ArgumentCaptor.forClass(PutUserPolicyRequest.class);
        verify(iam).putUserPolicy(policy.capture());
        assertEquals(BUCKET_UUID, policy.getValue().getUserName());
        assertEquals("the user reaches this bucket only", "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Action\":\"s3:*\","
                + "\"Resource\":[\"arn:aws:s3:::test-bucket\",\"arn:aws:s3:::test-bucket/*\"]}]}", policy.getValue().getPolicyDocument());
        verify(iam, never()).listAccessKeys(any(ListAccessKeysRequest.class));
        ArgumentCaptor<SetBucketPolicyRequest> bucketPolicy = ArgumentCaptor.forClass(SetBucketPolicyRequest.class);
        verify(rgwClient).setBucketPolicy(bucketPolicy.capture());
        String document = bucketPolicy.getValue().getPolicyText();
        assertTrue("grant for the IAM user", document.contains("arn:aws:iam::" + RGW_ACCOUNT_ID + ":user/" + BUCKET_UUID));
        assertFalse("a bucket without a policy stays private", document.contains("\"Principal\":\"*\""));
    }

    @Test
    public void testSetBucketPolicyPrivateKeepsCredentialGrant() {
        stubBucketPolicyWrite();
        cephObjectStoreDriverImpl.setBucketPolicy(bucketTO, "private", STORE_ID);
        ArgumentCaptor<SetBucketPolicyRequest> bucketPolicy = ArgumentCaptor.forClass(SetBucketPolicyRequest.class);
        verify(rgwClient).setBucketPolicy(bucketPolicy.capture());
        String document = bucketPolicy.getValue().getPolicyText();
        assertTrue(document.contains(":user/" + BUCKET_UUID));
        assertFalse(document.contains("\"Principal\":\"*\""));
    }

    @Test
    public void testSetBucketPolicyWithoutCredentialMatchesLegacyShape() {
        BucketVO legacyBucket = new BucketVO("legacy-bucket");
        legacyBucket.setAccessKey("bucket-ak");
        legacyBucket.setSecretKey("bucket-sk");
        doReturn(rgwClient).when(cephObjectStoreDriverImpl).getS3Client("http://localhost:8000", "bucket-ak", "bucket-sk");
        cephObjectStoreDriverImpl.setBucketPolicy(new BucketTO(legacyBucket), "private", STORE_ID);
        ArgumentCaptor<SetBucketPolicyRequest> bucketPolicy = ArgumentCaptor.forClass(SetBucketPolicyRequest.class);
        verify(rgwClient).setBucketPolicy(bucketPolicy.capture());
        assertEquals("{\"Version\":\"2012-10-17\",\"Statement\":[]}", bucketPolicy.getValue().getPolicyText());
        // signed with the bucket's own key: the account details may hold another store's key
        verify(accountDetailsDao, never()).findDetails(anyLong());
    }

    private void assertFailedCredentialIsReported(String reason) {
        try {
            cephObjectStoreDriverImpl.createBucketCredential(bucketTO, STORE_ID);
            fail("expected the failure to propagate");
        } catch (AmazonS3Exception expected) {
            assertTrue(expected.getMessage().contains(reason));
        }
    }

    private void stubFailedBucketGrant() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        stubBucketPolicyWrite();
        when(iam.createAccessKey(any(CreateAccessKeyRequest.class))).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("AK1").withSecretAccessKey("SK1")));
        doThrow(new AmazonS3Exception("policy refused")).when(rgwClient).setBucketPolicy(any(SetBucketPolicyRequest.class));
    }

    @Test
    public void testCreateBucketCredentialRemovesTheIamUserWhenItFails() {
        stubFailedBucketGrant();
        when(iam.listAccessKeys(any(ListAccessKeysRequest.class))).thenReturn(new ListAccessKeysResult().withAccessKeyMetadata(new AccessKeyMetadata().withAccessKeyId("AK1")));
        when(iam.listUserPolicies(any(ListUserPoliciesRequest.class))).thenReturn(new ListUserPoliciesResult().withPolicyNames(CephObjectStoreDriverImpl.BUCKET_POLICY_NAME));

        assertFailedCredentialIsReported("policy refused");

        verify(iam).deleteAccessKey(new DeleteAccessKeyRequest(BUCKET_UUID, "AK1"));
        verify(iam).deleteUserPolicy(new DeleteUserPolicyRequest(BUCKET_UUID, CephObjectStoreDriverImpl.BUCKET_POLICY_NAME));
        verify(iam).deleteUser(new DeleteUserRequest(BUCKET_UUID));
    }

    @Test
    public void testCreateBucketCredentialReportsTheFirstFailureWhenTheCleanupFailsToo() {
        stubFailedBucketGrant();
        when(iam.listAccessKeys(any(ListAccessKeysRequest.class))).thenThrow(new CloudRuntimeException("gateway down"));

        assertFailedCredentialIsReported("policy refused");
    }

    @Test
    public void testCreateBucketCredentialClearsOrphanKeysOnRetry() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        stubBucketPolicyWrite();
        when(iam.createUser(any(CreateUserRequest.class))).thenThrow(new EntityAlreadyExistsException("exists"));
        when(iam.listAccessKeys(any(ListAccessKeysRequest.class))).thenReturn(new ListAccessKeysResult().withAccessKeyMetadata(new AccessKeyMetadata().withAccessKeyId("ORPHAN")));
        when(iam.createAccessKey(any(CreateAccessKeyRequest.class))).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("AK2").withSecretAccessKey("SK2")));

        BucketCredentialTO credential = cephObjectStoreDriverImpl.createBucketCredential(bucketTO, STORE_ID);

        assertEquals("AK2", credential.getKeys().get(0).getAccessKey());
        verify(iam).deleteAccessKey(new DeleteAccessKeyRequest(BUCKET_UUID, "ORPHAN"));
        verify(iam).putUserPolicy(any(PutUserPolicyRequest.class));
    }

    @Test
    public void testCreateBucketCredentialKeyReturnsNewPair() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.createAccessKey(new CreateAccessKeyRequest(BUCKET_UUID))).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("AK3").withSecretAccessKey("SK3")));
        BucketKeyTO key = cephObjectStoreDriverImpl.createBucketCredentialKey(bucketTO, STORE_ID);
        assertEquals("AK3", key.getAccessKey());
        assertEquals("SK3", key.getSecretKey());
    }

    @Test
    public void testRemoveBucketCredentialKeyTreatsMissingAsRemoved() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.deleteAccessKey(any(DeleteAccessKeyRequest.class))).thenThrow(new NoSuchEntityException("gone"));
        assertTrue(cephObjectStoreDriverImpl.removeBucketCredentialKey(bucketTO, STORE_ID, "AK1"));
    }

    @Test
    public void testDeleteBucketCredentialRemovesKeysPolicyAndUser() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.listAccessKeys(any(ListAccessKeysRequest.class))).thenReturn(new ListAccessKeysResult().withAccessKeyMetadata(new AccessKeyMetadata().withAccessKeyId("AK1"), new AccessKeyMetadata().withAccessKeyId("AK2")));
        when(iam.listUserPolicies(any(ListUserPoliciesRequest.class))).thenReturn(new ListUserPoliciesResult().withPolicyNames(CephObjectStoreDriverImpl.BUCKET_POLICY_NAME));

        assertTrue(cephObjectStoreDriverImpl.deleteBucketCredential(bucketTO, STORE_ID));

        verify(iam).deleteAccessKey(new DeleteAccessKeyRequest(BUCKET_UUID, "AK1"));
        verify(iam).deleteAccessKey(new DeleteAccessKeyRequest(BUCKET_UUID, "AK2"));
        verify(iam).deleteUserPolicy(new DeleteUserPolicyRequest(BUCKET_UUID, CephObjectStoreDriverImpl.BUCKET_POLICY_NAME));
        verify(iam).deleteUser(new DeleteUserRequest(BUCKET_UUID));
    }

    @Test
    public void testDeleteBucketCredentialTreatsMissingUserAsRemoved() {
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.listAccessKeys(any(ListAccessKeysRequest.class))).thenThrow(new NoSuchEntityException("gone"));
        assertTrue(cephObjectStoreDriverImpl.deleteBucketCredential(bucketTO, STORE_ID));
        verify(iam, never()).deleteUser(any(DeleteUserRequest.class));
    }

    private void stubRootUserOnGateway(boolean isRoot) {
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.isAccountRootUser(ACCOUNT_UUID)).thenReturn(isRoot);
    }

    @Test
    public void testRotateAccountKeyRefusedWhenGatewayUserIsNotAccountRoot() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        stubRootUserOnGateway(false);
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
            fail("expected refusal when RGW does not know the user as an account root");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("migrate the account on this store first"));
        }
        verify(iam, never()).createAccessKey(any(CreateAccessKeyRequest.class));
    }

    @Test
    public void testRotateAccountKeyCreatesPersistsThenRemovesOld() {
        stubRootUserOnGateway(true);
        Map<String, String> details = accountModeDetails();
        details.put("ceph-rgw-accesskey", "root-ak");
        details.put("ceph-rgw-secretkey", "root-sk");
        when(account.getId()).thenReturn(ACCOUNT_ID);
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(details);
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.createAccessKey(new CreateAccessKeyRequest())).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("root-ak-2").withSecretAccessKey("root-sk-2")));
        // the root holds the key we recorded plus one left behind by an interrupted rotation
        when(iam.listAccessKeys(new ListAccessKeysRequest())).thenReturn(new ListAccessKeysResult()
                .withAccessKeyMetadata(new AccessKeyMetadata().withAccessKeyId("root-ak"),
                        new AccessKeyMetadata().withAccessKeyId("untracked-ak"),
                        new AccessKeyMetadata().withAccessKeyId("root-ak-2")));

        BucketKeyTO key = cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);

        assertEquals("root-ak-2", key.getAccessKey());
        assertEquals("root-sk-2", key.getSecretKey());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(iam, accountDetailsDao);
        order.verify(iam).createAccessKey(new CreateAccessKeyRequest());
        order.verify(accountDetailsDao).update(eq(ACCOUNT_ID), any());
        order.verify(iam).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak"));
        // a key CloudStack did not issue is reported, never deleted: it may be someone's own
        verify(iam, never()).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("untracked-ak"));
        verify(iam, never()).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak-2"));
        // the old key stays on record until the gateway has deleted it, and only then is the
        // account marked as rotated
        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), written.capture());
        Map<String, String> beforeRemoval = written.getAllValues().get(0);
        assertEquals("root-ak-2", beforeRemoval.get(key(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
        assertEquals("root-ak", beforeRemoval.get(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL)));
        assertFalse(beforeRemoval.containsKey(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
        assertEquals("true", written.getAllValues().get(1).get(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
        verify(accountDetailsDao).removeDetail(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL));
        verify(accountDetailsDao).removeDetail(ACCOUNT_ID, "ceph-rgw-accesskey");
        verify(accountDetailsDao).removeDetail(ACCOUNT_ID, "ceph-rgw-secretkey");
    }

    private void stubRotation(Map<String, String> details) {
        stubRootUserOnGateway(true);
        when(account.getId()).thenReturn(ACCOUNT_ID);
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(details);
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.createAccessKey(new CreateAccessKeyRequest())).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("root-ak-2").withSecretAccessKey("root-sk-2")));
    }

    @Test
    public void testRotateAccountKeyStaysPendingWhenTheOldKeyCannotBeRemoved() {
        stubRotation(accountModeDetails());
        when(iam.deleteAccessKey(any(DeleteAccessKeyRequest.class))).thenThrow(new RuntimeException("gateway down"));
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
            fail("expected the failed removal to be reported");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("Rotate the account key again"));
        }
        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(1)).update(eq(ACCOUNT_ID), written.capture());
        assertEquals("root-ak", written.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL)));
        assertFalse(written.getValue().containsKey(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
        verify(accountDetailsDao, never()).removeDetail(anyLong(), anyString());
    }

    @Test
    public void testRotateAccountKeyFirstRemovesTheKeyAnEarlierRotationLeft() {
        Map<String, String> details = accountModeDetails();
        details.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL), "root-ak-0");
        stubRotation(details);

        cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(iam);
        order.verify(iam).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak-0"));
        order.verify(iam).createAccessKey(new CreateAccessKeyRequest());
        order.verify(iam).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak"));
    }

    @Test
    public void testRotatedAccountIsPendingAgainWhileAReplacedKeyRemains() {
        Map<String, String> details = accountModeDetails();
        details.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED), "true");
        details.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL), "root-ak-0");
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(details);
        assertTrue(cephObjectStoreDriverImpl.isAccountKeyRotationPending(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testRotateAccountKeyKeepsLegacyDetailsOfAnotherStore() {
        Map<String, String> details = accountModeDetails();
        details.putAll(legacyDetails());
        stubRotation(details);
        cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
        verify(accountDetailsDao, never()).removeDetail(ACCOUNT_ID, "ceph-rgw-accesskey");
        verify(accountDetailsDao, never()).removeDetail(ACCOUNT_ID, "ceph-rgw-secretkey");
    }

    @Test
    public void testRotateAccountKeyKeepsLegacyDetailsWhileAnotherStoreIsInLegacyMode() {
        Map<String, String> details = accountModeDetails();
        details.put("ceph-rgw-accesskey", "root-ak");
        details.put("ceph-rgw-secretkey", "root-sk");
        stubRotation(details);
        ObjectStoreVO otherStore = mock(ObjectStoreVO.class);
        when(otherStore.getId()).thenReturn(2L);
        when(objectStoreVO.getProviderName()).thenReturn("Ceph");
        when(objectStoreDao.findByProvider("Ceph")).thenReturn(Collections.singletonList(otherStore));
        when(bucketDao.listByObjectStoreIdAndAccountId(2L, ACCOUNT_ID)).thenReturn(Collections.singletonList(new BucketVO("legacy-bucket")));
        cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
        verify(accountDetailsDao, never()).removeDetail(ACCOUNT_ID, "ceph-rgw-accesskey");
    }

    private void stubOtherStore() {
        ObjectStoreVO otherStore = mock(ObjectStoreVO.class);
        when(otherStore.getId()).thenReturn(2L);
        when(objectStoreVO.getProviderName()).thenReturn("Ceph");
        when(objectStoreDao.findByProvider("Ceph")).thenReturn(Collections.singletonList(otherStore));
    }

    private static String keyOnOtherStore(String name) {
        return CephObjectStoreDriverImpl.detailKey(2L, name);
    }

    private List<Map<String, String>> detailsWrittenByRotation(String rootKeyOnOtherStore) {
        Map<String, String> details = accountModeDetails();
        details.put(keyOnOtherStore(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID), RGW_ACCOUNT_ID);
        details.put(keyOnOtherStore(CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY), rootKeyOnOtherStore);
        details.put(keyOnOtherStore(CephObjectStoreDriverImpl.CEPH_ROOT_SECRET_KEY), "other-sk");
        stubRotation(details);
        stubOtherStore();
        withEncryption(() -> cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID));
        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), written.capture());
        return written.getAllValues();
    }

    @Test
    public void testRotateAccountKeyUpdatesEveryStoreOfTheSameGateway() {
        List<Map<String, String>> written = detailsWrittenByRotation("root-ak");
        for (long storeId : new long[] {STORE_ID, 2L}) {
            assertEquals("root-ak-2", written.get(0).get(CephObjectStoreDriverImpl.detailKey(storeId, CephObjectStoreDriverImpl.CEPH_ROOT_ACCESS_KEY)));
            assertEquals("encrypted:root-sk-2", written.get(0).get(CephObjectStoreDriverImpl.detailKey(storeId, CephObjectStoreDriverImpl.CEPH_ROOT_SECRET_KEY)));
            assertEquals("true", written.get(1).get(CephObjectStoreDriverImpl.detailKey(storeId, CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
        }
        assertFalse(written.get(0).containsKey(keyOnOtherStore(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_PENDING_REMOVAL)));
    }

    @Test
    public void testRotateAccountKeyLeavesAnotherGatewayAlone() {
        for (Map<String, String> written : detailsWrittenByRotation("other-ak")) {
            for (String name : written.keySet()) {
                assertTrue(name, name.startsWith(key("")));
            }
        }
    }

    @Test
    public void testRotateAccountKeyRefusedWhileABucketOnAnotherStoreUsesTheKey() {
        stubRotation(accountModeDetails());
        stubOtherStore();
        BucketVO sharedKeyBucket = new BucketVO("shared-key-bucket");
        sharedKeyBucket.setAccessKey("root-ak");
        when(bucketDao.listByObjectStoreIdAndAccountId(2L, ACCOUNT_ID)).thenReturn(Collections.singletonList(sharedKeyBucket));
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
            fail("expected refusal while a bucket still uses the key");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("shared-key-bucket"));
        }
        verify(iam, never()).createAccessKey(any(CreateAccessKeyRequest.class));
        verify(iam, never()).deleteAccessKey(any(DeleteAccessKeyRequest.class));
        verify(accountDetailsDao, never()).update(anyLong(), any());
    }

    @Test
    public void testListOtherStoresUsingAccountKey() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        stubOtherStore();
        BucketVO sharedKeyBucket = mock(BucketVO.class);
        when(sharedKeyBucket.getObjectStoreId()).thenReturn(2L);
        when(sharedKeyBucket.getAccessKey()).thenReturn("root-ak");
        when(bucketDao.listByObjectStoreIdAndAccountId(2L, ACCOUNT_ID)).thenReturn(Collections.singletonList(sharedKeyBucket));
        assertEquals(Collections.singleton(2L), cephObjectStoreDriverImpl.listOtherStoresUsingAccountKey(ACCOUNT_ID, STORE_ID));
        when(sharedKeyBucket.getAccessKey()).thenReturn("bucket-ak");
        assertTrue(cephObjectStoreDriverImpl.listOtherStoresUsingAccountKey(ACCOUNT_ID, STORE_ID).isEmpty());
    }

    @Test
    public void testRotateAccountKeyCompensatesWhenPersistFails() {
        stubRootUserOnGateway(true);
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        doReturn(iam).when(cephObjectStoreDriverImpl).getIamClient(anyLong(), anyLong());
        when(iam.createAccessKey(new CreateAccessKeyRequest())).thenReturn(new CreateAccessKeyResult().withAccessKey(new AccessKey().withAccessKeyId("root-ak-2").withSecretAccessKey("root-sk-2")));
        doThrow(new RuntimeException("db down")).when(accountDetailsDao).update(eq(ACCOUNT_ID), any());
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
            fail("expected the persist failure to propagate");
        } catch (RuntimeException expected) {
            assertEquals("db down", expected.getMessage());
        }
        verify(iam).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak-2"));
        verify(iam, never()).deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId("root-ak"));
    }

    @Test
    public void testRotateAccountKeyRequiresAccountMode() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, STORE_ID);
            fail("expected refusal for a legacy account");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("has not been migrated"));
        }
    }

    @Test
    public void testAdoptedAccountHasKeyRotationPendingUntilRotated() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        assertTrue("adopted account (no marker) is pending", cephObjectStoreDriverImpl.isAccountKeyRotationPending(ACCOUNT_ID, STORE_ID));
        Map<String, String> rotated = accountModeDetails();
        rotated.put(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED), "true");
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(rotated);
        assertFalse("rotated account is not pending", cephObjectStoreDriverImpl.isAccountKeyRotationPending(ACCOUNT_ID, STORE_ID));
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        assertFalse("legacy account is not pending", cephObjectStoreDriverImpl.isAccountKeyRotationPending(ACCOUNT_ID, STORE_ID));
    }

    @Test
    public void testFreshAccountIsCreatedWithRotatedMarker() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(new HashMap<>());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.empty());
        User rootUser = userWithKey("root-ak", "root-sk");
        when(rgwAdmin.createUser(eq(ACCOUNT_UUID), any())).thenReturn(rootUser);
        cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
        ArgumentCaptor<Map<String, String>> details = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), details.capture());
        assertEquals("true", details.getValue().get(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
    }

    @Test
    public void testAdoptedAccountIsNotMarkedRotated() {
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(legacyDetails());
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        User legacyUser = userWithKey("abc", "def");
        User adoptedUser = userWithKey("abc", "def");
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.of(legacyUser));
        when(rgwAdmin.modifyUser(eq(ACCOUNT_UUID), any())).thenReturn(adoptedUser);
        cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);
        ArgumentCaptor<Map<String, String>> details = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao).update(eq(ACCOUNT_ID), details.capture());
        assertFalse(details.getValue().containsKey(key(CephObjectStoreDriverImpl.CEPH_ROOT_KEY_ROTATED)));
    }

    @Test
    public void testAccountModeIsScopedPerStore() {
        stubRootUserOnGateway(true);
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(accountModeDetails());
        when(accountDetailsDao.findDetail(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID))).thenReturn(new AccountDetailVO(ACCOUNT_ID, key(CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID), RGW_ACCOUNT_ID));
        assertTrue("migrated on store 1", cephObjectStoreDriverImpl.accountSupportsBucketCredentials(ACCOUNT_ID, STORE_ID));
        assertFalse("legacy on store 2", cephObjectStoreDriverImpl.accountSupportsBucketCredentials(ACCOUNT_ID, 2L));
        assertFalse("nothing pending on store 2", cephObjectStoreDriverImpl.isAccountKeyRotationPending(ACCOUNT_ID, 2L));
        try {
            cephObjectStoreDriverImpl.rotateAccountKey(ACCOUNT_ID, 2L);
            fail("rotation on a store the account is not migrated on must be refused");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("on this store"));
        }
    }

    @Test
    public void testMigratingOnOneStoreKeepsOtherStoresRows() {
        Map<String, String> existing = new HashMap<>();
        existing.put(CephObjectStoreDriverImpl.detailKey(9L, CephObjectStoreDriverImpl.CEPH_ACCOUNT_ID), "RGW00000000000000009");
        existing.put("unrelated-detail", "keep-me");
        when(accountDetailsDao.findDetails(ACCOUNT_ID)).thenReturn(existing);
        doReturn(true).when(cephObjectStoreDriverImpl).supportsBucketCredentials(STORE_ID);
        doReturn(rgwAdmin).when(cephObjectStoreDriverImpl).getRgwAdminClient(anyLong());
        doReturn(rgwAccountClient).when(cephObjectStoreDriverImpl).getRgwAccountClient(anyLong());
        when(rgwAccountClient.createAccount(anyString(), eq(ACCOUNT_UUID))).thenReturn(new RgwAccountClient.RgwAccount(RGW_ACCOUNT_ID, ACCOUNT_UUID));
        when(rgwAdmin.getUserInfo(ACCOUNT_UUID)).thenReturn(Optional.empty());
        User rootUser = userWithKey("root-ak", "root-sk");
        when(rgwAdmin.createUser(eq(ACCOUNT_UUID), any())).thenReturn(rootUser);

        cephObjectStoreDriverImpl.migrateAccountForBucketCredentials(ACCOUNT_ID, STORE_ID);

        // rows are merged, never replaced: the DAO's update keeps everything not in the map
        verify(accountDetailsDao, never()).persist(anyLong(), any());
        ArgumentCaptor<Map<String, String>> written = ArgumentCaptor.forClass(Map.class);
        verify(accountDetailsDao, times(2)).update(eq(ACCOUNT_ID), written.capture());
        assertTrue(written.getValue().keySet().stream().allMatch(k -> k.startsWith(ObjectStore.accountDetailPrefix(STORE_ID))));
    }

    @Test
    public void testBucketCredentialOperationsRequireCredentialId() {
        BucketTO withoutCredential = new BucketTO("orphan");
        try {
            cephObjectStoreDriverImpl.createBucketCredentialKey(withoutCredential, STORE_ID);
            fail("expected failure without a provider credential id");
        } catch (CloudRuntimeException expected) {
            assertTrue(expected.getMessage().contains("no dedicated credential"));
        }
    }
}
