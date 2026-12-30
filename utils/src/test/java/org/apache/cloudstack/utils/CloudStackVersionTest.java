//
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
//
package org.apache.cloudstack.utils;

import com.google.common.testing.EqualsTester;
import com.tngtech.java.junit.dataprovider.DataProvider;
import com.tngtech.java.junit.dataprovider.DataProviderRunner;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(DataProviderRunner.class)
public final class CloudStackVersionTest {

    @Test
    @DataProvider({
        "1.2.3, 1.2.3",
        "1.2.3.4, 1.2.3.4",
        "1.2.3-12, 1.2.3",
        "1.2.3.4-14, 1.2.3.4",
        "23.9.5, 23.9.5",
        "24.0.0, 24.0.0",
        "24.0.1, 24.0.1",
        "25.1.1, 25.1.1",
        "24.0, 24.0.0",
        "24.1, 24.1.0",
        "24.0-SNAPSHOT, 24.0.0",
        "25.3-12, 25.3.0"
    })
    public void testValidParse(final String inputValue, final String expectedVersion) {
        final CloudStackVersion version = CloudStackVersion.parse(inputValue);
        assertNotNull(version);
        assertEquals(expectedVersion, version.toString());
    }

    @Test
    public void testParseComponentMappingForLegacyAndNewVersioning() {
        final CloudStackVersion legacyVersion = CloudStackVersion.parse("23.9.5");
        assertEquals(23, legacyVersion.getMajorRelease());
        assertEquals(9, legacyVersion.getMinorRelease());
        assertEquals(5, legacyVersion.getPatchRelease());
        Assert.assertNull(legacyVersion.getSecurityRelease());

        final CloudStackVersion newVersion = CloudStackVersion.parse("24.0.1");
        assertEquals(24, newVersion.getMajorRelease());
        assertEquals(0, newVersion.getMinorRelease());
        // Patch is retained as 0 to represent "no patch" in the new major.minor.security scheme.
        assertEquals(0, newVersion.getPatchRelease());
        assertEquals(Integer.valueOf(1), newVersion.getSecurityRelease());

        final CloudStackVersion futureNewVersion = CloudStackVersion.parse("25.1.1");
        assertEquals(25, futureNewVersion.getMajorRelease());
        assertEquals(1, futureNewVersion.getMinorRelease());
        assertEquals(0, futureNewVersion.getPatchRelease());
        assertEquals(Integer.valueOf(1), futureNewVersion.getSecurityRelease());
    }

    @Test(expected = IllegalArgumentException.class)
    @DataProvider({
        "1.2",
        "1",
        "23.9",
        "24",
        "1.2.3.4.5",
        "aaaa",
        "",
        "  ",
        "1.2.3.4.5",
        "24.0.0.1",
        "25.0.0.1",
        "26.2.3.4"
    })
    public void testInvalidParse(final String invalidValue) {
        CloudStackVersion.parse(invalidValue);
    }

    @Test
    public void testExternalParseIgnoresCutoverRule() {
        // A 3-component value with a major at/above the cutover is treated as major.minor.patch,
        // not major.minor.security, when parsed as an external (non-CloudStack) version.
        CloudStackVersion version = CloudStackVersion.parse("24.1.1", true);
        assertEquals(24, version.getMajorRelease());
        assertEquals(1, version.getMinorRelease());
        assertEquals(1, version.getPatchRelease());
        Assert.assertNull(version.getSecurityRelease());

        // A 4-component value with a major at/above the cutover, rejected by parse(value), is accepted
        // when parsed as external.
        CloudStackVersion legacyShapedVersion = CloudStackVersion.parse("24.1.1.2", true);
        assertEquals(24, legacyShapedVersion.getMajorRelease());
        assertEquals(1, legacyShapedVersion.getMinorRelease());
        assertEquals(1, legacyShapedVersion.getPatchRelease());
        assertEquals(Integer.valueOf(2), legacyShapedVersion.getSecurityRelease());
    }

    @Test
    public void testExternalParseNotCanonicalizedAsCloudStackVersion() {
        // An external version with major >= 24 and a literal patch digit of 0 (e.g. a 4-component
        // value like "24.0.0.5") must not have its toString()/usesNewVersioning() apply CloudStack's
        // own cutover canonicalization: doing so would misreport it as CloudStack version "24.0.5",
        // silently discarding the real ("0") patch component.
        CloudStackVersion version = CloudStackVersion.parse("24.0.0.5", true);
        Assert.assertFalse(version.usesNewVersioning());
        assertEquals("24.0.0.5", version.toString());
    }

    @Test
    public void testExternalCompareIgnoresCutoverRule() {
        // Without external=true, "24.1.0" would be new-versioning (patch dropped to 0, third
        // component treated as security), making it equal to "24.1.1"; external=true keeps the
        // patch component significant so these two compare as different, non-CloudStack versions.
        assertEquals(0, CloudStackVersion.compare("24.1.0", "24.1.0", true));
        Assert.assertTrue(CloudStackVersion.compare("24.1.1", "24.1.0", true) > 0);
        Assert.assertTrue(CloudStackVersion.compare("24.1.0", "24.1.1", true) < 0);

        // A 4-component value with a major at/above the cutover, rejected by compare(v1, v2), is
        // accepted when compared as external.
        assertEquals(0, CloudStackVersion.compare("24.1.1.2", "24.1.1.2", true));
    }

    @Test
    @DataProvider({
        "1.0.0",
        "1.0.0.0",
        "1.2.3",
        "1.2.3.4",
        "1.2.200",
        "1.2.200.5"
    })
    public void testEquals(final String value) {

        final CloudStackVersion version = CloudStackVersion.parse(value);
        assertNotNull(version);

        final CloudStackVersion thatVersion = CloudStackVersion.parse(value);
        assertNotNull(thatVersion);

        new EqualsTester()
                .addEqualityGroup(version, thatVersion)
                .testEquals();

    }

    @Test
    @DataProvider({
        "1.0.0.0, 1.0.0.0",
        "1.0.0, 1.0.0",
        "1.0.0.0, 1.0.0",
        "1.0.0-10, 1.0.0-10",
        "1.0.0-10, 1.0.0",
        "1.0.0.0, 1.0.0-10",
        "1.0.0.0, 1.0.0.0-10",
        "1.0.0-10, 1.0.0-11",
        "1.0.0-10, 1.0.0.0-14",
        "1.0.0.0-14, 1.0.0.0-15",
        "1.0.0.0-SNAPSHOT, 1.0.0.0-SNAPSHOT",
        "1.0.0.0-branding, 1.0.0.0-branding",
        "1.0.0.0-1518453362, 1.0.0.0-1519453362"
    })
    public void testEqualCompareTo(final String value, final String thatValue) {

        final CloudStackVersion version = CloudStackVersion.parse(value);
        assertNotNull(version);

        final CloudStackVersion thatVersion = CloudStackVersion.parse(thatValue);
        assertNotNull(thatVersion);

        assertEquals(0, version.compareTo(thatVersion));
        assertEquals(0, thatVersion.compareTo(version));

    }

    @Test
    @DataProvider({
        "1.0.0.0, 1.0.0.0",
        "1.0.0, 1.0.0",
        "1.0.0.0, 1.0.0",
        "1.0.0-10, 1.0.0-10",
        "1.0.0-10, 1.0.0",
        "1.0.0.0, 1.0.0-10",
        "1.0.0.0, 1.0.0.0-10",
        "1.0.0-10, 1.0.0-11",
        "1.0.0-10, 1.0.0.0-14",
        "1.0.0.0-14, 1.0.0.0-15",
        "1.0.0.0-SNAPSHOT, 1.0.0.0-SNAPSHOT",
        "1.0.0.0-branding, 1.0.0.0-branding",
        "1.0.0.0-1518453362, 1.0.0.0-1519453362"
    })
    public void testEqualCompareDirect(final String value, final String thatValue) {

        assertEquals(0, CloudStackVersion.compare(value, thatValue));
        assertEquals(0, CloudStackVersion.compare(thatValue, value));

    }

    @Test
    @DataProvider({
        "1.2.3.4, 1.2.3",
        "1.2.3, 1.0.0.0",
        "1.2.3.4, 1.0.0",
        "2.0.0, 1.2.3",
        "2.0.0, 1.2.3.4",
        "2.0.0.0, 1.2.3",
        "2.0.0.0, 1.2.3.4",
        "2.0.0.0, 1.2.3",
        "1.3.0, 1.2.3.4",
        "1.3.0.0, 1.2.3.4",
        "1.3.0.0, 1.2.3",
        "1.2.3.4-10, 1.0.0.0-5",
        "1.2.3-10, 1.0.0-5",
        "1.2.3.4, 1.0.0.0-5",
        "1.2.3.4-10, 1.0.0",
        "24.0.2, 24.0.1",
        "24.1.0, 24.0.9"
    })
    public void testGreaterThanAndLessThanCompareTo(final String value, final String thatValue) {

        final CloudStackVersion version = CloudStackVersion.parse(value);
        assertNotNull(version);

        final CloudStackVersion thatVersion = CloudStackVersion.parse(thatValue);
        assertNotNull(thatVersion);

        assertEquals(1, version.compareTo(thatVersion));
        assertEquals(-1, thatVersion.compareTo(version));

    }

    @Test
    @DataProvider({
        "1.2.3.4, 1.2.3",
        "1.2.3, 1.0.0.0",
        "1.2.3.4, 1.0.0",
        "2.0.0, 1.2.3",
        "2.0.0, 1.2.3.4",
        "2.0.0.0, 1.2.3",
        "2.0.0.0, 1.2.3.4",
        "2.0.0.0, 1.2.3",
        "1.3.0, 1.2.3.4",
        "1.3.0.0, 1.2.3.4",
        "1.3.0.0, 1.2.3",
        "1.2.3.4-10, 1.0.0.0-5",
        "1.2.3-10, 1.0.0-5",
        "1.2.3.4, 1.0.0.0-5",
        "1.2.3.4-10, 1.0.0",
        "24.0.2, 24.0.1",
        "24.1.0, 24.0.9"
    })
    public void testGreaterThanAndLessThanCompareDirect(final String value, final String thatValue) {

        assertEquals(1, CloudStackVersion.compare(value, thatValue));
        assertEquals(-1, CloudStackVersion.compare(thatValue, value));

    }

    @Test
    @DataProvider({
        "Cloudstack Release 1.2.3 Mon Jan  1 10:10:10 UTC 2018, 1.2.3",
        "Cloudstack Release 1.2.3.4 Mon Jan  1 10:10:10 UTC 2018, 1.2.3.4",
        "Cloudstack Release 1.2.3-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 1.2.3-SNAPSHOT",
        "Cloudstack Release 1.2.3.4-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 1.2.3.4-SNAPSHOT",
        "Cloudstack Release 1.2.3.4-1519453362 Mon Jan  1 10:10:10 UTC 2018, 1.2.3.4-1519453362",
        "Cloudstack Release 1.2.3.4-brnading-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 1.2.3.4-brnading-SNAPSHOT",
        "Cloudstack Release 1.2.3.4-brnading-1519453362 Mon Jan  1 10:10:10 UTC 2018, 1.2.3.4-brnading-1519453362",
        "Cloudstack Release 1.2 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release 1.2-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloud stack Release 1.2.3.4 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release 24.0.0 Mon Jan  1 10:10:10 UTC 2018, 24.0.0",
        "Cloudstack Release 24.0.0.1 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release 24.3 Mon Jan  1 10:10:10 UTC 2018, 24.3",
        "Cloudstack Release 24.3.4 Mon Jan  1 10:10:10 UTC 2018, 24.3.4",
        "Cloudstack Release 24.3-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 24.3-SNAPSHOT",
        "Cloudstack Release 24.3.4-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 24.3.4-SNAPSHOT",
        "Cloudstack Release 24.3.4-1519453362 Mon Jan  1 10:10:10 UTC 2018, 24.3.4-1519453362",
        "Cloudstack Release 24 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release 24-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloud stack Release 24.3.4 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release 24.3.4-brnading-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 24.3.4-brnading-SNAPSHOT",
        "Cloudstack Release 24.3.4-brnading-1519453362 Mon Jan  1 10:10:10 UTC 2018, 24.3.4-brnading-1519453362",
        "Cloudstack Release 24.0 Mon Jan  1 10:10:10 UTC 2018, 24.0",
        "Cloudstack Release 24.1 Mon Jan  1 10:10:10 UTC 2018, 24.1",
        "Cloudstack Release 24.0-SNAPSHOT Mon Jan  1 10:10:10 UTC 2018, 24.0-SNAPSHOT",
        "Cloudstack Release 23.9 Mon Jan  1 10:10:10 UTC 2018, 0.0.0",
        "Cloudstack Release a.b Mon Jan  1 10:10:10 UTC 2018, 0.0.0"
    })
    public void testTrimRouterVersion(final String value, final String expected) {

        assertEquals(expected, CloudStackVersion.trimRouterVersion(value));

    }

    @Test
    public void testTrimRouterVersionInvalidFallbackIsItselfParseable() {
        // The invalid-version fallback must be a value CloudStackVersion.parse()/compare() accepts:
        // callers (e.g. NetworkHelperImpl.checkRouterVersion) pass it straight into compare() with no
        // try/catch, so an unparseable fallback would turn a "router needs upgrading" case into an
        // uncaught exception.
        String fallback = CloudStackVersion.trimRouterVersion("not a router version string");
        CloudStackVersion parsed = CloudStackVersion.parse(fallback);
        assertNotNull(parsed);
        Assert.assertTrue(CloudStackVersion.compare(fallback, "1.0.0") < 0);
    }

    private void verifyGetVMwareParentVersion(String hypervisorVersion, String expectedParentVersion) {
        if (expectedParentVersion == null) {
            Assert.assertNull(CloudStackVersion.getVMwareParentVersion(hypervisorVersion));
        } else {
            Assert.assertEquals(CloudStackVersion.getVMwareParentVersion(hypervisorVersion), expectedParentVersion);
        }
    }

    @Test
    public void testGetParentVersion() {
        verifyGetVMwareParentVersion(null, null);
        verifyGetVMwareParentVersion("6.5", null);
        verifyGetVMwareParentVersion("6.7.3", "6.7.3");
        verifyGetVMwareParentVersion("7.0.3.0", "7.0.3");
        verifyGetVMwareParentVersion("8.0", null);
        verifyGetVMwareParentVersion("8.0.0", "8.0");
        verifyGetVMwareParentVersion("8.0.0.2", "8.0");
        verifyGetVMwareParentVersion("8.0.1.0", "8.0.1");
        // A hypervisor version whose major happens to match CloudStack's own new-versioning cutover (24)
        // must still be treated as an ordinary major.minor.patch VMware version, not as a CloudStack
        // major.minor.security value: the patch component ("1") must not be dropped.
        verifyGetVMwareParentVersion("24.1.0", "24.1");
        verifyGetVMwareParentVersion("24.1.1", "24.1.1");
        verifyGetVMwareParentVersion("24.1.1.2", "24.1.1");
    }
}
