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
