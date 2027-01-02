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

import com.cloud.agent.api.Command;
import org.apache.cloudstack.storage.to.SnapshotObjectTO;

import java.util.List;

public class RevertDiskOnlyVmSnapshotCommand extends Command {

    private List<SnapshotObjectTO> snapshotObjectTos;
    private String vmName;
    private final String vmUuid;
    private final boolean uefiEnabled;
    private final String nvramSnapshotPath;
    private final String memorySnapshotPath;

    public RevertDiskOnlyVmSnapshotCommand(List<SnapshotObjectTO> snapshotObjectTos, String vmName) {
        this(snapshotObjectTos, vmName, null, false, null);
    }

    public RevertDiskOnlyVmSnapshotCommand(List<SnapshotObjectTO> snapshotObjectTos, String vmName, String vmUuid, boolean uefiEnabled, String nvramSnapshotPath) {
        this(snapshotObjectTos, vmName, vmUuid, uefiEnabled, nvramSnapshotPath, null);
    }

    public RevertDiskOnlyVmSnapshotCommand(List<SnapshotObjectTO> snapshotObjectTos, String vmName, String vmUuid, boolean uefiEnabled, String nvramSnapshotPath,
            String memorySnapshotPath) {
        super();
        this.snapshotObjectTos = snapshotObjectTos;
        this.vmName = vmName;
        this.vmUuid = vmUuid;
        this.uefiEnabled = uefiEnabled;
        this.nvramSnapshotPath = nvramSnapshotPath;
        this.memorySnapshotPath = memorySnapshotPath;
    }

    public List<SnapshotObjectTO> getSnapshotObjectTos() {
        return snapshotObjectTos;
    }

    public String getVmName() {
        return vmName;
    }

    public String getVmUuid() {
        return vmUuid;
    }

    public boolean isUefiEnabled() {
        return uefiEnabled;
    }

    public String getNvramSnapshotPath() {
        return nvramSnapshotPath;
    }

    public String getMemorySnapshotPath() {
        return memorySnapshotPath;
    }

    @Override
    public boolean executeInSequence() {
        return false;
    }

}
