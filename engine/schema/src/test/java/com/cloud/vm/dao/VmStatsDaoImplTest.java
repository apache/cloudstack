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
package com.cloud.vm.dao;

import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.utils.db.Filter;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.vm.VmStatsVO;

@RunWith(MockitoJUnitRunner.class)
public class VmStatsDaoImplTest {

    @Spy
    VmStatsDaoImpl vmStatsDaoImplSpy;

    SearchCriteria<VmStatsVO> searchCriteriaMock;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() {
        SearchBuilder<VmStatsVO> searchBuilderMock = Mockito.mock(SearchBuilder.class);
        searchCriteriaMock = Mockito.mock(SearchCriteria.class);
        Mockito.when(searchBuilderMock.create()).thenReturn(searchCriteriaMock);
        vmStatsDaoImplSpy.vmIdSearch = searchBuilderMock;
    }

    @Test
    public void findLatestByVmIdReadsOneRowOrderedByNewestTimestamp() {
        VmStatsVO latest = Mockito.mock(VmStatsVO.class);
        ArgumentCaptor<Filter> filterCaptor = ArgumentCaptor.forClass(Filter.class);
        Mockito.doReturn(Arrays.asList(latest)).when(vmStatsDaoImplSpy).searchIncludingRemoved(Mockito.any(SearchCriteria.class), filterCaptor.capture(),
                Mockito.isNull(), Mockito.eq(false));

        VmStatsVO result = vmStatsDaoImplSpy.findLatestByVmId(1L);

        Assert.assertSame(latest, result);
        Mockito.verify(searchCriteriaMock).setParameters("vmId", 1L);
        Filter filter = filterCaptor.getValue();
        Assert.assertEquals(Long.valueOf(1L), filter.getLimit());
        Assert.assertTrue(filter.getOrderBy().contains("timestamp"));
        Assert.assertTrue(filter.getOrderBy().contains("DESC"));
    }

    @Test
    public void findLatestByVmIdReturnsNullWhenThereAreNoStats() {
        Mockito.doReturn(new ArrayList<VmStatsVO>()).when(vmStatsDaoImplSpy).searchIncludingRemoved(Mockito.any(SearchCriteria.class), Mockito.any(Filter.class),
                Mockito.isNull(), Mockito.eq(false));

        Assert.assertNull(vmStatsDaoImplSpy.findLatestByVmId(1L));
    }
}
