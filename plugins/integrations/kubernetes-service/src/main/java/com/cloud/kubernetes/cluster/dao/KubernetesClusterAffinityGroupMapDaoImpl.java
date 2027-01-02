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

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.commons.collections.CollectionUtils;
import org.springframework.stereotype.Component;

import com.cloud.kubernetes.cluster.KubernetesClusterAffinityGroupMapVO;
import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;

@Component
public class KubernetesClusterAffinityGroupMapDaoImpl extends GenericDaoBase<KubernetesClusterAffinityGroupMapVO, Long>
        implements KubernetesClusterAffinityGroupMapDao {

    private final SearchBuilder<KubernetesClusterAffinityGroupMapVO> clusterIdAndNodeTypeSearch;
    private final SearchBuilder<KubernetesClusterAffinityGroupMapVO> clusterIdSearch;
    private final SearchBuilder<KubernetesClusterAffinityGroupMapVO> affinityGroupIdSearch;

    public KubernetesClusterAffinityGroupMapDaoImpl() {
        clusterIdAndNodeTypeSearch = createSearchBuilder();
        clusterIdAndNodeTypeSearch.and("clusterId", clusterIdAndNodeTypeSearch.entity().getClusterId(), SearchCriteria.Op.EQ);
        clusterIdAndNodeTypeSearch.and("nodeType", clusterIdAndNodeTypeSearch.entity().getNodeType(), SearchCriteria.Op.EQ);
        clusterIdAndNodeTypeSearch.done();

        clusterIdSearch = createSearchBuilder();
        clusterIdSearch.and("clusterId", clusterIdSearch.entity().getClusterId(), SearchCriteria.Op.EQ);
        clusterIdSearch.done();

        affinityGroupIdSearch = createSearchBuilder();
        affinityGroupIdSearch.and("affinityGroupId", affinityGroupIdSearch.entity().getAffinityGroupId(), SearchCriteria.Op.EQ);
        affinityGroupIdSearch.done();
    }

    @Override
    public List<KubernetesClusterAffinityGroupMapVO> listByClusterIdAndNodeType(long clusterId, String nodeType) {
        SearchCriteria<KubernetesClusterAffinityGroupMapVO> sc = clusterIdAndNodeTypeSearch.create();
        sc.setParameters("clusterId", clusterId);
        sc.setParameters("nodeType", nodeType);
        return listBy(sc);
    }

    @Override
    public List<Long> listAffinityGroupIdsByClusterIdAndNodeType(long clusterId, String nodeType) {
        List<KubernetesClusterAffinityGroupMapVO> maps = listByClusterIdAndNodeType(clusterId, nodeType);
        if (CollectionUtils.isEmpty(maps)) {
            return new ArrayList<>();
        }
        return maps.stream().map(KubernetesClusterAffinityGroupMapVO::getAffinityGroupId).collect(Collectors.toList());
    }

    @Override
    public int removeByClusterId(long clusterId) {
        SearchCriteria<KubernetesClusterAffinityGroupMapVO> sc = clusterIdSearch.create();
        sc.setParameters("clusterId", clusterId);
        return remove(sc);
    }

    @Override
    public List<KubernetesClusterAffinityGroupMapVO> listByAffinityGroupId(long affinityGroupId) {
        SearchCriteria<KubernetesClusterAffinityGroupMapVO> sc = affinityGroupIdSearch.create();
        sc.setParameters("affinityGroupId", affinityGroupId);
        return listBy(sc);
    }

    @Override
    public int removeByClusterIdAndNodeType(long clusterId, String nodeType) {
        SearchCriteria<KubernetesClusterAffinityGroupMapVO> sc = clusterIdAndNodeTypeSearch.create();
        sc.setParameters("clusterId", clusterId);
        sc.setParameters("nodeType", nodeType);
        return remove(sc);
    }
}
