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

import org.apache.cloudstack.api.ApiConstants.DomainDetails;
import org.apache.cloudstack.api.response.ProjectResponse;
import org.junit.Assert;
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
import com.cloud.projects.dao.ProjectAccountDao;
import com.cloud.user.AccountVO;
import com.cloud.user.dao.AccountDao;

@RunWith(MockitoJUnitRunner.class)
public class ProjectJoinDaoImplTest {

    @InjectMocks
    private ProjectJoinDaoImpl projectJoinDaoImpl;

    @Mock
    private AccountDao accountDao;

    @Mock
    private ProjectAccountDao projectAccountDao;

    @Test
    public void testProjectResponseNamesTheProjectAccount() {
        ProjectJoinVO project = Mockito.mock(ProjectJoinVO.class);
        Mockito.when(project.getProjectAccountId()).thenReturn(7L);
        AccountVO projectAccount = Mockito.mock(AccountVO.class);
        Mockito.when(projectAccount.getUuid()).thenReturn("project-account-uuid");
        Mockito.when(projectAccount.getAccountName()).thenReturn("PrjAcct-project-1");
        Mockito.when(accountDao.findByIdIncludingRemoved(7L)).thenReturn(projectAccount);

        ProjectResponse response;
        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class)) {
            ignored.when(() -> ApiDBUtils.listResourceTagViewByResourceUUID(Mockito.any(), Mockito.any())).thenReturn(Collections.emptyList());
            response = projectJoinDaoImpl.newProjectResponse(EnumSet.of(DomainDetails.min), project);
        }

        Assert.assertEquals("project-account-uuid", ReflectionTestUtils.getField(response, "projectAccountId"));
        Assert.assertEquals("PrjAcct-project-1", ReflectionTestUtils.getField(response, "projectAccountName"));
    }
}
