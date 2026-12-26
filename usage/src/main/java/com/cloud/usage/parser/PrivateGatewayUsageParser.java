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

import com.cloud.usage.UsagePrivateGatewayVO;
import com.cloud.usage.UsageVO;
import com.cloud.usage.dao.UsagePrivateGatewayDao;
import com.cloud.user.AccountVO;
import javax.inject.Inject;
import org.apache.cloudstack.usage.UsageTypes;
import org.springframework.stereotype.Component;

import java.text.DecimalFormat;
import java.util.Date;
import java.util.List;

@Component
public class PrivateGatewayUsageParser extends UsageParser {
    @Inject
    private UsagePrivateGatewayDao privateGatewayDao;

    @Override
    public String getParserName() {
        return "Private Gateway";
    }

    @Override
    protected boolean parse(AccountVO account, Date startDate, Date endDate) {
        if ((endDate == null) || endDate.after(new Date())) {
            endDate = new Date();
        }

        final List<UsagePrivateGatewayVO> usageGateways = privateGatewayDao.getUsageRecords(account.getId(), startDate, endDate);
        if (usageGateways == null || usageGateways.isEmpty()) {
            logger.debug("Cannot find any private gateway usage for account [{}] in period between [{}] and [{}].", account, startDate, endDate);
            return true;
        }

        for (final UsagePrivateGatewayVO usageGateway : usageGateways) {
            Long zoneId = usageGateway.getZoneId();
            Date createdDate = usageGateway.getCreated();
            Date removedDate = usageGateway.getRemoved();
            if (createdDate.before(startDate)) {
                createdDate = startDate;
            }

            if (removedDate == null || removedDate.after(endDate)) {
                removedDate = endDate;
            }

            final long duration = (removedDate.getTime() - createdDate.getTime()) + 1;
            final float usage = duration / 1000f / 60f / 60f;
            DecimalFormat dFormat = new DecimalFormat("#.######");
            String usageDisplay = dFormat.format(usage);

            long gatewayId = usageGateway.getGatewayId();
            logger.debug("Creating private gateway usage record with id [{}], usage [{}], startDate [{}], and endDate [{}], for account [{}].",
                    gatewayId, usageDisplay, startDate, endDate, account.getId());

            String description = String.format("Private gateway usage for private gateway ID: %d", gatewayId);
            UsageVO usageRecord =
                    new UsageVO(zoneId, account.getAccountId(), account.getDomainId(), description, usageDisplay + " Hrs",
                            UsageTypes.PRIVATE_GATEWAY, (double) usage, null, null, null, null, gatewayId,
                            (long)0, null, startDate, endDate);
            usageDao.persist(usageRecord);
        }

        return true;
    }
}
