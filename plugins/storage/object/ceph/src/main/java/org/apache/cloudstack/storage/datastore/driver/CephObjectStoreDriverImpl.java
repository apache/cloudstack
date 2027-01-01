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
package org.apache.cloudstack.storage.datastore.driver;

import com.amazonaws.ClientConfiguration;
import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder;
import com.amazonaws.services.identitymanagement.AmazonIdentityManagement;
import com.amazonaws.services.identitymanagement.AmazonIdentityManagementClientBuilder;
import com.amazonaws.services.identitymanagement.model.AccessKey;
import com.amazonaws.services.identitymanagement.model.AccessKeyMetadata;
import com.amazonaws.services.identitymanagement.model.CreateAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.CreateUserRequest;
import com.amazonaws.services.identitymanagement.model.DeleteAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.DeleteUserPolicyRequest;
import com.amazonaws.services.identitymanagement.model.DeleteUserRequest;
import com.amazonaws.services.identitymanagement.model.EntityAlreadyExistsException;
import com.amazonaws.services.identitymanagement.model.ListAccessKeysRequest;
import com.amazonaws.services.identitymanagement.model.ListUserPoliciesRequest;
import com.amazonaws.services.identitymanagement.model.NoSuchEntityException;
import com.amazonaws.services.identitymanagement.model.PutUserPolicyRequest;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3ClientBuilder;
import com.amazonaws.services.s3.model.AmazonS3Exception;
import com.amazonaws.services.s3.model.AccessControlList;
import com.amazonaws.services.s3.model.BucketPolicy;
import com.amazonaws.services.s3.model.BucketVersioningConfiguration;
import com.amazonaws.services.s3.model.DeleteBucketPolicyRequest;
import com.amazonaws.services.s3.model.SetBucketPolicyRequest;
import com.amazonaws.services.s3.model.GetBucketPolicyRequest;
import com.amazonaws.services.s3.model.SetBucketVersioningConfigurationRequest;
import com.cloud.agent.api.to.BucketCredentialTO;
import com.cloud.agent.api.to.BucketKeyTO;
import com.cloud.agent.api.to.BucketTO;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.cloudstack.storage.object.Bucket;
import org.apache.cloudstack.storage.object.ObjectStore;
import com.cloud.storage.BucketVO;
import com.cloud.storage.dao.BucketDao;
import com.cloud.user.Account;
import com.cloud.user.AccountDetailsDao;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDetailsDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreVO;
import org.apache.cloudstack.storage.datastore.util.RgwAccountClient;
import org.apache.cloudstack.storage.datastore.util.RgwIamSigner;
import org.apache.cloudstack.storage.object.BaseObjectStoreDriverImpl;
import org.apache.cloudstack.storage.object.BucketApiService;
import org.apache.cloudstack.storage.object.BucketObject;
import org.twonote.rgwadmin4j.RgwAdmin;
import org.twonote.rgwadmin4j.RgwAdminBuilder;
import org.twonote.rgwadmin4j.impl.RgwAdminException;
import org.twonote.rgwadmin4j.model.BucketInfo;
import org.twonote.rgwadmin4j.model.S3Credential;
import org.twonote.rgwadmin4j.model.User;

import javax.inject.Inject;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class CephObjectStoreDriverImpl extends BaseObjectStoreDriverImpl {

    @Inject
    AccountDao _accountDao;

    @Inject
    AccountDetailsDao _accountDetailsDao;

    @Inject
    ObjectStoreDao _storeDao;

    @Inject
    BucketDao _bucketDao;

    @Inject
    ObjectStoreDetailsDao _storeDetailsDao;

    private static final String ACCESS_KEY = "accesskey";
    private static final String SECRET_KEY = "secretkey";

    // Legacy account-scoped RGW user: uid = CloudStack account UUID, keys stored in clear.
    private static final String CEPH_ACCESS_KEY = "ceph-rgw-accesskey";
    private static final String CEPH_SECRET_KEY = "ceph-rgw-secretkey";

    // RGW account mode (Squid+): the CloudStack account maps to an RGW account whose root user
    // is the same uid as the legacy user. Presence of the account id is the never-fall-back marker.
    // The rows are keyed per object store ("objectstore-<storeId>-account-id" and so on): an account
    // can be migrated on one Ceph store and still be legacy on another. That namespace is
    // CloudStack's own (see ObjectStore.ACCOUNT_DETAIL_PREFIX) and is kept out of API responses,
    // unlike the legacy rows above, which existing behaviour still exposes.
    protected static final String CEPH_ACCOUNT_ID = "account-id";
    protected static final String CEPH_ROOT_ACCESS_KEY = "root-accesskey";
    protected static final String CEPH_ROOT_SECRET_KEY = "root-secretkey";
    // set once the pre-migration account key has been rotated away; a brand-new account is
    // created with a key nobody else ever held, so it is marked rotated from the start
    protected static final String CEPH_ROOT_KEY_ROTATED = "root-key-rotated";
    // the root key a rotation has replaced and still has to delete from the gateway
    protected static final String CEPH_ROOT_KEY_PENDING_REMOVAL = "root-key-pending-removal";
    // recorded before CloudStack creates the account's user on a store, so that a setup that was
    // interrupted can tell its own user from one that was there before
    protected static final String CEPH_USER_CREATED = "user-created";

    // Bounds on the IAM calls, which run under the per-account-per-store lock. The SDK's own
    // defaults are a 50s socket timeout with three retries and no ceiling on the call as a whole.
    private static final int IAM_SOCKET_TIMEOUT_MILLIS = 20000;
    private static final int IAM_MAX_ERROR_RETRY = 1;
    private static final int IAM_CALL_TIMEOUT_MILLIS = 30000;

    protected static String detailKey(long storeId, String name) {
        return ObjectStore.accountDetailKey(storeId, name);
    }

    /** The account-mode rows for this store, with the store prefix stripped from the keys. */
    protected Map<String, String> accountModeDetails(long accountId, long storeId) {
        String prefix = ObjectStore.accountDetailPrefix(storeId);
        Map<String, String> scoped = new HashMap<>();
        for (Map.Entry<String, String> entry : _accountDetailsDao.findDetails(accountId).entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                scoped.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
        }
        return scoped;
    }

    /**
     * Merge the store's account-mode rows into the account's details. {@code update} keeps every
     * other row (other stores, unrelated details); {@code persist} would replace the whole map.
     */
    protected void persistAccountModeDetails(long accountId, long storeId, Map<String, String> details) {
        Map<String, String> prefixed = new HashMap<>();
        for (Map.Entry<String, String> entry : details.entrySet()) {
            prefixed.put(detailKey(storeId, entry.getKey()), entry.getValue());
        }
        _accountDetailsDao.update(accountId, prefixed);
    }

    protected static final String BUCKET_POLICY_NAME = "cloudstack-bucket-access";
    private static final long ACCOUNT_SUPPORT_CACHE_MILLIS = 5 * 60 * 1000L;
    private static final long GATEWAY_UNREACHABLE_CACHE_MILLIS = 30 * 1000L;

    private final Map<Long, AccountSupport> accountSupportCache = new ConcurrentHashMap<>();

    /** What a gateway last said about RGW accounts, or that it could not be asked. */
    private static class AccountSupport {
        private final boolean reachable;
        private final String unsupportedReason;
        private final long checkedAt = System.currentTimeMillis();

        AccountSupport(boolean reachable, String unsupportedReason) {
            this.reachable = reachable;
            this.unsupportedReason = unsupportedReason;
        }

        boolean isCurrent() {
            return System.currentTimeMillis() - checkedAt < (reachable ? ACCOUNT_SUPPORT_CACHE_MILLIS : GATEWAY_UNREACHABLE_CACHE_MILLIS);
        }
    }

    @Override
    public DataStoreTO getStoreTO(DataStore store) {
        return null;
    }

    @Override
    public Bucket createBucket(Bucket bucket, boolean objectLock) {
        String bucketName = bucket.getName();
        long storeId = bucket.getObjectStoreId();
        long accountId = bucket.getAccountId();
        AmazonS3 s3client = getS3Client(storeId, accountId);

        try {
            if (s3client.doesBucketExistV2(bucketName)) {
                throw new CloudRuntimeException("Bucket already exists with the name: " + bucketName);
            }
        } catch (AmazonS3Exception e) {
            if (e.getStatusCode() != 404) {
                throw new CloudRuntimeException(e);
            }
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
        try {
            s3client.createBucket(bucketName);
            ObjectStoreVO store = _storeDao.findById(storeId);
            BucketVO bucketVO = _bucketDao.findById(bucket.getId());
            if (accountSupportsBucketCredentials(accountId, storeId)) {
                // The bucket is about to get a credential of its own, which the service mirrors
                // onto the row. The account's root key must never touch the row even briefly:
                // every user of the account can list it there, and that key opens every bucket.
                logger.debug("Bucket {} of a migrated account is created without the account key; its own credential follows", bucketName);
            } else {
                BucketKeyTO accountKey = getAccountKey(accountId, storeId);
                bucketVO.setAccessKey(accountKey.getAccessKey());
                bucketVO.setSecretKey(accountKey.getSecretKey());
            }
            bucketVO.setBucketURL(store.getUrl() + "/" + bucketName);
            _bucketDao.update(bucket.getId(), bucketVO);
            return bucketVO;
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public List<Bucket> listBuckets(long storeId) {
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);
        List<Bucket> bucketsList = new ArrayList<>();
        try {
            List<String> buckets = rgwAdmin.listBucket();
            for(String name : buckets) {
                Bucket bucket = new BucketObject();
                bucket.setName(name);
                bucketsList.add(bucket);
            }
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
        return bucketsList;
    }

    @Override
    public boolean deleteBucket(BucketTO bucket, long storeId) {
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);

        try {
            Optional<BucketInfo> bucketInfo = rgwAdmin.getBucketInfo(bucket.getName());
            if (bucketInfo.isPresent() && !isOwnedByAccount(bucketInfo.get(), bucket.getAccountId(), storeId)) {
                logger.warn("Bucket {} now belongs to {} in Ceph RGW, not to account {}; leaving it alone and treating removal as done",
                        bucket.getName(), bucketInfo.get().getOwner(), bucket.getAccountId());
                return true;
            }
            rgwAdmin.removeBucket(bucket.getName());
        } catch (RgwAdminException e) {
            if (e.status() == 404) {
                logger.info("Bucket {} no longer exists in Ceph RGW; treating removal as done", bucket.getName());
                return true;
            }
            throw new CloudRuntimeException(e);
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
        return true;
    }

    /**
     * The gateway removes a bucket by name, with everything in it. Once an account's bucket is gone
     * another account can take its name, so the owner decides whether it is still the same bucket:
     * the account's RGW user, or its RGW account after a migration.
     */
    private boolean isOwnedByAccount(BucketInfo bucketInfo, long accountId, long storeId) {
        String uid = _accountDao.findByIdIncludingRemoved(accountId).getUuid();
        String rgwAccountId = accountModeDetails(accountId, storeId).getOrDefault(CEPH_ACCOUNT_ID, RgwAccountClient.accountIdFor(uid));
        return uid.equals(bucketInfo.getOwner()) || rgwAccountId.equals(bucketInfo.getOwner());
    }

    @Override
    public AccessControlList getBucketAcl(BucketTO bucket, long storeId) {
        return null;
    }

    @Override
    public void setBucketAcl(BucketTO bucket, AccessControlList acl, long storeId) {

    }

    @Override
    public void setBucketPolicy(BucketTO bucket, String policy, long storeId) {
        writeBucketPolicy(bucket, storeId, policy, bucket.getProviderCredentialId());
    }

    /**
     * The bucket policy is shared between two features: CloudStack's public/private access
     * setting and the grant that lets a bucket's dedicated IAM user reach objects the account
     * root wrote before the account migration (an identity policy alone does not cover those,
     * because they are still owned by the legacy user id). Always regenerate the whole document
     * from both inputs so neither feature overwrites the other.
     */
    protected void writeBucketPolicy(BucketTO bucket, long storeId, String policy, String credentialUserName) {
        JsonArray statements = new JsonArray();
        String bucketArn = "arn:aws:s3:::" + bucket.getName();
        if (policy != null && policy.equalsIgnoreCase("public")) {
            logger.debug("Setting public policy on bucket " + bucket.getName());
            statements.add(statement("*", new String[] {"s3:GetBucketLocation", "s3:ListBucket"}, new String[] {bucketArn}));
            statements.add(statement("*", new String[] {"s3:GetObject"}, new String[] {bucketArn + "/*"}));
        } else {
            logger.debug("Setting private policy on bucket " + bucket.getName());
        }
        if (credentialUserName != null) {
            statements.add(credentialGrant(bucket, storeId, credentialUserName));
        }
        JsonObject document = new JsonObject();
        document.addProperty("Version", "2012-10-17");
        document.add("Statement", statements);

        // A bucket on the shared credential signs with the key on its own row: the account's legacy
        // details hold one key only, which may belong to another Ceph store.
        AmazonS3 client = credentialUserName == null
                ? getS3Client(getStoreURL(storeId), bucket.getAccessKey(), bucket.getSecretKey())
                : getS3Client(storeId, bucket.getAccountId());
        client.setBucketPolicy(new SetBucketPolicyRequest(bucket.getName(), document.toString()));
    }

    private JsonObject credentialGrant(BucketTO bucket, long storeId, String credentialUserName) {
        String bucketArn = "arn:aws:s3:::" + bucket.getName();
        String accountId = accountModeDetails(bucket.getAccountId(), storeId).get(CEPH_ACCOUNT_ID);
        String principal = "arn:aws:iam::" + accountId + ":user/" + credentialUserName;
        return statement(principal, new String[] {"s3:*"}, new String[] {bucketArn, bucketArn + "/*"});
    }

    /**
     * The policy the bucket has on the gateway with the credential's grant added. The customer may
     * have set statements of their own over S3, so everything already there is kept.
     */
    private String policyWithCredentialGrant(AmazonS3 client, BucketTO bucket, long storeId, String credentialUserName) {
        String current = client.getBucketPolicy(new GetBucketPolicyRequest(bucket.getName())).getPolicyText();
        JsonObject document = new JsonObject();
        document.addProperty("Version", "2012-10-17");
        if (current != null) {
            document = JsonParser.parseString(current).getAsJsonObject();
        }
        JsonObject grant = credentialGrant(bucket, storeId, credentialUserName);
        JsonArray statements = new JsonArray();
        JsonElement existing = document.get("Statement");
        if (existing != null && existing.isJsonArray()) {
            statements = existing.getAsJsonArray();
        } else if (existing != null) {
            statements.add(existing);
        }
        if (!statements.contains(grant)) {
            statements.add(grant);
        }
        document.add("Statement", statements);
        return document.toString();
    }

    private static JsonObject statement(String principal, String[] actions, String[] resources) {
        JsonObject statement = new JsonObject();
        statement.addProperty("Effect", "Allow");
        if ("*".equals(principal)) {
            statement.addProperty("Principal", "*");
        } else {
            JsonObject aws = new JsonObject();
            aws.addProperty("AWS", principal);
            statement.add("Principal", aws);
        }
        JsonArray actionArray = new JsonArray();
        for (String action : actions) {
            actionArray.add(action);
        }
        statement.add("Action", actionArray);
        JsonArray resourceArray = new JsonArray();
        for (String resource : resources) {
            resourceArray.add(resource);
        }
        statement.add("Resource", resourceArray);
        return statement;
    }

    @Override
    public BucketPolicy getBucketPolicy(BucketTO bucket, long storeId) {
        AmazonS3 client = getS3Client(getStoreURL(storeId), bucket.getAccessKey(), bucket.getSecretKey());
        return client.getBucketPolicy(new GetBucketPolicyRequest(bucket.getName()));
    }

    @Override
    public void deleteBucketPolicy(BucketTO bucket, long storeId) {
        AmazonS3 client = getS3Client(getStoreURL(storeId), bucket.getAccessKey(), bucket.getSecretKey());
        client.deleteBucketPolicy(new DeleteBucketPolicyRequest(bucket.getName()));
    }

    /**
     * Ensure the account's backend identity exists. An account already in RGW account mode, or
     * one that already has a legacy user, keeps what it has. A brand-new account is created in
     * account mode when the store and the global setting allow it, otherwise as a legacy user.
     * Existing legacy accounts are never moved into account mode here; that is the explicit,
     * irreversible {@link #migrateAccountForBucketCredentials} operation.
     */
    @Override
    public boolean createUser(long accountId, long storeId) {
        if (accountModeDetails(accountId, storeId).containsKey(CEPH_ACCOUNT_ID)) {
            return true;
        }
        if (_accountDetailsDao.findDetails(accountId).containsKey(CEPH_ACCESS_KEY)) {
            return ensureLegacyUser(accountId, storeId);
        }
        if (BucketApiService.PerBucketCredentials.value() && canSetUpRgwAccount(storeId) && !hasLegacyUser(accountId, storeId)) {
            return migrateAccountForBucketCredentials(accountId, storeId);
        }
        return ensureLegacyUser(accountId, storeId);
    }

    /**
     * Whether a new account can be set up as an RGW account. The choice is lasting, so a gateway
     * that cannot be reached is asked again, and fails the setup when it still gives no answer.
     */
    private boolean canSetUpRgwAccount(long storeId) {
        accountSupportCache.computeIfPresent(storeId, (id, last) -> last.reachable ? last : null);
        if (supportsBucketCredentials(storeId)) {
            return true;
        }
        AccountSupport support = accountSupportCache.get(storeId);
        if (support != null && !support.reachable) {
            throw new CloudRuntimeException("Unable to set up the account: " + support.unsupportedReason);
        }
        return false;
    }

    /**
     * Whether the gateway holds a legacy user for this account. The legacy details are shared by all
     * Ceph stores, so rotating the account key on one store can remove them while the user remains here.
     */
    private boolean hasLegacyUser(long accountId, long storeId) {
        String uid = _accountDao.findById(accountId).getUuid();
        try {
            return getRgwAdminClient(storeId).getUserInfo(uid).isPresent() && !getRgwAccountClient(storeId).isAccountRootUser(uid);
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to read RGW user " + uid + ": " + e.getMessage(), e);
        }
    }

    private boolean ensureLegacyUser(long accountId, long storeId) {
        Account account = _accountDao.findById(accountId);
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);
        String username = account.getUuid();

        logger.debug("Attempting to create Ceph RGW user for account {} with UUID {}", account, username);
        Optional<User> user;
        try {
            user = rgwAdmin.getUserInfo(username);
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to read RGW user " + username + ": " + e.getMessage(), e);
        }
        if (user.isPresent()) {
            logger.info("User already exists in Ceph RGW: " + username);
            checkUserBelongsToAccount(user.get(), username, accountId, storeId);
            recordLegacyKey(accountId, storeId, user.get());
            return true;
        }

        logger.debug("User does not exist. Creating user in Ceph RGW: " + username);
        persistAccountModeDetails(accountId, storeId, Map.of(CEPH_USER_CREATED, "true"));
        try {
            rgwAdmin.createUser(username);
            User newUser = rgwAdmin.getUserInfo(username).get();
            recordLegacyKey(accountId, storeId, newUser);
            return true;
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    /**
     * Refuse a gateway user that CloudStack did not create for this account. The user has the
     * account's UUID as its name, and whoever creates an account can choose that UUID, so the name
     * alone would hand them the keys of any user on the gateway.
     */
    private void checkUserBelongsToAccount(User user, String uid, long accountId, long storeId) {
        Map<String, String> recorded = accountModeDetails(accountId, storeId);
        if (!recorded.containsKey(CEPH_ACCOUNT_ID) && !recorded.containsKey(CEPH_USER_CREATED)
                && findRecordedKey(user.getS3Credentials(), accountId, storeId) == null) {
            throw new CloudRuntimeException("Ceph RGW already has a user " + uid + " that CloudStack did not create for this account. "
                    + "Remove or rename that user on the gateway first");
        }
    }

    /**
     * Record the user's key on this store, unless the legacy details already hold it. The user is
     * recorded as CloudStack's own too, because those details can be removed while it remains.
     */
    private void recordLegacyKey(long accountId, long storeId, User user) {
        S3Credential credentials = findIssuedKey(user.getS3Credentials(), accountId, storeId);
        Map<String, String> recorded = _accountDetailsDao.findDetails(accountId);
        if (credentials.getAccessKey().equals(recorded.get(CEPH_ACCESS_KEY)) && recorded.containsKey(detailKey(storeId, CEPH_USER_CREATED))) {
            return;
        }
        Map<String, String> details = new HashMap<>();
        details.put(CEPH_ACCESS_KEY, credentials.getAccessKey());
        details.put(CEPH_SECRET_KEY, credentials.getSecretKey());
        details.put(detailKey(storeId, CEPH_USER_CREATED), "true");
        _accountDetailsDao.update(accountId, details);
    }

    @Override
    public boolean supportsBucketCredentials(long storeId) {
        return getAccountSupport(storeId).unsupportedReason == null;
    }

    @Override
    public String bucketCredentialsUnsupportedReason(long storeId) {
        return getAccountSupport(storeId).unsupportedReason;
    }

    /** Listing the stores asks this of every one of them, so the answer is kept for a while. */
    private AccountSupport getAccountSupport(long storeId) {
        AccountSupport support = accountSupportCache.get(storeId);
        if (support != null && support.isCurrent()) {
            return support;
        }
        try {
            support = new AccountSupport(true, getRgwAccountClient(storeId).unsupportedReason());
        } catch (Exception e) {
            support = new AccountSupport(false, "the object store's admin API could not be reached: " + e.getMessage());
        }
        logger.debug("Ceph RGW store {} {}", storeId, support.unsupportedReason == null ? "supports per-bucket credentials"
                : "does not support per-bucket credentials: " + support.unsupportedReason);
        accountSupportCache.put(storeId, support);
        return support;
    }

    @Override
    public boolean isAccountKeyRotationPending(long accountId, long storeId) {
        Map<String, String> details = accountModeDetails(accountId, storeId);
        return details.containsKey(CEPH_ACCOUNT_ID)
                && (!details.containsKey(CEPH_ROOT_KEY_ROTATED) || details.containsKey(CEPH_ROOT_KEY_PENDING_REMOVAL));
    }

    /**
     * Whether this account has been migrated to an RGW account on this store. Migration is
     * permanent on the backend, so CloudStack's own record is the answer: bucket listings ask this
     * for every bucket on the account key, and bucket creation asks it twice and needs the same
     * answer both times. Account key rotation confirms the record with the gateway itself.
     */
    @Override
    public boolean accountSupportsBucketCredentials(long accountId, long storeId) {
        return _accountDetailsDao.findDetail(accountId, detailKey(storeId, CEPH_ACCOUNT_ID)) != null;
    }

    /**
     * Create the RGW account for the CloudStack account and make its RGW user the account root.
     * An existing legacy user is adopted (its buckets move to the account, its keys keep working);
     * a missing one is created directly in the account. Idempotent; permanent on the backend.
     * An account already recorded as migrated is set up again when the gateway has lost its root
     * user or key.
     */
    @Override
    public boolean migrateAccountForBucketCredentials(long accountId, long storeId) {
        Map<String, String> recorded = accountModeDetails(accountId, storeId);
        if (recorded.containsKey(CEPH_ACCOUNT_ID) && isRecordedRootOnGateway(accountId, storeId, recorded)) {
            logger.debug("Account {} is already in Ceph RGW account mode on store {}", accountId, storeId);
            return true;
        }
        if (!supportsBucketCredentials(storeId)) {
            throw new CloudRuntimeException("The Ceph RGW object store does not support accounts (requires Ceph Squid or later and the accounts=write admin capability)");
        }
        Account account = _accountDao.findById(accountId);
        String uid = account.getUuid();
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);
        RgwAccountClient accountClient = getRgwAccountClient(storeId);

        Optional<User> existing;
        try {
            existing = rgwAdmin.getUserInfo(uid);
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to read RGW user " + uid + ": " + e.getMessage(), e);
        }
        if (existing.isPresent()) {
            checkUserBelongsToAccount(existing.get(), uid, accountId, storeId);
        }

        logger.info("Ensuring Ceph RGW account for CloudStack account {}", account);
        RgwAccountClient.RgwAccount rgwAccount = accountClient.createAccount(RgwAccountClient.accountIdFor(uid), uid);

        Map<String, String> userParams = new HashMap<>();
        userParams.put("account-id", rgwAccount.getId());
        userParams.put("account-root", "true");
        User rootUser;
        boolean adopted = false;
        try {
            if (existing.isPresent()) {
                logger.info("Adopting Ceph RGW user {} into account {} as its root user", uid, rgwAccount.getId());
                rootUser = rgwAdmin.modifyUser(uid, userParams);
                adopted = true;
            } else {
                logger.info("Creating Ceph RGW root user {} in account {}", uid, rgwAccount.getId());
                persistAccountModeDetails(accountId, storeId, Map.of(CEPH_USER_CREATED, "true"));
                rootUser = rgwAdmin.createUser(uid, userParams);
            }
            if (rootUser == null || rootUser.getS3Credentials() == null || rootUser.getS3Credentials().isEmpty()) {
                rootUser = rgwAdmin.getUserInfo(uid).orElseThrow(() -> new CloudRuntimeException("Ceph RGW root user " + uid + " not found after creation"));
            }
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to set up the Ceph RGW root user for account " + account.getAccountName() + ": " + e.getMessage(), e);
        }

        S3Credential rootKey = adopted && recorded.containsKey(CEPH_ACCOUNT_ID)
                ? findOrReplaceRootKey(rgwAdmin, rootUser, uid, recorded.get(CEPH_ROOT_ACCESS_KEY))
                : findIssuedKey(rootUser.getS3Credentials(), accountId, storeId);
        Map<String, String> newDetails = new HashMap<>();
        newDetails.put(CEPH_ACCOUNT_ID, rgwAccount.getId());
        newDetails.put(CEPH_ROOT_ACCESS_KEY, rootKey.getAccessKey());
        newDetails.put(CEPH_ROOT_SECRET_KEY, DBEncryptionUtil.encrypt(rootKey.getSecretKey()));
        if (!adopted) {
            newDetails.put(CEPH_ROOT_KEY_ROTATED, "true");
        }
        persistAccountModeDetails(accountId, storeId, newDetails);
        return true;
    }

    private boolean isRecordedRootOnGateway(long accountId, long storeId, Map<String, String> recorded) {
        String uid = _accountDao.findById(accountId).getUuid();
        try {
            Optional<User> user = getRgwAdminClient(storeId).getUserInfo(uid);
            S3Credential rootKey = user.isPresent() ? findKey(user.get().getS3Credentials(), recorded.get(CEPH_ROOT_ACCESS_KEY)) : null;
            return rootKey != null && rootKey.getSecretKey().equals(DBEncryptionUtil.decrypt(recorded.get(CEPH_ROOT_SECRET_KEY)))
                    && getRgwAccountClient(storeId).isAccountRootUser(uid);
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to read RGW user " + uid + ": " + e.getMessage(), e);
        }
    }

    /**
     * The recorded root key, or a new one when the gateway has lost it. Any other key on the user
     * was not issued by CloudStack, so it is left alone and not used.
     */
    private S3Credential findOrReplaceRootKey(RgwAdmin rgwAdmin, User rootUser, String uid, String recordedKey) {
        S3Credential rootKey = findKey(rootUser.getS3Credentials(), recordedKey);
        if (rootKey != null) {
            return rootKey;
        }
        logger.warn("Ceph RGW root user {} no longer has the key {} recorded for it; issuing a new one", uid, recordedKey);
        try {
            for (S3Credential credential : rgwAdmin.createS3Credential(uid)) {
                if (findKey(rootUser.getS3Credentials(), credential.getAccessKey()) == null) {
                    return credential;
                }
            }
        } catch (RgwAdminException e) {
            throw new CloudRuntimeException("Unable to issue a key for RGW user " + uid + ": " + e.getMessage(), e);
        }
        throw new CloudRuntimeException("Ceph RGW returned no new key for user " + uid);
    }

    private static S3Credential findKey(List<S3Credential> credentials, String accessKey) {
        return credentials.stream().filter(credential -> credential.getAccessKey().equals(accessKey)).findFirst().orElse(null);
    }

    /**
     * The key CloudStack handed out for the account on this store, which is the one a later
     * rotation has to revoke. The gateway user may hold other keys added by an operator.
     */
    private S3Credential findIssuedKey(List<S3Credential> credentials, long accountId, long storeId) {
        S3Credential recorded = findRecordedKey(credentials, accountId, storeId);
        return recorded != null ? recorded : credentials.get(0);
    }

    /**
     * The key CloudStack has on record for the account, or {@code null}. The account's legacy details
     * come first, then the keys on its buckets here, because those details are shared by all Ceph
     * stores and may describe another one. The root keys cover one gateway added as several stores.
     * The secret has to match as well: an administrator of the account can write the legacy details.
     */
    private S3Credential findRecordedKey(List<S3Credential> credentials, long accountId, long storeId) {
        Map<String, String> details = _accountDetailsDao.findDetails(accountId);
        Map<String, String> recordedKeys = new LinkedHashMap<>();
        recordedKeys.put(details.get(CEPH_ACCESS_KEY), details.get(CEPH_SECRET_KEY));
        for (BucketVO bucket : _bucketDao.listByObjectStoreIdAndAccountId(storeId, accountId)) {
            recordedKeys.put(bucket.getAccessKey(), bucket.getSecretKey());
        }
        for (ObjectStoreVO store : _storeDao.findByProvider(_storeDao.findById(storeId).getProviderName())) {
            String rootKey = details.get(detailKey(store.getId(), CEPH_ROOT_ACCESS_KEY));
            if (rootKey != null) {
                recordedKeys.put(rootKey, DBEncryptionUtil.decrypt(details.get(detailKey(store.getId(), CEPH_ROOT_SECRET_KEY))));
            }
        }
        for (Map.Entry<String, String> recorded : recordedKeys.entrySet()) {
            S3Credential credential = findKey(credentials, recorded.getKey());
            if (credential != null && credential.getSecretKey().equals(recorded.getValue())) {
                return credential;
            }
        }
        return null;
    }

    @Override
    public BucketCredentialTO createBucketCredential(BucketTO bucket, long storeId) {
        String userName = bucket.getUuid();
        // read before anything is created, so a policy that cannot be read leaves the bucket as it was
        AmazonS3 client = getS3Client(storeId, bucket.getAccountId());
        String policy = policyWithCredentialGrant(client, bucket, storeId, userName);
        AmazonIdentityManagement iam = getIamClient(storeId, bucket.getAccountId());
        try {
            BucketKeyTO key = createBucketUser(iam, userName, bucket);
            client.setBucketPolicy(new SetBucketPolicyRequest(bucket.getName(), policy));
            return new BucketCredentialTO(userName, Collections.singletonList(key));
        } catch (RuntimeException e) {
            logger.warn("Failed to set up IAM user {} for bucket {}; removing it from Ceph RGW", userName, bucket.getName(), e);
            try {
                deleteBucketUser(iam, userName, bucket);
            } catch (Exception cleanup) {
                logger.warn("Failed to remove IAM user {} of bucket {}; it needs manual cleanup", userName, bucket.getName(), cleanup);
            }
            throw e;
        }
    }

    private BucketKeyTO createBucketUser(AmazonIdentityManagement iam, String userName, BucketTO bucket) {
        boolean created = false;
        try {
            iam.createUser(new CreateUserRequest(userName));
            created = true;
            logger.info("Created IAM user {} for bucket {}", userName, bucket.getName());
        } catch (EntityAlreadyExistsException e) {
            logger.debug("IAM user {} for bucket {} already exists", userName, bucket.getName());
        }
        iam.putUserPolicy(new PutUserPolicyRequest(userName, BUCKET_POLICY_NAME, bucketPolicy(bucket.getName())));
        if (!created) {
            // CloudStack tracks no keys for this identity, so anything on it is an orphan from an
            // earlier failed attempt; clear it so the new key is the only one.
            for (AccessKeyMetadata orphan : iam.listAccessKeys(new ListAccessKeysRequest().withUserName(userName)).getAccessKeyMetadata()) {
                logger.info("Removing untracked access key {} from IAM user {}", orphan.getAccessKeyId(), userName);
                iam.deleteAccessKey(new DeleteAccessKeyRequest(userName, orphan.getAccessKeyId()));
            }
        }
        AccessKey key = iam.createAccessKey(new CreateAccessKeyRequest(userName)).getAccessKey();
        return new BucketKeyTO(key.getAccessKeyId(), key.getSecretAccessKey());
    }

    @Override
    public BucketKeyTO createBucketCredentialKey(BucketTO bucket, long storeId) {
        String userName = requireCredentialId(bucket);
        AmazonIdentityManagement iam = getIamClient(storeId, bucket.getAccountId());
        AccessKey key = iam.createAccessKey(new CreateAccessKeyRequest(userName)).getAccessKey();
        return new BucketKeyTO(key.getAccessKeyId(), key.getSecretAccessKey());
    }

    @Override
    public boolean removeBucketCredentialKey(BucketTO bucket, long storeId, String accessKey) {
        String userName = requireCredentialId(bucket);
        AmazonIdentityManagement iam = getIamClient(storeId, bucket.getAccountId());
        try {
            iam.deleteAccessKey(new DeleteAccessKeyRequest(userName, accessKey));
        } catch (NoSuchEntityException e) {
            logger.info("Access key {} of IAM user {} no longer exists; treating removal as done", accessKey, userName);
        }
        return true;
    }

    @Override
    public boolean deleteBucketCredential(BucketTO bucket, long storeId) {
        deleteBucketUser(getIamClient(storeId, bucket.getAccountId()), requireCredentialId(bucket), bucket);
        return true;
    }

    private void deleteBucketUser(AmazonIdentityManagement iam, String userName, BucketTO bucket) {
        try {
            for (AccessKeyMetadata key : iam.listAccessKeys(new ListAccessKeysRequest().withUserName(userName)).getAccessKeyMetadata()) {
                iam.deleteAccessKey(new DeleteAccessKeyRequest(userName, key.getAccessKeyId()));
            }
            for (String policyName : iam.listUserPolicies(new ListUserPoliciesRequest().withUserName(userName)).getPolicyNames()) {
                iam.deleteUserPolicy(new DeleteUserPolicyRequest(userName, policyName));
            }
            iam.deleteUser(new DeleteUserRequest(userName));
            logger.info("Deleted IAM user {} of bucket {}", userName, bucket.getName());
        } catch (NoSuchEntityException e) {
            logger.info("IAM user {} of bucket {} no longer exists; treating removal as done", userName, bucket.getName());
        }
    }

    /**
     * Issue a fresh key pair for the account's RGW root user, persist it and revoke the old one.
     * Create-before-remove, so CloudStack never loses its own management access: if persisting
     * the new key fails the new key is removed again and the old one stays in force. The old key
     * is recorded as pending removal until the gateway has deleted it, so a rotation that fails
     * there still shows as pending and the next one deletes that key first. One gateway can be
     * added as several stores, which then share the root user and its key: they all get the new key.
     */
    @Override
    public BucketKeyTO rotateAccountKey(long accountId, long storeId) {
        Map<String, String> details = accountModeDetails(accountId, storeId);
        if (!details.containsKey(CEPH_ACCOUNT_ID)) {
            throw new CloudRuntimeException("Account " + accountId + " has not been migrated to a Ceph RGW account on this store yet");
        }
        Account account = _accountDao.findById(accountId);
        // trust the gateway over our own records: the user must really be an RGW account root here
        if (!getRgwAccountClient(storeId).isAccountRootUser(account.getUuid())) {
            throw new CloudRuntimeException("Account " + account.getAccountName() + " is not the root of a Ceph RGW account on this store; migrate the account on this store first");
        }
        String oldAccessKey = details.get(CEPH_ROOT_ACCESS_KEY);
        List<BucketVO> bucketsOnOtherStores = listBucketsOnOtherStoresUsing(oldAccessKey, accountId, storeId);
        if (!bucketsOnOtherStores.isEmpty()) {
            throw new CloudRuntimeException("Cannot rotate the account key yet: " + bucketsOnOtherStores.size() + " bucket(s) on another object store still use it ("
                    + bucketsOnOtherStores.stream().map(BucketVO::getName).collect(Collectors.joining(", ")) + "). Move each of them to a per-bucket credential first");
        }
        List<Long> sameKeyStoreIds = listStoresWithRootKey(oldAccessKey, accountId, storeId);
        AmazonIdentityManagement iam = getIamClient(storeId, accountId);
        String pendingRemoval = details.get(CEPH_ROOT_KEY_PENDING_REMOVAL);
        if (pendingRemoval != null) {
            removeReplacedRootKey(iam, account, storeId, pendingRemoval);
        }

        // An RGW account root is not a listed IAM user (it does not appear in ListUsers and IAM
        // operations addressed to it by UserName - uid or display name alike - fail with
        // NoSuchEntity), so its own keys can only be managed via the self-referential, no-UserName
        // form of these calls, authenticated as the root itself.
        AccessKey newKey = iam.createAccessKey(new CreateAccessKeyRequest()).getAccessKey();
        try {
            Map<String, String> newDetails = new HashMap<>();
            for (long sameKeyStoreId : sameKeyStoreIds) {
                newDetails.put(detailKey(sameKeyStoreId, CEPH_ROOT_ACCESS_KEY), newKey.getAccessKeyId());
                newDetails.put(detailKey(sameKeyStoreId, CEPH_ROOT_SECRET_KEY), DBEncryptionUtil.encrypt(newKey.getSecretAccessKey()));
            }
            if (oldAccessKey != null) {
                newDetails.put(detailKey(storeId, CEPH_ROOT_KEY_PENDING_REMOVAL), oldAccessKey);
            }
            _accountDetailsDao.update(accountId, newDetails);
        } catch (RuntimeException e) {
            logger.warn("Failed to record the new root key for account {}; removing it from Ceph RGW", account, e);
            try {
                AmazonIdentityManagement iamWithNewKey = getIamClient(storeId, accountId);
                iamWithNewKey.deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId(newKey.getAccessKeyId()));
            } catch (Exception cleanup) {
                logger.warn("Failed to remove access key {} of RGW root user of account {}; it needs manual cleanup", newKey.getAccessKeyId(), account, cleanup);
            }
            throw e;
        }

        // the new key is recorded: from here on CloudStack authenticates with it
        AmazonIdentityManagement iamWithNewKey = getIamClient(storeId, accountId);
        if (oldAccessKey != null) {
            removeReplacedRootKey(iamWithNewKey, account, storeId, oldAccessKey);
        }
        Map<String, String> rotated = new HashMap<>();
        for (long sameKeyStoreId : sameKeyStoreIds) {
            rotated.put(detailKey(sameKeyStoreId, CEPH_ROOT_KEY_ROTATED), "true");
        }
        _accountDetailsDao.update(accountId, rotated);
        // Only the key CloudStack issued is removed. Anything else on the root user was put there
        // by someone else, or left by a rotation that was interrupted before it recorded its key,
        // and either way it still opens every bucket of the account. Report it rather than delete
        // it: removing a credential CloudStack did not create could break whatever depends on it.
        try {
            List<String> untracked = new ArrayList<>();
            for (AccessKeyMetadata existing : iamWithNewKey.listAccessKeys(new ListAccessKeysRequest()).getAccessKeyMetadata()) {
                if (!existing.getAccessKeyId().equals(newKey.getAccessKeyId())) {
                    untracked.add(existing.getAccessKeyId());
                }
            }
            if (!untracked.isEmpty()) {
                logger.warn("Account {} still has {} access key(s) on its object store root user that CloudStack did not issue ({}) on store {}. "
                        + "They keep full access to every bucket of the account and have to be reviewed and removed on the gateway.",
                        account, untracked.size(), String.join(", ", untracked), storeId);
            }
        } catch (Exception e) {
            logger.debug("Unable to check for other access keys on the root user of account {}", account, e);
        }
        logger.info("Rotated the Ceph RGW root key of account {} on store {}", account, storeId);
        return new BucketKeyTO(newKey.getAccessKeyId(), newKey.getSecretAccessKey());
    }

    /** Delete a root key that a rotation has replaced, then the records that still refer to it. */
    private void removeReplacedRootKey(AmazonIdentityManagement iam, Account account, long storeId, String accessKey) {
        try {
            iam.deleteAccessKey(new DeleteAccessKeyRequest().withAccessKeyId(accessKey));
        } catch (NoSuchEntityException e) {
            logger.info("Old root access key {} of account {} no longer exists", accessKey, account);
        } catch (RuntimeException e) {
            logger.warn("Failed to remove the replaced root access key {} of account {} on store {}", accessKey, account, storeId, e);
            throw new CloudRuntimeException("The previous account key of account " + account.getAccountName()
                    + " could not be removed from the object store and may still work. Rotate the account key again to remove it", e);
        }
        long accountId = account.getId();
        // the legacy rows are shared by all Ceph stores: drop them only when they hold the key just
        // revoked and no other store relies on them to know the account is still in legacy mode
        if (accessKey.equals(_accountDetailsDao.findDetails(accountId).get(CEPH_ACCESS_KEY)) && !hasLegacyBucketsOnOtherStores(accountId, storeId)) {
            _accountDetailsDao.removeDetail(accountId, CEPH_ACCESS_KEY);
            _accountDetailsDao.removeDetail(accountId, CEPH_SECRET_KEY);
        }
        _accountDetailsDao.removeDetail(accountId, detailKey(storeId, CEPH_ROOT_KEY_PENDING_REMOVAL));
    }

    /** This store and any other one that has the same root key on record, so is the same gateway. */
    private List<Long> listStoresWithRootKey(String accessKey, long accountId, long storeId) {
        List<Long> storeIds = new ArrayList<>();
        storeIds.add(storeId);
        for (ObjectStoreVO store : _storeDao.findByProvider(_storeDao.findById(storeId).getProviderName())) {
            if (store.getId() != storeId && accessKey != null
                    && accessKey.equals(accountModeDetails(accountId, store.getId()).get(CEPH_ROOT_ACCESS_KEY))) {
                storeIds.add(store.getId());
            }
        }
        return storeIds;
    }

    /** One gateway can be added as several stores, so buckets on another one can use this key too. */
    private List<BucketVO> listBucketsOnOtherStoresUsing(String accessKey, long accountId, long storeId) {
        List<BucketVO> buckets = new ArrayList<>();
        for (ObjectStoreVO store : _storeDao.findByProvider(_storeDao.findById(storeId).getProviderName())) {
            if (store.getId() == storeId) {
                continue;
            }
            for (BucketVO bucket : _bucketDao.listByObjectStoreIdAndAccountId(store.getId(), accountId)) {
                if (accessKey != null && accessKey.equals(bucket.getAccessKey())) {
                    buckets.add(bucket);
                }
            }
        }
        return buckets;
    }

    @Override
    public Set<Long> listOtherStoresUsingAccountKey(long accountId, long storeId) {
        String accessKey = accountModeDetails(accountId, storeId).get(CEPH_ROOT_ACCESS_KEY);
        return listBucketsOnOtherStoresUsing(accessKey, accountId, storeId).stream().map(BucketVO::getObjectStoreId).collect(Collectors.toSet());
    }

    private boolean hasLegacyBucketsOnOtherStores(long accountId, long storeId) {
        for (ObjectStoreVO store : _storeDao.findByProvider(_storeDao.findById(storeId).getProviderName())) {
            if (store.getId() != storeId
                    && !accountModeDetails(accountId, store.getId()).containsKey(CEPH_ACCOUNT_ID)
                    && !_bucketDao.listByObjectStoreIdAndAccountId(store.getId(), accountId).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean setBucketEncryption(BucketTO bucket, long storeId) {
        return false;
    }

    @Override
    public boolean deleteBucketEncryption(BucketTO bucket, long storeId) {
        return false;
    }

    @Override
    public boolean setBucketVersioning(BucketTO bucket, long storeId) {
        AmazonS3 client = getS3Client(getStoreURL(storeId), bucket.getAccessKey(), bucket.getSecretKey());
        try {
            BucketVersioningConfiguration configuration =
                    new BucketVersioningConfiguration().withStatus("Enabled");

            SetBucketVersioningConfigurationRequest setBucketVersioningConfigurationRequest =
                    new SetBucketVersioningConfigurationRequest(bucket.getName(), configuration);

            client.setBucketVersioningConfiguration(setBucketVersioningConfigurationRequest);
            return true;
        } catch (AmazonS3Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public boolean deleteBucketVersioning(BucketTO bucket, long storeId) {
        AmazonS3 client = getS3Client(getStoreURL(storeId), bucket.getAccessKey(), bucket.getSecretKey());
        try {
            BucketVersioningConfiguration configuration =
                    new BucketVersioningConfiguration().withStatus("Suspended");

            SetBucketVersioningConfigurationRequest setBucketVersioningConfigurationRequest =
                    new SetBucketVersioningConfigurationRequest(bucket.getName(), configuration);

            client.setBucketVersioningConfiguration(setBucketVersioningConfigurationRequest);
            return true;
        } catch (AmazonS3Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public void setBucketQuota(BucketTO bucket, long storeId, long size) {
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);

        try {
            rgwAdmin.setIndividualBucketQuota(null, bucket.getName(), -1, size * 1024 * 1024);
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public Map<String, Long> getAllBucketsUsage(long storeId) {
        RgwAdmin rgwAdmin = getRgwAdminClient(storeId);
        try {
            logger.debug("Fetching statistics for all buckets accessible by the RGW administrator of the provider with ID [{}].", storeId);
            List<BucketInfo> bucketsInfo = rgwAdmin.listBucketInfo();
            Map<String, Long> bucketsUsage = new HashMap<>();
            for (BucketInfo bucket : bucketsInfo) {
                BucketInfo.Usage usage = bucket.getUsage();
                if (usage == null || usage.getRgwMain() == null) {
                    logger.debug("Skipping bucket [{}] because RGW usage information is unavailable.", bucket.getBucket());
                    continue;
                }

                bucketsUsage.put(bucket.getBucket(), usage.getRgwMain().getSize());
            }

            return bucketsUsage;
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    protected static String bucketPolicy(String bucketName) {
        return "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Action\":\"s3:*\","
                + "\"Resource\":[\"arn:aws:s3:::" + bucketName + "\",\"arn:aws:s3:::" + bucketName + "/*\"]}]}";
    }

    private static String requireCredentialId(BucketTO bucket) {
        if (bucket.getProviderCredentialId() == null) {
            throw new CloudRuntimeException("Bucket " + bucket.getName() + " has no dedicated credential");
        }
        return bucket.getProviderCredentialId();
    }

    /**
     * The key pair CloudStack itself uses on behalf of the account: the RGW account root's in
     * account mode, the legacy user's otherwise.
     */
    protected BucketKeyTO getAccountKey(long accountId, long storeId) {
        Map<String, String> accountMode = accountModeDetails(accountId, storeId);
        if (accountMode.containsKey(CEPH_ACCOUNT_ID)) {
            return new BucketKeyTO(accountMode.get(CEPH_ROOT_ACCESS_KEY), DBEncryptionUtil.decrypt(accountMode.get(CEPH_ROOT_SECRET_KEY)));
        }
        Map<String, String> details = _accountDetailsDao.findDetails(accountId);
        if (!details.containsKey(CEPH_ACCESS_KEY)) {
            throw new CloudRuntimeException("No Ceph RGW credential is recorded for account " + accountId);
        }
        return new BucketKeyTO(details.get(CEPH_ACCESS_KEY), details.get(CEPH_SECRET_KEY));
    }

    protected RgwAdmin getRgwAdminClient(long storeId) {
        ObjectStoreVO store = _storeDao.findById(storeId);
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String url = store.getUrl();
        String accessKey = storeDetails.get(ACCESS_KEY);
        String secretKey = storeDetails.get(SECRET_KEY);
        RgwAdmin admin = new RgwAdminBuilder()
                .accessKey(accessKey)
                .secretKey(secretKey)
                .endpoint(url + "/admin")
                .build();
        if (admin == null) {
            throw new CloudRuntimeException("Error while creating Ceph RGW client");
        }
        return admin;
    }

    protected RgwAccountClient getRgwAccountClient(long storeId) {
        ObjectStoreVO store = _storeDao.findById(storeId);
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        return new RgwAccountClient(store.getUrl() + "/admin", storeDetails.get(ACCESS_KEY), storeDetails.get(SECRET_KEY));
    }

    /**
     * IAM client authenticated as the account's RGW root user. RGW serves the IAM API on the
     * same endpoint as S3.
     *
     * Account migration and account key rotation run under a lock for that account on that store,
     * and each makes several of these calls, so the SDK defaults (50s socket timeout, three
     * retries, no ceiling on the call as a whole) would let one unresponsive gateway hold that
     * lock for minutes. These are sub-second calls in normal operation.
     */
    protected AmazonIdentityManagement getIamClient(long storeId, long accountId) {
        if (!accountModeDetails(accountId, storeId).containsKey(CEPH_ACCOUNT_ID)) {
            throw new CloudRuntimeException("Account " + accountId + " has not been migrated to a Ceph RGW account on this store yet");
        }
        BucketKeyTO rootKey = getAccountKey(accountId, storeId);
        ClientConfiguration clientConfig = new ClientConfiguration()
                .withSignerOverride(RgwIamSigner.register())
                .withSocketTimeout(IAM_SOCKET_TIMEOUT_MILLIS)
                .withMaxErrorRetry(IAM_MAX_ERROR_RETRY)
                .withClientExecutionTimeout(IAM_CALL_TIMEOUT_MILLIS);
        return AmazonIdentityManagementClientBuilder.standard()
                .withClientConfiguration(clientConfig)
                .withCredentials(new AWSStaticCredentialsProvider(new BasicAWSCredentials(rootKey.getAccessKey(), rootKey.getSecretKey())))
                .withEndpointConfiguration(new AwsClientBuilder.EndpointConfiguration(getStoreURL(storeId), "us-east-1"))
                .build();
    }

    private String getStoreURL(long storeId) {
        ObjectStoreVO store = _storeDao.findById(storeId);
        String url = store.getUrl();
        return url;
    }

    protected AmazonS3 getS3Client(long storeId, long accountId) {
        String url = getStoreURL(storeId);
        BucketKeyTO accountKey = getAccountKey(accountId, storeId);
        return this.getS3Client(url, accountKey.getAccessKey(), accountKey.getSecretKey());
    }
    protected AmazonS3 getS3Client(String url, String accessKey, String secretKey) {
        AmazonS3 client = AmazonS3ClientBuilder.standard()
                .enablePathStyleAccess()
                .withCredentials(
                        new AWSStaticCredentialsProvider(
                                new BasicAWSCredentials(accessKey, secretKey)))
                .withEndpointConfiguration(
                        new AwsClientBuilder.EndpointConfiguration(url, "us-east-1"))
                .build();

        if (client == null) {
            throw new CloudRuntimeException("Error while creating Ceph RGW S3 client");
        }
        return client;
    }
}
