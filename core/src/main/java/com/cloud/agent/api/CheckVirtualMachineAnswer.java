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

package com.cloud.agent.api;

import com.cloud.vm.VirtualMachine.PowerState;

public class CheckVirtualMachineAnswer extends Answer {

    Integer vncPort;
    PowerState state;
    /** TRUE when the KVM agent confirms that the instance does not exist on the host or is shut off. Null means "not known"; it is never FALSE. */
    private Boolean confirmedNotRunning;

    protected CheckVirtualMachineAnswer() {
    }

    public CheckVirtualMachineAnswer(CheckVirtualMachineCommand cmd, PowerState state, Integer vncPort, String detail) {
        super(cmd, true, detail);
        this.state = state;
        this.vncPort = vncPort;
    }

    public CheckVirtualMachineAnswer(CheckVirtualMachineCommand cmd, PowerState state, Integer vncPort) {
        this(cmd, state, vncPort, null);
    }

    public CheckVirtualMachineAnswer(CheckVirtualMachineCommand cmd, String detail) {
        super(cmd, false, detail);
    }

    public Integer getVncPort() {
        return vncPort;
    }

    public PowerState getState() {
        return state;
    }

    public Boolean getConfirmedNotRunning() {
        return confirmedNotRunning;
    }

    public void setConfirmedNotRunning(Boolean confirmedNotRunning) {
        this.confirmedNotRunning = confirmedNotRunning;
    }
}
