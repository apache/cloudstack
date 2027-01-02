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
package com.cloud.api.query.dao;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.api.ApiConstants.DomainDetails;
import org.apache.cloudstack.api.response.ProjectResponse;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.api.ApiDBUtils;
import com.cloud.api.query.vo.ProjectJoinVO;
import com.cloud.projects.Project;
import com.cloud.projects.ProjectAccount;
import com.cloud.projects.ProjectAccountVO;
import com.cloud.projects.dao.ProjectAccountDao;
import com.cloud.server.ResourceTag.ResourceObjectType;
import com.cloud.user.AccountVO;
import com.cloud.user.UserVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.UserDao;

@RunWith(MockitoJUnitRunner.class)
public class ProjectJoinDaoImplTest {

    private static final long PROJECT_ID = 1L;
    private static final long PROJECT_ACCOUNT_ID = 2L;
    private static final long OWNER_ACCOUNT_ID = 3L;
    private static final long USER_ID = 4L;
    private static final long REMOVED_USER_ID = 5L;
    private static final long REMOVED_ACCOUNT_ID = 6L;

    @Mock
    private AccountDao _accountDao;
    @Mock
    private ProjectAccountDao projectAccountDao;
    @Mock
    private UserDao userDao;
    @Mock
    private ProjectJoinVO project;

    @InjectMocks
    private ProjectJoinDaoImpl projectJoinDao = new ProjectJoinDaoImpl();

    private MockedStatic<ApiDBUtils> apiDBUtils;

    @Before
    public void setUp() {
        apiDBUtils = Mockito.mockStatic(ApiDBUtils.class);
        apiDBUtils.when(() -> ApiDBUtils.listResourceTagViewByResourceUUID(Mockito.any(), Mockito.eq(ResourceObjectType.Project)))
                .thenReturn(Collections.emptyList());

        Mockito.when(project.getId()).thenReturn(PROJECT_ID);
        Mockito.when(project.getProjectAccountId()).thenReturn(PROJECT_ACCOUNT_ID);
        AccountVO projectAccount = Mockito.mock(AccountVO.class);
        Mockito.when(projectAccount.getAccountName()).thenReturn("PrjAcct");
        Mockito.when(_accountDao.findByIdIncludingRemoved(PROJECT_ACCOUNT_ID)).thenReturn(projectAccount);

        AccountVO ownerAccount = Mockito.mock(AccountVO.class);
        Mockito.when(ownerAccount.getAccountName()).thenReturn("owner");
        Mockito.when(_accountDao.findById(OWNER_ACCOUNT_ID)).thenReturn(ownerAccount);
    }

    @After
    public void tearDown() {
        apiDBUtils.close();
    }

    private ProjectAccountVO admin(long accountId, Long userId) {
        return new ProjectAccountVO(Mockito.mock(Project.class), accountId, ProjectAccount.Role.Admin, userId, null);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, String>> ownersOf(ProjectAccountVO... admins) {
        Mockito.when(projectAccountDao.listByProjectId(PROJECT_ID)).thenReturn(List.of(admins));
        ProjectResponse response = projectJoinDao.newProjectResponse(EnumSet.of(DomainDetails.min), project);
        return (List<Map<String, String>>) ReflectionTestUtils.getField(response, "owners");
    }

    @Test
    public void newProjectResponseTestListsAccountAndUserOwners() {
        UserVO user = Mockito.mock(UserVO.class);
        Mockito.when(user.getUsername()).thenReturn("projadmin");
        Mockito.when(user.getUuid()).thenReturn("user-uuid");
        Mockito.when(userDao.findById(USER_ID)).thenReturn(user);

        Assert.assertEquals(List.of(Map.of("account", "owner"), Map.of("account", "owner", "user", "projadmin", "userid", "user-uuid")),
                ownersOf(admin(OWNER_ACCOUNT_ID, null), admin(OWNER_ACCOUNT_ID, USER_ID)));
    }

    @Test
    public void newProjectResponseTestSkipsOwnerWhoseUserWasRemoved() {
        Assert.assertEquals(List.of(Map.of("account", "owner")),
                ownersOf(admin(OWNER_ACCOUNT_ID, REMOVED_USER_ID), admin(OWNER_ACCOUNT_ID, null)));
    }

    @Test
    public void newProjectResponseTestSkipsOwnerWhoseAccountWasRemoved() {
        Assert.assertEquals(List.of(Map.of("account", "owner")),
                ownersOf(admin(REMOVED_ACCOUNT_ID, null), admin(OWNER_ACCOUNT_ID, null)));
    }

    @Test
    public void newProjectResponseTestReturnsNoOwnersWhenOnlyOwnerWasRemoved() {
        Assert.assertEquals(Collections.emptyList(), ownersOf(admin(OWNER_ACCOUNT_ID, REMOVED_USER_ID)));
    }
}
