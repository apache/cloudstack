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
package com.cloud.upgrade.dao;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import com.cloud.upgrade.NetworkRateBackfill;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.cloud.utils.exception.CloudRuntimeException;

public class Upgrade42300to2400 extends DbUpgradeAbstractImpl implements DbUpgrade, DbUpgradeSystemVmTemplate {

    /**
     * A removed KMS wrapped key that a volume (not expunged) or a snapshot (not destroyed) still needs.
     */
    private static final String REMOVED_KMS_WRAPPED_KEY_IN_USE = "w.removed IS NOT NULL AND ("
            + "EXISTS (SELECT 1 FROM `cloud`.`volumes` v WHERE v.kms_wrapped_key_id = w.id"
            + " AND v.removed IS NULL AND v.state <> 'Expunged')"
            + " OR EXISTS (SELECT 1 FROM `cloud`.`snapshots` s JOIN `cloud`.`volumes` v ON v.id = s.volume_id"
            + " WHERE v.kms_wrapped_key_id = w.id AND s.removed IS NULL AND s.status <> 'Destroyed'))";
    /**
     * The KMS key, the KEK the key was wrapped with and the HSM profile of that KEK still exist. Deleting a KMS key
     * deletes its KEKs but leaves its version rows as they are. Deleting an HSM profile doesn't count removed keys,
     * so the profile may be gone while a removed key still refers to it, e.g. the profile a KMS key was rotated away
     * from.
     */
    private static final String KEK_VERSION_USABLE = "EXISTS (SELECT 1 FROM `cloud`.`kms_kek_versions` k"
            + " JOIN `cloud`.`kms_keys` kk ON kk.id = k.kms_key_id"
            + " JOIN `cloud`.`kms_hsm_profiles` p ON p.id = k.hsm_profile_id"
            + " WHERE k.id = w.kek_version_id AND k.removed IS NULL AND k.status <> 'Archived' AND kk.removed IS NULL"
            + " AND p.removed IS NULL)";

    @Override
    public String[] getUpgradableVersionRange() {
        return new String[]{"4.23.0.0", "24.0.0"};
    }

    @Override
    public String getUpgradedVersion() {
        return "24.0.0";
    }

    @Override
    public InputStream[] getPrepareScripts() {
        final String scriptFile = "META-INF/db/schema-42300to2400.sql";
        final InputStream script = Thread.currentThread().getContextClassLoader().getResourceAsStream(scriptFile);
        if (script == null) {
            throw new CloudRuntimeException("Unable to find " + scriptFile);
        }
        return new InputStream[]{script};
    }

    @Override
    public void performDataMigration(Connection conn) {
        addIndexes(conn);
        dropOldIndexes(conn);
        new NetworkRateBackfill(conn).backfillNetworkRates();
        encryptBgpPeerPasswords(conn);
        restoreKmsWrappedKeysStillInUse(conn);
        encryptUserData(conn, "user_vm",
                "SELECT `id`, `user_data` FROM `cloud`.`user_vm` WHERE `user_data` IS NOT NULL",
                "UPDATE `cloud`.`user_vm` SET `user_data` = ? WHERE `id` = ?");
        encryptUserData(conn, "user_data",
                "SELECT `id`, `user_data` FROM `cloud`.`user_data` WHERE `user_data` IS NOT NULL",
                "UPDATE `cloud`.`user_data` SET `user_data` = ? WHERE `id` = ?");
        encryptUserData(conn, "autoscale_vmprofiles",
                "SELECT `id`, `user_data` FROM `cloud`.`autoscale_vmprofiles` WHERE `user_data` IS NOT NULL",
                "UPDATE `cloud`.`autoscale_vmprofiles` SET `user_data` = ? WHERE `id` = ?");
    }

    private void addIndexes(Connection conn) {
        DbUpgradeUtils.addIndexWithNameIfNeeded(conn, "event", "i_event__archived__created",
                "archived", "created");
        DbUpgradeUtils.addIndexWithNameIfNeeded(conn, "event", "i_event__account_id__archived__created",
                "account_id", "archived", "created");
        DbUpgradeUtils.addIndexWithNameIfNeeded(conn, "event", "i_event__domain_id__archived__created",
                "domain_id", "archived", "created");
        DbUpgradeUtils.addIndexWithNameIfNeeded(conn, "event", "i_event__resource_type__resource_id__archived__created",
                "resource_type", "resource_id", "archived", "created");
    }

    private void dropOldIndexes(Connection conn) {
        if (DbUpgradeUtils.indexExists(conn, "event", "i_event__archived__created")) {
            DbUpgradeUtils.dropIndexIfExists(conn, "event", "archived");
        }
        if (DbUpgradeUtils.indexExists(conn, "event", "i_event__account_id__archived__created")) {
            DbUpgradeUtils.dropIndexIfExists(conn, "event", "i_event__account_id");
        }
        if (DbUpgradeUtils.indexExists(conn, "event", "i_event__resource_type__resource_id__archived__created")) {
            DbUpgradeUtils.dropIndexIfExists(conn, "event", "i_event__resource_type__resource_id");
        }
    }

    protected void encryptBgpPeerPasswords(Connection conn) {
        try (
                PreparedStatement selectStatement = conn.prepareStatement("SELECT id, password FROM `cloud`.`bgp_peers` WHERE password IS NOT NULL");
                ResultSet resultSet = selectStatement.executeQuery();
            ) {
            while (resultSet.next()) {
                long id = resultSet.getLong(1);
                String password = resultSet.getString(2);
                try {
                    password = DBEncryptionUtil.decrypt(password);
                } catch (CloudRuntimeException ignored) {
                    logger.debug("The password of BGP peer id={} is not encrypted, encrypting it.", id);
                }
                try (PreparedStatement updateStatement = conn.prepareStatement("UPDATE `cloud`.`bgp_peers` SET password = ? WHERE id = ?")) {
                    updateStatement.setString(1, DBEncryptionUtil.encrypt(password));
                    updateStatement.setLong(2, id);
                    updateStatement.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new CloudRuntimeException("Unable to encrypt the password column of bgp_peers", e);
        }
        logger.debug("Done encrypting the password column of bgp_peers");
    }

    /**
     * Removing a volume used to remove its KMS wrapped key too, even when the key was still needed by the volume it
     * was migrated to or by snapshots of the volume. Restores such keys while the KEK they were wrapped with still
     * exists, and logs the ones that can't be recovered anymore.
     */
    private void restoreKmsWrappedKeysStillInUse(Connection conn) {
        String lostKeysQuery = "SELECT w.uuid, v.uuid FROM `cloud`.`kms_wrapped_key` w"
                + " JOIN `cloud`.`volumes` v ON v.kms_wrapped_key_id = w.id"
                + " WHERE " + REMOVED_KMS_WRAPPED_KEY_IN_USE + " AND NOT " + KEK_VERSION_USABLE;
        try (PreparedStatement pstmt = conn.prepareStatement(lostKeysQuery); ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                logger.warn("KMS wrapped key [{}] of volume [{}] was removed while still in use and the KEK it was "
                        + "wrapped with is gone; the volume and its snapshots can't be decrypted anymore",
                        rs.getString(1), rs.getString(2));
            }
        } catch (SQLException e) {
            throw new CloudRuntimeException("Unable to look up KMS wrapped keys that were removed while still in use", e);
        }

        String restoreQuery = "UPDATE `cloud`.`kms_wrapped_key` w SET w.removed = NULL"
                + " WHERE " + REMOVED_KMS_WRAPPED_KEY_IN_USE + " AND " + KEK_VERSION_USABLE;
        try (PreparedStatement pstmt = conn.prepareStatement(restoreQuery)) {
            int restored = pstmt.executeUpdate();
            if (restored > 0) {
                logger.info("Restored {} KMS wrapped key(s) that were removed while still in use", restored);
            }
        } catch (SQLException e) {
            throw new CloudRuntimeException("Unable to restore KMS wrapped keys that were removed while still in use", e);
        }
    }

    private void encryptUserData(Connection conn, String table, String selectSql, String updateSql) {
        try (PreparedStatement selectStatement = conn.prepareStatement(selectSql);
             ResultSet resultSet = selectStatement.executeQuery();
             PreparedStatement updateStatement = conn.prepareStatement(updateSql)) {
            while (resultSet.next()) {
                updateStatement.setString(1, DBEncryptionUtil.encrypt(resultSet.getString(2)));
                updateStatement.setLong(2, resultSet.getLong(1));
                updateStatement.addBatch();
            }
            updateStatement.executeBatch();
        } catch (SQLException e) {
            throw new CloudRuntimeException(String.format("Failed to encrypt user_data in table %s", table), e);
        }
        logger.debug("Encrypted user_data in table {}", table);
    }
}
