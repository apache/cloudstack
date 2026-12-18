//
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
//

package com.cloud.hypervisor.kvm.resource.wrapper;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.GetHostCpuModelCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.utils.script.Script;

public class LibvirtGetHostCpuModelCommandWrapperTest {

    @Test
    public void extractsHostCpuElementFromCapabilities() {
        String caps = "<capabilities><host><uuid>x</uuid>"
                + "<cpu><arch>x86_64</arch><model>Skylake-Server-IBRS</model><vendor>Intel</vendor></cpu>"
                + "</host><guest></guest></capabilities>";
        Assert.assertEquals(
                "<cpu><arch>x86_64</arch><model>Skylake-Server-IBRS</model><vendor>Intel</vendor></cpu>",
                LibvirtGetHostCpuModelCommandWrapper.extractHostCpu(caps));
    }

    @Test
    public void returnsNullWhenNoCpuElement() {
        Assert.assertNull(LibvirtGetHostCpuModelCommandWrapper.extractHostCpu("<capabilities><host></host></capabilities>"));
        Assert.assertNull(LibvirtGetHostCpuModelCommandWrapper.extractHostCpu(""));
        Assert.assertNull(LibvirtGetHostCpuModelCommandWrapper.extractHostCpu(null));
    }

    @Test
    public void returnsNullWhenTheCpuElementIsUnterminatedOrOutOfOrder() {
        Assert.assertNull(LibvirtGetHostCpuModelCommandWrapper.extractHostCpu("<capabilities><host><cpu><arch>x86_64</arch></host></capabilities>"));
        Assert.assertNull(LibvirtGetHostCpuModelCommandWrapper.extractHostCpu("<capabilities></cpu><cpu></capabilities>"));
    }

    @Test
    public void executeReturnsTheHostCpuElementFromVirshCapabilities() {
        try (MockedStatic<Script> scriptMock = Mockito.mockStatic(Script.class)) {
            scriptMock.when(() -> Script.runSimpleBashScriptWithFullResult(Mockito.anyString(), Mockito.anyInt()))
                    .thenReturn("<capabilities><host><cpu><arch>x86_64</arch><model>Skylake-Server-IBRS</model></cpu></host></capabilities>");

            Answer answer = new LibvirtGetHostCpuModelCommandWrapper().execute(new GetHostCpuModelCommand(), Mockito.mock(LibvirtComputingResource.class));

            Assert.assertTrue(answer.getResult());
            Assert.assertEquals("<cpu><arch>x86_64</arch><model>Skylake-Server-IBRS</model></cpu>", answer.getDetails());
        }
    }

    @Test
    public void executeFailsWithTheVirshOutputWhenNoHostCpuIsReported() {
        try (MockedStatic<Script> scriptMock = Mockito.mockStatic(Script.class)) {
            scriptMock.when(() -> Script.runSimpleBashScriptWithFullResult(Mockito.anyString(), Mockito.anyInt()))
                    .thenReturn("error: failed to connect to the hypervisor");

            Answer answer = new LibvirtGetHostCpuModelCommandWrapper().execute(new GetHostCpuModelCommand(), Mockito.mock(LibvirtComputingResource.class));

            Assert.assertFalse(answer.getResult());
            Assert.assertEquals("error: failed to connect to the hypervisor", answer.getDetails());
        }
    }
}
