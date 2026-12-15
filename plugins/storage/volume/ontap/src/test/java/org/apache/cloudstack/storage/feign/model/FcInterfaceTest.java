/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.cloudstack.storage.feign.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FcInterfaceTest {

    @Test
    void deserializesOntapFcInterfaceResponseRecord() throws Exception {
        String json = "{"
                + "\"uuid\":\"fc-lif-uuid-1\","
                + "\"name\":\"lif_fc_01\","
                + "\"wwpn\":\"20:01:00:a0:98:11:22:33\","
                + "\"wwnn\":\"20:00:00:a0:98:11:22:33\","
                + "\"data_protocol\":\"fcp\","
                + "\"state\":\"up\","
                + "\"enabled\":true,"
                + "\"svm\":{\"uuid\":\"svm-uuid-1\",\"name\":\"svm_fc\"},"
                + "\"location\":{"
                + "  \"home_node\":{\"name\":\"node1\"},"
                + "  \"node\":{\"name\":\"node1\"},"
                + "  \"port\":{\"uuid\":\"port-uuid-1\",\"name\":\"0c\"},"
                + "  \"is_home\":true"
                + "},"
                + "\"unknown_future_field\":\"ignored\""
                + "}";

        ObjectMapper mapper = new ObjectMapper();
        FcInterface fc = mapper.readValue(json, FcInterface.class);

        assertEquals("fc-lif-uuid-1", fc.getUuid());
        assertEquals("lif_fc_01", fc.getName());
        assertEquals("20:01:00:a0:98:11:22:33", fc.getWwpn());
        assertEquals("20:00:00:a0:98:11:22:33", fc.getWwnn());
        assertEquals("fcp", fc.getDataProtocol());
        assertEquals("up", fc.getState());
        assertTrue(Boolean.TRUE.equals(fc.getEnabled()));
        assertNotNull(fc.getSvm());
        assertEquals("svm_fc", fc.getSvm().getName());
        assertNotNull(fc.getLocation());
        assertEquals("node1", fc.getLocation().getHomeNode().getName());
        assertEquals("node1", fc.getLocation().getNode().getName());
        assertEquals("0c", fc.getLocation().getPort().getName());
        assertTrue(Boolean.TRUE.equals(fc.getLocation().getIsHome()));
    }
}
