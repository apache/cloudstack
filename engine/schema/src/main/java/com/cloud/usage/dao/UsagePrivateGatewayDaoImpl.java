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

import com.cloud.usage.UsagePrivateGatewayVO;
import com.cloud.utils.DateUtil;
import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.TransactionLegacy;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

@Component
public class UsagePrivateGatewayDaoImpl extends GenericDaoBase<UsagePrivateGatewayVO, Long> implements UsagePrivateGatewayDao {
    protected static final String GET_USAGE_RECORDS_BY_ACCOUNT = "SELECT id, gateway_id, network_id, zone_id, account_id, domain_id, created, removed FROM usage_private_gateway WHERE " +
            " account_id = ? AND ((removed IS NULL AND created <= ?) OR (created BETWEEN ? AND ?) OR (removed BETWEEN ? AND ?) " +
            " OR ((created <= ?) AND (removed >= ?)))";

    private SearchBuilder<UsagePrivateGatewayVO> usagePrivateGatewaySearch;
    private SearchBuilder<UsagePrivateGatewayVO> networkSearch;

    @PostConstruct
    public void init() {
        usagePrivateGatewaySearch = createSearchBuilder();
        usagePrivateGatewaySearch.and("gatewayId", usagePrivateGatewaySearch.entity().getGatewayId(), SearchCriteria.Op.EQ);
        usagePrivateGatewaySearch.done();

        networkSearch = createSearchBuilder();
        networkSearch.and("networkId", networkSearch.entity().getNetworkId(), SearchCriteria.Op.EQ);
        networkSearch.done();
    }

    @Override
    public void remove(long gatewayId, Date removed) {
        TransactionLegacy txn = TransactionLegacy.open(TransactionLegacy.USAGE_DB);
        try {
            SearchCriteria<UsagePrivateGatewayVO> sc = this.createSearchCriteria();
            sc.addAnd("gatewayId", SearchCriteria.Op.EQ, gatewayId);
            sc.addAnd("removed", SearchCriteria.Op.NULL);
            List<UsagePrivateGatewayVO> entries = listBy(sc);
            for (UsagePrivateGatewayVO entry : entries) {
                entry.setRemoved(removed);
                update(entry.getId(), entry);
            }
        } catch (final Exception e) {
            txn.rollback();
            logger.error(String.format("Error updating usage of private gateway due to [%s].", e.getMessage()), e);
        } finally {
            txn.close();
        }
    }

    @Override
    public List<UsagePrivateGatewayVO> getUsageRecords(Long accountId, Date startDate, Date endDate) {
        List<UsagePrivateGatewayVO> usageRecords = new ArrayList<>();
        TransactionLegacy txn = TransactionLegacy.open(TransactionLegacy.USAGE_DB);
        PreparedStatement pstmt;
        try {
            int i = 1;
            pstmt = txn.prepareAutoCloseStatement(GET_USAGE_RECORDS_BY_ACCOUNT);
            pstmt.setLong(i++, accountId);

            // Compare the period's start and end dates with created and removed several times. Each ? needs its own value
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), endDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), startDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), endDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), startDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), endDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), startDate));
            pstmt.setString(i++, DateUtil.getDateDisplayString(TimeZone.getTimeZone("GMT"), endDate));

            ResultSet rs = pstmt.executeQuery();
            while (rs.next()) {
                long id = rs.getLong(1);
                long gatewayId = rs.getLong(2);
                Long networkId = rs.getObject(3) == null ? null : rs.getLong(3);
                long zoneId = rs.getLong(4);
                long acctId = rs.getLong(5);
                long domId = rs.getLong(6);
                Date createdDate = null;
                Date removedDate = null;
                String createdTS = rs.getString(7);
                String removedTS = rs.getString(8);

                if (createdTS != null) {
                    createdDate = DateUtil.parseDateString(s_gmtTimeZone, createdTS);
                }
                if (removedTS != null) {
                    removedDate = DateUtil.parseDateString(s_gmtTimeZone, removedTS);
                }
                usageRecords.add(new UsagePrivateGatewayVO(id, gatewayId, networkId, zoneId, acctId, domId, createdDate, removedDate));
            }
        } catch (Exception e) {
            txn.rollback();
            logger.warn("Error getting private gateway usage records", e);
        } finally {
            txn.close();
        }

        return usageRecords;
    }

    @Override
    public List<UsagePrivateGatewayVO> listAll(long gatewayId) {
        SearchCriteria<UsagePrivateGatewayVO> sc = usagePrivateGatewaySearch.create();
        sc.setParameters("gatewayId", gatewayId);
        return listBy(sc);
    }

    @Override
    public boolean isPrivateGatewayNetwork(long networkId) {
        SearchCriteria<UsagePrivateGatewayVO> sc = networkSearch.create();
        sc.setParameters("networkId", networkId);
        // A deleted gateway's last traffic is parsed after its delete event, so removed rows count too
        return findOneIncludingRemovedBy(sc) != null;
    }
}
