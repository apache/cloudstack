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

package org.apache.cloudstack.outofbandmanagement.driver.ipmitool;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.cloudstack.outofbandmanagement.OutOfBandManagement;
import org.apache.cloudstack.outofbandmanagement.driver.OutOfBandManagementDriverResponse;
import org.joda.time.Duration;
import org.junit.After;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.utils.exception.CloudRuntimeException;
import com.google.common.collect.ImmutableMap;

public class IpmitoolOutOfBandManagementDriverTest {

    private static final String IPMI_PASSWORD = "IpmiS3cr3t";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @After
    public void tearDown() {
        executor.shutdownNow();
    }

    @Test
    public void getIpmiUserIdDoesNotExposePasswordWhenUserListFails() {
        IpmitoolOutOfBandManagementDriver driver = new IpmitoolOutOfBandManagementDriver();
        IpmitoolWrapper ipmitool = Mockito.spy(new IpmitoolWrapper(executor));
        Mockito.doReturn(new OutOfBandManagementDriverResponse(null, "Unable to establish IPMI v2 / RMCP+ session", false))
                .when(ipmitool).executeCommands(ArgumentMatchers.<List<String>>any(), ArgumentMatchers.any(Duration.class));
        ReflectionTestUtils.setField(driver, "IPMITOOL", ipmitool);
        ImmutableMap<OutOfBandManagement.Option, String> options = ImmutableMap.of(
                OutOfBandManagement.Option.ADDRESS, "10.0.0.10",
                OutOfBandManagement.Option.USERNAME, "admin",
                OutOfBandManagement.Option.PASSWORD, IPMI_PASSWORD);

        Duration timeout = Duration.standardSeconds(10);

        CloudRuntimeException e = assertThrows(CloudRuntimeException.class,
                () -> ReflectionTestUtils.invokeMethod(driver, "getIpmiUserId", options, timeout));

        assertFalse(e.getMessage().contains(IPMI_PASSWORD));
        assertTrue(e.getMessage().contains("Failed to find IPMI user [admin]"));
        assertTrue(e.getMessage().contains("Unable to establish IPMI v2 / RMCP+ session"));
    }
}
