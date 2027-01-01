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
package com.cloud.hypervisor.vmware.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class VmwareResourceGuestOsMappingTest {

    @Test
    public void testSupportedPlatformEmulatorIsUsed() {
        assertEquals("ubuntu64Guest", VmwareResource.selectGuestOsMappingName("ubuntu64Guest", Arrays.asList("otherLinux64Guest")));
    }

    @Test
    public void testUnsupportedPlatformEmulatorFallsBackToFirstSupportedPrevious() {
        assertEquals("ubuntu64Guest", VmwareResource.selectGuestOsMappingName("notARealGuest", Arrays.asList("alsoNotReal", "ubuntu64Guest", "otherLinux64Guest")));
    }

    @Test
    public void testNoSupportedMappingReturnsPlatformEmulator() {
        assertEquals("notARealGuest", VmwareResource.selectGuestOsMappingName("notARealGuest", Arrays.asList("alsoNotReal")));
    }

    @Test
    public void testNullPreviousListReturnsPlatformEmulator() {
        assertEquals("notARealGuest", VmwareResource.selectGuestOsMappingName("notARealGuest", null));
    }

    @Test
    public void testEmptyPreviousListReturnsPlatformEmulator() {
        assertEquals("notARealGuest", VmwareResource.selectGuestOsMappingName("notARealGuest", Collections.emptyList()));
    }

    @Test
    public void testNullPlatformEmulatorFallsBackToPrevious() {
        assertEquals("ubuntu64Guest", VmwareResource.selectGuestOsMappingName(null, Arrays.asList("ubuntu64Guest")));
    }

    @Test
    public void testNullPlatformEmulatorWithoutPreviousReturnsNull() {
        assertNull(VmwareResource.selectGuestOsMappingName(null, null));
    }
}
