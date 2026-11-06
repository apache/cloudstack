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

package com.cloud.cluster;

import org.mockito.Mockito;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.mockito.MockedStatic;
import org.mockito.InjectMocks;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

@RunWith(MockitoJUnitRunner.class)
public class ClusterManagerImplTest {
    @InjectMocks
    ClusterManagerImpl clusterManager = createManager();

    // Give this test a server ID without starting CloudStack
    private static ClusterManagerImpl createManager() {
        try (MockedStatic<ManagementServerNode> node = Mockito.mockStatic(ManagementServerNode.class)) {
            node.when(ManagementServerNode::getManagementServerId).thenReturn(123L);
            return new ClusterManagerImpl();
        }
    }

    @Test
    public void testGetSelfNodeIP() {
        String ip = "1.2.3.4";
        ReflectionTestUtils.setField(clusterManager, "_clusterNodeIP", ip);
        Assert.assertEquals(ip, clusterManager.getSelfNodeIP());
    }
}
