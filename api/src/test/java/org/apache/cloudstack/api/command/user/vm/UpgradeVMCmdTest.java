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
package org.apache.cloudstack.api.command.user.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.api.ApiConstants;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.vm.VmDetailConstants;

public class UpgradeVMCmdTest {

    @Test
    public void getDetailsStoresIopsParametersUnderVmDetailKeys() {
        UpgradeVMCmd cmd = new UpgradeVMCmd();
        ReflectionTestUtils.setField(cmd, "minIops", 100L);
        ReflectionTestUtils.setField(cmd, "maxIops", 1000L);

        Map<String, String> details = cmd.getDetails();

        assertEquals("100", details.get(VmDetailConstants.MIN_IOPS));
        assertEquals("1000", details.get(VmDetailConstants.MAX_IOPS));
        assertFalse(details.containsKey(ApiConstants.MIN_IOPS));
        assertFalse(details.containsKey(ApiConstants.MAX_IOPS));
    }

    @Test
    public void getDetailsKeepsIopsPassedThroughDetailsMap() {
        UpgradeVMCmd cmd = new UpgradeVMCmd();
        Map<String, String> entry = new HashMap<>();
        entry.put(VmDetailConstants.MIN_IOPS, "150");
        entry.put(VmDetailConstants.MAX_IOPS, "750");
        Map<Integer, Map<String, String>> detailsParam = new HashMap<>();
        detailsParam.put(0, entry);
        ReflectionTestUtils.setField(cmd, "details", detailsParam);

        Map<String, String> details = cmd.getDetails();

        assertEquals("150", details.get(VmDetailConstants.MIN_IOPS));
        assertEquals("750", details.get(VmDetailConstants.MAX_IOPS));
    }

    @Test
    public void getDetailsOmitsIopsWhenNotProvided() {
        UpgradeVMCmd cmd = new UpgradeVMCmd();

        Map<String, String> details = cmd.getDetails();

        assertTrue(details.isEmpty());
    }
}
