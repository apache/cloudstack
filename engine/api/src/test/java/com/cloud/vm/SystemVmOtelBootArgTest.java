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

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SystemVmOtelBootArgTest {
    @Test
    public void validEndpointBecomesABootArgument() {
        assertEquals(" otelendpoint=http://collector.example:4318", SystemVmOtelBootArg.of("http://collector.example:4318"));
        assertEquals(" otelendpoint=https://10.1.1.5:4318/otlp", SystemVmOtelBootArg.of(" https://10.1.1.5:4318/otlp "));
        assertEquals(" otelendpoint=http://[fd00::5]:4318", SystemVmOtelBootArg.of("http://[fd00::5]:4318"));
    }

    @Test
    public void emptyOrUnsafeEndpointIsLeftOut() {
        assertEquals("", SystemVmOtelBootArg.of(null));
        assertEquals("", SystemVmOtelBootArg.of(""));
        assertEquals("", SystemVmOtelBootArg.of("collector:4318"));
        assertEquals("another boot argument", "", SystemVmOtelBootArg.of("http://c:4318 type=router"));
        assertEquals("", SystemVmOtelBootArg.of("http://c:4318/$(reboot)"));
        assertEquals("", SystemVmOtelBootArg.of("http://c:4318/;reboot"));
        assertEquals("", SystemVmOtelBootArg.of("file:///etc/passwd"));
    }
}
