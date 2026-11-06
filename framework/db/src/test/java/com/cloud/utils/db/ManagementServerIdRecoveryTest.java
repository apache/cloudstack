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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Properties;
import java.util.ServiceLoader;

import org.junit.Test;
import org.mockito.MockedStatic;

import org.apache.cloudstack.utils.identity.ManagementServerIdProvider;

import com.cloud.utils.exception.CloudRuntimeException;

public class ManagementServerIdRecoveryTest {
    private final ResultSet records = mock(ResultSet.class);

    // A new server has no old ID to recover
    @Test
    public void noMatchingRecordsReturnsEmpty() throws SQLException {
        assertFalse(ManagementServerIdProviderImpl.selectId(records).isPresent());
    }

    // Keep the old ID even when it has no saved update time
    @Test
    public void singleRecordReturnsMsid() throws SQLException {
        when(records.next()).thenReturn(true, false);
        when(records.getLong("msid")).thenReturn(111L);
        assertEquals(111L, ManagementServerIdProviderImpl.selectId(records).getAsLong());
    }

    // Reuse the newest ID when older copies of this server exist
    @Test
    public void newestRecordWins() throws SQLException {
        when(records.next()).thenReturn(true, true);
        when(records.getLong("msid")).thenReturn(222L, 111L);
        when(records.getTimestamp("last_update")).thenReturn(new Timestamp(2000), new Timestamp(1000));
        assertEquals(222L, ManagementServerIdProviderImpl.selectId(records).getAsLong());
    }

    // An old record with no update time does not beat a dated record
    @Test
    public void datedRecordWinsOverUnknownTime() throws SQLException {
        when(records.next()).thenReturn(true, true);
        when(records.getLong("msid")).thenReturn(222L, 111L);
        when(records.getTimestamp("last_update")).thenReturn(new Timestamp(2000), null);
        assertEquals(222L, ManagementServerIdProviderImpl.selectId(records).getAsLong());
    }

    // Do not guess when different IDs have the same latest update time
    @Test
    public void rejectsTiedLatestTimes() throws SQLException {
        when(records.next()).thenReturn(true, true);
        when(records.getLong("msid")).thenReturn(111L, 222L);
        when(records.getTimestamp("last_update")).thenReturn(new Timestamp(2000));
        assertThrows(CloudRuntimeException.class, () -> ManagementServerIdProviderImpl.selectId(records));
    }

    // Missing update times cannot tell us which of two IDs was used last
    @Test
    public void rejectsMultipleUnknownTimes() throws SQLException {
        when(records.next()).thenReturn(true, true);
        when(records.getLong("msid")).thenReturn(111L, 222L);
        assertThrows(CloudRuntimeException.class, () -> ManagementServerIdProviderImpl.selectId(records));
    }

    // Look up the configured server IP and exclude removed records in the query
    @Test
    public void queriesConfiguredIpUsingLatestNonRemovedRecords() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("cluster.node.IP", " 192.0.2.10 ");
        checkLookup(properties, "192.0.2.10", false);
    }

    // Keep the same default IP as the existing cluster manager
    @Test
    public void usesDefaultIpWhenNotConfigured() throws SQLException {
        checkLookup(new Properties(), "127.0.0.1", false);
    }

    // Database failures must stop recovery instead of pretending this is a new server
    @Test
    public void reportsDatabaseFailure() throws SQLException {
        checkLookup(new Properties(), "127.0.0.1", true);
    }

    private void checkLookup(Properties properties, String expectedIp, boolean fail) throws SQLException {
        TransactionLegacy transaction = mock(TransactionLegacy.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        try (MockedStatic<DbProperties> db = mockStatic(DbProperties.class);
                MockedStatic<TransactionLegacy> transactions = mockStatic(TransactionLegacy.class)) {
            db.when(DbProperties::getDbProperties).thenReturn(properties);
            transactions.when(() -> TransactionLegacy.open("RecoverManagementServerId")).thenReturn(transaction);
            when(transaction.prepareStatement(ManagementServerIdProviderImpl.FIND_EXISTING_ID)).thenReturn(statement);
            if (fail) {
                when(statement.executeQuery()).thenThrow(new SQLException("Unavailable"));
                assertThrows(CloudRuntimeException.class, () -> new ManagementServerIdProviderImpl().findExistingId());
            } else {
                when(statement.executeQuery()).thenReturn(records);
                when(records.next()).thenReturn(true, false);
                when(records.getLong("msid")).thenReturn(111L);
                assertEquals(111L, new ManagementServerIdProviderImpl().findExistingId().getAsLong());
            }
            verify(statement).setString(1, expectedIp);
            verify(statement).close();
            verify(transaction).close();
        }
    }

    // Read the recorded IP without changing the server record
    @Test
    public void readsIpForExistingId() throws SQLException {
        checkRecordedIp(true, false);
    }

    // A fresh ID has no recorded IP yet
    @Test
    public void missingIdHasNoRecordedIp() throws SQLException {
        checkRecordedIp(false, false);
    }

    // A broken lookup must not let a possible clone continue
    @Test
    public void recordedIpLookupFailureStopsStartup() throws SQLException {
        checkRecordedIp(false, true);
    }

    private void checkRecordedIp(boolean exists, boolean fail) throws SQLException {
        TransactionLegacy transaction = mock(TransactionLegacy.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        try (MockedStatic<TransactionLegacy> transactions = mockStatic(TransactionLegacy.class)) {
            transactions.when(() -> TransactionLegacy.open("CheckManagementServerIdentity")).thenReturn(transaction);
            when(transaction.prepareStatement("SELECT service_ip FROM mshost WHERE msid = ?")).thenReturn(statement);
            if (fail) {
                when(statement.executeQuery()).thenThrow(new SQLException("Unavailable"));
                assertThrows(CloudRuntimeException.class, () -> new ManagementServerIdProviderImpl().findServiceIp(111L));
            } else {
                when(statement.executeQuery()).thenReturn(records);
                when(records.next()).thenReturn(exists);
                if (exists) {
                    when(records.getString("service_ip")).thenReturn(" 192.0.2.1 ");
                    assertEquals("192.0.2.1", new ManagementServerIdProviderImpl().findServiceIp(111L).get());
                } else {
                    assertFalse(new ManagementServerIdProviderImpl().findServiceIp(111L).isPresent());
                }
            }
            verify(statement).setLong(1, 111L);
            verify(statement).close();
            verify(transaction).close();
        }
    }

    // Make sure the ID helper can discover the real database lookup
    @Test
    public void databaseProviderIsDiscoverable() {
        assertEquals(ManagementServerIdProviderImpl.class,
                ServiceLoader.load(ManagementServerIdProvider.class).findFirst().get().getClass());
    }
}
