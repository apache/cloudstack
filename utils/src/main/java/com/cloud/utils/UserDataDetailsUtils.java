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

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Helpers for the userdata details string, stored as {@code Map.toString()} ({@code {K1=v1, K2=v2}}).
 */
public final class UserDataDetailsUtils {

    public static final String MASK = "*****";

    private UserDataDetailsUtils() {
    }

    public static Map<String, String> parse(String details) {
        Map<String, String> result = new LinkedHashMap<>();
        if (org.apache.commons.lang3.StringUtils.isBlank(details)) {
            return result;
        }
        String content = details.trim();
        if (content.startsWith("{") && content.endsWith("}")) {
            content = content.substring(1, content.length() - 1);
        }
        for (String pair : content.split(", ")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                result.put(pair.substring(0, idx).trim(), pair.substring(idx + 1));
            }
        }
        return result;
    }

    public static Set<String> splitParams(String csv) {
        if (org.apache.commons.lang3.StringUtils.isBlank(csv)) {
            return new LinkedHashSet<>();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Replaces the value of each sensitive key with {@link #MASK}, keeping the original format.
     */
    public static String mask(String details, Set<String> sensitiveKeys) {
        if (details == null || sensitiveKeys == null || sensitiveKeys.isEmpty()) {
            return details;
        }
        Map<String, String> map = parse(details);
        if (map.keySet().stream().noneMatch(sensitiveKeys::contains)) {
            return details;
        }
        map.replaceAll((k, v) -> sensitiveKeys.contains(k) ? MASK : v);
        return map.toString();
    }

    /**
     * When a client sends back a masked value for a sensitive key, keep the stored value instead of overwriting it.
     */
    public static Map<String, String> keepMaskedValues(Map<String, String> incoming, String storedDetails, Set<String> sensitiveKeys) {
        if (incoming == null || sensitiveKeys == null || sensitiveKeys.isEmpty()) {
            return incoming;
        }
        Map<String, String> stored = parse(storedDetails);
        Map<String, String> result = new LinkedHashMap<>(incoming);
        result.replaceAll((k, v) -> MASK.equals(v) && sensitiveKeys.contains(k) && stored.containsKey(k) ? stored.get(k) : v);
        return result;
    }
}
