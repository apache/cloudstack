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

import com.cloud.event.Event;
import com.cloud.event.EventVO;
import com.cloud.utils.db.GenericDao;

public interface EventDao extends GenericDao<EventVO, Long> {
    /**
     * Finds the last non-archived start event matching the specified criteria.
     * Events are ordered by ID in descending order, returning the most recent one.
     *
     * @param type         the event type to search for
     * @param state        the event state to search for (e.g., {@link Event.State#Scheduled})
     * @param resourceId   the resource ID associated with the event
     * @param resourceType the resource type associated with the event
     * @return the most recent EventVO matching the criteria, or null if not found
     */
    EventVO findLastEvent(String type, Event.State state, Long resourceId, String resourceType);

    long archiveEvents(List<Long> ids, String type, Date startDate, Date endDate, Long accountId, List<Long> domainIds,
                       long limitPerQuery);

    long deleteEvents(List<Long> ids, Date startDate, Date endDate, Date limitDate, String type, Long accountId, List<Long> domainIds,
                      long limitPerQuery);

    /**
     * Returns the most recent outcome events (state Created or Completed) of the given type for a resource, newest first.
     * Scheduled and Started events are left out, as they precede every attempt and say nothing about how it ended.
     * Used to derive how many consecutive attempts have failed for that resource without a dedicated counter column.
     */
    List<EventVO> listLatestOutcomeEventsByResource(long resourceId, String resourceType, String type, int limit);

}
