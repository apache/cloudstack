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

package org.apache.cloudstack.kms.provider.pkcs11;

import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.crypt.DBEncryptionUtil;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.kms.KMSException;
import org.apache.cloudstack.framework.kms.KMSProvider;
import org.apache.cloudstack.framework.kms.KeyPurpose;
import org.apache.cloudstack.framework.kms.WrappedKey;
import org.apache.cloudstack.kms.HSMProfileDetailsVO;
import org.apache.cloudstack.kms.KMSKekVersionVO;
import org.apache.cloudstack.kms.dao.HSMProfileDetailsDao;
import org.apache.cloudstack.kms.dao.KMSKekVersionDao;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import jakarta.annotation.PostConstruct;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyGenerator;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import jakarta.inject.Inject;
import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.security.Security;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public class PKCS11HSMProvider extends AdapterBase implements KMSProvider {
    private static final Logger logger = LogManager.getLogger(PKCS11HSMProvider.class);
    private static final String PROVIDER_NAME = "pkcs11";
    /**
     * Name of the HSM profile detail that selects how DEKs are wrapped under this profile's KEKs.
     */
    static final String WRAP_ALGORITHM_DETAIL = "wrap_algorithm";
    /**
     * Authenticated: a modified blob fails to unwrap (AES-GCM, NIST SP 800-38D).
     */
    static final String ALG_GCM = "AES/GCM/NoPadding";
    /**
     * Authenticated key wrap with padding (RFC 5649, NIST SP 800-38F). Needs SunPKCS11 support, i.e. Java 18+.
     */
    static final String ALG_KWP = "AES/KWP/NoPadding";
    /**
     * Format of all keys wrapped before the wrap algorithm could be chosen. Not authenticated, so a modified blob can
     * unwrap to a different key without an error. Kept for HSMs that support neither of the above and to read
     * existing blobs.
     */
    static final String ALG_CBC = "AES/CBC/PKCS5Padding";
    private static final Set<String> WRAP_ALGORITHMS = Set.of(ALG_GCM, ALG_KWP, ALG_CBC);
    private static final int KWP_MIN_JAVA_FEATURE_VERSION = 18;
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int AES_BLOCK_LENGTH = 16;

    private static final long SESSION_ACQUIRE_TIMEOUT_MS = 5000L;

    private static final int[] VALID_KEY_SIZES = {128, 192, 256};
    private final Map<Long, HSMSessionPool> sessionPools = new ConcurrentHashMap<>();
    @Inject
    private HSMProfileDetailsDao hsmProfileDetailsDao;
    @Inject
    private KMSKekVersionDao kmsKekVersionDao;

    @PostConstruct
    public void init() {
        logger.info("Initializing PKCS11HSMProvider");
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    @Override
    public String createKek(KeyPurpose purpose, String label, int keyBits, Long hsmProfileId) throws KMSException {
        if (hsmProfileId == null) {
            throw KMSException.invalidParameter("HSM Profile ID is required for PKCS#11 provider");
        }
        if (StringUtils.isEmpty(label)) {
            throw KMSException.invalidParameter("KEK label cannot be empty");
        }
        return executeWithSession(hsmProfileId, session -> session.generateKey(label, keyBits, purpose));
    }

    @Override
    public void deleteKek(String kekId) throws KMSException {
        deleteKek(kekId, null);
    }

    @Override
    public void deleteKek(String kekId, Long hsmProfileId) throws KMSException {
        Long profileId = hsmProfileId != null ? hsmProfileId : resolveProfileId(kekId);
        executeWithSession(profileId, session -> {
            session.deleteKey(kekId);
            return null;
        });
    }

    Long resolveProfileId(String kekLabel) throws KMSException {
        KMSKekVersionVO version = kmsKekVersionDao.findByKekLabel(kekLabel);
        if (version != null && version.getHsmProfileId() != null) {
            return version.getHsmProfileId();
        }
        throw new KMSException(KMSException.ErrorType.KEK_NOT_FOUND,
                "Could not resolve HSM profile for KEK: " + kekLabel);
    }

    /**
     * Validates HSM profile configuration for PKCS#11 provider.
     *
     * <p>
     * Validates:
     * <ul>
     * <li>{@code library}: Required, should point to PKCS#11 library</li>
     * <li>{@code slot} or {@code slot_list_index}: At least one required</li>
     * <li>{@code pin}: Required for HSM authentication</li>
     * <li>{@code max_sessions}: Optional, must be positive integer if provided</li>
     * <li>{@code wrap_algorithm}: Optional, one of {@code AES/GCM/NoPadding} (default, added to
     * {@code config} when absent), {@code AES/KWP/NoPadding} (needs Java 18+) or
     * {@code AES/CBC/PKCS5Padding} (legacy, unauthenticated)</li>
     * </ul>
     *
     * @param config Configuration map from HSM profile details; the default wrap algorithm is added to it
     * @throws KMSException with {@code INVALID_PARAMETER} if validation fails
     */
    @Override
    public void validateProfileConfig(Map<String, String> config) throws KMSException {
        String libraryPath = config.get("library");
        if (StringUtils.isBlank(libraryPath)) {
            throw KMSException.invalidParameter("library is required for PKCS#11 HSM profile");
        }

        String slot = config.get("slot");
        String slotListIndex = config.get("slot_list_index");
        if (StringUtils.isAllBlank(slot, slotListIndex)) {
            throw KMSException.invalidParameter(
                    "One of 'slot' or 'slot_list_index' is required for PKCS#11 HSM profile");
        }

        if (StringUtils.isNotBlank(slot)) {
            try {
                Integer.parseInt(slot);
            } catch (NumberFormatException e) {
                throw KMSException.invalidParameter("slot must be a valid integer: " + slot);
            }
        }

        if (StringUtils.isNotBlank(slotListIndex)) {
            try {
                int idx = Integer.parseInt(slotListIndex);
                if (idx < 0) {
                    throw KMSException.invalidParameter("slot_list_index must be a non-negative integer");
                }
            } catch (NumberFormatException e) {
                throw KMSException.invalidParameter("slot_list_index must be a valid integer: " + slotListIndex);
            }
        }

        File libraryFile = new File(libraryPath);
        if (!libraryFile.exists() && !libraryFile.isAbsolute()) {
            // The HSM library might be in the system library path
            logger.debug("Library path {} does not exist as absolute path, will rely on system library path",
                    libraryPath);
        }

        String max_sessions = config.get("max_sessions");
        if (StringUtils.isNotBlank(max_sessions)) {
            try {
                int idx = Integer.parseInt(max_sessions);
                if (idx <= 0) {
                    throw KMSException.invalidParameter("max_sessions must be greater than 0");
                }
            } catch (NumberFormatException e) {
                throw KMSException.invalidParameter("max_sessions must be a valid integer: " + max_sessions);
            }
        }

        String wrapAlgorithm = config.get(WRAP_ALGORITHM_DETAIL);
        if (StringUtils.isBlank(wrapAlgorithm)) {
            config.put(WRAP_ALGORITHM_DETAIL, ALG_GCM);
        } else if (!WRAP_ALGORITHMS.contains(wrapAlgorithm)) {
            throw KMSException.invalidParameter(String.format("%s must be one of %s: %s", WRAP_ALGORITHM_DETAIL,
                    WRAP_ALGORITHMS, wrapAlgorithm));
        } else if (ALG_KWP.equals(wrapAlgorithm) && Runtime.version().feature() < KWP_MIN_JAVA_FEATURE_VERSION) {
            throw KMSException.invalidParameter(ALG_KWP + " requires Java " + KWP_MIN_JAVA_FEATURE_VERSION
                    + " or later on the management server");
        }
    }

    @Override
    public boolean isKekAvailable(String kekId) throws KMSException {
        try {
            Long hsmProfileId = resolveProfileId(kekId);
            return executeWithSession(hsmProfileId, session -> session.checkKeyExists(kekId));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public String getWrapAlgorithm(Long hsmProfileId) throws KMSException {
        if (hsmProfileId == null) {
            throw KMSException.invalidParameter("HSM Profile ID is required for PKCS#11 provider");
        }
        return getSessionPool(hsmProfileId).wrapAlgorithm;
    }

    @Override
    public WrappedKey wrapKey(byte[] plainDek, KeyPurpose purpose, String kekLabel,
            Long hsmProfileId) throws KMSException {
        if (hsmProfileId == null) {
            hsmProfileId = resolveProfileId(kekLabel);
        }

        String algorithm = getWrapAlgorithm(hsmProfileId);
        byte[] wrappedBlob = executeWithSession(hsmProfileId, session -> session.wrapKey(plainDek, kekLabel, algorithm));
        return new WrappedKey(kekLabel, purpose, algorithm, wrappedBlob, PROVIDER_NAME, new Date(), null);
    }

    /**
     * {@inheritDoc}
     * <p>
     * The blob is unwrapped with the algorithm recorded in {@code wrappedKey}, which can differ from the profile's
     * current algorithm, e.g. for blobs written before the profile was switched, or by an older release.
     */
    @Override
    public byte[] unwrapKey(WrappedKey wrappedKey, Long hsmProfileId) throws KMSException {
        if (hsmProfileId == null) {
            hsmProfileId = resolveProfileId(wrappedKey.getKekId());
        }

        return executeWithSession(hsmProfileId, session -> session.unwrapKey(wrappedKey.getWrappedKeyMaterial(),
                wrappedKey.getKekId(), wrappedKey.getAlgorithm()));
    }

    @Override
    public WrappedKey generateAndWrapDek(KeyPurpose purpose, String kekLabel, int keyBits,
            Long hsmProfileId) throws KMSException {
        if (hsmProfileId == null) {
            hsmProfileId = resolveProfileId(kekLabel);
        }
        byte[] dekBytes = executeWithSession(hsmProfileId, session -> session.generateRandom(keyBits / 8));

        try {
            return wrapKey(dekBytes, purpose, kekLabel, hsmProfileId);
        } finally {
            Arrays.fill(dekBytes, (byte) 0);
        }
    }

    @Override
    public WrappedKey rewrapKey(WrappedKey oldWrappedKey, String newKekLabel,
            Long targetHsmProfileId) throws KMSException {
        byte[] plainKey = unwrapKey(oldWrappedKey, null);
        try {
            Long profileId = targetHsmProfileId != null ? targetHsmProfileId : resolveProfileId(newKekLabel);
            return wrapKey(plainKey, oldWrappedKey.getPurpose(), newKekLabel, profileId);
        } finally {
            Arrays.fill(plainKey, (byte) 0);
        }
    }

    /**
     * Performs health check on all configured HSM profiles.
     *
     * <p>For each configured HSM profile:
     * <ol>
     *   <li>Attempts to acquire a test session</li>
     *   <li>Verifies HSM is responsive (lightweight KeyStore operation)</li>
     *   <li>Releases the session</li>
     * </ol>
     *
     * <p>If any HSM profile fails the health check, this method throws an exception.
     * If no profiles are configured, returns true (nothing to check).
     *
     * @return true if all configured HSM profiles are healthy
     * @throws KMSException with {@code HEALTH_CHECK_FAILED} if any HSM profile is unhealthy
     */
    @Override
    public boolean healthCheck() throws KMSException {
        if (sessionPools.isEmpty()) {
            logger.debug("No HSM profiles configured for health check");
            return true;
        }

        boolean allHealthy = true;
        for (Long profileId : sessionPools.keySet()) {
            if (!checkProfileHealth(profileId)) {
                allHealthy = false;
            }
        }

        if (!allHealthy) {
            throw KMSException.healthCheckFailed("One or more HSM profiles failed health check", null);
        }

        return true;
    }

    private boolean checkProfileHealth(Long profileId) {
        try {
            Boolean result = executeWithSession(profileId, session -> {
                try {
                    session.keyStore.size(); // Verify the HSM token is currently reachable
                } catch (KeyStoreException e) {
                    return false;
                }
                return true;
            });
            logger.debug("Health check {} for HSM profile {}", result ? "passed" : "failed", profileId);
            return result;
        } catch (Exception e) {
            logger.warn("Health check failed for HSM profile {}: {}", profileId, e.getMessage(), e);
            return false;
        }
    }

    @Override
    public void invalidateProfileCache(Long profileId) {
        HSMSessionPool pool = sessionPools.remove(profileId);
        if (pool != null) {
            pool.invalidate();
        }
        logger.info("Invalidated HSM session pool for profile {}", profileId);
    }

    /**
     * Executes an operation with a session from the pool, handling acquisition and release.
     *
     * @param hsmProfileId HSM profile ID
     * @param operation    Operation to execute with the session
     * @return Result of the operation
     * @throws KMSException if session acquisition fails or operation throws an exception
     */
    private <T> T executeWithSession(Long hsmProfileId, SessionOperation<T> operation) throws KMSException {
        HSMSessionPool pool = getSessionPool(hsmProfileId);
        PKCS11Session session = null;
        try {
            session = pool.acquireSession(SESSION_ACQUIRE_TIMEOUT_MS);
            return operation.execute(session);
        } catch (KMSException e) {
            // Only tear down the pool when a session we actually acquired failed with a
            // connection error (e.g. the HSM restarted mid-operation). This proactively
            // drops all the other now-stale idle sessions so concurrent callers don't each
            // rediscover the breakage one session at a time.
            //
            // Deliberately NOT invalidating when session == null: acquireSession() reports
            // CONNECTION_FAILED for capacity timeouts and interrupts too, which are not HSM
            // failures — tearing down a healthy pool there would cause needless churn. An
            // acquire-time connect() failure self-heals via the hsmRestartCount bump and the
            // isValid() check that discards stale idle sessions on the next poll.
            if (session != null && e.getErrorType() == KMSException.ErrorType.CONNECTION_FAILED) {
                invalidateProfileCache(hsmProfileId);
            } else if (session != null) {
                pool.discardSession(session);
                session = null;
            }
            throw e;
        } finally {
            // releaseSession is safe even after invalidateProfileCache: the invalidated
            // flag causes it to close the session and release the semaphore permit.
            pool.releaseSession(session);
        }
    }

    HSMSessionPool getSessionPool(Long profileId) {
        return sessionPools.computeIfAbsent(profileId, id -> {
            Map<String, String> config = loadProfileConfig(id);
            int maxSessions = Integer.parseInt(config.getOrDefault("max_sessions", "10"));
            return new HSMSessionPool(id, maxSessions, config.get(WRAP_ALGORITHM_DETAIL), this);
        });
    }

    Map<String, String> loadProfileConfig(Long profileId) {
        List<HSMProfileDetailsVO> details = hsmProfileDetailsDao.listByProfileId(profileId);
        Map<String, String> config = new HashMap<>();
        for (HSMProfileDetailsVO detail : details) {
            String value = detail.getValue();
            if (isSensitiveKey(detail.getName())) {
                value = DBEncryptionUtil.decrypt(value);
            }
            config.put(detail.getName(), value);
        }
        validateProfileConfig(config);
        return config;
    }

    boolean isSensitiveKey(String key) {
        return KMSProvider.isSensitiveKey(key);
    }


    @Override
    public String getConfigComponentName() {
        return PKCS11HSMProvider.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[0];
    }

    @FunctionalInterface
    private interface SessionOperation<T> {
        T execute(PKCS11Session session) throws KMSException;
    }

    private static class HSMSessionPool {
        private final BlockingQueue<PKCS11Session> availableSessions;
        private final Long profileId;
        private final PKCS11HSMProvider provider;
        private final int maxSessions;
        /**
         * Algorithm used to wrap new keys under this profile. Profile details cannot be changed after creation.
         */
        private final String wrapAlgorithm;
        // Counts total sessions (idle + active). Acquired on creation, released on close.
        private final Semaphore sessionPermits;
        private volatile boolean invalidated = false;

        HSMSessionPool(Long profileId, int maxSessions, String wrapAlgorithm, PKCS11HSMProvider provider) {
            this.profileId = profileId;
            this.provider = provider;
            this.maxSessions = maxSessions;
            this.wrapAlgorithm = wrapAlgorithm;
            this.sessionPermits = new Semaphore(maxSessions);
            this.availableSessions = new ArrayBlockingQueue<>(maxSessions);
        }

        PKCS11Session acquireSession(long timeoutMs) throws KMSException {
            // Try to get an existing idle session first (no semaphore change: it already owns a permit).
            PKCS11Session session = availableSessions.poll();
            if (session != null) {
                if (session.isValid()) {
                    return session;
                }
                // Stale idle session: discard it and free its permit so a new one can be created.
                logger.debug("Discarding stale idle PKCS#11 session for profile {}", profileId);
                session.close();
                sessionPermits.release();
            }

            // Acquire a permit to create a new session, blocking up to timeoutMs if at capacity.
            try {
                if (!sessionPermits.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
                    // One last try: a session may have been returned while we were waiting.
                    session = availableSessions.poll();
                    if (session != null && session.isValid()) {
                        return session;
                    }
                    if (session != null) {
                        session.close();
                        sessionPermits.release();
                    }
                    throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                            "Timed out waiting for an available HSM session for profile " + profileId
                            + " (max=" + maxSessions + ", timeout=" + timeoutMs + "ms)");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                        "Interrupted while waiting to acquire HSM session for profile " + profileId, e);
            }

            try {
                return createNewSession();
            } catch (KMSException e) {
                sessionPermits.release();
                throw e;
            }
        }

        private PKCS11Session createNewSession() throws KMSException {
            // Config (including decrypted PIN) is loaded fresh each time and not stored.
            return new PKCS11Session(provider.loadProfileConfig(profileId));
        }

        void releaseSession(PKCS11Session session) {
            if (session == null) return;
            if (!invalidated && session.isValid() && availableSessions.offer(session)) {
                return; // session returned to the idle pool; permit stays consumed
            }
            // Pool is invalidated, session is stale, or the idle queue is full: close immediately.
            session.close();
            sessionPermits.release();
        }

        /**
         * Closes a checked-out session instead of returning it to the pool, so the next caller gets a new one.
         * Used for a session whose operation failed: PKCS#11 ends an operation when it fails, but some HSMs leave it
         * active, and every later operation on that session then fails with CKR_OPERATION_ACTIVE.
         */
        void discardSession(PKCS11Session session) {
            session.close();
            sessionPermits.release();
        }

        /**
         * Marks the pool as invalidated and closes all idle sessions.
         * Any session currently checked out will be closed (and its permit released) when
         * it is returned via {@link #releaseSession} — the invalidated flag prevents re-pooling.
         */
        void invalidate() {
            invalidated = true;
            PKCS11Session session;
            while ((session = availableSessions.poll()) != null) {
                session.close();
                sessionPermits.release();
            }
        }
    }

    /**
     * Inner class representing an active PKCS#11 session with an HSM.
     * This class manages the connection to the HSM, key operations, and session lifecycle.
     *
     * <p>Key operations supported:
     * <ul>
     *   <li>Key generation: Generate AES keys directly in the HSM</li>
     *   <li>Key wrapping: Encrypt DEKs using KEKs stored in the HSM (AES-GCM, AES-KWP or legacy AES-CBC)</li>
     *   <li>Key unwrapping: Decrypt DEKs using KEKs stored in the HSM (AES-GCM, AES-KWP or legacy AES-CBC)</li>
     *   <li>Key deletion: Remove keys from the HSM</li>
     *   <li>Key existence check: Verify if a key exists in the HSM</li>
     * </ul>
     *
     * <p>Configuration requirements:
     * <ul>
     *   <li>{@code library}: Path to PKCS#11 library (required)</li>
     *   <li>{@code slot} or {@code slot_list_index}: HSM slot selection (at least one required)</li>
     *   <li>{@code pin}: PIN for HSM authentication (required, sensitive)</li>
     * </ul>
     *
     * <p>Error handling: PKCS#11 specific error codes are mapped to appropriate
     * {@link KMSException.ErrorType} values for proper retry logic and error reporting.
     */
    private static class PKCS11Session {
        private static final SecureRandom SECURE_RANDOM = new SecureRandom();

        // Counter to bypass JDK SunPKCS11 caching when the HSM restarts. The JDK's
        // PKCS11.getInstance caches the native module in a static map keyed by the library
        // path string and never removes entries, so a module attached to a dead HSM can
        // never be re-initialized under its original path. Each bump adds an extra slash
        // to the path (a distinct map key for the same file), forcing a fresh C_Initialize.
        private static final AtomicInteger hsmRestartCount = new AtomicInteger(0);

        private KeyStore keyStore;
        private Provider provider;
        private String providerName;
        private Path tempConfigFile;

        /**
         * Creates a new PKCS#11 session and connects to the HSM.
         * The config map (including any sensitive values such as the PIN) is used only
         * during connection setup and is not retained as a field.
         *
         * @param config HSM profile configuration containing library, slot/slot_list_index, and pin
         * @throws KMSException if connection fails or configuration is invalid
         */
        PKCS11Session(Map<String, String> config) throws KMSException {
            connect(config);
        }

        /**
         * Establishes connection to the PKCS#11 HSM.
         *
         * <p>This method:
         * <ol>
         *   <li>Validates required configuration (library, slot/slot_list_index, pin)</li>
         *   <li>Creates a SunPKCS11 provider with the HSM library</li>
         *   <li>Loads the PKCS#11 KeyStore</li>
         *   <li>Authenticates using the provided PIN</li>
         * </ol>
         *
         * <p>Slot/token selection:
         * <ul>
         *   <li>If {@code slot_list_index} is provided, it is used</li>
         *   <li>Otherwise, {@code slot} (numeric ID) is used</li>
         * </ul>
         *
         * @throws KMSException with appropriate ErrorType:
         *                      <ul>
         *                        <li>{@code AUTHENTICATION_FAILED} if PIN is incorrect</li>
         *                        <li>{@code INVALID_PARAMETER} if configuration is missing or invalid</li>
         *                        <li>{@code CONNECTION_FAILED} if HSM is unreachable or device error occurs</li>
         *                      </ul>
         */
        private void connect(Map<String, String> config) throws KMSException {
            boolean connected = false;
            try {
                // Unique suffix ensures each session gets its own provider name in java.security.Security,
                // allowing Security.removeProvider() in close() to target exactly this session's provider.
                String nameSuffix = UUID.randomUUID().toString().substring(0, 8);

                String configString = buildSunPKCS11Config(config, nameSuffix);

                // Java 9+ API: write config to temp file, then configure the provider
                tempConfigFile = Files.createTempFile("pkcs11-config-", ".cfg");
                try (FileWriter writer = new FileWriter(tempConfigFile.toFile(), StandardCharsets.UTF_8)) {
                    writer.write(configString);
                }

                Provider baseProvider = Security.getProvider("SunPKCS11");
                if (baseProvider == null) {
                    throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                            "SunPKCS11 provider not available in this JVM");
                }

                provider = baseProvider.configure(tempConfigFile.toAbsolutePath().toString());

                // Use the actual provider name so Security.removeProvider() in close() works correctly.
                providerName = provider.getName();

                // Security.addProvider returns -1 if a provider with this name is already registered.
                // With the UUID-based suffix this should be impossible in practice; guard defensively.
                if (Security.addProvider(provider) < 0) {
                    throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                            "Failed to register PKCS#11 provider '" + providerName + "': name already in use");
                }

                keyStore = KeyStore.getInstance("PKCS11", provider);

                String pin = config.get("pin");
                if (StringUtils.isEmpty(pin)) {
                    throw KMSException.invalidParameter("pin is required");
                }
                char[] pinChars = pin.toCharArray();
                try {
                    keyStore.load(null, pinChars);
                } finally {
                    // Wipe the PIN copy on every path, including load() failures
                    // (wrong PIN, CRYPTOKI_NOT_INITIALIZED after an HSM restart, etc.).
                    Arrays.fill(pinChars, '\0');
                }

                // The temp file is only needed during configure()/load(); delete it immediately
                // rather than holding it until the session is eventually closed.
                Files.deleteIfExists(tempConfigFile);
                tempConfigFile = null;

                connected = true;

                logger.debug("Successfully connected to PKCS#11 HSM at {}", config.get("library"));
            } catch (KMSException e) {
                throw e;
            } catch (KeyStoreException | CertificateException | NoSuchAlgorithmException e) {
                handlePKCS11Exception(e, "Failed to initialize PKCS#11 connection");
            } catch (IOException e) {
                String errorMsg = e.getMessage();
                if (errorMsg != null && errorMsg.contains("CKR_PIN_INCORRECT")) {
                    throw new KMSException(KMSException.ErrorType.AUTHENTICATION_FAILED,
                            "Incorrect PIN for HSM authentication", e);
                } else if (errorMsg != null && errorMsg.contains("CKR_SLOT_ID_INVALID")) {
                    throw KMSException.invalidParameter("Invalid slot ID: " + config.get("slot"));
                } else {
                    handlePKCS11Exception(e, "I/O error during PKCS#11 connection");
                }
            } catch (Exception e) {
                handlePKCS11Exception(e, "Unexpected error during PKCS#11 connection");
            } finally {
                if (!connected) {
                    // connect that failed after Security.addProvider() would otherwise leave
                    // the half-initialized provider registered in java.security.Security.
                    close();
                }
            }
        }

        /**
         * Builds SunPKCS11 provider configuration string.
         *
         * @param config HSM profile configuration
         * @return Configuration string for SunPKCS11 provider
         * @throws KMSException if required configuration is missing
         */
        private String buildSunPKCS11Config(Map<String, String> config, String nameSuffix) throws KMSException {
            String libraryPath = config.get("library");
            if (StringUtils.isBlank(libraryPath)) {
                throw KMSException.invalidParameter("library is required");
            }

            // Bypass JDK SunPKCS11 native wrapper caching by slightly altering the path string
            // when an HSM restart is detected. The OS dlopen() ignores extra slashes.
            int bypass = hsmRestartCount.get();
            if (bypass > 0) {
                String extraSlashes = "/".repeat(bypass);
                if (libraryPath.startsWith("/")) {
                    libraryPath = "/" + extraSlashes + libraryPath.substring(1);
                } else {
                    libraryPath = "./" + extraSlashes + libraryPath;
                }
            }
            StringBuilder configBuilder = new StringBuilder();
            // Include the unique suffix so that each session is registered under a distinct
            // provider name (SunPKCS11-CloudStackHSM-{suffix}), preventing name collisions
            // across concurrent sessions and allowing clean removal via Security.removeProvider().
            configBuilder.append("name=CloudStackHSM-").append(nameSuffix).append("\n");
            configBuilder.append("library=").append(libraryPath).append("\n");

            String slotListIndex = config.get("slot_list_index");
            String slot = config.get("slot");

            if (StringUtils.isNotBlank(slotListIndex)) {
                configBuilder.append("slotListIndex=").append(slotListIndex).append("\n");
            } else if (StringUtils.isNotBlank(slot)) {
                configBuilder.append("slot=").append(slot).append("\n");
            } else {
                throw KMSException.invalidParameter("One of 'slot' or 'slot_list_index' is required");
            }

            // Explicitly configure SunPKCS11 to generate AES keys as Data Encryption Keys.
            // Strict HSMs (like Thales Luna in FIPS mode) forbid a key from having both
            // CKA_WRAP and CKA_ENCRYPT attributes. Because CloudStack uses Cipher.ENCRYPT_MODE
            // (which maps to C_Encrypt) to protect the DEK, the KEK must have CKA_ENCRYPT=true.
            configBuilder.append("\nattributes(generate, CKO_SECRET_KEY, CKK_AES) = {\n");
            configBuilder.append("  CKA_ENCRYPT = true\n");
            configBuilder.append("  CKA_DECRYPT = true\n");
            configBuilder.append("  CKA_WRAP = false\n");
            configBuilder.append("  CKA_UNWRAP = false\n");
            configBuilder.append("}\n");

            return configBuilder.toString();
        }

        /**
         * Maps PKCS#11 specific exceptions to appropriate KMSException.ErrorType.
         *
         * <p>PKCS#11 error codes are parsed from exception messages and mapped as follows:
         * <ul>
         *   <li>{@code CKR_PIN_INCORRECT} → {@code AUTHENTICATION_FAILED}</li>
         *   <li>{@code CKR_SLOT_ID_INVALID} → {@code INVALID_PARAMETER}</li>
         *   <li>{@code CKR_KEY_NOT_FOUND} → {@code KEK_NOT_FOUND}</li>
         *   <li>{@code CKR_DEVICE_ERROR} → {@code CONNECTION_FAILED}</li>
         *   <li>{@code CKR_SESSION_HANDLE_INVALID} → {@code CONNECTION_FAILED}</li>
         *   <li>{@code CKR_KEY_ALREADY_EXISTS} → {@code KEY_ALREADY_EXISTS}</li>
         *   <li>{@code KeyStoreException} → {@code WRAP_UNWRAP_FAILED}</li>
         *   <li>Other errors → {@code KEK_OPERATION_FAILED}</li>
         * </ul>
         *
         * @param e       The exception to map
         * @param context Context description for the error message
         * @throws KMSException with appropriate ErrorType and detailed message
         */
        private void handlePKCS11Exception(Exception e, String context) throws KMSException {
            String errorMsg = e.getMessage();
            if (errorMsg == null) {
                errorMsg = e.getClass().getSimpleName();
            }
            logger.warn("PKCS#11 error: {} - {}", errorMsg, context, e);

            // The PKCS#11 error code (CKR_*) may be on the exception itself or its cause, so
            // match against both. KeyStore.getKey/load wrap the real code in a ProviderException.
            String causeMsg = e.getCause() != null ? e.getCause().getMessage() : null;
            String combinedMsg = errorMsg + " " + (causeMsg != null ? causeMsg : "");

            if (combinedMsg.contains("CRYPTOKI_NOT_INITIALIZED")) {
                hsmRestartCount.incrementAndGet();
                throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                        context + ": HSM requires re-initialization (CRYPTOKI_NOT_INITIALIZED)", e);
            } else if (combinedMsg.contains("PIN_INCORRECT")) {
                throw new KMSException(KMSException.ErrorType.AUTHENTICATION_FAILED,
                        context + ": Incorrect PIN", e);
            } else if (combinedMsg.contains("SLOT_ID_INVALID")) {
                throw KMSException.invalidParameter(context + ": Invalid slot ID");
            } else if (combinedMsg.contains("KEY_NOT_FOUND")) {
                throw KMSException.kekNotFound(context + ": Key not found");
            } else if (combinedMsg.contains("DEVICE_ERROR")) {
                hsmRestartCount.incrementAndGet();
                throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                        context + ": HSM device error", e);
            } else if (combinedMsg.contains("SESSION_HANDLE_INVALID")) {
                hsmRestartCount.incrementAndGet();
                throw new KMSException(KMSException.ErrorType.CONNECTION_FAILED,
                        context + ": Invalid session handle", e);
            } else if (combinedMsg.contains("KEY_ALREADY_EXISTS")) {
                throw KMSException.keyAlreadyExists(context);
            } else if (e instanceof KeyStoreException) {
                throw new KMSException(KMSException.ErrorType.WRAP_UNWRAP_FAILED,
                        context + ": " + errorMsg, e);
            } else {
                throw new KMSException(KMSException.ErrorType.KEK_OPERATION_FAILED,
                        context + ": " + errorMsg, e);
            }
        }

        /**
         * Validates that the PKCS#11 session is still active and connected to the HSM.
         *
         * <p>Checks performed:
         * <ul>
         *   <li>KeyStore object is not null</li>
         *   <li>Provider is still registered in Security</li>
         *   <li>HSM is responsive (lightweight operation: get KeyStore size)</li>
         * </ul>
         *
         * @return true if session is valid and HSM is accessible, false otherwise
         */
        boolean isValid() {
            try {
                if (keyStore == null) {
                    return false;
                }

                if (provider == null || Security.getProvider(provider.getName()) == null) {
                    return false;
                }

                keyStore.size();
                return true;
            } catch (Exception e) {
                logger.debug("Session validation failed: {}", e.getMessage());
                return false;
            }
        }

        /**
         * Closes the PKCS#11 session and cleans up resources.
         *
         * <p>
         * Note: Errors during cleanup are logged but do not throw exceptions
         * to ensure cleanup continues even if some steps fail.
         */
        void close() {
            try {
                if (keyStore instanceof Closeable) {
                    ((Closeable) keyStore).close();
                }

                if (provider != null && providerName != null) {
                    try {
                        Security.removeProvider(providerName);
                    } catch (Exception e) {
                        logger.debug("Failed to remove provider {}: {}", providerName, e.getMessage());
                    }
                }

                if (tempConfigFile != null) {
                    try {
                        Files.deleteIfExists(tempConfigFile);
                    } catch (IOException e) {
                        logger.debug("Failed to delete temporary config file {}: {}", tempConfigFile, e.getMessage());
                    }
                }
            } catch (Exception e) {
                logger.warn("Error during session close: {}", e.getMessage());
            } finally {
                keyStore = null;
                provider = null;
                providerName = null;
                tempConfigFile = null;
            }
        }

        /**
         * Generates an AES key directly in the HSM with the specified label.
         *
         * <p>
         * This method generates the key natively inside the HSM using a
         * {@link KeyGenerator} configured with the PKCS#11 provider, so the key
         * material never leaves the HSM boundary. The returned PKCS#11-native key
         * reference ({@code P11Key}) is then stored in the KeyStore under the
         * requested label.
         *
         * <p>
         * Using {@code KeyGenerator} with the HSM provider is required for
         * HSMs such as NetHSM that do not support importing raw secret-key bytes
         * via {@code KeyStore.setKeyEntry()}. By generating the key on the HSM first,
         * the value passed to {@code setKeyEntry()} is already a PKCS#11 token object,
         * so no raw-bytes import is attempted.
         *
         * <p>
         * Once stored, the key:
         * <ul>
         * <li>Resides permanently in the HSM token storage</li>
         * <li>Is marked as non-extractable (CKA_EXTRACTABLE=false) by the HSM</li>
         * <li>Can only be used for cryptographic operations via the HSM</li>
         * </ul>
         *
         * @param label   Unique label for the key in the HSM
         * @param keyBits Key size in bits (128, 192, or 256)
         * @param purpose Key purpose (for logging/auditing)
         * @return The label of the generated key
         * @throws KMSException if generation fails or key already exists
         */
        String generateKey(String label, int keyBits, KeyPurpose purpose) throws KMSException {
            validateKeySize(keyBits);

            try {
                // Check if key with this label already exists
                if (keyStore.containsAlias(label)) {
                    throw KMSException.keyAlreadyExists("Key with label '" + label + "' already exists in HSM");
                }

                // Generate the AES key natively inside the HSM using the PKCS#11 provider.
                // This avoids importing raw key bytes into the HSM, which is not supported
                // by all HSMs (e.g. NetHSM rejects SecretKeySpec via storeSkey()).
                // The resulting key is a PKCS#11-native P11Key that lives inside the token.
                KeyGenerator keyGen = KeyGenerator.getInstance("AES", provider);
                keyGen.init(keyBits);
                SecretKey hsmKey = keyGen.generateKey();

                // Associate the HSM-generated key with the requested label by storing
                // it in the PKCS#11 KeyStore. Because hsmKey is already a P11Key
                // (not a software SecretKeySpec), P11KeyStore.storeSkey() stores it
                // as a persistent token object (CKA_TOKEN=true) with CKA_LABEL=label
                // without attempting any raw-bytes conversion.
                keyStore.setKeyEntry(label, hsmKey, null, null);

                logger.info("Generated AES-{} key '{}' in HSM (purpose: {})",
                        keyBits, label, purpose);
                return label;

            } catch (KeyStoreException e) {
                if (e.getMessage() != null
                    && e.getMessage().contains("found multiple secret keys sharing same CKA_LABEL")) {
                    logger.warn("Multiple duplicate keys found with label '{}' in HSM. Reusing the existing key. " +
                                "Please purge duplicate keys manually if possible.", label);
                    return label;
                }
                handlePKCS11Exception(e, "Failed to store key in HSM KeyStore");
            } catch (NoSuchAlgorithmException e) {
                handlePKCS11Exception(e, "AES KeyGenerator not available via PKCS#11 provider");
            } catch (Exception e) {
                String errorMsg = e.getMessage();
                if (errorMsg != null && (errorMsg.contains("CKR_OBJECT_HANDLE_INVALID")
                                         || errorMsg.contains("already exists"))) {
                    throw KMSException.keyAlreadyExists("Key with label '" + label + "' already exists in HSM");
                } else {
                    handlePKCS11Exception(e, "Failed to generate key in HSM");
                }
            }
            return null;
        }

        /**
         * Validates that the key size is one of the supported AES key sizes.
         *
         * @param keyBits Key size in bits
         * @throws KMSException if key size is invalid
         */
        private void validateKeySize(int keyBits) throws KMSException {
            if (Arrays.stream(VALID_KEY_SIZES).noneMatch(size -> size == keyBits)) {
                throw KMSException.invalidParameter("Key size must be 128, 192, or 256 bits");
            }
        }

        /**
         * Generates random bytes with the token's random number generator (C_GenerateRandom), so that keys come from
         * the HSM. Falls back to the JVM's {@link SecureRandom} if the token has no random number generator.
         * <p>
         * SunPKCS11 reports a failed C_GenerateRandom as an unchecked {@link ProviderException}. It goes through
         * {@link #handlePKCS11Exception} like any other HSM error, so the session isn't reused and
         * {@code hsmRestartCount} is bumped where needed.
         *
         * @param length Number of bytes to generate
         * @return Random bytes; the caller zeroizes them once they're no longer needed
         */
        byte[] generateRandom(int length) {
            SecureRandom random = getRandomNumberGenerator();
            byte[] bytes = new byte[length];
            try {
                random.nextBytes(bytes);
            } catch (ProviderException e) {
                handlePKCS11Exception(e, "Failed to generate random bytes with HSM");
            }
            return bytes;
        }

        /**
         * @return the token's random number generator, or the JVM's {@link SecureRandom} if the token has none.
         * SunPKCS11 only offers a {@code PKCS11} SecureRandom when the token reports a random number generator.
         */
        private SecureRandom getRandomNumberGenerator() {
            try {
                return SecureRandom.getInstance("PKCS11", provider);
            } catch (NoSuchAlgorithmException e) {
                logger.debug("HSM token has no random number generator, using the JVM's SecureRandom");
                return SECURE_RANDOM;
            }
        }

        /**
         * Wraps (encrypts) a plaintext DEK using a KEK stored in the HSM.
         *
         * <p>Blob format by algorithm:
         * <ul>
         *   <li>{@code AES/GCM/NoPadding}: [IV (12 bytes)][ciphertext][tag (16 bytes)]</li>
         *   <li>{@code AES/KWP/NoPadding}: [wrapped key] (no IV)</li>
         *   <li>{@code AES/CBC/PKCS5Padding}: [IV (16 bytes)][ciphertext] (legacy, unauthenticated)</li>
         * </ul>
         *
         * <p>Security: The plaintext DEK should be zeroized by the caller after wrapping.
         *
         * @param plainDek  Plaintext DEK to wrap (will be encrypted)
         * @param kekLabel  Label of the KEK stored in the HSM
         * @param algorithm Wrap algorithm, one of {@link #ALG_GCM}, {@link #ALG_KWP} or {@link #ALG_CBC}
         * @return Wrapped key blob
         * @throws KMSException with appropriate ErrorType:
         *                      <ul>
         *                        <li>{@code INVALID_PARAMETER} if plainDek is null or empty, or the algorithm is unsupported</li>
         *                        <li>{@code KEK_NOT_FOUND} if KEK with label doesn't exist or is not accessible</li>
         *                        <li>{@code WRAP_UNWRAP_FAILED} if wrapping operation fails</li>
         *                      </ul>
         */
        byte[] wrapKey(byte[] plainDek, String kekLabel, String algorithm) throws KMSException {
            if (plainDek == null || plainDek.length == 0) {
                throw KMSException.invalidParameter("Plain DEK cannot be null or empty");
            }
            int ivLength = ivLength(algorithm);

            SecretKey kek = getKekFromKeyStore(kekLabel);
            try {
                byte[] iv = new byte[ivLength];
                SECURE_RANDOM.nextBytes(iv);

                Cipher cipher = Cipher.getInstance(algorithm, provider);
                initCipher(cipher, Cipher.ENCRYPT_MODE, kek, algorithm, iv);
                byte[] ciphertext = cipher.doFinal(plainDek);

                byte[] result = new byte[ivLength + ciphertext.length];
                System.arraycopy(iv, 0, result, 0, ivLength);
                System.arraycopy(ciphertext, 0, result, ivLength, ciphertext.length);

                logger.debug("Wrapped key with KEK '{}' using {}", kekLabel, algorithm);
                return result;
            } catch (IllegalBlockSizeException | BadPaddingException | InvalidKeyException e) {
                handlePKCS11Exception(e, "Invalid key or data for wrapping");
            } catch (NoSuchAlgorithmException | NoSuchPaddingException e) {
                handlePKCS11Exception(e, algorithm + " not supported by HSM");
            } catch (InvalidAlgorithmParameterException e) {
                handlePKCS11Exception(e, "Invalid parameters for " + algorithm);
            } catch (Exception e) {
                handlePKCS11Exception(e, "Failed to wrap key with HSM");
            }
            return null;
        }

        /**
         * Whether the HSM rejected the encrypted data (CKR_ENCRYPTED_DATA_INVALID or CKR_ENCRYPTED_DATA_LEN_RANGE).
         * An HSM that removes the padding itself (CKM_AES_CBC_PAD) reports bad padding this way.
         */
        private static boolean isEncryptedDataError(ProviderException e) {
            String message = e.getMessage() + " " + (e.getCause() != null ? e.getCause().getMessage() : "");
            return message.contains("CKR_ENCRYPTED_DATA_INVALID") || message.contains("CKR_ENCRYPTED_DATA_LEN_RANGE");
        }

        /**
         * The error for an unwrap that failed on the padding, the authentication tag or the block size. Every such
         * failure is reported the same way and without its cause, so the outcome of unwrapping a modified blob can't
         * be used as a padding oracle (through the API error, an event or the log).
         */
        private static KMSException unwrapFailedWithoutDetails() {
            return KMSException.wrapUnwrapFailed("Failed to unwrap key");
        }

        /**
         * Rejects a blob too short to hold the IV and at least one AES block. The GCM tag and the smallest KWP output
         * are one block each.
         */
        private static void checkWrappedBlobLength(byte[] wrappedBlob, int ivLength) throws KMSException {
            int minLength = ivLength + AES_BLOCK_LENGTH;
            if (wrappedBlob.length < minLength) {
                throw KMSException.invalidParameter("Wrapped blob too short: expected at least " + minLength + " bytes");
            }
        }

        private static int ivLength(String algorithm) throws KMSException {
            if (ALG_GCM.equals(algorithm)) {
                return GCM_IV_LENGTH;
            }
            if (ALG_CBC.equals(algorithm)) {
                return AES_BLOCK_LENGTH;
            }
            if (ALG_KWP.equals(algorithm)) {
                return 0;
            }
            throw KMSException.invalidParameter("Unsupported wrap algorithm: " + algorithm);
        }

        private static void initCipher(Cipher cipher, int mode, SecretKey kek, String algorithm, byte[] iv)
                throws InvalidKeyException, InvalidAlgorithmParameterException {
            if (ALG_GCM.equals(algorithm)) {
                cipher.init(mode, kek, new GCMParameterSpec(GCM_TAG_BITS, iv));
            } else if (ALG_CBC.equals(algorithm)) {
                cipher.init(mode, kek, new IvParameterSpec(iv));
            } else {
                cipher.init(mode, kek);
            }
        }

        /**
         * Looks up a key by its label. SunPKCS11 caches the labels of the token's keys when the KeyStore is loaded,
         * so a key created later through another session (e.g. by another management server) isn't found. On a miss
         * the labels are therefore reloaded once.
         *
         * @return the key, or null if the token has no key with the label
         */
        private Key findKey(String label) throws KMSException, KeyStoreException, NoSuchAlgorithmException,
                UnrecoverableKeyException {
            Key key = keyStore.getKey(label, null);
            if (key != null) {
                return key;
            }
            reloadKeyLabels();
            return keyStore.getKey(label, null);
        }

        /**
         * Reloads the labels of the token's keys into the KeyStore. The token is already logged in, so no PIN is
         * needed.
         */
        private void reloadKeyLabels() throws KMSException, NoSuchAlgorithmException {
            try {
                keyStore.load(null, null);
            } catch (IOException | CertificateException e) {
                handlePKCS11Exception(e, "Failed to reload the keys of the HSM");
            }
        }

        /**
         * Retrieves a KEK (Key Encryption Key) from the HSM KeyStore.
         *
         * @param kekLabel Label of the KEK to retrieve
         * @return SecretKey representing the KEK
         * @throws KMSException if KEK is not found or not accessible
         */
        private SecretKey getKekFromKeyStore(String kekLabel) throws KMSException {
            try {
                Key key = findKey(kekLabel);
                if (key == null) {
                    throw KMSException.kekNotFound("KEK with label '" + kekLabel + "' not found in HSM");
                }
                if (!(key instanceof SecretKey)) {
                    throw KMSException.kekNotFound("Key with label '" + kekLabel + "' is not a secret key");
                }
                return (SecretKey) key;
            } catch (UnrecoverableKeyException e) {
                throw KMSException.kekNotFound("KEK with label '" + kekLabel + "' is not accessible");
            } catch (NoSuchAlgorithmException e) {
                handlePKCS11Exception(e, "Algorithm not supported");
            } catch (KeyStoreException e) {
                handlePKCS11Exception(e, "Failed to retrieve KEK from HSM");
            } catch (ProviderException e) {
                // KeyStore.getKey() wraps PKCS#11 errors (e.g. CKR_CRYPTOKI_NOT_INITIALIZED after
                // an HSM restart) in ProviderException, an unchecked RuntimeException. Route it
                // through handlePKCS11Exception so hsmRestartCount is bumped and the caller retries.
                handlePKCS11Exception(e, "Failed to retrieve KEK from HSM");
            }
            return null;
        }

        /**
         * Unwraps (decrypts) a wrapped DEK using a KEK stored in the HSM.
         *
         * <p>
         * The blob is decrypted with the algorithm it was wrapped with; see
         * {@link #wrapKey(byte[], String, String)} for the format of each algorithm.
         *
         * <p>
         * Security: The returned plaintext DEK must be zeroized by the caller after
         * use.
         *
         * @param wrappedBlob Wrapped DEK blob
         * @param kekLabel    Label of the KEK stored in the HSM
         * @param algorithm   Algorithm the blob was wrapped with
         * @return Plaintext DEK
         * @throws KMSException with appropriate ErrorType:
         *                      <ul>
         *                      <li>{@code INVALID_PARAMETER} if wrappedBlob is null,
         *                      empty, or too short, or the algorithm is unsupported</li>
         *                      <li>{@code KEK_NOT_FOUND} if KEK with label doesn't
         *                      exist or is not accessible</li>
         *                      <li>{@code WRAP_UNWRAP_FAILED} if unwrapping fails</li>
         *                      </ul>
         */
        byte[] unwrapKey(byte[] wrappedBlob, String kekLabel, String algorithm) throws KMSException {
            if (wrappedBlob == null || wrappedBlob.length == 0) {
                throw KMSException.invalidParameter("Wrapped blob cannot be null or empty");
            }
            int ivLength = ivLength(algorithm);
            checkWrappedBlobLength(wrappedBlob, ivLength);

            SecretKey kek = getKekFromKeyStore(kekLabel);
            try {
                byte[] iv = Arrays.copyOfRange(wrappedBlob, 0, ivLength);
                byte[] ciphertext = Arrays.copyOfRange(wrappedBlob, ivLength, wrappedBlob.length);

                Cipher cipher = Cipher.getInstance(algorithm, provider);
                initCipher(cipher, Cipher.DECRYPT_MODE, kek, algorithm, iv);
                byte[] plainDek = cipher.doFinal(ciphertext);

                logger.debug("Unwrapped key with KEK '{}' using {}", kekLabel, algorithm);
                return plainDek;
            } catch (BadPaddingException | IllegalBlockSizeException e) {
                throw unwrapFailedWithoutDetails();
            } catch (ProviderException e) {
                if (isEncryptedDataError(e)) {
                    throw unwrapFailedWithoutDetails();
                }
                handlePKCS11Exception(e, "Failed to unwrap key with HSM");
            } catch (InvalidKeyException e) {
                handlePKCS11Exception(e, "Invalid key for unwrapping");
            } catch (NoSuchAlgorithmException | NoSuchPaddingException e) {
                handlePKCS11Exception(e, algorithm + " not supported by HSM");
            } catch (InvalidAlgorithmParameterException e) {
                handlePKCS11Exception(e, "Invalid parameters for " + algorithm);
            } catch (Exception e) {
                handlePKCS11Exception(e, "Failed to unwrap key with HSM");
            }
            return null;
        }

        /**
         * Deletes a key from the HSM.
         *
         * <p><strong>Warning:</strong> Deleting a KEK makes all DEKs wrapped with that KEK
         * permanently unrecoverable. This operation should be used with extreme caution.
         *
         * @param label Label of the key to delete
         * @throws KMSException with appropriate ErrorType:
         *                      <ul>
         *                        <li>{@code KEK_NOT_FOUND} if key with label doesn't exist</li>
         *                        <li>{@code KEK_OPERATION_FAILED} if deletion fails (e.g., key is in use)</li>
         *                      </ul>
         */
        void deleteKey(String label) throws KMSException {
            try {
                if (findKey(label) == null) {
                    throw KMSException.kekNotFound("Key with label '" + label + "' not found in HSM");
                }

                keyStore.deleteEntry(label);

                logger.debug("Deleted key '{}' from HSM", label);
            } catch (KeyStoreException e) {
                String errorMsg = e.getMessage();
                if (errorMsg != null && errorMsg.contains("not found")) {
                    throw KMSException.kekNotFound("Key with label '" + label + "' not found in HSM");
                } else if (errorMsg != null && errorMsg.contains("in use")) {
                    throw KMSException.kekOperationFailed(
                            "Key with label '" + label + "' is in use and cannot be deleted");
                } else {
                    handlePKCS11Exception(e, "Failed to delete key from HSM");
                }
            } catch (KMSException e) {
                throw e;
            } catch (Exception e) {
                handlePKCS11Exception(e, "Failed to delete key from HSM");
            }
        }

        /**
         * Checks if a key with the given label exists and is accessible in the HSM.
         *
         * @param label Label of the key to check
         * @return true if key exists and is accessible, false otherwise
         * @throws KMSException only for unexpected errors (KeyStoreException, etc.)
         *                      Returns false for expected cases (key not found, unrecoverable key)
         */
        boolean checkKeyExists(String label) throws KMSException {
            try {
                Key key = findKey(label);
                return key != null;
            } catch (KeyStoreException e) {
                logger.debug("KeyStore error while checking key existence: {}", e.getMessage());
                return false;
            } catch (UnrecoverableKeyException e) {
                // Key exists but is not accessible (might be a different key type)
                logger.debug("Key '{}' exists but is not accessible: {}", label, e.getMessage());
                return false;
            } catch (NoSuchAlgorithmException e) {
                logger.debug("Algorithm error while checking key existence: {}", e.getMessage());
                return false;
            } catch (Exception e) {
                logger.debug("Unexpected error while checking key existence: {}", e.getMessage());
                return false;
            }
        }
    }
}
