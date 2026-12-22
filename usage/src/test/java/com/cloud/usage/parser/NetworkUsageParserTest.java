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
package com.cloud.usage.parser;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

import org.apache.cloudstack.usage.UsageTypes;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.usage.UsageNetworkVO;
import com.cloud.usage.UsageVO;
import com.cloud.usage.dao.UsageDao;
import com.cloud.usage.dao.UsageNetworkDao;
import com.cloud.usage.dao.UsagePrivateGatewayDao;
import com.cloud.user.AccountVO;
import com.cloud.utils.db.SearchCriteria;

@RunWith(MockitoJUnitRunner.class)
public class NetworkUsageParserTest {

    private static final long ACCOUNT_ID = 2L;
    private static final long DOMAIN_ID = 1L;
    private static final long ZONE_ID = 1L;
    private static final long ROUTER_ID = 10L;
    private static final long TIER_NETWORK_ID = 200L;
    private static final long PRIVATE_GATEWAY_NETWORK_ID = 300L;

    @Mock
    private UsageNetworkDao usageNetworkDao;

    @Mock
    private UsagePrivateGatewayDao usagePrivateGatewayDao;

    @Mock
    private UsageDao usageDao;

    @Mock
    private AccountVO account;

    @Mock
    private SearchCriteria<UsageNetworkVO> searchCriteria;

    @InjectMocks
    private NetworkUsageParser parser = new NetworkUsageParser();

    private final Date startDate = new Date(1_700_000_000_000L);
    private final Date endDate = new Date(startDate.getTime() + 60L * 60L * 1000L);

    @Before
    public void setUp() {
        parser.usageDao = usageDao;
        Mockito.when(account.getId()).thenReturn(ACCOUNT_ID);
        Mockito.when(account.getDomainId()).thenReturn(DOMAIN_ID);
        Mockito.when(usageNetworkDao.createSearchCriteria()).thenReturn(searchCriteria);
        Mockito.when(usagePrivateGatewayDao.isPrivateGatewayNetwork(TIER_NETWORK_ID)).thenReturn(false);
        Mockito.when(usagePrivateGatewayDao.isPrivateGatewayNetwork(PRIVATE_GATEWAY_NETWORK_ID)).thenReturn(true);
    }

    private UsageNetworkVO row(long networkId, long bytesSent, long bytesReceived) {
        return new UsageNetworkVO(ACCOUNT_ID, ZONE_ID, ROUTER_ID, "DomainRouter", networkId, bytesSent, bytesReceived, 0L, 0L, startDate.getTime());
    }

    private List<UsageVO> parse(UsageNetworkVO... rows) {
        Mockito.when(usageNetworkDao.search(searchCriteria, null)).thenReturn(Arrays.asList(rows));

        Assert.assertTrue(parser.parse(account, startDate, endDate));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<UsageVO>> captor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(usageDao).saveUsageRecords(captor.capture());
        return captor.getValue();
    }

    private UsageVO recordOfType(List<UsageVO> records, int usageType) {
        return records.stream().filter(r -> r.getUsageType() == usageType).findFirst().orElse(null);
    }

    @Test
    public void parseTestPrivateGatewayNetworkUsesPrivateGatewayTypes() {
        List<UsageVO> records = parse(row(PRIVATE_GATEWAY_NETWORK_ID, 1000L, 2000L));

        Assert.assertEquals(2, records.size());
        UsageVO sent = recordOfType(records, UsageTypes.PRIVATE_GATEWAY_BYTES_SENT);
        UsageVO received = recordOfType(records, UsageTypes.PRIVATE_GATEWAY_BYTES_RECEIVED);
        Assert.assertEquals(1000.0, sent.getRawUsage(), 0);
        Assert.assertEquals(2000.0, received.getRawUsage(), 0);
        Assert.assertEquals(Long.valueOf(PRIVATE_GATEWAY_NETWORK_ID), sent.getNetworkId());
        Assert.assertEquals(Long.valueOf(ROUTER_ID), sent.getUsageId());
    }

    @Test
    public void parseTestOtherNetworkKeepsNetworkTypes() {
        List<UsageVO> records = parse(row(TIER_NETWORK_ID, 1000L, 2000L));

        Assert.assertEquals(2, records.size());
        Assert.assertEquals(1000.0, recordOfType(records, UsageTypes.NETWORK_BYTES_SENT).getRawUsage(), 0);
        Assert.assertEquals(2000.0, recordOfType(records, UsageTypes.NETWORK_BYTES_RECEIVED).getRawUsage(), 0);
    }

    @Test
    public void parseTestPrivateGatewayAndPublicTrafficOnOneRouterStaySeparate() {
        List<UsageVO> records = parse(row(TIER_NETWORK_ID, 1000L, 2000L), row(PRIVATE_GATEWAY_NETWORK_ID, 30L, 40L));

        Assert.assertEquals(4, records.size());
        Assert.assertEquals(1000.0, recordOfType(records, UsageTypes.NETWORK_BYTES_SENT).getRawUsage(), 0);
        Assert.assertEquals(30.0, recordOfType(records, UsageTypes.PRIVATE_GATEWAY_BYTES_SENT).getRawUsage(), 0);
    }
}
