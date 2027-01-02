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
package com.cloud.cluster.dao;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.cluster.ManagementServerHostVO;
import com.cloud.utils.db.GenericSearchBuilder;
import com.cloud.utils.db.SearchCriteria;

@RunWith(MockitoJUnitRunner.class)
public class ManagementServerHostDaoImplTest {
    @Spy
    ManagementServerHostDaoImpl dao = new ManagementServerHostDaoImpl();

    private SearchCriteria<String> nonUpSc;
    private SearchCriteria<String> upSc;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() {
        GenericSearchBuilder<ManagementServerHostVO, String> nonUpSearch = mock(GenericSearchBuilder.class);
        GenericSearchBuilder<ManagementServerHostVO, String> upSearch = mock(GenericSearchBuilder.class);
        nonUpSc = mock(SearchCriteria.class);
        upSc = mock(SearchCriteria.class);
        when(nonUpSearch.create()).thenReturn(nonUpSc);
        when(upSearch.create()).thenReturn(upSc);
        dao.NonUpStateMsSearch = nonUpSearch;
        dao.UpStateMsIpSearch = upSearch;
    }

    @Test
    public void listNonUpStateMsIPsExcludesAddressesOfUpManagementServers() {
        doReturn(List.of("10.1.1.1", "10.1.1.2")).when(dao).customSearch(nonUpSc, null);
        doReturn(List.of("10.1.1.1")).when(dao).customSearch(upSc, null);
        assertEquals(List.of("10.1.1.2"), dao.listNonUpStateMsIPs());
    }

    @Test
    public void listNonUpStateMsIPsKeepsAddressesNoUpManagementServerUses() {
        doReturn(List.of("10.1.1.2")).when(dao).customSearch(nonUpSc, null);
        doReturn(List.of("10.1.1.1")).when(dao).customSearch(upSc, null);
        assertEquals(List.of("10.1.1.2"), dao.listNonUpStateMsIPs());
    }

    @Test
    public void listNonUpStateMsIPsDoesNotQueryUpServersWhenAllAreUp() {
        doReturn(Collections.emptyList()).when(dao).customSearch(nonUpSc, null);
        assertTrue(dao.listNonUpStateMsIPs().isEmpty());
        verify(dao, never()).customSearch(upSc, null);
    }
}
