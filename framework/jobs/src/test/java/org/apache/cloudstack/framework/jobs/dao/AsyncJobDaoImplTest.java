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
package org.apache.cloudstack.framework.jobs.dao;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.junit.Before;
import org.junit.Test;

import com.cloud.utils.Pair;
import com.cloud.utils.db.Attribute;
import com.cloud.utils.db.SearchCriteria;

public class AsyncJobDaoImplTest {

    private AsyncJobDaoImpl dao;
    /** Ids of each query, in order. */
    private final List<List<Long>> queriedIds = new ArrayList<>();
    /** Selected fields of each query, in order. */
    private final List<List<String>> selectedFields = new ArrayList<>();

    @Before
    public void setUp() {
        dao = spy(new AsyncJobDaoImpl());
        doAnswer(invocation -> {
            SearchCriteria<?> sc = invocation.getArgument(0);
            List<Long> ids = new ArrayList<>();
            for (Pair<Attribute, Object> value : sc.getValues()) {
                ids.add((Long) value.second());
            }
            queriedIds.add(ids);
            selectedFields.add(sc.getSelectFields().stream().map(Field::getName).collect(Collectors.toList()));
            List<AsyncJobVO> jobs = new ArrayList<>();
            for (Long id : ids) {
                if (id % 100 == 7) {
                    continue; // no such job
                }
                AsyncJobVO job = new AsyncJobVO();
                job.setId(id);
                job.setContextJson(id % 2 == 0 ? "{\"traceid\":\"t" + id + "\"}" : null);
                jobs.add(job);
            }
            return jobs;
        }).when(dao).customSearchIncludingRemoved(any(SearchCriteria.class), isNull());
    }

    private static List<Long> ids(long count) {
        return LongStream.rangeClosed(1, count).boxed().collect(Collectors.toList());
    }

    @Test
    public void getContextJsonsByIdsQueriesNothingWithoutIds() {
        assertTrue(dao.getContextJsonsByIds(null).isEmpty());
        assertTrue(dao.getContextJsonsByIds(Collections.emptyList()).isEmpty());
        verify(dao, never()).customSearchIncludingRemoved(any(SearchCriteria.class), any());
    }

    @Test
    public void getContextJsonsByIdsSelectsOnlyIdAndContextIncludingRemovedJobs() {
        Map<Long, String> contexts = dao.getContextJsonsByIds(Arrays.asList(2L, 3L, 7L));

        assertEquals(Collections.singletonList(Arrays.asList("id", "contextJson")), selectedFields);
        assertEquals(Collections.singletonList(Arrays.asList(2L, 3L, 7L)), queriedIds);
        verify(dao, never()).customSearch(any(SearchCriteria.class), any());
        assertEquals(2, contexts.size());
        assertEquals("{\"traceid\":\"t2\"}", contexts.get(2L));
        assertTrue(contexts.containsKey(3L));
        assertEquals(null, contexts.get(3L));
        assertTrue(!contexts.containsKey(7L));
    }

    @Test
    public void getContextJsonsByIdsQueriesAtMost500IdsAtATime() {
        dao.getContextJsonsByIds(ids(AsyncJobDaoImpl.CONTEXT_IDS_BATCH_SIZE));
        assertEquals(Collections.singletonList(ids(500)), queriedIds);

        queriedIds.clear();
        List<Long> ids = ids(1201);
        Map<Long, String> contexts = dao.getContextJsonsByIds(ids);

        assertEquals(Arrays.asList(ids.subList(0, 500), ids.subList(500, 1000), ids.subList(1000, 1201)), queriedIds);
        assertEquals(1201 - 12, contexts.size());
        assertEquals("{\"traceid\":\"t500\"}", contexts.get(500L));
        assertEquals("{\"traceid\":\"t1200\"}", contexts.get(1200L));
    }
}
