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
package com.cloud.agent.resource.virtualnetwork;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.joda.time.Duration;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.utils.ExecutionResult;

@RunWith(MockitoJUnitRunner.class)
public class VirtualRoutingResourceSystemVMSetupTest {

    private static final String CONTROL_IP = "169.254.3.4";

    @Mock
    private VirtualRouterDeployer deployer;

    private VirtualRoutingResource resource;

    @Before
    public void setUp() {
        resource = new VirtualRoutingResource(deployer);
    }

    @Test
    public void isSystemVMSetupWaitsForBootstrapMarkerOnSecondaryStorageVm() throws InterruptedException {
        when(deployer.executeInVR(anyString(), anyString(), anyString(), any(Duration.class))).thenReturn(new ExecutionResult(true, ""));

        assertTrue(resource.isSystemVMSetup("s-1-VM", CONTROL_IP));

        verify(deployer).executeInVR(CONTROL_IP, VRScripts.SYSTEM_VM_PATCHED, VRScripts.SYSTEM_VM_BOOTSTRAP_DONE, VRScripts.VR_SCRIPT_EXEC_TIMEOUT);
    }

    @Test
    public void isSystemVMSetupWaitsForBootstrapMarkerOnConsoleProxyVm() throws InterruptedException {
        when(deployer.executeInVR(anyString(), anyString(), anyString(), any(Duration.class))).thenReturn(new ExecutionResult(true, ""));

        assertTrue(resource.isSystemVMSetup("v-2-VM", CONTROL_IP));

        verify(deployer).executeInVR(CONTROL_IP, VRScripts.SYSTEM_VM_PATCHED, VRScripts.SYSTEM_VM_BOOTSTRAP_DONE, VRScripts.VR_SCRIPT_EXEC_TIMEOUT);
    }

    @Test
    public void isSystemVMSetupRetriesUntilBootstrapMarkerExists() throws InterruptedException {
        when(deployer.executeInVR(anyString(), anyString(), anyString(), any(Duration.class)))
                .thenReturn(new ExecutionResult(false, "No such file or directory"))
                .thenReturn(new ExecutionResult(true, ""));

        assertTrue(resource.isSystemVMSetup("s-1-VM", CONTROL_IP));

        verify(deployer, times(2)).executeInVR(CONTROL_IP, VRScripts.SYSTEM_VM_PATCHED, VRScripts.SYSTEM_VM_BOOTSTRAP_DONE, VRScripts.VR_SCRIPT_EXEC_TIMEOUT);
    }

    @Test
    public void isSystemVMSetupSkipsCheckForRouters() throws InterruptedException {
        assertTrue(resource.isSystemVMSetup("r-3-VM", CONTROL_IP));

        verify(deployer, never()).executeInVR(anyString(), anyString(), anyString(), any(Duration.class));
    }
}
