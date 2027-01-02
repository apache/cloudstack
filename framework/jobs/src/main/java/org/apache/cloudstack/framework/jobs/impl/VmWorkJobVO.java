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
package org.apache.cloudstack.framework.jobs.impl;

import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.Table;

import com.cloud.vm.VirtualMachine;

@Entity
@Table(name = "vm_work_job")
@DiscriminatorValue(value = "VmWork")
@PrimaryKeyJoinColumn(name = "id")
public class VmWorkJobVO extends AsyncJobVO {

    // These steps are rather arbitrary.  What's recorded depends on the
    // the operation being performed.
    public enum Step {
        Filed(false), Prepare(false), Starting(true), Started(false), Release(false), Done(false), Migrating(true), Reconfiguring(false), Error(false);

        boolean updateState; // Should the VM State be updated after this step?

        private Step(boolean updateState) {
            this.updateState = updateState;
        }

        boolean updateState() {
            return updateState;
        }
    }

    @Column(name = "step")
    Step step;

    @Column(name = "vm_type")
    @Enumerated(value = EnumType.STRING)
    VirtualMachine.Type vmType;

    @Column(name = "vm_instance_id")
    long vmInstanceId;

    @Column(name = "secondary_object")
    String secondaryObjectIdentifier;

    protected VmWorkJobVO() {
    }

    public VmWorkJobVO(String related) {
        step = Step.Filed;
        setRelated(related);
    }

    public VmWorkJobVO(String related, long userId, long accountId, String cmd, Long instanceId, VirtualMachine.Type vmType, Step step) {
        super(null, userId, accountId, cmd, null, instanceId, null, null);
        setRelated(related);
        this.vmType = vmType;
        this.step = step;
        this.vmInstanceId = instanceId;
    }

    public Step getStep() {
        return step;
    }

    public void setStep(Step step) {
        this.step = step;
    }

    public VirtualMachine.Type getVmType() {
        return vmType;
    }

    public void setVmType(VirtualMachine.Type vmType) {
        this.vmType = vmType;
    }

    public long getVmInstanceId() {
        return vmInstanceId;
    }

    public void setVmInstanceId(long vmInstanceId) {
        this.vmInstanceId = vmInstanceId;
    }

    public String getSecondaryObjectIdentifier() {
        return secondaryObjectIdentifier;
    }

    public void setSecondaryObjectIdentifier(String secondaryObjectIdentifier) {
        this.secondaryObjectIdentifier = secondaryObjectIdentifier;
    }

    @Override
    public String toString() {
        StringBuffer sb = new StringBuffer();
        sb.append("VmWorkJobVO : {").
                append(", step: ").append(getStep()).
                append(", vmType: ").append(getVmType()).
                append(", vmInstanceId: ").append(getVmInstanceId()).
                append(", secondaryObjectIdentifier: ").append(getSecondaryObjectIdentifier()).
                append(super.toString()).
                append("}");
        return sb.toString();
    }
}
