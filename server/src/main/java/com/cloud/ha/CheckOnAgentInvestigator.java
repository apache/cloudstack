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

import javax.inject.Inject;


import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.Host;
import com.cloud.host.Status;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.utils.component.AdapterBase;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.PowerState;

public class CheckOnAgentInvestigator extends AdapterBase implements Investigator {
    @Inject
    AgentManager _agentMgr;

    protected CheckOnAgentInvestigator() {
    }

    @Override
    public Status getHostAgentStatus(Host agent) {
        return null;
    }

    /**
     * Asks the given host, which is not always the one that the instance record names. An instance is alive when the
     * host says that it is powered on, and not alive when it says that it is powered off, which a migrating KVM instance
     * also needs confirmed. Everything else leaves the answer to the other investigators and the fencers.
     */
    @Override
    public boolean isVmAlive(VirtualMachine vm, Host host) throws UnknownVM {
        CheckVirtualMachineCommand cmd = new CheckVirtualMachineCommand(vm.getInstanceName());
        try {
            Answer answer = _agentMgr.send(host.getId(), cmd);
            if (!(answer instanceof CheckVirtualMachineAnswer) || !answer.getResult()) {
                logger.debug("Unable to get the state of {} on host {}: {}", vm, host, answer == null ? "no answer" : answer.getDetails());
                throw new UnknownVM();
            }

            CheckVirtualMachineAnswer vmAnswer = (CheckVirtualMachineAnswer)answer;
            PowerState state = vmAnswer.getState();
            logger.debug("Agent of host {} answered with state {} for {}", host, state, vm);
            if (state == PowerState.PowerOn) {
                return true;
            }
            if (state == PowerState.PowerOff && isPowerOffReliable(vm, vmAnswer)) {
                return false;
            }
            logger.debug("State {} does not say whether {} runs on host {}", state, vm, host);
            throw new UnknownVM();
        } catch (AgentUnavailableException e) {
            logger.debug("Unable to reach the agent for " + vm.toString() + ": " + e.getMessage());
            throw new UnknownVM();
        } catch (OperationTimedoutException e) {
            logger.debug("Operation timed out for " + vm.toString() + ": " + e.getMessage());
            throw new UnknownVM();
        }
    }

    /**
     * A migrating KVM instance may run on two hosts, and older KVM agents also answer PowerOff after a failed check, so
     * its PowerOff has to be confirmed. Other PowerOff answers are taken as they are.
     */
    private boolean isPowerOffReliable(VirtualMachine vm, CheckVirtualMachineAnswer answer) {
        boolean needsConfirmation = vm.getState() == VirtualMachine.State.Migrating && vm.getHypervisorType() == HypervisorType.KVM;
        return !needsConfirmation || Boolean.TRUE.equals(answer.getConfirmedNotRunning());
    }
}
