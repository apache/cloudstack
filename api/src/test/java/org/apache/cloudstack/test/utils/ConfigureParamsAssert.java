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

package org.apache.cloudstack.test.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import javax.naming.ConfigurationException;

import com.cloud.utils.component.ComponentLifecycle;

/**
 * Assertions on the {@link ConfigurationException} that {@link ComponentLifecycle#configure(String, Map)} throws for a
 * missing parameter: the message must not contain the parameter map, which holds credentials.
 */
public final class ConfigureParamsAssert {

    public static final String SECRET = "Sup3rS3cr3t";
    private static final String VALUE_SUFFIX = "-value";

    private ConfigureParamsAssert() {
    }

    /**
     * For each of the {@code requiredKeys}, calls configure on a new component with that key left out, given only the
     * parameters read before it and a password, and checks that the {@link ConfigurationException} contains no value
     * from the parameter map.
     *
     * @param newComponent creates the component to configure
     * @param keysReadFirst keys that configure reads before the required ones, without failing when they are missing
     * @param requiredKeys keys that configure fails on when missing, in the order it reads them
     */
    public static void assertConfigureFailsWithoutLeakingParams(Supplier<? extends ComponentLifecycle> newComponent,
            List<String> keysReadFirst, List<String> requiredKeys) {
        List<String> keysInOrder = new ArrayList<>(keysReadFirst);
        keysInOrder.addAll(requiredKeys);
        for (String missing : requiredKeys) {
            Map<String, Object> params = new HashMap<>();
            params.put("password", SECRET);
            for (String key : keysInOrder.subList(0, keysInOrder.indexOf(missing))) {
                params.put(key, "password".equals(key) ? SECRET : key + VALUE_SUFFIX);
            }
            params.remove(missing);
            ComponentLifecycle component = newComponent.get();

            ConfigurationException e = assertThrows(ConfigurationException.class, () -> component.configure("test", params));

            assertNotNull(e.getMessage());
            assertFalse("configure leaks the password when " + missing + " is missing", e.getMessage().contains(SECRET));
            assertFalse("configure leaks a parameter value when " + missing + " is missing", e.getMessage().contains(VALUE_SUFFIX));
        }
    }
}
