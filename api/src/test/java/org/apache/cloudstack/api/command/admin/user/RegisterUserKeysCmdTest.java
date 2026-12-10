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

package org.apache.cloudstack.api.command.admin.user;

import org.apache.cloudstack.query.QueryService;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.db.EntityManager;

@RunWith(MockitoJUnitRunner.class)
public class RegisterUserKeysCmdTest {
    @Mock
    private EntityManager entityManager;

    @Mock
    private QueryService queryService;

    @InjectMocks
    private RegisterUserKeysCmd cmd;

    @Test
    public void getEntityOwnerIdReturnsTargetUserAccountWithoutListingUsers() {
        User user = Mockito.mock(User.class);
        Mockito.when(user.getAccountId()).thenReturn(42L);
        Mockito.when(entityManager.findById(User.class, 7L)).thenReturn(user);
        cmd.setUserId(7L);

        Assert.assertEquals(42L, cmd.getEntityOwnerId());
        Mockito.verifyNoInteractions(queryService);
    }

    @Test
    public void getEntityOwnerIdReturnsSystemAccountWhenUserDoesNotExist() {
        Mockito.when(entityManager.findById(User.class, 7L)).thenReturn(null);
        cmd.setUserId(7L);

        Assert.assertEquals(Account.ACCOUNT_ID_SYSTEM, cmd.getEntityOwnerId());
        Mockito.verifyNoInteractions(queryService);
    }
}
