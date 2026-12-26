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
package com.cloud.hypervisor.xenserver.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.HashSet;

import org.junit.Test;

public class CitrixResourceBaseGuestOsTemplateTest {

    private static Set<String> existing(String... names) {
        return new HashSet<>(Arrays.asList(names));
    }

    @Test
    public void testPrimaryTemplateIsUsedWhenPresent() {
        Set<String> templates = existing("Ubuntu Noble Numbat 24.04", "Ubuntu Resolute 26.04");
        assertEquals("Ubuntu Resolute 26.04", CitrixResourceBase.selectGuestOsTemplateName(
                Arrays.asList("Ubuntu Resolute 26.04", "Ubuntu Noble Numbat 24.04"), templates::contains));
    }

    @Test
    public void testFallsBackToFirstPreviousTemplateThatExists() {
        Set<String> templates = existing("Ubuntu Noble Numbat 24.04", "Ubuntu Jammy Jellyfish 22.04");
        assertEquals("Ubuntu Noble Numbat 24.04", CitrixResourceBase.selectGuestOsTemplateName(
                Arrays.asList("Ubuntu Resolute 26.04", "Ubuntu Noble Numbat 24.04", "Ubuntu Jammy Jellyfish 22.04"), templates::contains));
    }

    @Test
    public void testReturnsNullWhenNoCandidateExists() {
        assertNull(CitrixResourceBase.selectGuestOsTemplateName(
                Arrays.asList("Ubuntu Resolute 26.04", "Ubuntu Noble Numbat 24.04"), existing()::contains));
    }

    @Test
    public void testSingleCandidateWithoutFallbacks() {
        assertEquals("Other install media", CitrixResourceBase.selectGuestOsTemplateName(
                Collections.singletonList("Other install media"), existing("Other install media")::contains));
    }
}
