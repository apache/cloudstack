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

import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.DomainInfo.DomainState;
import org.libvirt.LibvirtException;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import com.cloud.vm.VirtualMachine.PowerState;

@ResourceWrapper(handles =  CheckVirtualMachineCommand.class)
public final class LibvirtCheckVirtualMachineCommandWrapper extends CommandWrapper<CheckVirtualMachineCommand, Answer, LibvirtComputingResource> {

    @Override
    public Answer execute(final CheckVirtualMachineCommand command, final LibvirtComputingResource libvirtComputingResource) {
        final String vmName = command.getVmName();
        try {
            final Connect conn = libvirtComputingResource.getLibvirtUtilitiesHelper().getConnectionByVmName(vmName);
            final DomainState domainState = getDomainState(conn, vmName);
            final PowerState powerState = libvirtComputingResource.convertToPowerState(domainState);
            final Integer vncPort = powerState == PowerState.PowerOn ? libvirtComputingResource.getVncPort(conn, vmName) : null;
            return createAnswer(command, powerState, domainState, vncPort);
        } catch (final LibvirtException e) {
            return new CheckVirtualMachineAnswer(command, e.getMessage());
        }
    }

    /**
     * Returns the state of the domain. A domain that does not exist is reported as shut off.
     */
    private DomainState getDomainState(final Connect conn, final String vmName) throws LibvirtException {
        Domain domain = null;
        try {
            domain = conn.domainLookupByName(vmName);
            return domain.getInfo().state;
        } catch (final LibvirtException e) {
            if (LibvirtComputingResource.isDomainNotFound(e)) {
                return DomainState.VIR_DOMAIN_SHUTOFF;
            }
            throw e;
        } finally {
            free(domain);
        }
    }

    private CheckVirtualMachineAnswer createAnswer(final CheckVirtualMachineCommand command, final PowerState powerState,
            final DomainState domainState, final Integer vncPort) {
        final boolean paused = domainState == DomainState.VIR_DOMAIN_PAUSED;
        final CheckVirtualMachineAnswer answer = new CheckVirtualMachineAnswer(command, paused ? PowerState.PowerUnknown : powerState, vncPort);
        // A domain that is shutting down is PowerOff too, but it is not confirmed
        if (domainState == DomainState.VIR_DOMAIN_SHUTOFF) {
            answer.setConfirmedNotRunning(Boolean.TRUE);
        }
        return answer;
    }

    private void free(final Domain domain) {
        if (domain == null) {
            return;
        }
        try {
            domain.free();
        } catch (final LibvirtException e) {
            logger.trace("Ignoring libvirt error.", e);
        }
    }
}
