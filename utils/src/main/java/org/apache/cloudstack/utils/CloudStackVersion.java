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

import com.google.common.base.Joiner;
import com.google.common.base.Objects;
import com.google.common.collect.ImmutableList;

import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;

/**
 *
 * A value object representing a version of the Management or Usage Server (as opposed to a Virtual Router).  It is
 * intended to supersede {@link com.cloud.maint.Version}.
 *
 * @since 4.8.2.0
 *
 */
public final class CloudStackVersion implements Comparable<CloudStackVersion> {

    private final static Pattern NUMBER_VERSION_FORMAT = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:\\.\\d+)?");
    private final static Pattern FULL_VERSION_FORMAT = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:\\.\\d+)?(?:-[a-zA-Z]+)?(?:-\\d+)?(?:-SNAPSHOT)?");
    // major.minor formats, only for new versions (>= 24)
    private final static Pattern NEW_NUMBER_VERSION_FORMAT = Pattern.compile("\\d+\\.\\d+");
    private final static Pattern NEW_FULL_VERSION_FORMAT = Pattern.compile("\\d+\\.\\d+(?:-[a-zA-Z]+)?(?:-\\d+)?(?:-SNAPSHOT)?");
    // Kept in sync with the same constant in engine/schema/templateConfig.sh and
    // scripts/installer/export-templates.sh, which independently generate/consume
    // system VM template metadata using this same versioning cutover rule.
    private final static int NEW_VERSIONING_CUTOVER_MAJOR_VERSION = 24;

    private final int majorRelease;
    private final int minorRelease;
    private final int patchRelease;
    private final Integer securityRelease;
    // Whether this instance was parsed via parse(value, true) — a version scheme other than
    // CloudStack's own. Deliberately excluded from equals()/hashCode(): two instances with the same
    // component values represent the same version regardless of which parsing mode produced them.
    // It only gates whether the new-versioning cutover rule's *interpretation* (toString()'s
    // canonicalization, usesNewVersioning()) applies, since that rule is specific to CloudStack's own
    // release numbering.
    private final boolean external;

    private CloudStackVersion(final int majorRelease, final int minorRelease, final int patchRelease, final Integer securityRelease, final boolean external) {

        super();

        checkArgument(majorRelease >= 0, CloudStackVersion.class.getName() + "(int, int, int, Integer) requires a majorRelease greater than 0.");
        checkArgument(minorRelease >= 0, CloudStackVersion.class.getName() + "(int, int, int, Integer) requires a minorRelease greater than 0.");
        checkArgument(patchRelease >= 0, CloudStackVersion.class.getName() + "(int, int, int, Integer) requires a patchRelease greater than 0.");
        checkArgument(securityRelease == null || securityRelease >= 0,
                CloudStackVersion.class.getName() + "(int, int, int, Integer) requires a null securityRelease or a non-null value greater than 0.");

        this.majorRelease = majorRelease;
        this.minorRelease = minorRelease;
        this.patchRelease = patchRelease;
        this.securityRelease = securityRelease;
        this.external = external;

    }

    /**
     *
     * Parses a <code>String</code> representation of a version that conforms one of the following
     * formats into a <code>CloudStackVersion</code> instance:
     * <ul>
     *     <li><code>&lt;major&gt;.&lt;minor&gt;.&lt;patch&gt;</code> (legacy, deprecated since 24.0.0, allowed only below major version 24)</li>
     *     <li><code>&lt;major&gt;.&lt;minor&gt;.&lt;patch&gt;.&lt;security&gt;</code> (legacy, deprecated since 24.0.0, allowed only below major version 24)</li>
     *     <li><code>&lt;major&gt;.&lt;minor&gt;.&lt;security release&gt;</code> (for versions &gt;= 24.0.0)</li>
     *     <li><code>&lt;major&gt;.&lt;minor&gt;</code> (for versions &gt;= 24.0, same as <code>&lt;major&gt;.&lt;minor&gt;.0</code>)</li>
     * </ul>
     *
     * Legacy patch-based formats remain supported for backward compatibility, e.g. <code>4.23.0.1-SNAPSHOT</code>,
     * but only below major version 24: a 4-position value whose major release is at or above 24, e.g.
     * <code>24.0.0.1</code>, is rejected.
     *
     * If the string contains a suffix that begins with a "-" character, then the "-" and all characters following it
     * will be dropped.
     *
     * @param value The value to parse which must be non-blank and conform the formats listed above
     *
     * @return <code>value</code> parsed into a <code>CloudStackVersion</code> instance
     *
     * @since 4.8.2
     *
     */
    public static CloudStackVersion parse(final String value) {
        return parse(value, false);
    }

    /**
     * Parses a version string the same way as {@link #parse(String)}, but with {@code external} set to
     * <code>true</code>, always applies the legacy major.minor.patch(.security) component mapping and
     * never the major-24-and-above new-versioning cutover rule.
     * <p>
     * CloudStack's own versioning cutover (see {@link #NEW_VERSIONING_CUTOVER_MAJOR_VERSION}) is a fact
     * about CloudStack's own release numbering. It has no bearing on unrelated version schemes, such as a
     * VMware/ESXi hypervisor version, that may coincidentally reach the same major version number. Callers
     * parsing such external version strings must pass <code>external = true</code> so a value like
     * <code>24.0.1</code> is not misread as a CloudStack security release.
     *
     * @param value The value to parse which must be non-blank and conform the formats listed above
     * @param external whether {@code value} comes from a version scheme other than CloudStack's own
     *
     * @return <code>value</code> parsed into a <code>CloudStackVersion</code> instance
     */
    public static CloudStackVersion parse(final String value, final boolean external) {

        // Strip out any legacy patch information from the version string ...
        String trimmedValue = StringUtils.substringBefore(value, "-");

        // New versioning (major version 24 and above) allows major.minor, which is the same as major.minor.0
        if (!external && NEW_NUMBER_VERSION_FORMAT.matcher(trimmedValue).matches()
                && isNewVersioning(Integer.parseInt(StringUtils.substringBefore(trimmedValue, ".")))) {
            trimmedValue += ".0";
        }

        checkArgument(StringUtils.isNotBlank(trimmedValue), CloudStackVersion.class.getName() + ".parse(String) requires a non-blank value");
        checkArgument(NUMBER_VERSION_FORMAT.matcher(trimmedValue).matches(), CloudStackVersion.class.getName() + ".parse(String) passed " +
                value + ", but requires a value in the format of int.int.int(.int)(-<suffix>)");

        final String[] components = trimmedValue.split("\\.");

        checkState(components != null && (components.length == 3 || components.length == 4), "Expected " + value +
                " to parse to 3 or 4 positions.");

        final int majorRelease = Integer.valueOf(components[0]);
        final int minorRelease = Integer.valueOf(components[1]);
        final int thirdComponent = Integer.valueOf(components[2]);

        final int patchRelease;
        final Integer securityRelease;

        if (components.length == 4) {
            checkArgument(external || isLegacyVersioning(majorRelease), CloudStackVersion.class.getName() + ".parse(String) passed " + value +
                    ", but major versions at or above 24 do not support legacy int.int.int.int format");
            // Deprecated legacy format: major.minor.patch.security
            patchRelease = thirdComponent;
            securityRelease = Integer.valueOf(components[3]);
        } else if (!external && isNewVersioning(majorRelease)) {
            // New format: major.minor.securityRelease (patch dropped)
            patchRelease = 0;
            securityRelease = thirdComponent;
        } else {
            // Deprecated legacy format: major.minor.patch
            patchRelease = thirdComponent;
            securityRelease = null;
        }

        return new CloudStackVersion(majorRelease, minorRelease, patchRelease, securityRelease, external);

    }

    /**
     * Shortcut method to {@link #parse(String)} and {@link #compareTo(CloudStackVersion)} two versions
     *
     * @param version1 the first value to be parsed and compared
     * @param version2 the second value to be parsed and compared
     *
     * @return A value less than zero (0) indicates <code>version1</code> is less than <code>version2</code>.  A value
     *         equal to zero (0) indicates <code>version1</code> equals <code>version2</code>.  A value greater than zero (0)
     *         indicates <code>version1</code> is greater than <code>version2</code>.
     *
     * @since 4.12.0.0
     */
    public static int compare(String version1, String version2) {
        return compare(version1, version2, false);
    }

    /**
     * Shortcut method to {@link #parse(String, boolean)} and {@link #compareTo(CloudStackVersion)} two versions.
     * Pass <code>external = true</code> when comparing version strings from a scheme other than CloudStack's
     * own (e.g. a VMware/ESXi or NSX/Nicira NVP version), so CloudStack's own new-versioning cutover rule is
     * not applied to them.
     *
     * @param version1 the first value to be parsed and compared
     * @param version2 the second value to be parsed and compared
     * @param external whether <code>version1</code>/<code>version2</code> come from a version scheme other
     *                 than CloudStack's own
     *
     * @return A value less than zero (0) indicates <code>version1</code> is less than <code>version2</code>.  A value
     *         equal to zero (0) indicates <code>version1</code> equals <code>version2</code>.  A value greater than zero (0)
     *         indicates <code>version1</code> is greater than <code>version2</code>.
     */
    public static int compare(String version1, String version2, boolean external) {
        return parse(version1, external).compareTo(parse(version2, external));
    }

    /**
     * {@inheritDoc}
     *
     * A couple of notes about the comparison rules for this method:
     * <ul>
     *     <li>Three position versions are normalized to four position versions with the security release being
     *         defaulted to zero (0).  For example, for the purposes of comparison, <code>4.8.1</code> would be
     *         normalized to <code>4.8.1.0</code> for all comparison operations.</li>
     *     <li>A three position version with a null security release is considered equal to a four position
     *         version number where the major release, minor release, and patch release are the same and the security
     *         release for the four position version is zero (0). Therefore, the results of this method are <b>not</b>
     *         symmetric with <code>equals</code></li>
     *     <li>When comparing to <code>null</code>, this version is always considered greater than (i.e. returning
     *         a value greater than zero (0).</li>
     * </ul>
     *
     * @param thatVersion The version to which to compare this instance
     *
     * @return A value less than zero (0) indicates this version is less than <code>thatVersion</code>.  A value
     *         equal to zero (0) indicates this value equals <code>thatValue</code>.  A value greater than zero (0)
     *         indicates this version is greater than <code>thatVersion</code>.
     *
     * @since 4.8.2.0
     *
     */
    @Override
    public int compareTo(final CloudStackVersion thatVersion) {

        if (thatVersion == null) {
            return 1;
        }

        // Normalize the versions to be 4 positions for the purposes of comparison ...
        final ImmutableList<Integer> values = normalizeVersionValues(asList());
        final ImmutableList<Integer> thoseValues = normalizeVersionValues(thatVersion.asList());

        for (int i = 0; i < values.size(); i++) {
            final int result = values.get(i).compareTo(thoseValues.get(i));
            if (result != 0) {
                return result;
            }
        }

        return 0;

    }

    /**
     * Trim full version from router version. Valid versions are:
     *
     * <ul>
     *    <li><code>&lt;major&gt;.&lt;minor&gt;[.&lt;patch&gt;[.&lt;security&gt;]]</li>
     *    <li><code>&lt;major&gt;.&lt;minor&gt;[.&lt;patch&gt;[.&lt;security&gt;]]-&lt;branding&gt;</li>
     *    <li><code>&lt;major&gt;.&lt;minor&gt;[.&lt;patch&gt;[.&lt;security&gt;]][-&lt;branding&gt;]-SNAPSHOT</li>
     *    <li><code>&lt;major&gt;.&lt;minor&gt;[.&lt;patch&gt;[.&lt;security&gt;]][-&lt;branding&gt;]-&lt;epoch timestamp&gt;</li>
     * </ul>
     *
     * @param version to trim
     *
     * @return actual trimmed version
     */
    public static String trimRouterVersion(String version) {
        final String[] tokens = version.split(" ");

        // major.minor is only accepted for new versions (>= 24)
        if (tokens.length >= 3 && (FULL_VERSION_FORMAT.matcher(tokens[2]).matches() || NEW_FULL_VERSION_FORMAT.matcher(tokens[2]).matches())
                && isParseableVersion(tokens[2])) {
            return tokens[2];
        }

        // A sentinel that sorts lower than any real version, so callers that feed this straight into
        // parse()/compare() (as the router-version-check call sites do, with no try/catch) get a
        // "definitely needs upgrading" result instead of an uncaught parse failure. Must itself be a
        // value parse() accepts.
        return "0.0.0";
    }

    /**
     * Whether {@link #parse(String)} would accept the given value, following the same cutover rule that
     * rejects a 4-position <code>major.minor.patch.security</code> value once the major release reaches 24.
     */
    private static boolean isParseableVersion(final String value) {
        try {
            parse(value);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static ImmutableList<Integer> normalizeVersionValues(final ImmutableList<Integer> values) {

        checkArgument(values != null);
        checkArgument(values.size() == 3 || values.size() == 4);

        if (values.size() == 3) {
            return ImmutableList.<Integer>builder().addAll(values).add(0).build();
        }

        return values;

    }

    private static boolean isLegacyVersioning(final int majorRelease) {
        return majorRelease < NEW_VERSIONING_CUTOVER_MAJOR_VERSION;
    }

    private static boolean isNewVersioning(final int majorRelease) {
        return majorRelease >= NEW_VERSIONING_CUTOVER_MAJOR_VERSION;
    }

    /**
     *
     * @return The components of this version as an {@link ImmutableList} in order of major release, minor release,
     * patch release, and security release
     *
     * @since 4.8.2.0
     *
     */
    public ImmutableList<Integer> asList() {

        final ImmutableList.Builder<Integer> values = ImmutableList.<Integer>builder().add
                (majorRelease, minorRelease, patchRelease);

        if (securityRelease != null) {
            values.add(securityRelease);
        }

        return values.build();

    }

    public int getMajorRelease() {
        return majorRelease;
    }

    public int getMinorRelease() {
        return minorRelease;
    }

    public int getPatchRelease() {
        return patchRelease;
    }

    public Integer getSecurityRelease() {
        return securityRelease;
    }

    public boolean usesNewVersioning() {
        return !external && isNewVersioning(majorRelease);
    }

    /**
     * The release component that identifies this version's "tiny"/build release: the security
     * release for a new-versioning (post-cutover) CloudStack version, or the patch release otherwise.
     * Consolidates a mapping that callers (e.g. system VM template version resolution, the Veeam
     * integration's version reporting) would otherwise have to re-derive from
     * {@link #usesNewVersioning()} themselves.
     */
    public int getTinyRelease() {
        return usesNewVersioning() ? securityRelease : patchRelease;
    }

    @Override
    public boolean equals(final Object thatObject) {

        if (this == thatObject) {
            return true;
        }

        if (thatObject == null || getClass() != thatObject.getClass()) {
            return false;
        }

        final CloudStackVersion thatVersion = (CloudStackVersion) thatObject;
        return majorRelease == thatVersion.majorRelease &&
                minorRelease == thatVersion.minorRelease &&
                patchRelease == thatVersion.patchRelease &&
                Objects.equal(securityRelease, thatVersion.securityRelease);

    }

    @Override
    public int hashCode() {
        return Objects.hashCode(majorRelease, minorRelease, patchRelease, securityRelease);
    }

    @Override
    public String toString() {
        // Canonicalize cutover-and-later versions to major.minor.securityRelease.
        if (securityRelease != null && patchRelease == 0 && usesNewVersioning()) {
            return Joiner.on(".").join(ImmutableList.of(majorRelease, minorRelease, securityRelease));
        }

        return Joiner.on(".").join(asList());
    }

    /**
     * Get the parent version of VMware hypervisor version
     * @since 4.18.1.0
     */
    public static String getVMwareParentVersion(String hypervisorVersion) {
        try {
            CloudStackVersion version = CloudStackVersion.parse(hypervisorVersion, true);
            String parentVersion = String.format("%s.%s", version.getMajorRelease(), version.getMinorRelease());
            if (version.getPatchRelease() != 0) {
                parentVersion = String.format("%s.%s", parentVersion, version.getPatchRelease());
            }
            return parentVersion;
        } catch (Exception ex) {
            return null;
        }
    }
}
