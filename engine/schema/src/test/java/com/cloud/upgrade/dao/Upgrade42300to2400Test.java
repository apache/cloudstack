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

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.upgrade.NetworkRateBackfill;
import com.cloud.utils.crypt.DBEncryptionUtil;
import com.cloud.utils.exception.CloudRuntimeException;

public class Upgrade42300to2400Test {

    private final Upgrade42300to2400 upgrade = new Upgrade42300to2400();

    @Test
    public void upgradesFrom4230To2400() {
        Assert.assertArrayEquals(new String[]{"4.23.0.0", "24.0.0"}, upgrade.getUpgradableVersionRange());
        Assert.assertEquals("24.0.0", upgrade.getUpgradedVersion());
    }

    @Test
    public void prepareScriptIsFound() throws IOException {
        final InputStream[] scripts = upgrade.getPrepareScripts();

        Assert.assertEquals(1, scripts.length);
        Assert.assertNotNull(scripts[0]);
        scripts[0].close();
    }

    @Test(expected = CloudRuntimeException.class)
    public void prepareScriptMissingFails() {
        final ClassLoader original = Thread.currentThread().getContextClassLoader();
        // a loader that has no parent can't see the script
        Thread.currentThread().setContextClassLoader(new ClassLoader(null) { });
        try {
            upgrade.getPrepareScripts();
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @Test
    public void dataMigrationBackfillsNetworkRatesOnTheUpgradeConnection() throws SQLException {
        final Connection conn = mockConnection(Mockito.mock(PreparedStatement.class));

        final List<Object> constructorArgs = new ArrayList<>();
        try (MockedStatic<DbUpgradeUtils> ignored = Mockito.mockStatic(DbUpgradeUtils.class);
             MockedConstruction<NetworkRateBackfill> backfills = Mockito.mockConstruction(NetworkRateBackfill.class,
                (mock, context) -> constructorArgs.addAll(context.arguments()))) {
            upgrade.performDataMigration(conn);

            Assert.assertEquals(1, backfills.constructed().size());
            Assert.assertEquals(List.of(conn), constructorArgs);
            Mockito.verify(backfills.constructed().get(0)).backfillNetworkRates();
        }
    }

    private PreparedStatement mockBgpPeerRow(Connection conn, String storedPassword) throws SQLException {
        final PreparedStatement statement = Mockito.mock(PreparedStatement.class);
        final ResultSet resultSet = Mockito.mock(ResultSet.class);
        Mockito.when(conn.prepareStatement(Mockito.anyString())).thenReturn(statement);
        Mockito.when(statement.executeQuery()).thenReturn(resultSet);
        Mockito.when(resultSet.next()).thenReturn(true, false);
        Mockito.when(resultSet.getString(2)).thenReturn(storedPassword);
        return statement;
    }

    @Test
    public void bgpPeerPlainTextPasswordIsEncrypted() throws SQLException {
        final Connection conn = Mockito.mock(Connection.class);
        final PreparedStatement statement = mockBgpPeerRow(conn, "peer-secret");
        try (MockedStatic<DBEncryptionUtil> crypt = Mockito.mockStatic(DBEncryptionUtil.class)) {
            crypt.when(() -> DBEncryptionUtil.decrypt("peer-secret")).thenThrow(new CloudRuntimeException("not encrypted"));
            crypt.when(() -> DBEncryptionUtil.encrypt("peer-secret")).thenReturn("encrypted");
            upgrade.encryptBgpPeerPasswords(conn);
        }
        Mockito.verify(statement).setString(1, "encrypted");
    }

    @Test
    public void bgpPeerPasswordAlreadyEncryptedIsNotEncryptedTwice() throws SQLException {
        final Connection conn = Mockito.mock(Connection.class);
        final PreparedStatement statement = mockBgpPeerRow(conn, "encrypted");
        try (MockedStatic<DBEncryptionUtil> crypt = Mockito.mockStatic(DBEncryptionUtil.class)) {
            crypt.when(() -> DBEncryptionUtil.decrypt("encrypted")).thenReturn("peer-secret");
            crypt.when(() -> DBEncryptionUtil.encrypt("peer-secret")).thenReturn("re-encrypted");
            upgrade.encryptBgpPeerPasswords(conn);
        }
        Mockito.verify(statement).setString(1, "re-encrypted");
    }

    /**
     * KMS wrapped keys that were removed while a volume or snapshot still needed them are restored.
     */
    @Test
    public void dataMigrationRestoresKmsWrappedKeysStillInUse() throws SQLException {
        final PreparedStatement statement = Mockito.mock(PreparedStatement.class);
        final Connection conn = mockConnection(statement);

        try (MockedStatic<DbUpgradeUtils> ignored = Mockito.mockStatic(DbUpgradeUtils.class);
             MockedConstruction<NetworkRateBackfill> ignoredBackfills = Mockito.mockConstruction(NetworkRateBackfill.class)) {
            upgrade.performDataMigration(conn);
        }

        Mockito.verify(conn).prepareStatement(Mockito.startsWith("UPDATE `cloud`.`kms_wrapped_key` w SET w.removed = NULL"));
        Mockito.verify(statement).executeUpdate();
    }

    /**
     * A key whose KEK is in a deleted HSM profile can't be unwrapped anymore, so it isn't restored.
     */
    @Test
    public void dataMigrationRestoresOnlyKeysWhoseHsmProfileExists() throws SQLException {
        final Connection conn = mockConnection(Mockito.mock(PreparedStatement.class));

        try (MockedStatic<DbUpgradeUtils> ignored = Mockito.mockStatic(DbUpgradeUtils.class);
             MockedConstruction<NetworkRateBackfill> ignoredBackfills = Mockito.mockConstruction(NetworkRateBackfill.class)) {
            upgrade.performDataMigration(conn);
        }

        Mockito.verify(conn).prepareStatement(Mockito.argThat((String sql) ->
                sql.startsWith("UPDATE `cloud`.`kms_wrapped_key` w SET w.removed = NULL")
                        && sql.contains("JOIN `cloud`.`kms_hsm_profiles` p ON p.id = k.hsm_profile_id")
                        && sql.contains("AND p.removed IS NULL")));
    }

    @Test
    public void dataMigrationEncryptsUserDataInAllTables() throws SQLException {
        final PreparedStatement select = Mockito.mock(PreparedStatement.class);
        final PreparedStatement update = Mockito.mock(PreparedStatement.class);
        final ResultSet rows = Mockito.mock(ResultSet.class);
        final Connection conn = mockConnection(Mockito.mock(PreparedStatement.class));
        Mockito.when(conn.prepareStatement(Mockito.startsWith("SELECT `id`, `user_data`"))).thenReturn(select);
        Mockito.when(conn.prepareStatement(Mockito.matches("UPDATE `cloud`\\.`(user_vm|user_data|autoscale_vmprofiles)` .*"))).thenReturn(update);
        Mockito.when(select.executeQuery()).thenReturn(rows);
        Mockito.when(rows.next()).thenReturn(true, false);
        Mockito.when(rows.getLong(1)).thenReturn(42L);
        Mockito.when(rows.getString(2)).thenReturn("plain");

        try (MockedStatic<DbUpgradeUtils> ignored = Mockito.mockStatic(DbUpgradeUtils.class);
             MockedConstruction<NetworkRateBackfill> ignoredBackfill = Mockito.mockConstruction(NetworkRateBackfill.class);
             MockedStatic<DBEncryptionUtil> encryption = Mockito.mockStatic(DBEncryptionUtil.class)) {
            encryption.when(() -> DBEncryptionUtil.encrypt("plain")).thenReturn("cipher");

            upgrade.performDataMigration(conn);
        }

        for (String table : List.of("user_vm", "user_data", "autoscale_vmprofiles")) {
            Mockito.verify(conn).prepareStatement(Mockito.contains("UPDATE `cloud`.`" + table + "`"));
        }
        Mockito.verify(update, Mockito.times(1)).setString(1, "cipher");
        Mockito.verify(update, Mockito.times(1)).setLong(2, 42L);
        Mockito.verify(update, Mockito.times(3)).executeBatch();
    }

    @Test(expected = CloudRuntimeException.class)
    public void dataMigrationFailsWhenUserDataCannotBeRead() throws SQLException {
        final Connection conn = mockConnection(Mockito.mock(PreparedStatement.class));
        Mockito.when(conn.prepareStatement(Mockito.startsWith("SELECT `id`, `user_data`"))).thenThrow(new SQLException("boom"));

        try (MockedStatic<DbUpgradeUtils> ignored = Mockito.mockStatic(DbUpgradeUtils.class);
             MockedConstruction<NetworkRateBackfill> ignoredBackfill = Mockito.mockConstruction(NetworkRateBackfill.class)) {
            upgrade.performDataMigration(conn);
        }
    }

    /**
     * A connection whose statements are all the given one, which finds no rows.
     */
    private Connection mockConnection(PreparedStatement statement) throws SQLException {
        Mockito.when(statement.executeQuery()).thenReturn(Mockito.mock(ResultSet.class));
        final Connection conn = Mockito.mock(Connection.class);
        Mockito.when(conn.prepareStatement(Mockito.anyString())).thenReturn(statement);
        return conn;
    }
}
