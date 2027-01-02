/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.cloud.agent.api.storage;


import com.cloud.agent.api.VMSnapshotBaseCommand;
import com.cloud.agent.api.VMSnapshotTO;
import com.cloud.utils.Pair;
import com.cloud.vm.VirtualMachine;
import org.apache.cloudstack.storage.to.VolumeObjectTO;

import java.util.List;
import java.util.stream.Collectors;

public class CreateDiskOnlyVmSnapshotCommand extends VMSnapshotBaseCommand {

    protected VirtualMachine.State vmState;
    private final String vmUuid;
    private final boolean uefiEnabled;
    private final boolean snapshotMemory;

    List<Pair<VolumeObjectTO, String>> volumeTosAndNewPaths;

    public CreateDiskOnlyVmSnapshotCommand(String vmName, VMSnapshotTO snapshot, List<Pair<VolumeObjectTO, String>> volumeTosAndNewPaths, String guestOSType, VirtualMachine.State vmState) {
        this(vmName, null, snapshot, volumeTosAndNewPaths, guestOSType, vmState, false);
    }

    public CreateDiskOnlyVmSnapshotCommand(String vmName, String vmUuid, VMSnapshotTO snapshot, List<Pair<VolumeObjectTO, String>> volumeTosAndNewPaths, String guestOSType,
            VirtualMachine.State vmState, boolean uefiEnabled) {
        this(vmName, vmUuid, snapshot, volumeTosAndNewPaths, guestOSType, vmState, uefiEnabled, false);
    }

    public CreateDiskOnlyVmSnapshotCommand(String vmName, String vmUuid, VMSnapshotTO snapshot, List<Pair<VolumeObjectTO, String>> volumeTosAndNewPaths, String guestOSType,
            VirtualMachine.State vmState, boolean uefiEnabled, boolean snapshotMemory) {
        super(vmName, snapshot, volumeTosAndNewPaths == null ? null : volumeTosAndNewPaths.stream()
                .map(Pair::first).collect(Collectors.toList()), guestOSType);
        this.vmUuid = vmUuid;
        this.vmState = vmState;
        this.volumeTosAndNewPaths = volumeTosAndNewPaths;
        this.uefiEnabled = uefiEnabled;
        this.snapshotMemory = snapshotMemory;
    }

    public VirtualMachine.State getVmState() {
        return vmState;
    }

    public List<Pair<VolumeObjectTO, String>> getVolumeTosAndNewPaths() {
        return volumeTosAndNewPaths;
    }

    public String getVmUuid() {
        return vmUuid;
    }

    public boolean isUefiEnabled() {
        return uefiEnabled;
    }

    public boolean isSnapshotMemory() {
        return snapshotMemory;
    }
}
