/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package com.cloud.network.dao;

import com.cloud.network.Networks;
import com.cloud.utils.db.GenericSearchBuilder;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Collections;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class NetworkDaoImplTest {

    @Mock
    SearchBuilder<NetworkVO> searchBuilderNetworkVoMock;

    @Mock
    SearchCriteria<NetworkVO> searchCriteriaNetworkVoMock;

    @Mock
    List<NetworkVO> listNetworkVoMock;

    @Test
    public void listByPhysicalNetworkTrafficTypeTestSetParametersValidation() {
        NetworkDaoImpl networkDaoImplSpy = Mockito.spy(NetworkDaoImpl.class);
        networkDaoImplSpy.AllFieldsSearch = searchBuilderNetworkVoMock;
        Mockito.doReturn(searchCriteriaNetworkVoMock).when(searchBuilderNetworkVoMock).create();
        Mockito.doNothing().when(searchCriteriaNetworkVoMock).setParameters(Mockito.anyString(), Mockito.any());
        Mockito.doReturn(listNetworkVoMock).when(networkDaoImplSpy).listBy(Mockito.any(SearchCriteria.class));

        long expectedPhysicalNetwork = 2513l;

        for (Networks.TrafficType trafficType : Networks.TrafficType.values()) {
            List<NetworkVO> result = networkDaoImplSpy.listByPhysicalNetworkTrafficType(expectedPhysicalNetwork, trafficType);
            Assert.assertEquals(listNetworkVoMock, result);
            Mockito.verify(searchCriteriaNetworkVoMock).setParameters("trafficType", trafficType);
        }

        Mockito.verify(searchCriteriaNetworkVoMock, Mockito.times(Networks.TrafficType.values().length)).setParameters("physicalNetworkId", expectedPhysicalNetwork);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void getNextGuestNetworkSortKeyTest() {
        NetworkDaoImpl networkDaoImplSpy = Mockito.spy(NetworkDaoImpl.class);
        GenericSearchBuilder<NetworkVO, Integer> maxSearchBuilder = Mockito.mock(GenericSearchBuilder.class);
        GenericSearchBuilder<NetworkVO, Integer> minSearchBuilder = Mockito.mock(GenericSearchBuilder.class);
        SearchCriteria<Integer> maxCriteria = Mockito.mock(SearchCriteria.class);
        SearchCriteria<Integer> minCriteria = Mockito.mock(SearchCriteria.class);

        networkDaoImplSpy.MaxSortKeySearch = maxSearchBuilder;
        networkDaoImplSpy.MinSortKeySearch = minSearchBuilder;
        Mockito.doReturn(maxCriteria).when(maxSearchBuilder).create();
        Mockito.doReturn(minCriteria).when(minSearchBuilder).create();

        Mockito.doReturn(Collections.singletonList(null)).when(networkDaoImplSpy).customSearch(maxCriteria, null);
        Assert.assertEquals(1, networkDaoImplSpy.getNextGuestNetworkSortKey(true));

        Mockito.doReturn(Collections.singletonList(10)).when(networkDaoImplSpy).customSearch(maxCriteria, null);
        Assert.assertEquals(11, networkDaoImplSpy.getNextGuestNetworkSortKey(true));

        Mockito.doReturn(Collections.singletonList(1)).when(networkDaoImplSpy).customSearch(minCriteria, null);
        Assert.assertEquals(0, networkDaoImplSpy.getNextGuestNetworkSortKey(false));
    }

    @Test
    public void listByIdsTestNullOrEmptyIdsReturnsEmptyList() {
        NetworkDaoImpl networkDaoImplSpy = Mockito.spy(NetworkDaoImpl.class);

        Assert.assertTrue(networkDaoImplSpy.listByIds(null).isEmpty());
        Assert.assertTrue(networkDaoImplSpy.listByIds(Collections.emptyList()).isEmpty());
        Mockito.verify(networkDaoImplSpy, Mockito.never()).listBy(Mockito.any(SearchCriteria.class));
    }

    @Test
    public void listByIdsTestBuildsInClause() {
        NetworkDaoImpl networkDaoImplSpy = Mockito.spy(NetworkDaoImpl.class);
        Mockito.doReturn(listNetworkVoMock).when(networkDaoImplSpy).listBy(Mockito.any(SearchCriteria.class));

        List<NetworkVO> result = networkDaoImplSpy.listByIds(List.of(1L, 2L, 3L));

        Assert.assertEquals(listNetworkVoMock, result);
        ArgumentCaptor<SearchCriteria> scCaptor = ArgumentCaptor.forClass(SearchCriteria.class);
        Mockito.verify(networkDaoImplSpy).listBy(scCaptor.capture());
        Assert.assertEquals("networks.id IN (?,?,?)", scCaptor.getValue().getWhereClause().trim());
    }
}
