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

import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.utils.db.GenericDao;

import java.util.List;

public interface KubernetesClusterVmMapDao extends GenericDao<KubernetesClusterVmMapVO, Long> {
    public List<KubernetesClusterVmMapVO> listByClusterId(long clusterId);

    public KubernetesClusterVmMapVO getClusterMapFromVmId(long vmId);

    List<KubernetesClusterVmMapVO> listByVmId(long vmId);

    public List<KubernetesClusterVmMapVO> listByClusterIdAndVmIdsIn(long clusterId, List<Long> vmIds);

    int removeByClusterIdAndVmIdsIn(long clusterId, List<Long> vmIds);

    public int removeByClusterId(long clusterId);

    /**
     * Lists the VMs of the cluster of the given node type. For the WORKER node type only the
     * nodes of the default worker pool are listed, nodes of the node groups are excluded
     */
    List<KubernetesClusterVmMapVO> listByClusterIdAndVmType(long clusterId, KubernetesClusterNodeType nodeType);

    List<KubernetesClusterVmMapVO> listByNodeGroupId(long nodeGroupId);

    KubernetesClusterVmMapVO findByVmId(long vmId);
}
