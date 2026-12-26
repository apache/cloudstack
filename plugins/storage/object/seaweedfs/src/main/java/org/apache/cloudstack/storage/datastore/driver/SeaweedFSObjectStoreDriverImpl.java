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
// SPDX-License-Identifier: Apache-2.0
package org.apache.cloudstack.storage.datastore.driver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.inject.Inject;

import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreDetailsDao;
import org.apache.cloudstack.storage.datastore.db.ObjectStoreVO;
import org.apache.cloudstack.storage.datastore.util.SeaweedFSObjectStoreUtil;
import org.apache.cloudstack.storage.object.BaseObjectStoreDriverImpl;
import org.apache.cloudstack.storage.object.Bucket;
import org.apache.cloudstack.storage.object.BucketObject;

import com.amazonaws.AmazonClientException;
import com.amazonaws.services.identitymanagement.AmazonIdentityManagement;
import com.amazonaws.services.identitymanagement.model.AccessKey;
import com.amazonaws.services.identitymanagement.model.AccessKeyMetadata;
import com.amazonaws.services.identitymanagement.model.CreateAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.CreateAccessKeyResult;
import com.amazonaws.services.identitymanagement.model.CreateUserRequest;
import com.amazonaws.services.identitymanagement.model.DeleteAccessKeyRequest;
import com.amazonaws.services.identitymanagement.model.EntityAlreadyExistsException;
import com.amazonaws.services.identitymanagement.model.ListAccessKeysRequest;
import com.amazonaws.services.identitymanagement.model.PutUserPolicyRequest;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.AccessControlList;
import com.amazonaws.services.s3.model.BucketPolicy;
import com.amazonaws.services.s3.model.BucketVersioningConfiguration;
import com.amazonaws.services.s3.model.CreateBucketRequest;
import com.amazonaws.services.s3.model.DeleteBucketPolicyRequest;
import com.amazonaws.services.s3.model.BucketCrossOriginConfiguration;
import com.amazonaws.services.s3.model.CORSRule;
import com.amazonaws.services.s3.model.GetBucketPolicyRequest;
import com.amazonaws.services.s3.model.SSEAlgorithm;
import com.amazonaws.services.s3.model.ServerSideEncryptionByDefault;
import com.amazonaws.services.s3.model.ServerSideEncryptionConfiguration;
import com.amazonaws.services.s3.model.ServerSideEncryptionRule;
import com.amazonaws.services.s3.model.SetBucketCrossOriginConfigurationRequest;
import com.amazonaws.services.s3.model.SetBucketEncryptionRequest;
import com.amazonaws.services.s3.model.SetBucketVersioningConfigurationRequest;
import com.cloud.agent.api.to.BucketTO;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.storage.BucketVO;
import com.cloud.storage.dao.BucketDao;
import com.cloud.user.Account;
import com.cloud.user.AccountDetailsDao;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;

/**
 * SeaweedFS object store driver.
 *
 * Bucket operations use the AWS S3 SDK v1 (path-style access, endpoint-pinned).
 * User/credential management uses the AWS IAM SDK v1, since SeaweedFS exposes a
 * standard AWS IAM-compatible API. No proprietary admin client is needed.
 *
 * Modeled on CloudianHyperStoreObjectStoreDriverImpl, which uses the same
 * S3 + IAM SDK pair.
 */
public class SeaweedFSObjectStoreDriverImpl extends BaseObjectStoreDriverImpl {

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

    private static final String ACS_PREFIX = "acs";

    /**
     * DB-backed global lock name prefix for serializing IAM provisioning and
     * policy refreshes per store+account. Uses {@link GlobalLock} so the
     * critical section is serialized across management servers in a
     * clustered deployment, not just within a single JVM.
     */
    private static final String IAM_LOCK_PREFIX = "seaweedfs.iam.";
    private static final String BUCKET_NAME_LOCK_PREFIX = "seaweedfs.bucket.";

    private static String getIamLockName(long storeId, long accountId) {
        return IAM_LOCK_PREFIX + storeId + "." + accountId;
    }

    /**
     * Acquire a DB-backed global lock for IAM operations on the given
     * store+account. Returns a {@link GlobalLock} that the caller must
     * {@link GlobalLock#unlock()} in a {@code finally} block, or {@code null}
     * if the lock could not be acquired within the timeout.
     *
     * <p>Protected so tests can override with a no-op lock (the DB-backed
     * {@link GlobalLock} requires a real transaction context).
     */
    protected GlobalLock acquireIamLock(long storeId, long accountId) {
        GlobalLock lock = GlobalLock.getInternLock(getIamLockName(storeId, accountId));
        if (!lock.lock(300)) {
            logger.warn("Failed to acquire IAM lock for store {} account {}", storeId, accountId);
            lock.releaseRef();
            return null;
        }
        return lock;
    }

    private static String getBucketNameLockName(long storeId, String bucketName) {
        return BUCKET_NAME_LOCK_PREFIX + storeId + "." + bucketName;
    }

    /**
     * Acquire a DB-backed global lock covering a bucket <em>name</em> on a store,
     * independent of the owning account.
     *
     * S3 bucket names are globally unique within a store and are reusable after
     * deletion, while the IAM lock is scoped to (store, account). Without this
     * lock, once a delete removes the remote bucket but before the old owner's
     * IAM policy is refreshed, a different account can recreate the same name and
     * the old owner's credentials would still grant that ARN. Both createBucket
     * and deleteBucket take this lock so the two never interleave for a name.
     *
     * <p>Protected so tests can override with a no-op lock (the DB-backed
     * {@link GlobalLock} requires a real transaction context).
     *
     * @return the held lock, which the caller must {@link GlobalLock#unlock()}
     *         and {@link GlobalLock#releaseRef()}, or {@code null} on timeout
     */
    protected GlobalLock acquireBucketNameLock(long storeId, String bucketName) {
        GlobalLock lock = GlobalLock.getInternLock(getBucketNameLockName(storeId, bucketName));
        if (!lock.lock(300)) {
            logger.warn("Failed to acquire bucket name lock for store {} bucket {}", storeId, bucketName);
            lock.releaseRef();
            return null;
        }
        return lock;
    }

    @Override
    public DataStoreTO getStoreTO(DataStore store) {
        return null;
    }

    /**
     * Get the SeaweedFS IAM user name for the given CloudStack account and
     * store. The store ID is included so that two CloudStack pools pointing
     * at the same SeaweedFS IAM service do not collide on the same
     * {@code acs-<uuid>} user and overwrite each other's policy and access
     * keys.
     */
    protected String getUserNameForAccount(Account account, long storeId) {
        return String.format("%s-%d-%s", ACS_PREFIX, storeId, account.getUuid());
    }

    /**
     * Create the IAM user for the CloudStack account if it doesn't exist,
     * attach the restricted S3 policy, and ensure the account has a usable
     * IAM access key persisted in its account details.
     *
     * <p>If a previously stored access key is still present in IAM, it is
     * reused rather than rotated. A new key is only created when no stored
     * key exists or the stored key is no longer found in IAM; in the latter
     * case any unmanaged (leftover) keys for the user are deleted first to
     * avoid hitting IAM access-key limits. This keeps bucket records that
     * reference the stored credentials valid across repeated calls.
     *
     * @return true if the user exists or was created, false on failure.
     */
    @Override
    public boolean createUser(long accountId, long storeId) {
        Account account = _accountDao.findById(accountId);
        if (account == null) {
            logger.error("Account {} not found", accountId);
            return false;
        }
        String userName = getUserNameForAccount(account, storeId);
        AmazonIdentityManagement iamClient = getIAMClient(storeId);

        // Serialize per store+account across management servers so two
        // concurrent bucket requests do not both rotate credentials and leave
        // bucket rows with mismatched key pairs.
        GlobalLock lock = acquireIamLock(storeId, accountId);
        if (lock == null) {
            return false;
        }
        try {

        // Create the IAM user if it doesn't already exist
        try {
            iamClient.createUser(new CreateUserRequest(userName));
            logger.info("Created IAM user {} for account {}", userName, account.getAccountName());
        } catch (EntityAlreadyExistsException e) {
            logger.debug("IAM user {} already exists", userName);
        }

        // Attach a scoped IAM policy that allows access only to this
        // account's own buckets (the tenant boundary). Refreshed whenever
        // buckets are created or deleted. Use the lock-free variant since
        // createUser already holds the IAM lock.
        updateAccountIAMPolicyLocked(iamClient, storeId, accountId, null);

        // Reuse the stored access key only if both the access key id and the
        // secret key are present and the key is still Active in IAM; otherwise
        // create a replacement.
        Map<String, String> details = _accountDetailsDao.findDetails(accountId);
        String accessKeyDetailKey = SeaweedFSObjectStoreUtil.keyAccessKey(storeId);
        String secretKeyDetailKey = SeaweedFSObjectStoreUtil.keySecretKey(storeId);
        String storedAccessKeyId = details.get(accessKeyDetailKey);
        String storedSecretKey = details.get(secretKeyDetailKey);
        if (storedAccessKeyId != null && storedSecretKey != null
                && iamAccessKeyExists(iamClient, userName, storedAccessKeyId)) {
            logger.debug("Reusing existing IAM access key {} for user {}", storedAccessKeyId, userName);
            updateAccountBucketCredentials(storeId, accountId, storedAccessKeyId, storedSecretKey);
            return true;
        }

        // The stored key is missing, inactive, or no longer in IAM. Clean up
        // ALL keys (including the inactive stored one) before creating a
        // replacement so we do not accumulate keys and hit IAM limits.
        deleteUnmanagedAccessKeys(iamClient, userName, null);

        CreateAccessKeyResult result = iamClient.createAccessKey(
                new CreateAccessKeyRequest().withUserName(userName));
        AccessKey key = result.getAccessKey();

        // Persist the credential pair in account details (namespaced by storeId)
        // before updating BucketVO rows. The reuse path above reconciles bucket
        // rows every time, so a later bucket update failure is repairable on
        // retry. AccountDetailsDao.persist(accountId, map) is deliberately not
        // used: it expunges every detail for the account and can clobber another
        // store's namespaced credentials.
        try {
            persistAccountCredentialsOrRollback(accountId, accessKeyDetailKey, secretKeyDetailKey,
                    storedAccessKeyId, storedSecretKey, key);
        } catch (RuntimeException e) {
            deleteAccessKeyAfterCredentialPersistenceFailure(iamClient, userName, key.getAccessKeyId(), e);
            throw e;
        }

        updateAccountBucketCredentials(storeId, accountId, key);

        logger.info("Created IAM credentials {} for user {}", key.getAccessKeyId(), userName);
        return true;
        } finally {
            lock.unlock();
            lock.releaseRef();
        }
    }

    /**
     * Persist a SeaweedFS IAM credential pair without using
     * AccountDetailsDao.persist(accountId, map), and restore the previous pair if
     * either single-key write fails so callers never observe a half-new pair.
     */
    private void persistAccountCredentialsOrRollback(long accountId, String accessKeyDetailKey, String secretKeyDetailKey,
            String previousAccessKey, String previousSecretKey, AccessKey key) {
        try {
            _accountDetailsDao.addDetail(accountId, accessKeyDetailKey, key.getAccessKeyId(), false);
            _accountDetailsDao.addDetail(accountId, secretKeyDetailKey, key.getSecretAccessKey(), false);
        } catch (RuntimeException e) {
            CloudRuntimeException wrapped = new CloudRuntimeException("Failed to persist SeaweedFS IAM credential pair for account " + accountId, e);
            restoreAccountCredentialDetail(accountId, accessKeyDetailKey, previousAccessKey, wrapped);
            restoreAccountCredentialDetail(accountId, secretKeyDetailKey, previousSecretKey, wrapped);
            throw wrapped;
        }
    }

    private void restoreAccountCredentialDetail(long accountId, String detailKey, String previousValue, RuntimeException cause) {
        try {
            if (previousValue == null) {
                _accountDetailsDao.removeDetail(accountId, detailKey);
            } else {
                _accountDetailsDao.addDetail(accountId, detailKey, previousValue, false);
            }
        } catch (RuntimeException rollbackEx) {
            logger.error("Failed to restore account detail {} for account {} after SeaweedFS credential persistence failed",
                    detailKey, accountId, rollbackEx);
            cause.addSuppressed(rollbackEx);
        }
    }

    private void deleteAccessKeyAfterCredentialPersistenceFailure(AmazonIdentityManagement iamClient, String userName,
            String accessKeyId, RuntimeException cause) {
        try {
            iamClient.deleteAccessKey(new DeleteAccessKeyRequest()
                    .withUserName(userName)
                    .withAccessKeyId(accessKeyId));
        } catch (AmazonClientException cleanupEx) {
            logger.error("Failed to delete IAM access key {} for user {} after account credential persistence failed",
                    accessKeyId, userName, cleanupEx);
            cause.addSuppressed(cleanupEx);
        }
    }

    private void updateAccountBucketCredentials(long storeId, long accountId, AccessKey iamCredential) {
        updateAccountBucketCredentials(storeId, accountId, iamCredential.getAccessKeyId(), iamCredential.getSecretAccessKey());
    }

    /**
     * Update the IAM credentials on all BucketVO rows for this store/account so
     * previously created buckets reflect the current key pair.
     */
    private void updateAccountBucketCredentials(long storeId, long accountId, String accessKeyId, String secretAccessKey) {
        List<BucketVO> bucketList = _bucketDao.listByObjectStoreIdAndAccountId(storeId, accountId);
        for (BucketVO bucketVO : bucketList) {
            if (accessKeyId.equals(bucketVO.getAccessKey()) && secretAccessKey.equals(bucketVO.getSecretKey())) {
                continue;
            }
            logger.info("Updating accountId={} bucket {} with new IAM credentials", accountId, bucketVO.getName());
            bucketVO.setAccessKey(accessKeyId);
            bucketVO.setSecretKey(secretAccessKey);
            if (!_bucketDao.update(bucketVO.getId(), bucketVO)) {
                throw new CloudRuntimeException("Failed to update IAM credentials on bucket " + bucketVO.getName());
            }
        }
    }

    /**
     * Refresh the per-account IAM user policy so it grants S3 access only to
     * the account's current buckets (optionally excluding one, e.g. a bucket
     * being deleted). This is the tenant boundary: each account's IAM
     * credentials can only operate on that account's own buckets.
     *
     * Acquires the per-store/account IAM lock. Callers that already hold the
     * lock (e.g. createUser, createBucket post-create) should call
     * {@link #updateAccountIAMPolicyLocked} instead to avoid re-entrant lock
     * acquisition warnings from GlobalLock.
     *
     * @param iamClient the IAM client
     * @param storeId the object store
     * @param accountId the CloudStack account
     * @param excludeBucket a bucket name to omit (e.g. a bucket being deleted),
     *                      or null to include all of the account's buckets
     */
    protected void updateAccountIAMPolicy(AmazonIdentityManagement iamClient, long storeId, long accountId, String excludeBucket) {
        GlobalLock lock = acquireIamLock(storeId, accountId);
        if (lock == null) {
            throw new CloudRuntimeException("Failed to acquire IAM lock for store " + storeId + " account " + accountId);
        }
        try {
            updateAccountIAMPolicyLocked(iamClient, storeId, accountId, excludeBucket);
        } finally {
            lock.unlock();
            lock.releaseRef();
        }
    }

    /**
     * Lock-free variant of {@link #updateAccountIAMPolicy} for callers that
     * already hold the per-store/account IAM lock. Performs the policy refresh
     * without reacquiring the lock, avoiding the GlobalLock re-entrant
     * acquisition warning.
     */
    protected void updateAccountIAMPolicyLocked(AmazonIdentityManagement iamClient, long storeId, long accountId, String excludeBucket) {
        Account account = _accountDao.findById(accountId);
        if (account == null) {
            return;
        }
        String userName = getUserNameForAccount(account, storeId);
        List<BucketVO> buckets = _bucketDao.listByObjectStoreIdAndAccountId(storeId, accountId);
        List<String> bucketNames = new ArrayList<>();
        for (BucketVO bvo : buckets) {
            if (excludeBucket != null && excludeBucket.equals(bvo.getName())) {
                continue;
            }
            if (!isGrantable(bvo)) {
                continue;
            }
            bucketNames.add(bvo.getName());
        }
        String policy = SeaweedFSObjectStoreUtil.buildAccountIAMPolicy(bucketNames);
        iamClient.putUserPolicy(new PutUserPolicyRequest(userName,
                SeaweedFSObjectStoreUtil.IAM_USER_POLICY_NAME, policy));
    }

    /**
     * Check whether the given access key id is still listed and Active in IAM
     * for the user. Listing failures are propagated rather than swallowed so
     * a transient IAM outage does not send createUser into the replacement
     * path (which would overwrite stored credentials and invalidate bucket
     * records).
     */
    private boolean iamAccessKeyExists(AmazonIdentityManagement iamClient, String userName, String accessKeyId) {
        for (AccessKeyMetadata metadata :
                iamClient.listAccessKeys(new ListAccessKeysRequest()
                        .withUserName(userName)).getAccessKeyMetadata()) {
            if (accessKeyId.equals(metadata.getAccessKeyId())) {
                return "Active".equalsIgnoreCase(metadata.getStatus());
            }
        }
        return false;
    }

    /**
     * Delete access keys for the user other than the (optionally) preserved
     * key id. Used to clean up unmanaged leftover keys before creating a
     * replacement so repeated calls do not hit IAM access-key limits.
     */
    private void deleteUnmanagedAccessKeys(AmazonIdentityManagement iamClient, String userName, String preserveAccessKeyId) {
        try {
            for (AccessKeyMetadata metadata :
                    iamClient.listAccessKeys(new ListAccessKeysRequest()
                            .withUserName(userName)).getAccessKeyMetadata()) {
                String keyId = metadata.getAccessKeyId();
                if (preserveAccessKeyId != null && preserveAccessKeyId.equals(keyId)) {
                    continue;
                }
                DeleteAccessKeyRequest deleteReq =
                        new DeleteAccessKeyRequest()
                                .withUserName(userName)
                                .withAccessKeyId(keyId);
                logger.info("Deleting un-managed IAM access key {} for user {}", keyId, userName);
                iamClient.deleteAccessKey(deleteReq);
            }
        } catch (AmazonClientException e) {
            // Propagate so the caller does not proceed to create a replacement
            // key while stale unmanaged keys remain (which could hit IAM key
            // limits or leave orphaned credentials).
            throw new CloudRuntimeException("Failed to clean up IAM access keys for user " + userName, e);
        }
    }

    @Override
    public Bucket createBucket(Bucket bucket, boolean objectLock) {
        String bucketName = bucket.getName();
        long storeId = bucket.getObjectStoreId();

        // Serialize against a concurrent deleteBucket of the same name by any
        // account on this store. Bucket names are globally unique per store and
        // reusable, so without this an account could claim a name while the
        // previous owner's IAM policy still granted that ARN.
        GlobalLock nameLock = acquireBucketNameLock(storeId, bucketName);
        if (nameLock == null) {
            throw new CloudRuntimeException("Failed to acquire bucket name lock for store " + storeId + " bucket " + bucketName);
        }
        try {
            return createBucketLocked(bucket, objectLock);
        } finally {
            nameLock.unlock();
            nameLock.releaseRef();
        }
    }

    private Bucket createBucketLocked(Bucket bucket, boolean objectLock) {
        String bucketName = bucket.getName();
        long storeId = bucket.getObjectStoreId();
        long accountId = bucket.getAccountId();

        // Use the store's admin credentials to create the bucket
        AmazonS3 s3client = getS3ClientByStoreId(storeId);

        // Check if the bucket already exists
        try {
            if (s3client.doesBucketExistV2(bucketName)) {
                throw new CloudRuntimeException("Bucket already exists with name " + bucketName);
            }
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }

        // Create the bucket
        try {
            CreateBucketRequest request = new CreateBucketRequest(bucketName);
            if (objectLock) {
                request.setObjectLockEnabledForBucket(true);
            }
            s3client.createBucket(request);
        } catch (AmazonClientException e) {
            logger.error("Create bucket failed", e);
            throw new CloudRuntimeException(e);
        }

        // Step 2: update the bucket record with the account's IAM credentials,
        // configure CORS, and refresh the IAM policy. If any of these fail,
        // clean up the remote bucket so a retry does not find it already
        // existing — mirroring the Cloudian createBucket pattern.
        //
        // Hold the IAM lock for the account so a concurrent createUser key
        // rotation does not change the account credentials between reading
        // them and writing the BucketVO, which would leave the bucket with
        // a stale key pair.
        GlobalLock iamLock = acquireIamLock(storeId, accountId);
        if (iamLock == null) {
            // The S3 bucket has already been created. Clean it up so a
            // retry does not find it already existing, then throw.
            try {
                s3client.deleteBucket(bucketName);
            } catch (AmazonClientException cleanupEx) {
                logger.error("Failed to clean up bucket {} after IAM lock timeout", bucketName, cleanupEx);
            }
            throw new CloudRuntimeException("Failed to acquire IAM lock for store " + storeId + " account " + accountId);
        }
        try {
            // Configure permissive CORS so the CloudStack S3 bucket browser
            // (which performs list/upload/delete from the browser) can function.
            // SeaweedFS supports the standard PutBucketCors operation.
            configureBucketCORS(s3client, bucketName);

            Map<String, String> accountDetails = _accountDetailsDao.findDetails(accountId);
            String accessKey = accountDetails.get(SeaweedFSObjectStoreUtil.keyAccessKey(storeId));
            String secretKey = accountDetails.get(SeaweedFSObjectStoreUtil.keySecretKey(storeId));
            if (accessKey == null || secretKey == null) {
                throw new CloudRuntimeException("No IAM credentials found for account " + accountId
                        + " on store " + storeId + ". Run createUser before creating a bucket.");
            }

            String s3Url = getS3Url(storeId);
            BucketVO bucketVO = _bucketDao.findById(bucket.getId());
            if (bucketVO == null) {
                throw new CloudRuntimeException("Bucket record " + bucket.getId()
                        + " not found for bucket " + bucketName);
            }
            bucketVO.setAccessKey(accessKey);
            bucketVO.setSecretKey(secretKey);
            // Normalize the endpoint: s3Url is operator-supplied and may carry a
            // trailing slash, which would persist a broken "...//bucket" URL
            // that BucketResponse and the object store browser both use.
            bucketVO.setBucketURL(SeaweedFSObjectStoreUtil.stripTrailingSlashes(s3Url) + "/" + bucketName);
            if (!_bucketDao.update(bucket.getId(), bucketVO)) {
                // A failed row update must fail the create: otherwise the IAM
                // refresh below would grant the new bucket ARN while the
                // returned BucketVO carries credentials/URL that were never
                // persisted. The catch block revokes the policy grant and
                // removes the remote bucket.
                throw new CloudRuntimeException("Failed to persist credentials and URL for bucket " + bucketName);
            }

            // Refresh the account's IAM policy to include the new bucket.
            // Use the lock-free variant since createBucket already holds the
            // IAM lock for the post-create section.
            AmazonIdentityManagement iamClient = getIAMClient(storeId);
            updateAccountIAMPolicyLocked(iamClient, storeId, accountId, null);

            // Return the updated BucketVO (not the stale input bucket) so
            // BucketApiServiceImpl.createBucket does not overwrite the
            // persisted credentials with the stale values.
            return bucketVO;
        } catch (Exception e) {
            logger.error("Post-create bucket record update failed for {}; cleaning up", bucketName, e);
            CloudRuntimeException primary = new CloudRuntimeException(e);
            // Revoke the IAM policy grant for the new bucket BEFORE deleting
            // the remote S3 bucket. If the policy PUT succeeded before the DB
            // update failed, the grant would otherwise persist and could be
            // reused if another account later creates the same bucket name.
            // Use the lock-free variant since createBucket already holds the
            // IAM lock.
            //
            // If the policy revocation fails, the remote S3 bucket is LEFT IN
            // PLACE: deleting it would free the bucket name for another account
            // to claim while this account's policy still grants the ARN,
            // letting the old credentials reach the new tenant's bucket. The
            // leftover remote bucket keeps the name occupied until an operator
            // reconciles; the row is removed by the caller so a retry reports
            // "bucket already exists" rather than silently re-granting access.
            //
            // Mark the row first: if the management server stops after the
            // remote delete, a row still carrying the bucket URL must not be
            // granted again on a name another account may have claimed. If the
            // mark cannot be persisted, the remote bucket is kept for the same
            // reason as a failed revocation.
            boolean rowMarked = false;
            try {
                markBucketDestroyed(_bucketDao.findById(bucket.getId()));
                rowMarked = true;
            } catch (Exception markEx) {
                logger.error("Failed to mark bucket {} Destroyed during create cleanup", bucketName, markEx);
                primary.addSuppressed(markEx);
            }
            try {
                AmazonIdentityManagement iamClient = getIAMClient(storeId);
                updateAccountIAMPolicyLocked(iamClient, storeId, accountId, bucketName);
            } catch (Exception policyEx) {
                logger.error("Failed to revoke IAM policy for bucket {} after create failure; "
                        + "leaving the remote bucket in place to prevent name reuse", bucketName, policyEx);
                primary.addSuppressed(policyEx);
                throw primary;
            }
            if (!rowMarked) {
                logger.error("Leaving remote bucket {} in place: its row could not be marked Destroyed", bucketName);
                throw primary;
            }
            // Policy revocation succeeded: the stale grant is gone, so it is
            // safe to delete the remote bucket and free the name.
            try {
                s3client.deleteBucket(bucketName);
                logger.info("Cleanup of bucket {} succeeded", bucketName);
            } catch (AmazonClientException cleanupEx) {
                logger.error("Cleanup of bucket {} also failed", bucketName, cleanupEx);
                primary.addSuppressed(cleanupEx);
            }
            throw primary;
        } finally {
            iamLock.unlock();
            iamLock.releaseRef();
        }
    }

    /**
     * Configure a permissive CORS policy on the bucket so the CloudStack
     * S3 bucket browser (which performs list/upload/delete from the
     * browser) can function. Mirrors the Cloudian configureBucketCORS.
     */
    private void configureBucketCORS(AmazonS3 s3client, String bucketName) {
        logger.debug("Configuring CORS for bucket {}", bucketName);
        List<CORSRule> corsRules = new ArrayList<>();
        CORSRule allowAnyRule = new CORSRule().withId("AllowAny");
        allowAnyRule.setAllowedOrigins("*");
        allowAnyRule.setAllowedHeaders("*");
        allowAnyRule.setAllowedMethods(
            CORSRule.AllowedMethods.HEAD,
            CORSRule.AllowedMethods.GET,
            CORSRule.AllowedMethods.PUT,
            CORSRule.AllowedMethods.POST,
            CORSRule.AllowedMethods.DELETE);
        corsRules.add(allowAnyRule);
        BucketCrossOriginConfiguration corsConfig = new BucketCrossOriginConfiguration();
        corsConfig.setRules(corsRules);
        SetBucketCrossOriginConfigurationRequest corsRequest = new SetBucketCrossOriginConfigurationRequest(bucketName, corsConfig);
        s3client.setBucketCrossOriginConfiguration(corsRequest);
        logger.info("Successfully configured CORS for bucket {}", bucketName);
    }

    @Override
    public List<Bucket> listBuckets(long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        List<Bucket> bucketsList = new ArrayList<>();
        try {
            List<com.amazonaws.services.s3.model.Bucket> s3Buckets = s3client.listBuckets();
            for (com.amazonaws.services.s3.model.Bucket s3Bucket : s3Buckets) {
                Bucket bucket = new BucketObject();
                bucket.setName(s3Bucket.getName());
                bucketsList.add(bucket);
            }
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
        return bucketsList;
    }

    @Override
    public boolean deleteBucket(BucketTO bucket, long storeId) {
        String bucketName = bucket.getName();

        // Hold the store-wide bucket name lock across the remote delete and the
        // IAM policy refresh. The IAM lock below is scoped to (store, account)
        // and therefore does not serialize against createBucket for a *different*
        // account: once the S3 delete succeeded, that account could claim the now
        // free name while this account's policy still granted the ARN, letting the
        // old credentials reach the new tenant's bucket.
        GlobalLock nameLock = acquireBucketNameLock(storeId, bucketName);
        if (nameLock == null) {
            throw new CloudRuntimeException("Failed to acquire bucket name lock for store " + storeId + " bucket " + bucketName);
        }
        try {
            return deleteBucketLocked(bucket, storeId);
        } finally {
            nameLock.unlock();
            nameLock.releaseRef();
        }
    }

    private boolean deleteBucketLocked(BucketTO bucket, long storeId) {
        String bucketName = bucket.getName();
        long accountId = bucket.getAccountId();
        AmazonS3 s3client = getS3ClientByStoreId(storeId);

        // Acquire the per-store/account IAM lock so the S3 delete and the
        // subsequent policy refresh are atomic with respect to concurrent
        // createUser operations for this account.
        GlobalLock iamLock = acquireIamLock(storeId, accountId);
        if (iamLock == null) {
            throw new CloudRuntimeException("Failed to acquire IAM lock for store " + storeId + " account " + accountId);
        }
        try {
            AmazonIdentityManagement iamClient = getIAMClient(storeId);
            BucketVO row = findBucketRow(storeId, accountId, bucketName);
            if (row != null && Bucket.State.Destroyed.equals(row.getState())) {
                // An earlier attempt already freed the name, and another account
                // may have claimed it since: only finish the policy cleanup.
                updateAccountIAMPolicyLocked(iamClient, storeId, accountId, bucketName);
                return true;
            }

            // Revoke the grant before freeing the name, so a policy refresh that
            // fails cannot leave this account's credentials on a bucket name
            // another account can now create. The row stays for
            // BucketApiServiceImpl.deleteCheckedBucket's resource accounting.
            Bucket.State previousState = row == null ? null : row.getState();
            markBucketDestroyed(row);
            try {
                updateAccountIAMPolicyLocked(iamClient, storeId, accountId, bucketName);
                if (s3client.doesBucketExistV2(bucketName)) {
                    s3client.deleteBucket(bucketName);
                }
            } catch (RuntimeException e) {
                // The bucket is still there (non-empty, transient error): give it back.
                restoreBucketGrant(iamClient, storeId, accountId, row, previousState, e);
                throw e instanceof CloudRuntimeException ? e : new CloudRuntimeException(e);
            }
            return true;
        } finally {
            iamLock.unlock();
            iamLock.releaseRef();
        }
    }

    @Override
    public AccessControlList getBucketAcl(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            return s3client.getBucketAcl(bucket.getName());
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public void setBucketAcl(BucketTO bucket, AccessControlList acl, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            s3client.setBucketAcl(bucket.getName(), acl);
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public void setBucketPolicy(BucketTO bucket, String policy, long storeId) {
        if ("private".equalsIgnoreCase(policy)) {
            deleteBucketPolicy(bucket, storeId);
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"Version\": \"2012-10-17\",\n");
        sb.append("  \"Statement\": [\n");
        sb.append("    {\n");
        sb.append("      \"Sid\": \"PublicReadForObjects\",\n");
        sb.append("      \"Effect\": \"Allow\",\n");
        sb.append("      \"Principal\": \"*\",\n");
        sb.append("      \"Action\": \"s3:GetObject\",\n");
        sb.append("      \"Resource\": \"arn:aws:s3:::%s/*\"\n");
        sb.append("    }\n");
        sb.append("  ]\n");
        sb.append("}\n");

        String jsonPolicy = String.format(sb.toString(), bucket.getName());
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            s3client.setBucketPolicy(bucket.getName(), jsonPolicy);
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public BucketPolicy getBucketPolicy(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            return s3client.getBucketPolicy(new GetBucketPolicyRequest(bucket.getName()));
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public void deleteBucketPolicy(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            s3client.deleteBucketPolicy(new DeleteBucketPolicyRequest(bucket.getName()));
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public boolean setBucketEncryption(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            SetBucketEncryptionRequest eRequest = new SetBucketEncryptionRequest();
            eRequest.setBucketName(bucket.getName());

            ServerSideEncryptionByDefault sseByDefault = new ServerSideEncryptionByDefault();
            sseByDefault.setSSEAlgorithm(SSEAlgorithm.AES256.toString());

            ServerSideEncryptionRule sseRule = new ServerSideEncryptionRule();
            sseRule.setApplyServerSideEncryptionByDefault(sseByDefault);

            List<ServerSideEncryptionRule> sseRules = new ArrayList<>();
            sseRules.add(sseRule);

            ServerSideEncryptionConfiguration sseConf = new ServerSideEncryptionConfiguration();
            sseConf.setRules(sseRules);

            eRequest.setServerSideEncryptionConfiguration(sseConf);
            s3client.setBucketEncryption(eRequest);
            return true;
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public boolean deleteBucketEncryption(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            s3client.deleteBucketEncryption(bucket.getName());
            return true;
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public boolean setBucketVersioning(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            BucketVersioningConfiguration vConf = new BucketVersioningConfiguration(BucketVersioningConfiguration.ENABLED);
            s3client.setBucketVersioningConfiguration(
                    new SetBucketVersioningConfigurationRequest(bucket.getName(), vConf));
            return true;
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    @Override
    public boolean deleteBucketVersioning(BucketTO bucket, long storeId) {
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        try {
            BucketVersioningConfiguration vConf = new BucketVersioningConfiguration(BucketVersioningConfiguration.SUSPENDED);
            s3client.setBucketVersioningConfiguration(
                    new SetBucketVersioningConfigurationRequest(bucket.getName(), vConf));
            return true;
        } catch (AmazonClientException e) {
            throw new CloudRuntimeException(e);
        }
    }

    /**
     * Set the bucket quota via the SeaweedFS S3 extension
     * ({@code PUT /{bucket}?seaweedfs-quota}), signed with the store admin
     * S3 credentials.
     *
     * SeaweedFS enforces bucket quota server-side by setting a read-only flag
     * when usage exceeds the configured limit. The quota is configured via the
     * SeaweedFS S3 extension endpoint PUT /{bucket}?seaweedfs-quota,
     * authenticated via standard S3 SigV4 and authorized via the
     * s3:PutBucketQuota IAM permission.
     *
     * @param size the GiB size to set the quota to. 0 disables quota.
     * @throws CloudRuntimeException if the S3 endpoint or credentials are missing or the request fails.
     */
    @Override
    public void setBucketQuota(BucketTO bucket, long storeId, long size) {
        String s3Url = getS3Url(storeId);
        String accessKey = getAccessKey(storeId);
        String secretKey = getSecretKey(storeId);
        if (s3Url == null || s3Url.isEmpty() || accessKey == null || accessKey.isEmpty() || secretKey == null || secretKey.isEmpty()) {
            throw new CloudRuntimeException("SeaweedFS S3 URL and credentials are required to set bucket quota. " +
                    "Configure 's3Url', 'accesskey', and 'secretkey' in the object store details.");
        }
        // A 404/405 from the optional quota extension is only tolerable on the
        // initial create, where CreateBucketCmd always calls setQuota and there
        // is no existing quota to clear. Every other call - an update, or the
        // rollback of a failed update - must propagate the failure so
        // CloudStack accounting cannot diverge from SeaweedFS state.
        //
        // The initial create is identified by the BucketVO still being in the
        // Allocated state: BucketApiServiceImpl.createBucket only promotes it to
        // Created after setQuota returns. Keying off the previous quota value
        // instead would misclassify an update from quota 0, and would wrongly
        // tolerate a 404 while rolling such an update back even though the
        // successful positive update had just proved the extension exists.
        boolean initialCreate = isBucketAllocated(storeId, bucket);
        SeaweedFSObjectStoreUtil.setBucketQuotaViaS3Extension(s3Url, accessKey, secretKey, bucket.getName(), size,
                getS3ExtensionHttpClient(), initialCreate);
    }

    /**
     * Whether the account's IAM policy may grant this bucket. A Destroyed row
     * has freed its name, and an Allocated row without a bucket URL never got
     * its remote bucket (the URL is persisted only after the create), so in
     * both cases the name may now belong to another account.
     */
    protected static boolean isGrantable(BucketVO bvo) {
        return !Bucket.State.Destroyed.equals(bvo.getState()) && bvo.getBucketURL() != null;
    }

    protected BucketVO findBucketRow(long storeId, long accountId, String bucketName) {
        for (BucketVO bvo : _bucketDao.listByObjectStoreIdAndAccountId(storeId, accountId)) {
            if (bucketName.equals(bvo.getName())) {
                return bvo;
            }
        }
        return null;
    }

    /**
     * Mark the row {@link Bucket.State#Destroyed} so
     * {@link #updateAccountIAMPolicyLocked} stops granting its ARN while the
     * row is still present for the caller's resource accounting. Must be
     * called while holding the store/account IAM lock.
     */
    protected void markBucketDestroyed(BucketVO bvo) {
        if (bvo == null || Bucket.State.Destroyed.equals(bvo.getState())) {
            return;
        }
        Bucket.State previous = bvo.getState();
        bvo.setState(Bucket.State.Destroyed);
        if (!_bucketDao.update(bvo.getId(), bvo)) {
            bvo.setState(previous);
            throw new CloudRuntimeException("Failed to mark bucket " + bvo.getName() + " as Destroyed");
        }
    }

    /**
     * Undo {@link #markBucketDestroyed} after the remote delete did not happen,
     * and grant the bucket again. If the row cannot be restored it stays
     * Destroyed: the bucket is then left ungranted rather than exposed.
     */
    private void restoreBucketGrant(AmazonIdentityManagement iamClient, long storeId, long accountId,
            BucketVO row, Bucket.State previousState, RuntimeException cause) {
        if (row == null) {
            return;
        }
        row.setState(previousState);
        try {
            if (!_bucketDao.update(row.getId(), row)) {
                throw new CloudRuntimeException("Failed to restore the state of bucket " + row.getName());
            }
            updateAccountIAMPolicyLocked(iamClient, storeId, accountId, null);
        } catch (RuntimeException restoreEx) {
            logger.error("Failed to restore access to bucket {} after a failed delete", row.getName(), restoreEx);
            if (restoreEx != cause) {
                cause.addSuppressed(restoreEx);
            }
        }
    }

    /**
     * Returns true when the persisted BucketVO for this bucket is still in the
     * {@link Bucket.State#Allocated} state, i.e. the bucket is being created and
     * has not yet been promoted to {@link Bucket.State#Created}. Used to
     * recognise the initial create, which is the only call permitted to tolerate
     * a missing optional quota extension.
     */
    protected boolean isBucketAllocated(long storeId, BucketTO bucket) {
        BucketVO bvo = findBucketRow(storeId, bucket.getAccountId(), bucket.getName());
        return bvo != null && Bucket.State.Allocated.equals(bvo.getState());
    }

    /**
     * Returns the HTTP client used to send SeaweedFS S3 extension requests
     * (e.g. PUT /{bucket}?seaweedfs-quota). Exposed as a protected seam so
     * tests can inject a mock client and assert the signed request without
     * touching the network.
     */
    protected java.net.http.HttpClient getS3ExtensionHttpClient() {
        return SeaweedFSObjectStoreUtil.newS3ExtensionHttpClient();
    }

    @Override
    public Map<String, Long> getAllBucketsUsage(long storeId) {
        Map<String, Long> bucketUsage = new HashMap<>();
        List<BucketVO> bucketList = _bucketDao.listByObjectStoreId(storeId);
        // Rows can linger in Destroyed state while the caller's resource
        // accounting settles. Their remote buckets are already gone, so they
        // must not be required by the metrics scrape (no sample exists,
        // which would force a scrape failure) nor listed by the S3 fallback
        // (NoSuchBucket would fail the whole call).
        List<BucketVO> liveBuckets = new ArrayList<>();
        for (BucketVO bucket : bucketList) {
            if (!Bucket.State.Destroyed.equals(bucket.getState())) {
                liveBuckets.add(bucket);
            }
        }
        if (liveBuckets.isEmpty()) {
            return bucketUsage;
        }

        // If the operator has configured a Prometheus metricsUrl, scrape
        // per-bucket sizes from the /metrics endpoint in a single HTTP GET.
        // This is O(buckets) and avoids the O(total objects) ListObjectsV2
        // scan that doesn't scale to large deployments. Falls back to
        // ListObjectsV2 when metricsUrl is not configured.
        String metricsUrl = getMetricsUrl(storeId);
        if (metricsUrl != null) {
            java.util.Set<String> bucketNames = new java.util.HashSet<>();
            for (BucketVO bucket : liveBuckets) {
                bucketNames.add(bucket.getName());
            }
            try {
                return SeaweedFSObjectStoreUtil.parseBucketUsageFromMetrics(
                        metricsUrl, bucketNames, getS3ExtensionHttpClient());
            } catch (CloudRuntimeException e) {
                logger.warn("Prometheus metrics scrape failed for store {}; falling back to ListObjectsV2", storeId, e);
            }
        }

        // Fallback: list objects per bucket via S3. This is O(total objects)
        // and does not scale to large deployments; configure metricsUrl for
        // production usage reporting. ListObjectsV2 only counts current
        // object versions; noncurrent versions and delete markers are omitted.
        AmazonS3 s3client = getS3ClientByStoreId(storeId);
        for (BucketVO bucket : liveBuckets) {
            try {
                long size = 0L;
                com.amazonaws.services.s3.model.ListObjectsV2Result result;
                String continuationToken = null;
                do {
                    com.amazonaws.services.s3.model.ListObjectsV2Request req =
                            new com.amazonaws.services.s3.model.ListObjectsV2Request()
                                    .withBucketName(bucket.getName())
                                    .withMaxKeys(1000);
                    if (continuationToken != null) {
                        req.setContinuationToken(continuationToken);
                    }
                    result = s3client.listObjectsV2(req);
                    for (com.amazonaws.services.s3.model.S3ObjectSummary summary : result.getObjectSummaries()) {
                        size += summary.getSize();
                    }
                    continuationToken = result.getNextContinuationToken();
                } while (result.isTruncated());
                bucketUsage.put(bucket.getName(), size);
            } catch (AmazonClientException e) {
                // Propagate the failure so BucketApiServiceImpl does not
                // overwrite objectStoreVO.usedSize with a partial total.
                // Returning only the successful buckets would under-report
                // store usage and trigger false capacity alerts.
                throw new CloudRuntimeException("Failed to get usage for bucket " + bucket.getName(), e);
            }
        }
        return bucketUsage;
    }

    // ---- Client builders ----

    protected String getS3Url(long storeId) {
        // Read the configured S3 endpoint from the persisted details first
        // (it may differ from the generic ObjectStoreVO.url), falling back to
        // the store URL only if the detail is missing. This matches the
        // Cloudian HyperStore pattern.
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String s3Url = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_S3_URL);
        if (s3Url == null || s3Url.isEmpty()) {
            ObjectStoreVO store = _storeDao.findById(storeId);
            if (store != null) {
                s3Url = store.getUrl();
            }
        }
        // The object-store browser builds its MinIO client from only the host
        // and port of the stored bucket URL and drops any path prefix, so a
        // path-prefixed endpoint would work for server-side calls but break
        // the browser. initialize() rejects such URLs at registration, but
        // updateObjectStore can still set one on the generic store URL, so
        // enforce it here too — at the point every operation resolves the
        // endpoint.
        if (SeaweedFSObjectStoreUtil.hasPathPrefix(s3Url)) {
            throw new CloudRuntimeException("SeaweedFS S3 URL '" + s3Url + "' must not contain a path prefix "
                    + "(e.g. '/s3'); the CloudStack object-store browser only uses the host and port and "
                    + "cannot reach a path-prefixed endpoint. Expose SeaweedFS at the URL root.");
        }
        return s3Url;
    }

    protected String getIAMUrl(long storeId) {
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String iamUrl = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_IAM_URL);
        if (iamUrl == null || iamUrl.isEmpty()) {
            // iamUrl was not explicitly configured; SeaweedFS serves the IAM
            // API from the same endpoint as S3 by default, so fall back to
            // the current S3 endpoint. This also keeps IAM provisioning on the
            // live endpoint after updateObjectStore changes the store URL.
            iamUrl = getS3Url(storeId);
        }
        return iamUrl;
    }

    protected String getAccessKey(long storeId) {
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        return storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_ACCESS_KEY);
    }

    protected String getSecretKey(long storeId) {
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        return storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_SECRET_KEY);
    }

    /**
     * Returns the configured Prometheus metrics endpoint URL for the store,
     * or {@code null} if not configured. When set, {@link #getAllBucketsUsage}
     * scrapes per-bucket sizes from this endpoint instead of listing every
     * object via S3 ListObjectsV2.
     *
     * The URL must point at a single SeaweedFS S3 server's Prometheus exporter
     * (the address configured with {@code -metricsPort}), not at a Prometheus
     * server and not at a load-balanced S3 service: SeaweedFS only refreshes
     * the bucket-size gauges on the instance holding the {@code s3.leader}
     * lock. A wrong endpoint is detected by the scrape validation and falls
     * back to the S3 listing. See
     * {@link SeaweedFSObjectStoreUtil#parseBucketUsageFromMetrics}.
     */
    protected String getMetricsUrl(long storeId) {
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String metricsUrl = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_METRICS_URL);
        if (metricsUrl == null || metricsUrl.isEmpty()) {
            return null;
        }
        return metricsUrl;
    }

    protected AmazonS3 getS3ClientByStoreId(long storeId) {
        String s3Url = getS3Url(storeId);
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String accessKey = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_ACCESS_KEY);
        String secretKey = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_SECRET_KEY);
        return SeaweedFSObjectStoreUtil.getS3Client(s3Url, accessKey, secretKey);
    }

    protected AmazonIdentityManagement getIAMClient(long storeId) {
        String iamUrl = getIAMUrl(storeId);
        Map<String, String> storeDetails = _storeDetailsDao.getDetails(storeId);
        String accessKey = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_ACCESS_KEY);
        String secretKey = storeDetails.get(SeaweedFSObjectStoreUtil.STORE_DETAILS_KEY_SECRET_KEY);
        return SeaweedFSObjectStoreUtil.getIAMClient(iamUrl, accessKey, secretKey);
    }
}
