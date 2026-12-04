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
package org.apache.cloudstack.utils.numa;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

public class NumaSettingsTest {

    private Map<String, String> details(String policy, String nodes, String pin) {
        Map<String, String> details = new HashMap<>();
        details.put(NumaSettings.POLICY, policy);
        details.put(NumaSettings.NODES, nodes);
        details.put(NumaSettings.PIN, pin);
        return details;
    }

    @Test
    public void fromDetailsDefaultsToNotNumaAware() {
        for (Map<String, String> details : Arrays.asList(null, Collections.<String, String>emptyMap(), details(null, null, null), details(" ", "", ""))) {
            NumaSettings settings = NumaSettings.fromDetails(details);

            Assert.assertFalse(settings.isEnabled());
            Assert.assertEquals(NumaSettings.Policy.NONE, settings.getPolicy());
            Assert.assertEquals(0, settings.getNodes());
            Assert.assertEquals(NumaSettings.Pin.NODE, settings.getPin());
        }
    }

    @Test
    public void fromDetailsReadsEachSetting() {
        NumaSettings settings = NumaSettings.fromDetails(details("Strict", " 2 ", "none"));

        Assert.assertTrue(settings.isEnabled());
        Assert.assertTrue(settings.isStrict());
        Assert.assertEquals(2, settings.getNodes());
        Assert.assertEquals(NumaSettings.Pin.NONE, settings.getPin());

        settings = NumaSettings.fromDetails(details("preferred", "AUTO", "node"));

        Assert.assertTrue(settings.isEnabled());
        Assert.assertFalse(settings.isStrict());
        Assert.assertEquals(0, settings.getNodes());
        Assert.assertEquals(NumaSettings.Pin.NODE, settings.getPin());
    }

    @Test
    public void fromDetailsRefusesInvalidValues() {
        Map<String, Map<String, String>> invalid = new LinkedHashMap<>();
        invalid.put(NumaSettings.POLICY, details("always", null, null));
        invalid.put(NumaSettings.NODES, details("strict", "0", null));
        invalid.put(NumaSettings.NODES + " ", details("strict", "-1", null));
        invalid.put(NumaSettings.NODES + "  ", details("strict", "two", null));
        invalid.put(NumaSettings.PIN, details("strict", null, "core"));

        for (Map.Entry<String, Map<String, String>> entry : invalid.entrySet()) {
            IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class, () -> NumaSettings.fromDetails(entry.getValue()));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains(entry.getKey().trim()));
        }
    }

    @Test
    public void policyAndPinPrintInLowerCase() {
        Assert.assertEquals("strict", NumaSettings.Policy.STRICT.toString());
        Assert.assertEquals("preferred", NumaSettings.Policy.PREFERRED.toString());
        Assert.assertEquals("node", NumaSettings.Pin.NODE.toString());
    }
}
