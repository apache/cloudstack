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

import com.cloud.usage.UsagePrivateGatewayVO;
import com.cloud.usage.UsageVO;
import com.cloud.usage.dao.UsageDao;
import com.cloud.usage.dao.UsagePrivateGatewayDao;
import com.cloud.user.AccountVO;

@RunWith(MockitoJUnitRunner.class)
public class PrivateGatewayUsageParserTest {

    private static final long HOUR = 60L * 60L * 1000L;
    private static final long ACCOUNT_ID = 2L;
    private static final long DOMAIN_ID = 1L;
    private static final long ZONE_ID = 1L;

    @Mock
    private UsagePrivateGatewayDao privateGatewayDao;

    @Mock
    private UsageDao usageDao;

    @Mock
    private AccountVO account;

    @InjectMocks
    private PrivateGatewayUsageParser parser = new PrivateGatewayUsageParser();

    private final Date startDate = new Date(1_700_000_000_000L);
    private final Date endDate = new Date(startDate.getTime() + 24 * HOUR - 1);

    @Before
    public void setUp() {
        parser.usageDao = usageDao;
        Mockito.when(account.getId()).thenReturn(ACCOUNT_ID);
        Mockito.when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        Mockito.when(account.getDomainId()).thenReturn(DOMAIN_ID);
    }

    private List<UsageVO> parseAndCapture(UsagePrivateGatewayVO... rows) {
        Mockito.when(privateGatewayDao.getUsageRecords(ACCOUNT_ID, startDate, endDate)).thenReturn(Arrays.asList(rows));

        Assert.assertTrue(parser.parse(account, startDate, endDate));

        ArgumentCaptor<UsageVO> captor = ArgumentCaptor.forClass(UsageVO.class);
        Mockito.verify(usageDao, Mockito.times(rows.length)).persist(captor.capture());
        return captor.getAllValues();
    }

    @Test
    public void gatewayExistingForTheWholePeriodIsMeteredForTheWholePeriod() {
        UsageVO usage = parseAndCapture(new UsagePrivateGatewayVO(10L, 7L, ZONE_ID, ACCOUNT_ID, DOMAIN_ID, new Date(startDate.getTime() - 30 * HOUR), null)).get(0);

        Assert.assertEquals(UsageTypes.PRIVATE_GATEWAY, usage.getUsageType());
        Assert.assertEquals(Long.valueOf(10L), usage.getUsageId());
        Assert.assertEquals(Long.valueOf(ZONE_ID), usage.getZoneId());
        Assert.assertEquals(Long.valueOf(ACCOUNT_ID), usage.getAccountId());
        Assert.assertEquals(24.0, usage.getRawUsage(), 0.001);
    }

    @Test
    public void gatewayCreatedAndDeletedInThePeriodIsMeteredForItsLifetime() {
        Date created = new Date(startDate.getTime() + 2 * HOUR);
        Date removed = new Date(startDate.getTime() + 7 * HOUR);

        UsageVO usage = parseAndCapture(new UsagePrivateGatewayVO(10L, 7L, ZONE_ID, ACCOUNT_ID, DOMAIN_ID, created, removed)).get(0);

        Assert.assertEquals(5.0, usage.getRawUsage(), 0.001);
    }

    @Test
    public void noGatewaysCreatesNoRecords() {
        Mockito.when(privateGatewayDao.getUsageRecords(ACCOUNT_ID, startDate, endDate)).thenReturn(Arrays.asList());

        Assert.assertTrue(parser.parse(account, startDate, endDate));

        Mockito.verify(usageDao, Mockito.never()).persist(Mockito.any(UsageVO.class));
    }
}
