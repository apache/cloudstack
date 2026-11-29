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
package org.apache.cloudstack.api.command.user.kubernetes.cluster;

import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.api.ApiConstants;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.kubernetes.cluster.utils.KubeadmConfigBuilder.Component;

public class CreateKubernetesClusterCmdTest {

    private static Map<String, Map<String, String>> argsParam(String... keyValues) {
        Map<String, Map<String, String>> param = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            param.put(String.valueOf(i / 2), Map.of(ApiConstants.KEY, keyValues[i], ApiConstants.VALUE, keyValues[i + 1]));
        }
        return param;
    }

    @Test
    public void getComponentArgs() {
        CreateKubernetesClusterCmd cmd = new CreateKubernetesClusterCmd();
        ReflectionTestUtils.setField(cmd, "etcdArgs", argsParam("heartbeat-interval", "500", "election-timeout", "5000"));
        ReflectionTestUtils.setField(cmd, "schedulerArgs", argsParam("leader-elect-lease-duration", "60s"));
        Map<Component, Map<String, String>> args = cmd.getComponentArgs();
        Assert.assertEquals(Map.of(
                Component.ETCD, Map.of("heartbeat-interval", "500", "election-timeout", "5000"),
                Component.SCHEDULER, Map.of("leader-elect-lease-duration", "60s")), args);
    }

    @Test
    public void getComponentArgsNone() {
        Assert.assertTrue(new CreateKubernetesClusterCmd().getComponentArgs().isEmpty());
    }

    @Test(expected = InvalidParameterValueException.class)
    public void getComponentArgsDuplicate() {
        CreateKubernetesClusterCmd cmd = new CreateKubernetesClusterCmd();
        ReflectionTestUtils.setField(cmd, "controllerManagerArgs", argsParam("leader-elect-retry-period", "5s", "leader-elect-retry-period", "2s"));
        cmd.getComponentArgs();
    }
}
