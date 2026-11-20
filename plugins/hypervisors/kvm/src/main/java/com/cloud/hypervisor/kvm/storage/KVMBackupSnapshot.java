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
package com.cloud.hypervisor.kvm.storage;

import java.util.List;

/**
 * A snapshot the storage takes of the volumes of a VM, for a backup that is read from the snapshot instead of from
 * the volumes: it is the point in time of the backup, of a running VM as well as of a stopped one. A storage that
 * tracks the changes of its volumes can also tell which extents changed since the snapshot of the last backup,
 * and which ones were never written.
 * See {@link KVMStoragePool#prepareBackupSnapshot}.
 *
 * <p>Every snapshot has to be {@link #delete() deleted}, also after a failure of one of the other steps.</p>
 */
public interface KVMBackupSnapshot {

    /**
     * Takes the snapshot of all volumes at once. Does not take long, the guest filesystems may be frozen meanwhile.
     */
    void create();

    /**
     * Makes the snapshot readable on this host, which can take a while.
     *
     * @return for each volume, in their order, where to read it and what identifies this snapshot of it
     */
    List<Volume> open();

    /**
     * Writes the extents of a volume that changed since an earlier snapshot of it to {@code file}: a line
     * {@code <offset> <length>} in bytes per extent, in ascending order.
     *
     * @param volumeIndex the position of the volume
     * @param baseChangeId the {@link Volume#getChangeId() change id} of the earlier snapshot
     * @return false if the storage does not know the changes since that snapshot, the file is not written then
     */
    boolean writeChangedExtents(int volumeIndex, String baseChangeId, String file);

    /**
     * Writes the extents of a volume that were never written to {@code file}, in the format of
     * {@link #writeChangedExtents}. They hold no data, a backup does not have to read them.
     *
     * @param volumeIndex the position of the volume
     * @return false if the storage does not know the never written extents, the file is not written then
     */
    boolean writeUnwrittenExtents(int volumeIndex, String file);

    /**
     * Removes the snapshot from this host and from the storage. Does not fail: what cannot be removed is logged.
     */
    void delete();

    class Volume {
        private final String devicePath;
        private final String changeId;

        public Volume(String devicePath, String changeId) {
            this.devicePath = devicePath;
            this.changeId = changeId;
        }

        /**
         * The read-only block device of the snapshot of the volume on this host.
         */
        public String getDevicePath() {
            return devicePath;
        }

        /**
         * Identifies this snapshot of the volume for {@link KVMBackupSnapshot#writeChangedExtents} of a later
         * snapshot, null if the storage does not track the changes of the volume.
         */
        public String getChangeId() {
            return changeId;
        }
    }
}
