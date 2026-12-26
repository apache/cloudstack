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
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;

/**
 * The NUMA settings of a compute offering, as the management server and the KVM agent read them.
 */
public class NumaSettings {

    /** Whether to build guest NUMA nodes and bind their memory: none, preferred or strict. */
    public static final String POLICY = "numa.policy";
    /** Number of guest NUMA nodes: auto, or a number from 1 up. */
    public static final String NODES = "numa.nodes";
    /** Whether the vCPUs of a guest node are pinned to the CPUs of its host node: node or none. */
    public static final String PIN = "numa.pin";

    public static final String AUTO = "auto";
    public static final List<String> KEYS = Arrays.asList(POLICY, NODES, PIN);

    public enum Policy {
        NONE, PREFERRED, STRICT;

        public static Policy fromString(String value) {
            if (StringUtils.isBlank(value)) {
                return NONE;
            }
            for (Policy policy : values()) {
                if (policy.name().equalsIgnoreCase(value.trim())) {
                    return policy;
                }
            }
            throw new IllegalArgumentException(String.format("Invalid value '%s' for %s. Use none, preferred or strict.", value, POLICY));
        }

        @Override
        public String toString() {
            return name().toLowerCase();
        }
    }

    public enum Pin {
        NODE, NONE;

        public static Pin fromString(String value) {
            if (StringUtils.isBlank(value)) {
                return NODE;
            }
            for (Pin pin : values()) {
                if (pin.name().equalsIgnoreCase(value.trim())) {
                    return pin;
                }
            }
            throw new IllegalArgumentException(String.format("Invalid value '%s' for %s. Use node or none.", value, PIN));
        }

        @Override
        public String toString() {
            return name().toLowerCase();
        }
    }

    private final Policy policy;
    private final int nodes;
    private final Pin pin;

    /**
     * @param nodes the number of guest NUMA nodes, or 0 to let CloudStack choose
     */
    public NumaSettings(Policy policy, int nodes, Pin pin) {
        this.policy = policy;
        this.nodes = nodes;
        this.pin = pin;
    }

    /**
     * Reads the settings from a details map.
     *
     * @throws IllegalArgumentException when a value is not valid
     */
    public static NumaSettings fromDetails(Map<String, String> details) {
        if (details == null) {
            return new NumaSettings(Policy.NONE, 0, Pin.NODE);
        }
        return new NumaSettings(Policy.fromString(details.get(POLICY)), parseNodes(details.get(NODES)), Pin.fromString(details.get(PIN)));
    }

    protected static int parseNodes(String value) {
        if (StringUtils.isBlank(value) || AUTO.equalsIgnoreCase(value.trim())) {
            return 0;
        }
        try {
            int nodes = Integer.parseInt(value.trim());
            if (nodes >= 1) {
                return nodes;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new IllegalArgumentException(String.format("Invalid value '%s' for %s. Use auto or a number from 1 up.", value, NODES));
    }

    public Policy getPolicy() {
        return policy;
    }

    /**
     * @return the number of guest NUMA nodes, or 0 when CloudStack chooses
     */
    public int getNodes() {
        return nodes;
    }

    public Pin getPin() {
        return pin;
    }

    public boolean isEnabled() {
        return policy != Policy.NONE;
    }

    public boolean isStrict() {
        return policy == Policy.STRICT;
    }

    @Override
    public String toString() {
        return String.format("NumaSettings{policy=%s, nodes=%s, pin=%s}", policy, nodes == 0 ? AUTO : String.valueOf(nodes), pin);
    }
}
