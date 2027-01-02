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
package com.cloud.utils.backoff.impl;

import java.util.Map;

final class BackoffParams {

    private BackoffParams() {
    }

    static long parsePositive(Map<String, Object> params, String key, long defaultValue) {
        Object raw = params == null ? null : params.get(key);
        if (raw == null) {
            return defaultValue;
        }
        String value = String.valueOf(raw).trim();
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(String.format("%s must be a positive number, got '%s'", key, value), e);
        }
        if (parsed <= 0) {
            throw new IllegalArgumentException(String.format("%s must be a positive number, got %d", key, parsed));
        }
        return parsed;
    }

    static int parsePositiveInt(Map<String, Object> params, String key, int defaultValue) {
        long parsed = parsePositive(params, key, defaultValue);
        if (parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(String.format("%s must not exceed %d, got %d", key, Integer.MAX_VALUE, parsed));
        }
        return (int) parsed;
    }
}
