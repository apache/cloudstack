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
package org.apache.cloudstack.api.command.user.kubernetes.nodegroup;

import java.util.List;

import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.BaseAsyncCmd;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.kubernetes.cluster.KubernetesClusterNodeGroup;
import com.cloud.utils.db.EntityManager;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterNodeGroupCmdsTest {
    @Mock
    private EntityManager entityManager;

    @Test
    public void testApiResourceIsClusterOfNodeGroup() {
        KubernetesClusterNodeGroup nodeGroup = Mockito.mock(KubernetesClusterNodeGroup.class);
        Mockito.when(nodeGroup.getClusterId()).thenReturn(1L);
        Mockito.when(entityManager.findById(KubernetesClusterNodeGroup.class, 11L)).thenReturn(nodeGroup);

        for (BaseAsyncCmd cmd : List.of(new ScaleKubernetesClusterNodeGroupCmd(), new UpdateKubernetesClusterNodeGroupCmd(),
                new DeleteKubernetesClusterNodeGroupCmd())) {
            cmd._entityMgr = entityManager;
            ReflectionTestUtils.setField(cmd, "id", 11L);
            Assert.assertEquals(ApiCommandResourceType.KubernetesCluster, cmd.getApiResourceType());
            Assert.assertEquals(Long.valueOf(1), cmd.getApiResourceId());

            ReflectionTestUtils.setField(cmd, "id", 12L);
            Assert.assertNull(cmd.getApiResourceId());
        }
    }
}
