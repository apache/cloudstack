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

package org.apache.cloudstack.backup;

import com.cloud.agent.api.Command;
import com.cloud.agent.api.LogLevel;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;

import java.util.List;

public class TakeBackupCommand extends Command {
    private String vmName;
    private String backupPath;
    private String backupRepoType;
    private String backupRepoAddress;
    private List<PrimaryDataStoreTO> volumePools;
    private List<String> volumePaths;
    private Boolean quiesce;
    private Integer quiesceTimeout;
    @LogLevel(LogLevel.Log4jLevel.Off)
    private String mountOptions;

    // Incremental backup fields (NAS provider; null/empty for legacy full-only callers).
    private String mode;          // "full" or "incremental"; null => legacy behaviour (script default)
    private String method;        // "qcow2" (bitmaps, push mode) or "content" (pull mode); null => "qcow2"
    private String bitmapNew;     // Checkpoint/bitmap name to create with this backup (timestamp-based)
    private String bitmapParent;  // Incremental: parent bitmap to read changes since

    // Per-volume parent backup file paths (one per VM volume, ordered by deviceId — same
    // order as volumePaths). The script rebases each new qcow2 onto the matching parent.
    // Backup file UUIDs differ across volumes, so a single parentPath would have rebased
    // every data disk onto the root file. New callers MUST populate parentPaths.
    private List<String> parentPaths;

    // Method "content" only. Set if the caller keeps the change ids of the answer: the agent then reads the backup
    // from a snapshot of the volumes if their storage can take one, instead of from a libvirt pull-mode backup.
    private Boolean storageSnapshot;
    // The change ids the answer for the parent backup had, one per VM volume in the order of volumePaths, null if
    // it had none. With them an incremental takes the changed extents from the storage instead of comparing.
    private List<String> parentChangeIds;

    public TakeBackupCommand(String vmName, String backupPath) {
        super();
        this.vmName = vmName;
        this.backupPath = backupPath;
    }

    public String getVmName() {
        return vmName;
    }

    public void setVmName(String vmName) {
        this.vmName = vmName;
    }

    public String getBackupPath() {
        return backupPath;
    }

    public void setBackupPath(String backupPath) {
        this.backupPath = backupPath;
    }

    public String getBackupRepoType() {
        return backupRepoType;
    }

    public void setBackupRepoType(String backupRepoType) {
        this.backupRepoType = backupRepoType;
    }

    public String getBackupRepoAddress() {
        return backupRepoAddress;
    }

    public void setBackupRepoAddress(String backupRepoAddress) {
        this.backupRepoAddress = backupRepoAddress;
    }

    public String getMountOptions() {
        return mountOptions;
    }

    public void setMountOptions(String mountOptions) {
        this.mountOptions = mountOptions;
    }

    public List<PrimaryDataStoreTO> getVolumePools() {
        return volumePools;
    }

    public void setVolumePools(List<PrimaryDataStoreTO> volumePools) {
        this.volumePools = volumePools;
    }

    public List<String> getVolumePaths() {
        return volumePaths;
    }

    public void setVolumePaths(List<String> volumePaths) {
        this.volumePaths = volumePaths;
    }

    public Boolean getQuiesce() {
        return quiesce;
    }

    public void setQuiesce(Boolean quiesce) {
        this.quiesce = quiesce;
    }

    public Integer getQuiesceTimeout() {
        return quiesceTimeout;
    }

    public void setQuiesceTimeout(Integer quiesceTimeout) {
        this.quiesceTimeout = quiesceTimeout;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method;
    }

    public String getBitmapNew() {
        return bitmapNew;
    }

    public void setBitmapNew(String bitmapNew) {
        this.bitmapNew = bitmapNew;
    }

    public String getBitmapParent() {
        return bitmapParent;
    }

    public void setBitmapParent(String bitmapParent) {
        this.bitmapParent = bitmapParent;
    }

    public List<String> getParentPaths() {
        return parentPaths;
    }

    public void setParentPaths(List<String> parentPaths) {
        this.parentPaths = parentPaths;
    }

    public Boolean getStorageSnapshot() {
        return storageSnapshot;
    }

    public void setStorageSnapshot(Boolean storageSnapshot) {
        this.storageSnapshot = storageSnapshot;
    }

    public List<String> getParentChangeIds() {
        return parentChangeIds;
    }

    public void setParentChangeIds(List<String> parentChangeIds) {
        this.parentChangeIds = parentChangeIds;
    }

    @Override
    public boolean executeInSequence() {
        return true;
    }
}
