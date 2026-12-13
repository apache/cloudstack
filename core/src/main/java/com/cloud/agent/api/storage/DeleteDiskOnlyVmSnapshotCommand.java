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
import com.cloud.agent.api.to.DataTO;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;

import java.util.List;

public class DeleteDiskOnlyVmSnapshotCommand extends Command {

    private final List<DataTO> snapshots;
    private final String nvramSnapshotPath;
    private final PrimaryDataStoreTO primaryDataStore;
    private final String memorySnapshotPath;

    public DeleteDiskOnlyVmSnapshotCommand(List<DataTO> snapshots) {
        this(snapshots, null);
    }

    public DeleteDiskOnlyVmSnapshotCommand(List<DataTO> snapshots, String nvramSnapshotPath) {
        this(snapshots, nvramSnapshotPath, null);
    }

    public DeleteDiskOnlyVmSnapshotCommand(List<DataTO> snapshots, String nvramSnapshotPath, PrimaryDataStoreTO primaryDataStore) {
        this(snapshots, nvramSnapshotPath, primaryDataStore, null);
    }

    public DeleteDiskOnlyVmSnapshotCommand(List<DataTO> snapshots, String nvramSnapshotPath, PrimaryDataStoreTO primaryDataStore, String memorySnapshotPath) {
        this.snapshots = snapshots;
        this.nvramSnapshotPath = nvramSnapshotPath;
        this.primaryDataStore = primaryDataStore;
        this.memorySnapshotPath = memorySnapshotPath;
    }

    public List<DataTO> getSnapshots() {
        return snapshots;
    }

    public String getNvramSnapshotPath() {
        return nvramSnapshotPath;
    }

    public String getMemorySnapshotPath() {
        return memorySnapshotPath;
    }

    public PrimaryDataStoreTO getPrimaryDataStore() {
        return primaryDataStore;
    }

    @Override
    public boolean executeInSequence() {
        return false;
    }
}
