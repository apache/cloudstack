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
package com.cloud.ha;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.agent.api.Command;
import com.cloud.host.Host;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.PowerState;

@RunWith(MockitoJUnitRunner.class)
public class CheckOnAgentInvestigatorTest {

    private static final long HOST_ID = 7L;
    private static final long RECORDED_HOST_ID = 8L;

    @Mock
    private AgentManager agentMgr;
    @Mock
    private VirtualMachine vm;
    @Mock
    private Host host;

    private final CheckOnAgentInvestigator investigator = new CheckOnAgentInvestigator();

    @Before
    public void setUp() {
        investigator._agentMgr = agentMgr;
        Mockito.when(vm.getInstanceName()).thenReturn("i-2-3-VM");
        Mockito.lenient().when(vm.getHostId()).thenReturn(RECORDED_HOST_ID);
        Mockito.lenient().when(vm.getState()).thenReturn(VirtualMachine.State.Running);
        Mockito.lenient().when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        Mockito.when(host.getId()).thenReturn(HOST_ID);
    }

    private static CheckVirtualMachineAnswer stateAnswer(final PowerState state) {
        return new CheckVirtualMachineAnswer(new CheckVirtualMachineCommand("i-2-3-VM"), state, null);
    }

    private void answers(final Answer answer) throws Exception {
        Mockito.when(agentMgr.send(eq(HOST_ID), any(Command.class))).thenReturn(answer);
    }

    private void assertUnknown() {
        assertThrows(Investigator.UnknownVM.class, () -> investigator.isVmAlive(vm, host));
    }

    @Test
    public void poweredOnIsAlive() throws Exception {
        answers(stateAnswer(PowerState.PowerOn));

        assertTrue(investigator.isVmAlive(vm, host));
    }

    @Test
    public void poweredOffIsNotAlive() throws Exception {
        answers(stateAnswer(PowerState.PowerOff));

        assertFalse(investigator.isVmAlive(vm, host));
    }

    @Test
    public void unknownStateIsUnknown() throws Exception {
        answers(stateAnswer(PowerState.PowerUnknown));

        assertUnknown();
    }

    @Test
    public void failedAnswerIsUnknown() throws Exception {
        answers(new CheckVirtualMachineAnswer(new CheckVirtualMachineCommand("i-2-3-VM"), "libvirt is not there"));

        assertUnknown();
    }

    @Test
    public void noAnswerIsUnknown() throws Exception {
        answers(null);

        assertUnknown();
    }

    @Test
    public void anotherAnswerTypeIsUnknown() throws Exception {
        answers(new Answer(new CheckVirtualMachineCommand("i-2-3-VM"), true, null));

        assertUnknown();
    }

    @Test
    public void poweredOffOfAMigratingInstanceNeedsTheConfirmation() throws Exception {
        Mockito.when(vm.getState()).thenReturn(VirtualMachine.State.Migrating);
        final CheckVirtualMachineAnswer answer = stateAnswer(PowerState.PowerOff);
        answers(answer);

        assertUnknown();

        answer.setConfirmedNotRunning(Boolean.TRUE);
        assertFalse(investigator.isVmAlive(vm, host));
    }
}
