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
package com.cloud.configuration;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.utils.numa.NumaSettings;
import org.junit.Assert;
import org.junit.Test;

import com.cloud.exception.InvalidParameterValueException;

public class ConfigurationManagerImplNumaTest {

    private final ConfigurationManagerImpl configurationManager = new ConfigurationManagerImpl();

    @Test
    public void offeringDetailsWithoutNumaSettingsAreAccepted() {
        configurationManager.validateNumaSettingsInServiceOfferingDetails(new HashMap<>(), true);
        configurationManager.validateNumaSettingsInServiceOfferingDetails(Collections.singletonMap(NumaSettings.POLICY, "none"), true);
    }

    @Test
    public void aNumaAwareOfferingWithoutDynamicScalingIsAccepted() {
        Map<String, String> details = new HashMap<>();
        details.put(NumaSettings.POLICY, "strict");
        details.put(NumaSettings.NODES, "auto");
        details.put(NumaSettings.PIN, "node");

        configurationManager.validateNumaSettingsInServiceOfferingDetails(details, false);
    }

    @Test
    public void aNumaAwareOfferingWithDynamicScalingIsRefused() {
        Map<String, String> details = Collections.singletonMap(NumaSettings.POLICY, "preferred");

        InvalidParameterValueException e = Assert.assertThrows(InvalidParameterValueException.class,
                () -> configurationManager.validateNumaSettingsInServiceOfferingDetails(details, true));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains("dynamic scaling"));
    }

    @Test
    public void invalidNumaSettingsAreRefused() {
        Map<String, String> badPolicy = Collections.singletonMap(NumaSettings.POLICY, "always");
        Map<String, String> badNodes = new HashMap<>();
        badNodes.put(NumaSettings.POLICY, "strict");
        badNodes.put(NumaSettings.NODES, "0");

        Assert.assertThrows(InvalidParameterValueException.class, () -> configurationManager.validateNumaSettingsInServiceOfferingDetails(badPolicy, false));
        Assert.assertThrows(InvalidParameterValueException.class, () -> configurationManager.validateNumaSettingsInServiceOfferingDetails(badNodes, false));
    }
}
