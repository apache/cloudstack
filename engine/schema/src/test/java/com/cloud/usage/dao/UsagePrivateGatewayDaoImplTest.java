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
package com.cloud.usage.dao;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.List;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.usage.UsagePrivateGatewayVO;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;

@RunWith(MockitoJUnitRunner.class)
public class UsagePrivateGatewayDaoImplTest {

    private static final long NETWORK_ID = 7L;

    @Mock
    private SearchBuilder<UsagePrivateGatewayVO> networkSearch;

    @Mock
    private SearchCriteria<UsagePrivateGatewayVO> searchCriteria;

    @Spy
    private UsagePrivateGatewayDaoImpl usagePrivateGatewayDao;

    private boolean activeRowsOnly;

    @Before
    public void setUp() {
        ReflectionTestUtils.setField(usagePrivateGatewayDao, "networkSearch", networkSearch);
        when(networkSearch.create()).thenReturn(searchCriteria);
        // Return only active rows when the search asks for them
        lenient().doAnswer(invocation -> activeRowsOnly = true).when(searchCriteria).addAnd(eq("removed"), eq(SearchCriteria.Op.NULL));
    }

    private void mockRows(UsagePrivateGatewayVO... rows) {
        doAnswer(invocation -> activeRowsOnly ? List.of() : List.of(rows))
                .when(usagePrivateGatewayDao).searchIncludingRemoved(eq(searchCriteria), any(Filter.class), isNull(), eq(false));
    }

    @Test
    public void isPrivateGatewayNetworkFindsDeletedGateway() {
        // Find deleted gateways too. Their last traffic is parsed after the delete event
        mockRows(new UsagePrivateGatewayVO(1L, NETWORK_ID, 1L, 2L, 3L, new Date(1_000_000L), new Date(2_000_000L)));

        Assert.assertTrue(usagePrivateGatewayDao.isPrivateGatewayNetwork(NETWORK_ID));
    }

    @Test
    public void isPrivateGatewayNetworkIsFalseForOtherNetworks() {
        mockRows();

        Assert.assertFalse(usagePrivateGatewayDao.isPrivateGatewayNetwork(NETWORK_ID));
    }
}
