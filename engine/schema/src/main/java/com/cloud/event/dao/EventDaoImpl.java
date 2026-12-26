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
package com.cloud.event.dao;

import java.util.Date;
import java.util.List;


import org.apache.commons.collections4.CollectionUtils;
import org.springframework.stereotype.Component;

import com.cloud.event.Event.State;
import com.cloud.event.EventVO;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.SearchCriteria.Op;
import com.cloud.utils.db.UpdateBuilder;

@Component
public class EventDaoImpl extends GenericDaoBase<EventVO, Long> implements EventDao {

    private static final String FIELD_RESOURCE_ID = "resourceId";
    private static final String FIELD_RESOURCE_TYPE = "resourceType";

    protected final SearchBuilder<EventVO> ToArchiveOrDeleteEventSearch;
    protected final SearchBuilder<EventVO> LastStartEventSearch;
    protected final SearchBuilder<EventVO> LatestEventsByResourceSearch;

    public EventDaoImpl() {
        LatestEventsByResourceSearch = createSearchBuilder();
        LatestEventsByResourceSearch.and(FIELD_RESOURCE_ID, LatestEventsByResourceSearch.entity().getResourceId(), Op.EQ);
        LatestEventsByResourceSearch.and(FIELD_RESOURCE_TYPE, LatestEventsByResourceSearch.entity().getResourceType(), Op.EQ);
        LatestEventsByResourceSearch.and("type", LatestEventsByResourceSearch.entity().getType(), Op.EQ);
        LatestEventsByResourceSearch.and("state", LatestEventsByResourceSearch.entity().getState(), Op.IN);
        LatestEventsByResourceSearch.and("archived", LatestEventsByResourceSearch.entity().getArchived(), Op.EQ);
        LatestEventsByResourceSearch.done();

        ToArchiveOrDeleteEventSearch = createSearchBuilder();
        ToArchiveOrDeleteEventSearch.and("id", ToArchiveOrDeleteEventSearch.entity().getId(), Op.IN);
        ToArchiveOrDeleteEventSearch.and("type", ToArchiveOrDeleteEventSearch.entity().getType(), Op.EQ);
        ToArchiveOrDeleteEventSearch.and("accountId", ToArchiveOrDeleteEventSearch.entity().getAccountId(), Op.EQ);
        ToArchiveOrDeleteEventSearch.and("domainIds", ToArchiveOrDeleteEventSearch.entity().getDomainId(), Op.IN);
        ToArchiveOrDeleteEventSearch.and("createdDateB", ToArchiveOrDeleteEventSearch.entity().getCreateDate(), Op.BETWEEN);
        ToArchiveOrDeleteEventSearch.and("createdDateG", ToArchiveOrDeleteEventSearch.entity().getCreateDate(), Op.GTEQ);
        ToArchiveOrDeleteEventSearch.and("createdDateL", ToArchiveOrDeleteEventSearch.entity().getCreateDate(), Op.LTEQ);
        ToArchiveOrDeleteEventSearch.and("createdDateLT", ToArchiveOrDeleteEventSearch.entity().getCreateDate(), Op.LT);
        ToArchiveOrDeleteEventSearch.and("archived", ToArchiveOrDeleteEventSearch.entity().getArchived(), Op.EQ);
        ToArchiveOrDeleteEventSearch.done();

        LastStartEventSearch = createSearchBuilder();
        LastStartEventSearch.and("type", LastStartEventSearch.entity().getType(), Op.EQ);
        LastStartEventSearch.and("state", LastStartEventSearch.entity().getState(), Op.EQ);
        LastStartEventSearch.and(FIELD_RESOURCE_ID, LastStartEventSearch.entity().getResourceId(), Op.EQ);
        LastStartEventSearch.and(FIELD_RESOURCE_TYPE, LastStartEventSearch.entity().getResourceType(), Op.EQ);
        LastStartEventSearch.and("archived", LastStartEventSearch.entity().getArchived(), Op.EQ);
        LastStartEventSearch.done();
    }

    @Override
    public EventVO findLastEvent(String type, State state, Long resourceId, String resourceType) {
        SearchCriteria<EventVO> sc = LastStartEventSearch.create();
        sc.setParameters("type", type);
        sc.setParameters("state", state);
        sc.setParameters(FIELD_RESOURCE_ID, resourceId);
        sc.setParameters(FIELD_RESOURCE_TYPE, resourceType);
        sc.setParameters("archived", false);
        return findLastOneBy(sc);
    }

    private SearchCriteria<EventVO> createEventSearchCriteria(List<Long> ids, String type, Date startDate, Date endDate,
                                                              Date limitDate, Long accountId, List<Long> domainIds) {
        SearchCriteria<EventVO> sc = ToArchiveOrDeleteEventSearch.create();

        if (CollectionUtils.isNotEmpty(ids)) {
            sc.setParameters("id", ids.toArray(new Object[0]));
        }
        if (CollectionUtils.isNotEmpty(domainIds)) {
            sc.setParameters("domainIds", domainIds.toArray(new Object[0]));
        }
        if (startDate != null && endDate != null) {
            sc.setParameters("createdDateB", startDate, endDate);
        } else if (endDate != null) {
            sc.setParameters("createdDateL", endDate);
        } else if (startDate != null) {
            sc.setParameters("createdDateG", startDate);
        }
        sc.setParametersIfNotNull("accountId", accountId);
        sc.setParametersIfNotNull("createdDateLT", limitDate);
        sc.setParametersIfNotNull("type", type);
        sc.setParameters("archived", false);

        return sc;
    }

    private boolean allIdsMatch(List<Long> ids, SearchCriteria<EventVO> sc) {
        return CollectionUtils.isEmpty(ids) || getCountIncludingRemoved(sc) == ids.size();
    }

    @Override
    public List<EventVO> listLatestOutcomeEventsByResource(long resourceId, String resourceType, String type, int limit) {
        SearchCriteria<EventVO> sc = LatestEventsByResourceSearch.create();
        sc.setParameters(FIELD_RESOURCE_ID, resourceId);
        sc.setParameters(FIELD_RESOURCE_TYPE, resourceType);
        sc.setParameters("type", type);
        sc.setParameters("state", State.Created, State.Completed);
        sc.setParameters("archived", false);
        Filter filter = new Filter(EventVO.class, "createDate", false, 0L, (long) limit);
        // created has one-second granularity; break ties by insertion order
        filter.addOrderBy(EventVO.class, "id", false);
        return listBy(sc, filter);
    }

    @Override
    public long archiveEvents(List<Long> ids, String type, Date startDate, Date endDate, Long accountId, List<Long> domainIds,
                              long limitPerQuery) {
        SearchCriteria<EventVO> sc = createEventSearchCriteria(ids, type, startDate, endDate, null, accountId, domainIds);
        if (!allIdsMatch(ids, sc)) {
            return 0L;
        }

        long totalArchived = 0L;
        int archived;
        do {
            EventVO eventForUpdate = createForUpdate();
            eventForUpdate.setArchived(true);
            UpdateBuilder ub = getUpdateBuilder(eventForUpdate);
            archived = update(ub, sc, limitPerQuery > 0 ? (int) Math.min(limitPerQuery, Integer.MAX_VALUE) : null);
            totalArchived += archived;
        } while (limitPerQuery > 0 && archived >= limitPerQuery);

        return totalArchived;
    }

    @Override
    public long deleteEvents(List<Long> ids, Date startDate, Date endDate, Date limitDate, String type, Long accountId,
                             List<Long> domainIds, long limitPerQuery) {
        SearchCriteria<EventVO> sc = createEventSearchCriteria(ids, type, startDate, endDate, limitDate, accountId, domainIds);
        if (!allIdsMatch(ids, sc)) {
            return 0L;
        }
        return batchExpunge(sc, limitPerQuery);
    }
}
