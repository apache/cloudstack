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
package com.cloud.vm;

import java.util.regex.Pattern;

/** The system VM boot argument for {@link VirtualMachineManager#SystemVmOtelEndpoint}. */
public final class SystemVmOtelBootArg {
    /** One http(s) URL without blanks or shell characters: it becomes a boot argument. */
    private static final Pattern ENDPOINT = Pattern.compile("https?://[A-Za-z0-9.:\\[\\]_/-]+");

    private SystemVmOtelBootArg() {
    }

    /** {@code " otelendpoint=<url>"}, with its leading blank, or "" when the endpoint is empty or not a valid URL. */
    public static String of(String endpoint) {
        if (endpoint == null || !ENDPOINT.matcher(endpoint.trim()).matches()) {
            return "";
        }
        return " otelendpoint=" + endpoint.trim();
    }
}
