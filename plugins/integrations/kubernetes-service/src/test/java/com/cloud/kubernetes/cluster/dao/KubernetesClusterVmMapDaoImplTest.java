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
package com.cloud.kubernetes.cluster.dao;

import java.util.List;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.kubernetes.cluster.KubernetesClusterNodeGroupVO;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Attribute;
import com.cloud.utils.db.SearchCriteria;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterVmMapDaoImplTest {

    @Mock
    private KubernetesClusterNodeGroupDao kubernetesClusterNodeGroupDao;

    private KubernetesClusterVmMapDaoImpl dao;

    @Before
    public void setUp() {
        dao = Mockito.spy(new KubernetesClusterVmMapDaoImpl());
        ReflectionTestUtils.setField(dao, "kubernetesClusterNodeGroupDao", kubernetesClusterNodeGroupDao);
        Mockito.doReturn(List.of()).when(dao).listBy(Mockito.<SearchCriteria<KubernetesClusterVmMapVO>>any());
    }

    @SuppressWarnings("unchecked")
    private SearchCriteria<KubernetesClusterVmMapVO> captureCriteria(KubernetesClusterNodeType nodeType) {
        dao.listByClusterIdAndVmType(1L, nodeType);
        ArgumentCaptor<SearchCriteria<KubernetesClusterVmMapVO>> captor = ArgumentCaptor.forClass(SearchCriteria.class);
        Mockito.verify(dao).listBy(captor.capture());
        return captor.getValue();
    }

    private Object getNodeGroupIdValue(SearchCriteria<KubernetesClusterVmMapVO> sc) {
        Object value = null;
        for (Pair<Attribute, Object> pair : sc.getValues()) {
            if ("node_group_id".equals(ReflectionTestUtils.getField(pair.first(), "columnName"))) {
                value = pair.second();
            }
        }
        return value;
    }

    @Test
    public void testListWorkersIsLimitedToDefaultNodeGroupAndExternalNodes() {
        KubernetesClusterNodeGroupVO nodeGroup = Mockito.mock(KubernetesClusterNodeGroupVO.class);
        Mockito.when(nodeGroup.getId()).thenReturn(5L);
        Mockito.when(kubernetesClusterNodeGroupDao.findDefaultByClusterId(1L)).thenReturn(nodeGroup);

        SearchCriteria<KubernetesClusterVmMapVO> sc = captureCriteria(KubernetesClusterNodeType.WORKER);

        String where = sc.getWhereClause().replaceAll("\\s+", " ");
        Assert.assertTrue(where, where.contains("node_group_id IS NULL"));
        Assert.assertTrue(where, where.contains("OR"));
        Assert.assertEquals(5L, getNodeGroupIdValue(sc));
    }

    @Test
    public void testListWorkersWithoutDefaultNodeGroup() {
        Assert.assertEquals(-1L, getNodeGroupIdValue(captureCriteria(KubernetesClusterNodeType.WORKER)));
    }

    @Test
    public void testListControlNodesIgnoresNodeGroups() {
        String where = captureCriteria(KubernetesClusterNodeType.CONTROL).getWhereClause();
        Assert.assertFalse(where, where.contains("node_group_id"));
    }
}
