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
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import com.cloud.upgrade.NetworkRateBackfill;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.cloud.utils.exception.CloudRuntimeException;

public class Upgrade42300to2400 extends DbUpgradeAbstractImpl implements DbUpgrade, DbUpgradeSystemVmTemplate {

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
        encryptUserDataDetails(conn, "user_vm");
        encryptUserDataDetails(conn, "autoscale_vmprofiles");
    }

    /**
     * Userdata details may carry secrets (passwords, tokens) and are now stored encrypted.
     */
    private void encryptUserDataDetails(Connection conn, String table) {
        logger.debug("Encrypting user_data_details of table {}", table);
        String selectSql = String.format("SELECT id, user_data_details FROM `cloud`.`%s` WHERE user_data_details IS NOT NULL", table);
        String updateSql = String.format("UPDATE `cloud`.`%s` SET user_data_details = ? WHERE id = ?", table);
        try (PreparedStatement select = conn.prepareStatement(selectSql);
             PreparedStatement update = conn.prepareStatement(updateSql);
             ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                update.setBytes(1, DBEncryptionUtil.encrypt(rs.getString(2)).getBytes(StandardCharsets.UTF_8));
                update.setLong(2, rs.getLong(1));
                update.executeUpdate();
            }
        } catch (SQLException e) {
            throw new CloudRuntimeException(String.format("Unable to encrypt user_data_details of table %s", table), e);
        }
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
}
