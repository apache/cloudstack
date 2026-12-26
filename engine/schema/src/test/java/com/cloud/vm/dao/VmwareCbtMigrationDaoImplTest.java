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

package com.cloud.vm.dao;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.tngtech.java.junit.dataprovider.DataProvider;
import com.tngtech.java.junit.dataprovider.DataProviderRunner;

@RunWith(DataProviderRunner.class)
public class VmwareCbtMigrationDaoImplTest {
    private static class BindingDao extends VmwareCbtMigrationDaoImpl {
        void bind(PreparedStatement statement, String field, String value) throws SQLException {
            prepareAttribute(1, statement, getAllAttributes().get(field), value);
        }
    }

    @Test
    @DataProvider({"dataDiskOfferingMap", "nicNetworkMap", "nicIpAddressMap", "importDetails"})
    public void preservesJsonLongerThan255Characters(String field) throws SQLException {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("UEFI", "LEGACY");
        details.put("kvm.guest.os.machine.type", "q35");
        details.put("video.hardware", "vga");
        details.put("video.ram", "32768");
        details.put("vddk.lib.dir", "/opt/vmware/vmware-vix-disklib-distrib");
        details.put("vddk.transports", "nbdssl");
        details.put("vddk.thumbprint", "AB:".repeat(19) + "AB");
        Gson gson = new Gson();
        String json = gson.toJson(details);
        assertEquals(257, json.length());

        PreparedStatement statement = mock(PreparedStatement.class);
        new BindingDao().bind(statement, field, json);

        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(statement).setBytes(eq(1), bytes.capture());
        assertArrayEquals(json.getBytes(UTF_8), bytes.getValue());
        Map<String, String> actual = gson.fromJson(new String(bytes.getValue(), UTF_8),
                new TypeToken<Map<String, String>>() { }.getType());
        assertEquals(details, actual);
    }
}
