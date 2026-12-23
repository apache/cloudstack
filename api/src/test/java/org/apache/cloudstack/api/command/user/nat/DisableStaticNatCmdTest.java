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
package org.apache.cloudstack.api.command.user.nat;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.IpAddress;
import com.cloud.utils.db.EntityManager;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

@RunWith(MockitoJUnitRunner.class)
public class DisableStaticNatCmdTest {

    @Mock
    private EntityManager entityManager;

    @InjectMocks
    private DisableStaticNatCmd cmd = new DisableStaticNatCmd();

    @Test
    public void getEntityOwnerIdReturnsAccountOfIpAddress() {
        IpAddress ip = Mockito.mock(IpAddress.class);
        Mockito.when(ip.getAccountId()).thenReturn(5L);
        Mockito.when(entityManager.findById(IpAddress.class, 1L)).thenReturn(ip);
        ReflectionTestUtils.setField(cmd, "_entityMgr", entityManager);
        ReflectionTestUtils.setField(cmd, "ipAddressId", 1L);

        Assert.assertEquals(5L, cmd.getEntityOwnerId());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void getEntityOwnerIdThrowsWhenIpAddressIsMissing() {
        ReflectionTestUtils.setField(cmd, "_entityMgr", entityManager);
        ReflectionTestUtils.setField(cmd, "ipAddressId", 1L);

        cmd.getEntityOwnerId();
    }
}
