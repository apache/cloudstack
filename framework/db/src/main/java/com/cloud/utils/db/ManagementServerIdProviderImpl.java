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

package com.cloud.utils.db;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Optional;

import org.apache.cloudstack.utils.identity.ManagementServerIdProvider;

import com.cloud.utils.exception.CloudRuntimeException;

// Finds the last ID used by this management server before the ID file existed
public class ManagementServerIdProviderImpl implements ManagementServerIdProvider {
    static final String FIND_EXISTING_ID = "SELECT msid, last_update FROM mshost "
            + "WHERE service_ip = ? AND removed IS NULL ORDER BY last_update DESC, msid ASC LIMIT 2";

    @Override
    public OptionalLong findExistingId() {
        // Use the same IP setting and default as the cluster manager
        String serviceIp = getServiceIp();
        try (TransactionLegacy transaction = TransactionLegacy.open("RecoverManagementServerId");
                PreparedStatement statement = transaction.prepareStatement(FIND_EXISTING_ID)) {
            statement.setString(1, serviceIp);
            try (ResultSet records = statement.executeQuery()) {
                return selectId(records);
            }
        } catch (SQLException e) {
            // A broken database connection must not make us save a new ID
            throw new CloudRuntimeException("Unable to recover the management server ID for " + serviceIp, e);
        }
    }

    @Override
    public String getServiceIp() {
        return DbProperties.getDbProperties().getProperty("cluster.node.IP", "127.0.0.1").trim();
    }

    @Override
    public Optional<String> findServiceIp(long id) {
        // Read only so a rejected clone cannot change the original server record
        try (TransactionLegacy transaction = TransactionLegacy.open("CheckManagementServerIdentity");
                PreparedStatement statement = transaction.prepareStatement("SELECT service_ip FROM mshost WHERE msid = ?")) {
            statement.setLong(1, id);
            try (ResultSet records = statement.executeQuery()) {
                return records.next() ? Optional.of(records.getString("service_ip").trim()) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new CloudRuntimeException("Unable to check the recorded IP for management server ID " + id, e);
        }
    }

    static OptionalLong selectId(ResultSet records) throws SQLException {
        if (!records.next()) {
            return OptionalLong.empty();
        }
        long msid = records.getLong("msid");
        Timestamp lastUpdate = records.getTimestamp("last_update");
        // The query puts the most recently used ID first
        // If two IDs are equally recent, ask the admin to choose instead of guessing
        if (records.next() && records.getLong("msid") != msid
                && Objects.equals(lastUpdate, records.getTimestamp("last_update"))) {
            throw new CloudRuntimeException("Multiple management server IDs have the same latest last_update; "
                    + "set management.server.id to the intended msid from mshost");
        }
        return OptionalLong.of(msid);
    }
}
