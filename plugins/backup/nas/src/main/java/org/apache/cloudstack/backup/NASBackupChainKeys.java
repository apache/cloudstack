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
package org.apache.cloudstack.backup;

/**
 * Keys used by the NAS backup provider when storing incremental-chain metadata
 * in the existing {@code backup_details} key/value table. Stored here (not on
 * the {@code backups} table) so other providers do not need a schema change to
 * support their own incremental implementations.
 */
public final class NASBackupChainKeys {

    /** UUID of the parent backup (full or previous incremental). Empty for full backups. */
    public static final String PARENT_BACKUP_ID = "nas.parent_backup_id";

    /** QEMU dirty-bitmap name created by this backup, used as the {@code <incremental>} reference for the next one. */
    public static final String BITMAP_NAME = "nas.bitmap_name";

    /** Identifier shared by every backup in the same chain (the full anchors a chain; its incrementals inherit the id). */
    public static final String CHAIN_ID = "nas.chain_id";

    /** Position within the chain: 0 for the full, 1 for the first incremental, and so on. */
    public static final String CHAIN_POSITION = "nas.chain_position";

    /**
     * Content method only: what identifies, to the primary storage, the snapshot of each volume this backup was
     * read from. Comma separated, one entry per backed up volume in their order, an entry is empty if the storage
     * does not track the changes of that volume. Only present if the backup was read from a storage snapshot. The
     * next incremental hands them to the agent, which then asks the storage for the extents changed since.
     */
    public static final String CHANGE_IDS = "nas.change_ids";

    /**
     * In-memory chain-mode sentinels used by {@code ChainDecision.mode}. The persisted
     * full-vs-incremental backup type lives on the {@code backup.type} column (set in
     * {@code takeBackup}) — single source of truth. Not duplicated into backup_details.
     */
    public static final String TYPE_FULL = "full";
    public static final String TYPE_INCREMENTAL = "incremental";
    // Feature disabled: behave exactly like the pre-incremental full-only backup — no QEMU
    // bitmap/checkpoint is created and no chain metadata is persisted. Matches nasbackup.sh's
    // "legacy-full" mode token (which sets make_checkpoint=0).
    public static final String TYPE_LEGACY_FULL = "legacy-full";

    /**
     * In-memory backup-method sentinels used by {@code ChainDecision.method}: how a backup is
     * taken, independent of whether it is a full or an incremental ({@code ChainDecision.mode}).
     * Both methods write the same chain of qcow2 files, so restore and delete do not care.
     *
     * <p>{@link #METHOD_QCOW2}: libvirt push-mode backup; incrementals come from QEMU persistent
     * dirty bitmaps (libvirt checkpoints), which only qcow2 volumes can carry.</p>
     */
    public static final String METHOD_QCOW2 = "qcow2";

    /**
     * Content-based libvirt pull-mode backup, used for raw block-device storage such as
     * LINSTOR/DRBD which cannot carry persistent dirty bitmaps. A full is written as a sparse
     * qcow2 in a single pass; an incremental is a qcow2 overlay on the disk's NBD export,
     * safe-rebased onto the parent so it holds only the clusters that differ.
     */
    public static final String METHOD_CONTENT = "content";

    /**
     * VM-scoped detail (stored in {@code vm_instance_details}) holding the QEMU dirty-bitmap
     * name that currently exists on the running VM and is therefore the only valid parent
     * for the next incremental backup. Written by {@link #BITMAP_NAME} on each successful
     * backup; cleared on restore (the restored disk image has no bitmap, so the next backup
     * must be a fresh full). When the VM has no detail, {@code decideChain} forces full.
     */
    public static final String VM_ACTIVE_CHECKPOINT_ID = "nas.active_checkpoint_id";

    private NASBackupChainKeys() {
    }
}
