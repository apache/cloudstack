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
import org.libvirt.DomainJobInfo;
import org.libvirt.LibvirtException;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.GetVmMigrationProgressAnswer;
import com.cloud.agent.api.GetVmMigrationProgressCommand;
import com.cloud.agent.api.VmMigrationProgress;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;

@ResourceWrapper(handles = GetVmMigrationProgressCommand.class)
public final class LibvirtGetVmMigrationProgressCommandWrapper
        extends CommandWrapper<GetVmMigrationProgressCommand, Answer, LibvirtComputingResource> {

    private static final int DOMAIN_JOB_BOUNDED = 1;
    private static final int DOMAIN_JOB_UNBOUNDED = 2;

    @Override
    public Answer execute(final GetVmMigrationProgressCommand command,
                          final LibvirtComputingResource libvirtComputingResource) {
        final String vmName = command.getVmName();
        Domain domain = null;

        try {
            final Connect conn = libvirtComputingResource.getLibvirtUtilitiesHelper()
                    .getConnectionByVmName(vmName);

            domain = conn.domainLookupByName(vmName);
            final DomainJobInfo jobInfo = domain.getJobInfo();

            if (jobInfo.getType() != DOMAIN_JOB_BOUNDED && jobInfo.getType() != DOMAIN_JOB_UNBOUNDED) {
                return new GetVmMigrationProgressAnswer(command, null);
            }

            final VmMigrationProgress progress = new VmMigrationProgress(
                    jobInfo.getDataTotal(),
                    jobInfo.getDataProcessed(),
                    jobInfo.getDataRemaining(),
                    jobInfo.getMemTotal(),
                    jobInfo.getMemProcessed(),
                    jobInfo.getMemRemaining(),
                    jobInfo.getFileTotal(),
                    jobInfo.getFileProcessed(),
                    jobInfo.getFileRemaining(),
                    jobInfo.getTimeElapsed(),
                    jobInfo.getTimeRemaining()
            );

            return new GetVmMigrationProgressAnswer(command, progress);
        } catch (final LibvirtException e) {
            logger.debug("Unable to retrieve migration progress for VM " + vmName, e);
            return new GetVmMigrationProgressAnswer(command, null);
        } finally {
            if (domain != null) {
                try {
                    domain.free();
                } catch (final LibvirtException e) {
                    logger.debug("Unable to release libvirt domain for VM " + vmName, e);
                }
            }
        }
    }
}
