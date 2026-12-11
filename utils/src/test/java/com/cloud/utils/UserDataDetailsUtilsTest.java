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
package com.cloud.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class UserDataDetailsUtilsTest {

    private static final String DETAILS = "{POSTGRES_VERSION=18, POSTGRES_PASSWORD=GTmM5Iu, POSTGRES_USER_NAME=cloudstack}";

    @Test
    public void parseKeepsOrderAndValues() {
        Map<String, String> map = UserDataDetailsUtils.parse(DETAILS);
        assertEquals("[POSTGRES_VERSION, POSTGRES_PASSWORD, POSTGRES_USER_NAME]", map.keySet().toString());
        assertEquals("GTmM5Iu", map.get("POSTGRES_PASSWORD"));
    }

    @Test
    public void parseNullOrEmpty() {
        assertTrue(UserDataDetailsUtils.parse(null).isEmpty());
        assertTrue(UserDataDetailsUtils.parse("").isEmpty());
        assertTrue(UserDataDetailsUtils.parse("{}").isEmpty());
    }

    @Test
    public void parseValueContainingEquals() {
        assertEquals("a=b", UserDataDetailsUtils.parse("{K=a=b}").get("K"));
    }

    @Test
    public void maskOnlySensitiveKeys() {
        assertEquals("{POSTGRES_VERSION=18, POSTGRES_PASSWORD=*****, POSTGRES_USER_NAME=cloudstack}",
                UserDataDetailsUtils.mask(DETAILS, Set.of("POSTGRES_PASSWORD")));
    }

    @Test
    public void maskWithoutSensitiveKeysReturnsInput() {
        assertEquals(DETAILS, UserDataDetailsUtils.mask(DETAILS, Set.of()));
        assertEquals(DETAILS, UserDataDetailsUtils.mask(DETAILS, null));
        assertNull(UserDataDetailsUtils.mask(null, Set.of("X")));
    }

    @Test
    public void maskIgnoresAbsentKey() {
        assertEquals(DETAILS, UserDataDetailsUtils.mask(DETAILS, Set.of("NOT_THERE")));
    }

    @Test
    public void splitParams() {
        assertEquals(Set.of("A", "B"), UserDataDetailsUtils.splitParams(" A, B ,"));
        assertTrue(UserDataDetailsUtils.splitParams(null).isEmpty());
    }

    @Test
    public void keepMaskedValuesRestoresStoredSecret() {
        Map<String, String> incoming = new java.util.LinkedHashMap<>(Map.of("POSTGRES_PASSWORD", UserDataDetailsUtils.MASK));
        Map<String, String> result = UserDataDetailsUtils.keepMaskedValues(incoming, DETAILS, Set.of("POSTGRES_PASSWORD"));
        assertEquals("GTmM5Iu", result.get("POSTGRES_PASSWORD"));
    }
}
