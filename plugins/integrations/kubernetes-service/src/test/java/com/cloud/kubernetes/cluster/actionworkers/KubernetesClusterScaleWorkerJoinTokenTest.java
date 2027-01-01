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
package com.cloud.kubernetes.cluster.actionworkers;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.HashMap;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.DEFAULT;

@RunWith(MockitoJUnitRunner.class)
public class KubernetesClusterScaleWorkerJoinTokenTest {

    @Mock
    private KubernetesCluster kubernetesCluster;
    @Mock
    private KubernetesClusterManagerImpl clusterManager;
    @Mock
    private KubernetesClusterDao kubernetesClusterDao;

    @Test
    public void testScaleUpDeletesJoinTokenWhenProvisioningFails() throws Exception {
        Mockito.when(kubernetesCluster.getState()).thenReturn(KubernetesCluster.State.Scaling);
        Mockito.when(kubernetesCluster.getNodeCount()).thenReturn(1L);
        KubernetesClusterScaleWorker worker = Mockito.spy(new KubernetesClusterScaleWorker(kubernetesCluster,
                new HashMap<>(), 2L, null, false, null, null, clusterManager));
        worker.kubernetesClusterDao = kubernetesClusterDao;
        Mockito.doNothing().when(worker).validateKubernetesClusterScaleSizeParameters();
        Mockito.doNothing().when(worker).enterScalingState(Mockito.any());
        Mockito.doReturn(new Pair<>("10.1.1.1", 2222)).when(worker).getKubernetesClusterServerIpSshPort(null);
        Mockito.doReturn("10.1.1.1").when(worker).resolveApiPublicIpAddress(Mockito.any());
        Mockito.doReturn(false).when(worker).isDefaultTemplateUsed();
        Mockito.doNothing().when(worker).createJoinToken(Mockito.anyLong());
        Mockito.doThrow(new CloudRuntimeException("no capacity")).when(worker)
                .provisionKubernetesClusterNodeVms(Mockito.anyLong(), Mockito.anyInt(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.doNothing().when(worker).deleteJoinToken();

        Assert.assertThrows(CloudRuntimeException.class, () -> worker.scaleKubernetesClusterSize(DEFAULT));

        Mockito.verify(worker).createJoinToken(Mockito.anyLong());
        Mockito.verify(worker).deleteJoinToken();
    }
}
