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
package com.cloud.upgrade;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.apache.cloudstack.utils.CloudStackVersion;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.upgrade.DatabaseUpgradeChecker.NoopDbUpgrade;
import com.cloud.upgrade.dao.DbUpgrade;
import com.cloud.upgrade.dao.Upgrade41000to41100;
import com.cloud.upgrade.dao.Upgrade41100to41110;
import com.cloud.upgrade.dao.Upgrade41110to41120;
import com.cloud.upgrade.dao.Upgrade41120to41130;
import com.cloud.upgrade.dao.Upgrade41120to41200;
import com.cloud.upgrade.dao.Upgrade41510to41520;
import com.cloud.upgrade.dao.Upgrade41610to41700;
import com.cloud.upgrade.dao.Upgrade42020to42030;
import com.cloud.upgrade.dao.Upgrade42030to42040;
import com.cloud.upgrade.dao.Upgrade42040to42100;
import com.cloud.upgrade.dao.Upgrade42210to42300;
import com.cloud.upgrade.dao.Upgrade42300to2400;
import com.cloud.upgrade.dao.Upgrade452to453;
import com.cloud.upgrade.dao.Upgrade453to460;
import com.cloud.upgrade.dao.Upgrade460to461;
import com.cloud.upgrade.dao.Upgrade461to470;
import com.cloud.upgrade.dao.Upgrade470to471;
import com.cloud.upgrade.dao.Upgrade471to480;
import com.cloud.upgrade.dao.Upgrade480to481;
import com.cloud.upgrade.dao.Upgrade490to4910;
import com.cloud.utils.db.TransactionLegacy;


@RunWith(MockitoJUnitRunner.class)
public class DatabaseUpgradeCheckerTest {

    @Mock
    DataSource dataSource;

    @Mock
    Connection connection;

    @Mock
    PreparedStatement preparedStatement;

    @Mock
    ResultSet resultSet;

    private DataSource backupDataSource;
    private String previousCsMajorVersion;
    private String previousCsTinyVersion;

    @Before
    public void setup() throws Exception {
        Field dsField = TransactionLegacy.class.getDeclaredField("s_ds");
        dsField.setAccessible(true);
        backupDataSource = (DataSource) dsField.get(null);
        dsField.set(null, dataSource);

        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.prepareStatement(ArgumentMatchers.anyString())).thenReturn(preparedStatement);
        Mockito.when(preparedStatement.executeQuery()).thenReturn(resultSet);

        previousCsMajorVersion = SystemVmTemplateRegistration.CS_MAJOR_VERSION;
        previousCsTinyVersion = SystemVmTemplateRegistration.CS_TINY_VERSION;
    }

    @After
    public void cleanup() throws Exception {
        Field dsField = TransactionLegacy.class.getDeclaredField("s_ds");
        dsField.setAccessible(true);
        dsField.set(null, backupDataSource);

        SystemVmTemplateRegistration.CS_MAJOR_VERSION = previousCsMajorVersion;
        SystemVmTemplateRegistration.CS_TINY_VERSION = previousCsTinyVersion;
    }

    @Test
    public void testCalculateUpgradePath480to481() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.8.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.8.1");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertTrue(upgrades.length >= 1);
        assertTrue(upgrades[0] instanceof Upgrade480to481);

    }

    @Test
    public void testCalculateUpgradePath490to4910() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.9.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.9.1.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertTrue(upgrades.length >= 1);
        assertTrue(upgrades[0] instanceof Upgrade490to4910);

        assertArrayEquals(new String[]{"4.9.0", currentVersion.toString()}, upgrades[0].getUpgradableVersionRange());
        assertEquals(currentVersion.toString(), upgrades[0].getUpgradedVersion());

    }

    @Test
    public void testCalculateUpgradePath410to412() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.10.0.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.12.0.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertTrue(upgrades.length >= 1);
        assertTrue(upgrades[0] instanceof Upgrade41000to41100);
        assertTrue(upgrades[1] instanceof Upgrade41100to41110);
        assertTrue(upgrades[2] instanceof Upgrade41110to41120);
        assertTrue(upgrades[3] instanceof Upgrade41120to41130);
        assertTrue(upgrades[4] instanceof Upgrade41120to41200);

        assertArrayEquals(new String[]{"4.11.0.0", "4.11.1.0"}, upgrades[1].getUpgradableVersionRange());
        assertEquals(currentVersion.toString(), upgrades[4].getUpgradedVersion());

    }

    @Test
    public void testFindUpgradePath470to481() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.7.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.8.1");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);

        assertTrue(upgrades[0] instanceof Upgrade470to471);
        assertTrue(upgrades[1] instanceof Upgrade471to480);
        assertTrue(upgrades[2] instanceof Upgrade480to481);

    }

    @Test
    public void testFindUpgradePath452to490() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.5.2");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.9.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);

        assertTrue(upgrades[0] instanceof Upgrade452to453);
        assertTrue(upgrades[1] instanceof Upgrade453to460);
        assertTrue(upgrades[2] instanceof Upgrade460to461);
        assertTrue(upgrades[3] instanceof Upgrade461to470);
        assertTrue(upgrades[4] instanceof Upgrade470to471);
        assertTrue(upgrades[5] instanceof Upgrade471to480);
        assertTrue(upgrades[6] instanceof Upgrade480to481);

        assertArrayEquals(new String[]{"4.8.1", currentVersion.toString()}, upgrades[upgrades.length - 1].getUpgradableVersionRange());
        assertEquals(currentVersion.toString(), upgrades[upgrades.length - 1].getUpgradedVersion());
    }

    @Test
    public void testCalculateUpgradePathUnknownDbVersion() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("99.0.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("99.1.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);
        assertEquals("We should have 1 upgrade step", 1, upgrades.length);
        assertTrue(upgrades[0] instanceof NoopDbUpgrade);

    }

    @Test
    public void testCalculateUpgradePathFromKnownDbVersion() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.17.0.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("99.1.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);
        assertTrue(upgrades.length > 2);
        assertTrue(upgrades[upgrades.length - 1] instanceof NoopDbUpgrade);

    }

     @Test
    public void testCalculateUpgradePathFromUnregisteredSecVersion() {
         final CloudStackVersion dbVersion = CloudStackVersion.parse("4.15.1.3");
         assertNotNull(dbVersion);

         final CloudStackVersion currentVersion = CloudStackVersion.parse("4.17.0.0");
         assertNotNull(currentVersion);

         final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
         final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
         assertNotNull("there should be upgrade paths", upgrades);
         assertTrue(upgrades.length > 1);
         assertTrue(upgrades[0] instanceof Upgrade41510to41520);
         assertTrue(upgrades[upgrades.length - 1] instanceof Upgrade41610to41700);
     }

    @Test
    public void testCalculateUpgradePathFromLatestDbVersion() {
        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();

        final CloudStackVersion dbVersion = checker.getLatestVersion();
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = getNextSecurityRelease(dbVersion);
        assertNotNull(currentVersion);

        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);
        assertEquals("We should have 1 upgrade step", 1, upgrades.length);
        assertTrue(upgrades[0] instanceof NoopDbUpgrade);
    }

    @Test
    public void testCalculateUpgradePathFrom41800toNextSecurityRelease() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.18.0.0");
        assertNotNull(dbVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final CloudStackVersion currentVersion = checker.getLatestVersion();
        assertNotNull(currentVersion);

        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);

        final CloudStackVersion nextSecurityRelease = getNextSecurityRelease(currentVersion);
        assertNotNull(nextSecurityRelease);

        final DbUpgrade[] upgradesToNext = checker.calculateUpgradePath(dbVersion, nextSecurityRelease);
        assertNotNull(upgradesToNext);

        assertEquals(upgrades.length + 1, upgradesToNext.length);
        assertTrue(upgradesToNext[upgradesToNext.length - 1] instanceof NoopDbUpgrade);
    }

    private static CloudStackVersion getNextSecurityRelease(CloudStackVersion version, int increment) {
        String nextSecurityReleaseVersionStr = version.getMajorRelease() + "."
                + version.getMinorRelease() + "."
                + (version.usesNewVersioning() ? "" : version.getPatchRelease() + ".")
                + (version.getSecurityRelease() + increment);

        return CloudStackVersion.parse(nextSecurityReleaseVersionStr);
    }

    private static CloudStackVersion getNextSecurityRelease(CloudStackVersion version) {
        return getNextSecurityRelease(version, 1);
    }

    @Test
    public void testCalculateUpgradePathFromSecurityReleaseToLatest() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.17.2.0");    // a EOL version
        assertNotNull(dbVersion);

        final CloudStackVersion oldSecurityRelease = getNextSecurityRelease(dbVersion, 100);
        assertNotNull(oldSecurityRelease);      // fake security release 4.17.2.100

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final CloudStackVersion currentVersion = checker.getLatestVersion();
        assertNotNull(currentVersion);

        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);

        final DbUpgrade[] upgradesFromSecurityRelease = checker.calculateUpgradePath(oldSecurityRelease, currentVersion);
        assertNotNull(upgradesFromSecurityRelease);

        assertEquals("The upgrade paths should be the same", upgrades.length, upgradesFromSecurityRelease.length);
    }

    @Test
    public void testCalculateUpgradePathFromSecurityReleaseToNextSecurityRelease() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.17.2.0");    // a EOL version
        assertNotNull(dbVersion);

        final CloudStackVersion oldSecurityRelease = CloudStackVersion.parse(dbVersion.getMajorRelease() + "."
                + dbVersion.getMinorRelease() + "."
                + dbVersion.getPatchRelease() + "."
                + (dbVersion.getSecurityRelease() + 100));
        assertNotNull(oldSecurityRelease);      // fake security release 4.17.2.100

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final CloudStackVersion currentVersion = checker.getLatestVersion();
        assertNotNull(currentVersion);

        final CloudStackVersion nextSecurityRelease = getNextSecurityRelease(currentVersion);
        assertNotNull(nextSecurityRelease);     // fake security release

        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);
        assertNotNull(upgrades);

        final DbUpgrade[] upgradesFromSecurityReleaseToNext = checker.calculateUpgradePath(oldSecurityRelease, nextSecurityRelease);
        assertNotNull(upgradesFromSecurityReleaseToNext);

        assertEquals(upgrades.length + 1, upgradesFromSecurityReleaseToNext.length);
        assertTrue(upgradesFromSecurityReleaseToNext[upgradesFromSecurityReleaseToNext.length - 1] instanceof NoopDbUpgrade);
    }

    @Test
    public void isStandalone() throws SQLException {
        // simulate zero 'UP' hosts -> standalone
        Mockito.when(resultSet.next()).thenReturn(true);
        Mockito.when(resultSet.getInt(1)).thenReturn(0);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        assertTrue("DatabaseUpgradeChecker should be a standalone component", checker.isStandalone());
    }

    @Test
    public void isNotStandalone() throws SQLException {
        // simulate at least one 'UP' host -> not standalone
        Mockito.when(resultSet.next()).thenReturn(true);
        Mockito.when(resultSet.getInt(1)).thenReturn(1);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        assertFalse("DatabaseUpgradeChecker should not be a standalone component", checker.isStandalone());
    }

    @Test
    public void testCalculateUpgradePath42010to42030() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.20.1.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.20.3.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertEquals(1, upgrades.length);
        assertTrue(upgrades[0] instanceof Upgrade42020to42030);

        assertArrayEquals(new String[]{"4.20.2.0", "4.20.3.0"}, upgrades[0].getUpgradableVersionRange());
        assertEquals(currentVersion.toString(), upgrades[0].getUpgradedVersion());
    }

    @Test
    public void testCalculateUpgradePath42010to42100() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.20.1.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("4.21.0.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertEquals(3, upgrades.length);
        assertTrue(upgrades[0] instanceof Upgrade42020to42030);
        assertTrue(upgrades[1] instanceof Upgrade42030to42040);
        assertTrue(upgrades[2] instanceof Upgrade42040to42100);
        assertEquals(currentVersion.toString(), upgrades[2].getUpgradedVersion());
    }

    @Test
    public void testCalculateUpgradePath42300to2400() {

        final CloudStackVersion dbVersion = CloudStackVersion.parse("4.23.0.0");
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("24.0.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertEquals(1, upgrades.length);
        assertTrue(upgrades[0] instanceof Upgrade42300to2400);

        assertArrayEquals(new String[]{"4.23.0.0", "24.0.0"}, upgrades[0].getUpgradableVersionRange());
        assertEquals(currentVersion.toString(), upgrades[0].getUpgradedVersion());
    }

    private void assertUpgradePathFrom422xTo2400(final String fromVersion) {
        final CloudStackVersion dbVersion = CloudStackVersion.parse(fromVersion);
        assertNotNull(dbVersion);

        final CloudStackVersion currentVersion = CloudStackVersion.parse("24.0.0");
        assertNotNull(currentVersion);

        final DatabaseUpgradeChecker checker = new DatabaseUpgradeChecker();
        final DbUpgrade[] upgrades = checker.calculateUpgradePath(dbVersion, currentVersion);

        assertNotNull(upgrades);
        assertEquals(2, upgrades.length);
        assertTrue(upgrades[0] instanceof Upgrade42210to42300);
        assertTrue(upgrades[1] instanceof Upgrade42300to2400);

        assertEquals("4.23.0.0", upgrades[0].getUpgradedVersion());
        assertEquals(currentVersion.toString(), upgrades[1].getUpgradedVersion());
    }

    @Test
    public void testCalculateUpgradePath42210to2400() {
        // 4.22.1.0 and 4.22.2.0 both register Upgrade42210to42300; it must run only once
        assertUpgradePathFrom422xTo2400("4.22.1.0");
    }

    @Test
    public void testCalculateUpgradePath42220to2400() {
        assertUpgradePathFrom422xTo2400("4.22.2.0");
    }

    @Test
    public void testCalculateUpgradePath42230to2400() {
        // 4.22.3.0 is not registered, so the path is derived from the nearest earlier version (4.22.2.0)
        assertUpgradePathFrom422xTo2400("4.22.3.0");
    }

    @Test
    public void testUpdateSystemVmTemplateVersionBelowCutover() {
        DatabaseUpgradeChecker.updateSystemVmTemplateVersion(CloudStackVersion.parse("4.22.1.0"));

        assertEquals("4.22", SystemVmTemplateRegistration.CS_MAJOR_VERSION);
        assertEquals("1", SystemVmTemplateRegistration.CS_TINY_VERSION);
    }

    @Test
    public void testUpdateSystemVmTemplateVersionAtCutover() {
        DatabaseUpgradeChecker.updateSystemVmTemplateVersion(CloudStackVersion.parse("24.0.1"));

        assertEquals("24.0", SystemVmTemplateRegistration.CS_MAJOR_VERSION);
        assertEquals("1", SystemVmTemplateRegistration.CS_TINY_VERSION);
    }

    @Test
    public void testUpdateSystemVmTemplateVersionAfterCutover() {
        DatabaseUpgradeChecker.updateSystemVmTemplateVersion(CloudStackVersion.parse("25.3.2"));

        assertEquals("25.3", SystemVmTemplateRegistration.CS_MAJOR_VERSION);
        assertEquals("2", SystemVmTemplateRegistration.CS_TINY_VERSION);
    }
}
