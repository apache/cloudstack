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

import static com.cloud.utils.StringUtils.maskCephKey;

import com.cloud.agent.api.Answer;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.DiskDef;
import com.cloud.hypervisor.kvm.storage.KVMPhysicalDisk;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import org.apache.cloudstack.backup.BackupAnswer;
import org.apache.cloudstack.backup.TakeBackupCommand;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.DomainInfo;
import org.libvirt.LibvirtException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@ResourceWrapper(handles = TakeBackupCommand.class)
public class LibvirtTakeBackupCommandWrapper extends CommandWrapper<TakeBackupCommand, Answer, LibvirtComputingResource> {
    private static final Integer EXIT_CLEANUP_FAILED = 20;
    // nasbackup.sh prints this on stdout when it could not proceed as an incremental and
    // completed a full backup instead; the orchestrator then records the backup as a full.
    private static final String INCREMENTAL_FALLBACK_MARKER = "INCREMENTAL_FALLBACK=true";

    private static final String MODE_FULL = "full";
    private static final String MODE_INCREMENTAL = "incremental";
    // Incremental feature disabled: plain full backup with no QEMU bitmap/checkpoint and no
    // chain metadata. Matches nasbackup.sh's "legacy-full" mode (make_checkpoint=0).
    private static final String MODE_LEGACY_FULL = "legacy-full";

    // Backup methods, orthogonal to the mode. qcow2 is the push-mode path with QEMU dirty bitmaps,
    // also assumed when the management server sends none. content is libvirt pull mode, used for
    // raw block-device storage such as LINSTOR/DRBD which cannot carry persistent dirty bitmaps:
    // it needs no bitmap names, an incremental only its per-disk parent paths.
    private static final String METHOD_QCOW2 = "qcow2";
    private static final String METHOD_CONTENT = "content";
    // Fixed part of the qcow2 metadata on a scratch device, with room to spare.
    private static final long SCRATCH_EXTRA_BYTES = 4L * 1024 * 1024;

    @Override
    public Answer execute(TakeBackupCommand command, LibvirtComputingResource libvirtComputingResource) {
        final String vmName = command.getVmName();
        List<PrimaryDataStoreTO> volumePools = command.getVolumePools();
        final List<String> volumePaths = command.getVolumePaths();
        KVMStoragePoolManager storagePoolMgr = libvirtComputingResource.getStoragePoolMgr();
        int timeout = command.getWait() > 0 ? command.getWait() * 1000 : libvirtComputingResource.getCmdsTimeout();

        // Pre-validate incremental args here rather than relying on the script to error out.
        // Keeps the script agnostic to caller policy (it just does what it's told).
        String validationError = validateBackupArgs(command);
        if (validationError != null) {
            return new BackupAnswer(command, false, validationError);
        }

        List<String> diskPaths = new ArrayList<>();
        if (Objects.nonNull(volumePaths)) {
            for (int idx = 0; idx < volumePaths.size(); idx++) {
                PrimaryDataStoreTO volumePool = volumePools.get(idx);
                String volumePath = volumePaths.get(idx);
                if (volumePool.getPoolType() != Storage.StoragePoolType.RBD) {
                    diskPaths.add(volumePath);
                } else {
                    KVMStoragePool volumeStoragePool = storagePoolMgr.getStoragePool(volumePool.getPoolType(), volumePool.getUuid());
                    String rbdDestVolumeFile = KVMPhysicalDisk.RBDStringBuilder(volumeStoragePool, volumePath);
                    diskPaths.add(rbdDestVolumeFile);
                }
            }
        }

        // A stopped VM is copied straight from its volumes, but a LINSTOR volume only has a device on
        // the hosts that hold a resource of it, and once the VM is stopped its last host may hold none.
        List<Pair<PrimaryDataStoreTO, String>> connectedVolumes;
        try {
            connectedVolumes = connectMissingLinstorVolumes(storagePoolMgr, volumePools, volumePaths);
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to make the volumes of VM {} available for its backup", vmName, e);
            return new BackupAnswer(command, false,
                    String.format("Failed to make the volumes of VM %s available: %s", vmName, e.getMessage()));
        }

        KVMStoragePool scratchPool = null;
        Pair<String, List<String>> scratch = null;
        try {
            // A pull-mode backup of a running VM needs a copy-before-write scratch device per disk, provided by
            // the VM's primary storage. A stopped VM is copied straight from its disks and needs none.
            if (METHOD_CONTENT.equals(command.getMethod())) {
                try {
                    List<Long> diskSizes = getRunningVmDiskSizes(libvirtComputingResource, vmName);
                    if (diskSizes != null) {
                        if (CollectionUtils.isEmpty(volumePools)) {
                            return new BackupAnswer(command, false, "No volumes to back up for VM " + vmName);
                        }
                        PrimaryDataStoreTO scratchPoolTO = volumePools.get(0);
                        scratchPool = storagePoolMgr.getStoragePool(scratchPoolTO.getPoolType(), scratchPoolTO.getUuid());
                        scratch = scratchPool.createBackupScratch(vmName,
                                diskSizes.stream().map(LibvirtTakeBackupCommandWrapper::scratchSize).collect(Collectors.toList()));
                    }
                } catch (LibvirtException | CloudRuntimeException e) {
                    logger.warn("Failed to create the backup scratch space for VM {}", vmName, e);
                    return new BackupAnswer(command, false,
                            String.format("Failed to create the backup scratch space for VM %s: %s", vmName, e.getMessage()));
                }
            }

            return runBackup(libvirtComputingResource, command, diskPaths, scratch != null ? scratch.second() : null, timeout);
        } finally {
            if (scratch != null) {
                try {
                    scratchPool.deleteBackupScratch(scratch.first());
                } catch (CloudRuntimeException e) {
                    logger.warn("Failed to delete the backup scratch space {} of VM {}, delete it manually: {}",
                            scratch.first(), vmName, e.getMessage());
                }
            }
            disconnectVolumes(storagePoolMgr, connectedVolumes);
        }
    }

    private Answer runBackup(LibvirtComputingResource libvirtComputingResource, TakeBackupCommand command,
            List<String> diskPaths, List<String> scratchDevices, int timeout) {
        final String vmName = command.getVmName();
        Pair<Integer, String> result = runBackupScript(libvirtComputingResource, command, vmName, command.getBackupRepoType(),
                command.getBackupRepoAddress(), command.getMountOptions(), command.getBackupPath(), diskPaths, command.getMode(),
                command.getBitmapNew(), command.getBitmapParent(), command.getParentPaths(), scratchDevices, timeout);

        if (result.first() != 0) {
            String error = maskCephKey(result.second());
            logger.debug("Failed to take VM backup: " + error);
            if (Script.ERR_TIMEOUT.equals(result.second()) && METHOD_CONTENT.equals(command.getMethod())) {
                abortPullBackupJob(vmName);
            }
            BackupAnswer answer = new BackupAnswer(command, false, StringUtils.trimToEmpty(error));
            if (EXIT_CLEANUP_FAILED.equals(result.first())) {
                logger.debug("Backup cleanup failed");
                answer.setNeedsCleanup(true);
            }
            return answer;
        }

        // The script self-heals to a full backup when an incremental can't proceed (e.g. the
        // parent checkpoint can't be re-registered) and signals it with INCREMENTAL_FALLBACK
        // on stdout. Detect it, then strip the marker line before parsing the backup size.
        String rawStdout = result.second();
        boolean incrementalFallback = StringUtils.contains(rawStdout, INCREMENTAL_FALLBACK_MARKER);
        String stdout = stripMarkerLines(rawStdout).trim();
        long backupSize = parseBackupSize(stdout, diskPaths);

        BackupAnswer answer = new BackupAnswer(command, true, stdout);
        answer.setSize(backupSize);
        // A successful run always created command.getBitmapNew() (full and incremental both do;
        // it is null for legacy-full, which the orchestrator treats as "no bitmap").
        answer.setBitmapCreated(command.getBitmapNew());
        answer.setIncrementalFallback(incrementalFallback);
        return answer;
    }

    /**
     * Makes each LINSTOR volume whose device does not exist on this host available here; connecting
     * returns once the device exists. A volume of a running VM, or one this host holds a replica of,
     * already has its device and is left alone. Returns the pool and uuid of every volume it connected,
     * for {@link #disconnectVolumes}.
     */
    private List<Pair<PrimaryDataStoreTO, String>> connectMissingLinstorVolumes(KVMStoragePoolManager storagePoolMgr,
            List<PrimaryDataStoreTO> volumePools, List<String> volumePaths) {
        List<Pair<PrimaryDataStoreTO, String>> connected = new ArrayList<>();
        if (volumePaths == null) {
            return connected;
        }
        try {
            for (int idx = 0; idx < volumePaths.size(); idx++) {
                PrimaryDataStoreTO volumePool = volumePools.get(idx);
                String volumePath = volumePaths.get(idx);
                if (volumePool.getPoolType() != Storage.StoragePoolType.Linstor || deviceExists(volumePath)) {
                    continue;
                }
                String volumeUuid = LibvirtRestoreBackupCommandWrapper.getVolumeUuidFromPath(volumePath, volumePool);
                logger.debug("Making LINSTOR volume {} available for the backup", volumeUuid);
                storagePoolMgr.connectPhysicalDisk(volumePool.getPoolType(), volumePool.getUuid(), volumeUuid, null);
                connected.add(new Pair<>(volumePool, volumeUuid));
            }
        } catch (CloudRuntimeException e) {
            disconnectVolumes(storagePoolMgr, connected);
            throw e;
        }
        return connected;
    }

    private void disconnectVolumes(KVMStoragePoolManager storagePoolMgr, List<Pair<PrimaryDataStoreTO, String>> volumes) {
        for (Pair<PrimaryDataStoreTO, String> volume : volumes) {
            try {
                storagePoolMgr.disconnectPhysicalDisk(volume.first().getPoolType(), volume.first().getUuid(), volume.second());
            } catch (CloudRuntimeException e) {
                logger.warn("Failed to disconnect volume {} after the backup: {}", volume.second(), e.getMessage());
            }
        }
    }

    boolean deviceExists(String path) {
        return Files.exists(Paths.get(path));
    }

    /**
     * A pull-mode backup job never ends on its own: nasbackup.sh ends it once the data is read,
     * and its EXIT trap does so on failure. A timed-out script is killed with SIGKILL, which
     * no trap can catch, so end the job here. Otherwise it keeps the NBD server and the scratch
     * devices busy and blocks every later backup or migration of the VM.
     */
    private void abortPullBackupJob(String vmName) {
        logger.warn("Backup of VM {} timed out, aborting its pull-mode backup job", vmName);
        int exitValue = Script.executeCommandForExitValue(Script.getExecutableAbsolutePath("virsh"),
                "-c", "qemu:///system", "domjobabort", vmName);
        if (exitValue != 0) {
            logger.warn("Failed to abort the backup job of VM {} (exit code {})", vmName, exitValue);
        }
    }

    /**
     * The capacity of each disk of the VM in domain order, which is the order nasbackup.sh lists them in, or
     * {@code null} if the VM is not running here. nasbackup.sh takes a stopped VM's backup without pull mode.
     */
    private List<Long> getRunningVmDiskSizes(LibvirtComputingResource libvirtComputingResource, String vmName)
            throws LibvirtException {
        Connect conn = libvirtComputingResource.getLibvirtUtilitiesHelper().getConnectionByVmName(vmName);
        Domain dm;
        try {
            dm = libvirtComputingResource.getDomain(conn, vmName);
        } catch (LibvirtException e) {
            logger.debug("VM {} is not defined on this host: {}", vmName, e.getMessage());
            return null;
        }
        try {
            if (dm.getInfo().state != DomainInfo.DomainState.VIR_DOMAIN_RUNNING) {
                return null;
            }
            List<Long> sizes = new ArrayList<>();
            for (DiskDef disk : libvirtComputingResource.getDisks(conn, vmName)) {
                if (disk.getDeviceType() == DiskDef.DeviceType.DISK) {
                    sizes.add(dm.blockInfo(disk.getDiskLabel()).getCapacity());
                }
            }
            return sizes;
        } finally {
            dm.free();
        }
    }

    /**
     * Size of a scratch device for a disk of {@code diskSize} bytes. libvirt formats it as a qcow2 that may
     * end up holding every block of the disk, plus metadata: about 0.015% of the disk with 64 KiB clusters.
     */
    static long scratchSize(long diskSize) {
        return diskSize + diskSize / 4096 + SCRATCH_EXTRA_BYTES;
    }

    /** Remove nasbackup.sh's stdout signalling marker lines so they don't pollute size parsing. */
    private String stripMarkerLines(String stdout) {
        if (StringUtils.isBlank(stdout)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : stdout.split("\n", -1)) {
            if (line.contains(INCREMENTAL_FALLBACK_MARKER)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
        }
        return sb.toString();
    }

    /**
     * Run nasbackup.sh once with the given args. Returns the exit code + captured stdout.
     */
    private Pair<Integer, String> runBackupScript(LibvirtComputingResource libvirtComputingResource,
            TakeBackupCommand command, String vmName, String backupRepoType, String backupRepoAddress,
            String mountOptions, String backupPath, List<String> diskPaths, String mode,
            String bitmapNew, String bitmapParent, List<String> parentPaths, List<String> scratchDevices, int timeout) {
        boolean quiesce = command.getQuiesce() != null && command.getQuiesce();
        List<String> argv = new ArrayList<>(Arrays.asList(
                libvirtComputingResource.getNasBackupPath(),
                "-o", "backup",
                "-v", vmName,
                "-t", backupRepoType,
                "-s", backupRepoAddress,
                "-m", Objects.nonNull(mountOptions) ? mountOptions : "",
                "-p", backupPath,
                "-q", quiesce ? "true" : "false",
                "-d", CollectionUtils.isEmpty(diskPaths) ? "" : String.join(",", diskPaths)
        ));
        Integer quiesceTimeout = command.getQuiesceTimeout();
        if (quiesce && quiesceTimeout != null && quiesceTimeout > 0) {
            argv.add("--quiesce-timeout");
            argv.add(String.valueOf(quiesceTimeout));
        }
        if (StringUtils.isNotBlank(mode)) {
            argv.add("-M");
            argv.add(mode);
        }
        if (StringUtils.isNotBlank(command.getMethod())) {
            argv.add("--method");
            argv.add(command.getMethod());
        }
        if (StringUtils.isNotBlank(bitmapNew)) {
            argv.add("--bitmap-new");
            argv.add(bitmapNew);
        }
        if (StringUtils.isNotBlank(bitmapParent)) {
            argv.add("--bitmap-parent");
            argv.add(bitmapParent);
        }
        if (CollectionUtils.isNotEmpty(parentPaths)) {
            argv.add("--parent-paths");
            argv.add(String.join(",", parentPaths));
        }
        if (CollectionUtils.isNotEmpty(scratchDevices)) {
            argv.add("--scratch-devs");
            argv.add(String.join(",", scratchDevices));
        }

        // Optional enhancement flags (compression / encryption / bandwidth / integrity check).
        // Encryption writes the passphrase to a private temp file for the script; it is always
        // removed once the script returns, whether the backup succeeded or not.
        File passphraseFile;
        try {
            passphraseFile = appendEnhancementFlags(argv, command.getDetails());
        } catch (BackupConfigException e) {
            return new Pair<>(1, e.getMessage());
        }

        List<String[]> commands = new ArrayList<>();
        commands.add(argv.toArray(new String[0]));
        try {
            return Script.executePipedCommands(commands, timeout);
        } finally {
            if (passphraseFile != null && passphraseFile.exists() && !passphraseFile.delete()) {
                logger.warn("Could not delete temporary backup passphrase file " + passphraseFile);
            }
        }
    }

    /**
     * Return a human-readable validation error string, or {@code null} if the command's
     * incremental-backup args are internally consistent.
     */
    private String validateBackupArgs(TakeBackupCommand command) {
        String mode = command.getMode();
        String method = StringUtils.defaultIfBlank(command.getMethod(), METHOD_QCOW2);
        if (METHOD_CONTENT.equals(method)) {
            return validateContentBackupArgs(command);
        }
        if (!METHOD_QCOW2.equals(method)) {
            return "Unknown backup method: " + method;
        }
        if (StringUtils.isBlank(mode)) {
            return null; // legacy full-only, no extra args expected
        }
        if (MODE_INCREMENTAL.equals(mode)) {
            if (StringUtils.isBlank(command.getBitmapNew())) {
                return "incremental mode requires bitmapNew";
            }
            if (StringUtils.isBlank(command.getBitmapParent())) {
                return "incremental mode requires bitmapParent";
            }
            if (CollectionUtils.isEmpty(command.getParentPaths())) {
                return "incremental mode requires parentPaths";
            }
            return null;
        }
        if (MODE_FULL.equals(mode)) {
            if (StringUtils.isBlank(command.getBitmapNew())) {
                return "full mode requires bitmapNew (the bitmap to create for the next incremental)";
            }
            return null;
        }
        if (MODE_LEGACY_FULL.equals(mode)) {
            return null; // feature-off full backup, no bitmap or chain args expected
        }
        return "Unknown backup mode: " + mode;
    }

    private String validateContentBackupArgs(TakeBackupCommand command) {
        String mode = command.getMode();
        if (MODE_FULL.equals(mode)) {
            return null; // pull-mode full — no bitmap, no parent
        }
        if (MODE_INCREMENTAL.equals(mode)) {
            // No bitmap is involved: the delta comes from comparing the disk against the parent.
            if (CollectionUtils.isEmpty(command.getParentPaths())) {
                return "content incremental mode requires parentPaths";
            }
            return null;
        }
        return "Unsupported mode for the content backup method: " + mode;
    }

    /**
     * Sum the per-disk size lines emitted by nasbackup.sh. Single-volume mode emits one
     * line containing just the byte count; multi-volume mode emits one line per disk
     * whose first whitespace-separated token is the byte count.
     */
    private long parseBackupSize(String stdout, List<String> diskPaths) {
        long backupSize = 0L;
        if (CollectionUtils.isEmpty(diskPaths)) {
            List<String> outputLines = Arrays.asList(stdout.split("\n"));
            if (!outputLines.isEmpty()) {
                backupSize = Long.parseLong(outputLines.get(outputLines.size() - 1).trim());
            }
        } else {
            for (String line : stdout.split("\n")) {
                backupSize = backupSize + Long.parseLong(line.split(" ")[0].trim());
            }
        }
        return backupSize;
    }

    /**
     * Translates the optional backup-enhancement details (compression, encryption,
     * bandwidth limit, integrity check) into nasbackup.sh CLI flags appended to
     * {@code cmdArgs}. Returns the temporary passphrase file when encryption is
     * enabled (the caller deletes it after the backup), or {@code null} otherwise.
     */
    File appendEnhancementFlags(List<String> cmdArgs, Map<String, String> details) throws BackupConfigException {
        if (details == null) {
            return null;
        }
        if ("true".equals(details.get(TakeBackupCommand.DETAIL_COMPRESSION))) {
            cmdArgs.add("-c");
        }
        File passphraseFile = null;
        if ("true".equals(details.get(TakeBackupCommand.DETAIL_ENCRYPTION))) {
            String passphrase = details.get(TakeBackupCommand.DETAIL_ENCRYPTION_PASSPHRASE);
            if (passphrase == null || passphrase.isEmpty()) {
                throw new BackupConfigException("Encryption is enabled but no passphrase was provided");
            }
            passphraseFile = writePassphraseFile(passphrase);
            cmdArgs.add("-e"); cmdArgs.add(passphraseFile.getAbsolutePath());
        }
        String bwLimit = details.get(TakeBackupCommand.DETAIL_BANDWIDTH_LIMIT);
        if (bwLimit != null && !"0".equals(bwLimit)) {
            cmdArgs.add("-b"); cmdArgs.add(bwLimit);
        }
        if ("true".equals(details.get(TakeBackupCommand.DETAIL_INTEGRITY_CHECK))) {
            cmdArgs.add("--verify");
        }
        return passphraseFile;
    }

    /**
     * Writes {@code passphrase} to a 0600 UTF-8 temp file for nasbackup.sh's {@code -e}
     * flag. Scheduled for deletion on JVM exit; the caller removes it after the backup.
     */
    private File writePassphraseFile(String passphrase) throws BackupConfigException {
        try {
            return NasBackupPassphraseFile.write(passphrase);
        } catch (IOException e) {
            logger.error("Failed to create encryption passphrase file", e);
            throw new BackupConfigException("Failed to create encryption passphrase file: " + e.getMessage());
        }
    }

    /** Signals an invalid or unsatisfiable backup-enhancement configuration. */
    static class BackupConfigException extends Exception {
        BackupConfigException(String message) {
            super(message);
        }
    }
}
