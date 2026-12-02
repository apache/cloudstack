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

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.api.ApiConstants.HostDetails;
import org.apache.cloudstack.api.response.HostResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.ha.dao.HAConfigDao;
import org.apache.cloudstack.outofbandmanagement.dao.OutOfBandManagementDao;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.api.ApiDBUtils;
import com.cloud.api.query.vo.HostJoinVO;
import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.host.Host;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.resource.ResourceState;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;

@RunWith(MockitoJUnitRunner.class)
public class HostJoinDaoImplTest {

    @Mock
    private HostDetailsDao hostDetailsDao;
    @Mock
    private HAConfigDao haConfigDao;
    @Mock
    private OutOfBandManagementDao outOfBandManagementDao;
    @Mock
    private ManagementServerHostDao managementServerHostDao;
    @Mock
    private AnnotationDao annotationDao;
    @Mock
    private AccountManager accountManager;

    @InjectMocks
    private HostJoinDaoImpl hostJoinDao;

    private HostResponse newRoutingHostResponse(Map<String, String> hostDetails) {
        HostJoinVO host = Mockito.mock(HostJoinVO.class);
        Mockito.when(host.getId()).thenReturn(1L);
        Mockito.when(host.getType()).thenReturn(Host.Type.Routing);
        Mockito.when(host.getResourceState()).thenReturn(ResourceState.Enabled);
        Mockito.when(hostDetailsDao.findDetails(1L)).thenReturn(hostDetails);
        CallContext callContext = Mockito.mock(CallContext.class);
        Mockito.when(callContext.getCallingAccount()).thenReturn(Mockito.mock(Account.class));

        try (MockedStatic<ApiDBUtils> ignored = Mockito.mockStatic(ApiDBUtils.class);
             MockedStatic<CallContext> callContextMocked = Mockito.mockStatic(CallContext.class)) {
            callContextMocked.when(CallContext::current).thenReturn(callContext);
            return hostJoinDao.newHostResponse(host, EnumSet.of(HostDetails.min));
        }
    }

    @Test
    public void newHostResponseReportsTheMigrationIpOfAHostWithADedicatedMigrationNetwork() {
        Map<String, String> hostDetails = new HashMap<>();
        hostDetails.put(Host.HOST_MIGRATION_IP, "10.5.5.5");

        Assert.assertEquals("10.5.5.5", newRoutingHostResponse(hostDetails).getMigrationIp());
    }

    @Test
    public void newHostResponseLeavesTheMigrationIpUnsetWithoutADedicatedMigrationNetwork() {
        Assert.assertNull(newRoutingHostResponse(new HashMap<>()).getMigrationIp());
    }
}
