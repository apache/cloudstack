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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.apache.cloudstack.backup.BackupAnswer;
import org.apache.cloudstack.backup.RestoreBackupCommand;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.libvirt.LibvirtException;

import com.cloud.agent.api.Answer;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.storage.KVMPhysicalDisk;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import com.cloud.vm.VirtualMachine;

@ResourceWrapper(handles = RestoreBackupCommand.class)
public class LibvirtRestoreBackupCommandWrapper extends CommandWrapper<RestoreBackupCommand, Answer, LibvirtComputingResource> {
    private static final String BACKUP_TEMP_FILE_PREFIX = "csbackup";
    private static final String FILE_PATH_PLACEHOLDER = "%s/%s";
    /** id of the qemu secret object that carries the LUKS passphrase on the qemu-img command line. */
    private static final String LUKS_SECRET_ID = "sec0";
    /** qemu-img check exit status for an image with leaked clusters only (no corruption). */
    private static final int QEMU_IMG_CHECK_LEAKS = 3;

    // Flattens the backing-file chain into a single self-contained qcow2 written to the
    // destination volume path. Used when the source backup is an incremental whose qcow2
    // has a backing reference to its parent (chain set up by nasbackup.sh's qemu-img rebase).
    private static final String QEMU_IMG_HAS_BACKING_COMMAND =
            "qemu-img info --output=json %s 2>/dev/null | grep -q '\"backing-filename\"'";

    static String getVolumeUuidFromPath(String volumePath, PrimaryDataStoreTO volumePool) {
        if (Storage.StoragePoolType.Linstor.equals(volumePool.getPoolType())) {
            Path path = Paths.get(volumePath);
            String rscName = path.getParent().getFileName().toString();
            if (rscName.startsWith("cs-")) {
                rscName = rscName.substring(3);
            }
            return rscName;
        } else {
            int lastIndex = volumePath.lastIndexOf("/");
            return volumePath.substring(lastIndex + 1);
        }
    }

    @Override
    public Answer execute(RestoreBackupCommand command, LibvirtComputingResource serverResource) {
        String vmName = command.getVmName();
        String backupPath = command.getBackupPath();
        String backupRepoAddress = command.getBackupRepoAddress();
        String backupRepoType = command.getBackupRepoType();
        String mountOptions = command.getMountOptions();
        Boolean vmExists = command.isVmExists();
        String diskType = command.getDiskType();
        List<String> backedVolumeUUIDs = command.getBackupVolumesUUIDs();
        List<PrimaryDataStoreTO> restoreVolumePools = command.getRestoreVolumePools();
        List<String> restoreVolumePaths = command.getRestoreVolumePaths();
        Integer mountTimeout = command.getMountTimeout() * 1000;
        int timeout = command.getWait() > 0 ? command.getWait() * 1000 : serverResource.getCmdsTimeout();
        KVMStoragePoolManager storagePoolMgr = serverResource.getStoragePoolMgr();
        List<String> backupFiles = command.getBackupFiles();

        String newVolumeId = null;
        File keyFile = null;
        try {
            keyFile = NasBackupPassphraseFile.write(command.getEncryptionPassphrase());
            String mountDirectory = mountBackupDirectory(backupRepoAddress, backupRepoType, mountOptions, mountTimeout);
            if (Objects.isNull(vmExists)) {
                PrimaryDataStoreTO volumePool = restoreVolumePools.get(0);
                String volumePath = restoreVolumePaths.get(0);
                String backupFile = backupFiles.get(0);
                newVolumeId = getVolumeUuidFromPath(volumePath, volumePool);
                Long size = command.getRestoreVolumeSizes().get(0);
                restoreVolume(storagePoolMgr, backupPath, volumePool, volumePath, diskType, backupFile, size,
                        new Pair<>(vmName, command.getVmState()), mountDirectory, timeout, mountTimeout, keyFile);
            } else if (Boolean.TRUE.equals(vmExists)) {
                restoreVolumesOfExistingVM(storagePoolMgr, restoreVolumePools, restoreVolumePaths, backedVolumeUUIDs, backupPath, backupFiles, mountDirectory, timeout, mountTimeout, keyFile);
            } else {
                restoreVolumesOfDestroyedVMs(storagePoolMgr, restoreVolumePools, restoreVolumePaths, backupPath, backupFiles, mountDirectory, timeout, mountTimeout, keyFile);
            }
        } catch (CloudRuntimeException e) {
            String errorMessage = e.getMessage() != null ? e.getMessage() : "";
            return new BackupAnswer(command, false, errorMessage);
        } catch (IOException e) {
            return new BackupAnswer(command, false, "Failed to prepare the backup encryption passphrase: " + e.getMessage());
        } finally {
            NasBackupPassphraseFile.delete(keyFile);
        }

        return new BackupAnswer(command, true, newVolumeId);
    }

    private void verifyBackupFile(String backupPath, String volUuid, File keyFile) {
        if (!checkBackupPathExists(backupPath)) {
            throw new CloudRuntimeException(String.format("Backup file for the volume [%s] does not exist.", volUuid));
        }
        if (!checkBackupFileImage(backupPath, keyFile)) {
            throw new CloudRuntimeException(String.format("Backup qcow2 file for the volume [%s] is corrupt.", volUuid));
        }
    }

    private void restoreVolumesOfExistingVM(KVMStoragePoolManager storagePoolMgr, List<PrimaryDataStoreTO> restoreVolumePools,
                                            List<String> restoreVolumePaths, List<String> backedVolumesUUIDs,
                                            String backupPath, List<String> backupFiles, String mountDirectory, int timeout, Integer mountTimeout, File keyFile) {
        String diskType = "root";
        try {
            // The management server sends the instance's volumes in the order of the backed up volumes,
            // each one being the volume that backup has to be written into (it matches them by uuid, see
            // NASBackupProvider#getVolumesToRestoreInto), so they are paired by position here.
            for (int idx = 0; idx < restoreVolumePaths.size(); idx++) {
                PrimaryDataStoreTO restoreVolumePool = restoreVolumePools.get(idx);
                String restoreVolumePath = restoreVolumePaths.get(idx);
                String backupFile = backupFiles.get(idx);
                String backupVolumeUuid = backedVolumesUUIDs.get(idx);
                String fullPath = getBackupPath(mountDirectory, backupPath, backupFile, diskType);
                diskType = "datadisk";

                verifyBackupFile(fullPath, backupVolumeUuid, keyFile);
                if (!replaceVolumeWithBackup(storagePoolMgr, restoreVolumePool, restoreVolumePath, fullPath, timeout, keyFile)) {
                    throw new CloudRuntimeException(String.format("Unable to restore contents from the backup volume [%s].", backupVolumeUuid));
                }
            }
        } finally {
            unmountBackupDirectory(mountDirectory, mountTimeout);
            deleteTemporaryDirectory(mountDirectory);
        }
    }

    private void restoreVolumesOfDestroyedVMs(KVMStoragePoolManager storagePoolMgr, List<PrimaryDataStoreTO> volumePools,
                                              List<String> volumePaths, String backupPath, List<String> backupFiles, String mountDirectory, int timeout, Integer mountTimeout, File keyFile) {
        String diskType = "root";
        try {
            for (int i = 0; i < volumePaths.size(); i++) {
                PrimaryDataStoreTO volumePool = volumePools.get(i);
                String volumePath = volumePaths.get(i);
                String backupFile = backupFiles.get(i);
                String bkpPath = getBackupPath(mountDirectory, backupPath, backupFile, diskType);
                String volumeUuid = getVolumeUuidFromPath(volumePath, volumePool);
                diskType = "datadisk";
                verifyBackupFile(bkpPath, volumeUuid, keyFile);
                if (!replaceVolumeWithBackup(storagePoolMgr, volumePool, volumePath, bkpPath, timeout, keyFile)) {
                    throw new CloudRuntimeException(String.format("Unable to restore contents from the backup volume [%s].", volumeUuid));
                }
            }
        } finally {
            unmountBackupDirectory(mountDirectory, mountTimeout);
            deleteTemporaryDirectory(mountDirectory);
        }
    }

    private void restoreVolume(KVMStoragePoolManager storagePoolMgr, String backupPath, PrimaryDataStoreTO volumePool, String volumePath, String diskType, String backupFile,
                               Long size, Pair<String, VirtualMachine.State> vmNameAndState, String mountDirectory, int timeout, Integer mountTimeout, File keyFile) {
        String bkpPath;
        String volumeUuid;
        try {
            bkpPath = getBackupPath(mountDirectory, backupPath, backupFile, diskType);
            volumeUuid = getVolumeUuidFromPath(volumePath, volumePool);
            verifyBackupFile(bkpPath, volumeUuid, keyFile);
            if (!replaceVolumeWithBackup(storagePoolMgr, volumePool, volumePath, bkpPath, timeout, true, size, keyFile)) {
                throw new CloudRuntimeException(String.format("Unable to restore contents from the backup volume [%s].", volumeUuid));

            }
            if (VirtualMachine.State.Running.equals(vmNameAndState.second())) {
                if (!attachVolumeToVm(storagePoolMgr, vmNameAndState.first(), volumePool, volumePath)) {
                    throw new CloudRuntimeException(String.format("Failed to attach volume to VM: %s", vmNameAndState.first()));
                }
            }
        } finally {
            unmountBackupDirectory(mountDirectory, mountTimeout);
            deleteTemporaryDirectory(mountDirectory);
        }
    }


    private String mountBackupDirectory(String backupRepoAddress, String backupRepoType, String mountOptions, Integer mountTimeout) {
        String randomChars = RandomStringUtils.random(5, true, false);
        String mountDirectory = String.format("%s.%s",BACKUP_TEMP_FILE_PREFIX , randomChars);

        try {
            mountDirectory = Files.createTempDirectory(mountDirectory).toString();
        } catch (IOException e) {
            logger.error("Failed to create the tmp mount directory {} for restore", mountDirectory, e);
            throw new CloudRuntimeException("Failed to create the tmp mount directory for restore on the KVM host");
        }
        int exitValue;
        try {
            String mountPath = Script.getExecutableAbsolutePath("mount");
            List<String> mountCmd = new ArrayList<>();
            mountCmd.add("sudo");
            mountCmd.add(mountPath);
            mountCmd.add("-t");
            mountCmd.add(backupRepoType);
            mountCmd.add(backupRepoAddress);
            mountCmd.add(mountDirectory);
            if ("cifs".equals(backupRepoType)) {
                if (StringUtils.isBlank(mountOptions)) {
                    mountOptions = "nobrl";
                } else {
                    mountOptions += ",nobrl";
                }
            }
            if (StringUtils.isNotBlank(mountOptions)) {
                mountCmd.add("-o");
                mountCmd.add(mountOptions);
            }
            exitValue = Script.executeCommandForExitValue(mountTimeout, mountCmd.toArray(new String[0]));
        } catch (Exception e) {
            logger.error("Failed to mount repository {} of type {} to the directory {}", backupRepoAddress, backupRepoType, mountDirectory, e);
            throw new CloudRuntimeException("Failed to mount the backup repository on the KVM host");
        }
        if (exitValue != 0) {
            logger.error("Failed to mount repository {} of type {} to the directory {}, mount exited with {}", backupRepoAddress,
                    backupRepoType, mountDirectory, exitValue);
            removeTemporaryDirectoryQuietly(mountDirectory);
            throw new CloudRuntimeException("Failed to mount the backup repository on the KVM host");
        }
        return mountDirectory;
    }

    private void unmountBackupDirectory(String backupDirectory, Integer mountTimeout) {
        int exitValue;
        try {
            String umountPath = Script.getExecutableAbsolutePath("umount");
            String[] umountCmd = new String[] { "sudo", umountPath, backupDirectory };
            exitValue = Script.executeCommandForExitValue(mountTimeout, umountCmd);
        } catch (Exception e) {
            logger.error("Failed to unmount backup directory {}", backupDirectory, e);
            throw new CloudRuntimeException("Failed to unmount the backup directory");
        }
        if (exitValue != 0) {
            logger.error("Failed to unmount backup directory {}, umount exited with {}", backupDirectory, exitValue);
            throw new CloudRuntimeException("Failed to unmount the backup directory");
        }
    }

    private void removeTemporaryDirectoryQuietly(String backupDirectory) {
        try {
            Files.deleteIfExists(Paths.get(backupDirectory));
        } catch (IOException e) {
            logger.warn("Failed to remove the temporary mount directory {} after the mount failed.", backupDirectory, e);
        }
    }

    private void deleteTemporaryDirectory(String backupDirectory) {
        try {
            Files.deleteIfExists(Paths.get(backupDirectory));
        } catch (IOException e) {
            logger.error("Failed to delete backup directory: {}}", backupDirectory, e);
            throw new CloudRuntimeException("Failed to delete the backup directory");
        }
    }

    private String getBackupPath(String mountDirectory, String backupPath, String backupFile, String diskType) {
        String bkpPath = String.format(FILE_PATH_PLACEHOLDER, mountDirectory, backupPath);
        String backupFileName = String.format("%s.%s.qcow2", diskType.toLowerCase(Locale.ROOT), backupFile);
        bkpPath = String.format(FILE_PATH_PLACEHOLDER, bkpPath, backupFileName);
        return bkpPath;
    }

    private boolean checkBackupFileImage(String backupPath, File keyFile) {
        int exitValue;
        if (!isEncryptedImage(backupPath)) {
            exitValue = Script.runSimpleBashScriptForExitValue(String.format("qemu-img check %s", backupPath));
        } else {
            List<String> cmd = new ArrayList<>(List.of("qemu-img", "check"));
            cmd.addAll(encryptedSourceArgs(backupPath, keyFile));
            exitValue = Script.executeCommandForExitValue(cmd.toArray(new String[0]));
        }
        return isQemuImgCheckPass(exitValue, backupPath);
    }

    /**
     * qemu-img check exits 0 for a clean image and 3 for leaked clusters, which waste space but leave the
     * data intact; both are a pass. 2 (corruption), 1 (check could not complete) and anything else fail.
     */
    private boolean isQemuImgCheckPass(int exitValue, String backupPath) {
        if (exitValue == QEMU_IMG_CHECK_LEAKS) {
            logger.warn("qemu-img check found leaked clusters in backup file {}; the data is intact, continuing", backupPath);
        }
        return exitValue == 0 || exitValue == QEMU_IMG_CHECK_LEAKS;
    }

    /**
     * True when qemu reports the backup qcow2 as encrypted (LUKS, produced by nasbackup.sh {@code -e}).
     * Reading the header needs no secret, so this works before any passphrase is involved. Fails closed:
     * when qemu-img cannot read the header at all, the restore stops here instead of treating the file as
     * plain and copying a possibly encrypted image onto the volume.
     */
    private boolean isEncryptedImage(String backupPath) {
        String info = Script.executeCommand("qemu-img", "info", "--output=json", backupPath);
        if (info == null || !info.contains("\"format\"")) {
            throw new CloudRuntimeException(String.format("Could not read the image header of backup file [%s] with qemu-img info, "
                    + "so it is not known whether it is encrypted; refusing to restore it.", backupPath));
        }
        return info.replaceAll("\\s", "").contains("\"encrypted\":true");
    }

    /**
     * qemu-img arguments that open an encrypted {@code backupPath} as the source image, with the LUKS
     * secret read from {@code keyFile}. Fails clearly when the backup is encrypted but no passphrase
     * reached the host, instead of letting qemu-img fail with an opaque "Could not open" error.
     */
    private static List<String> encryptedSourceArgs(String backupPath, File keyFile) {
        if (keyFile == null) {
            throw new CloudRuntimeException(String.format("Backup file [%s] is LUKS-encrypted but no passphrase is configured (nas.backup.encryption.passphrase).", backupPath));
        }
        return List.of("--object", "secret,id=" + LUKS_SECRET_ID + ",file=" + keyFile.getAbsolutePath(),
                "--image-opts", "driver=qcow2,file.filename=" + backupPath + ",encrypt.key-secret=" + LUKS_SECRET_ID);
    }

    private boolean checkBackupPathExists(String backupPath) {
        int exitValue = Script.runSimpleBashScriptForExitValue(String.format("ls %s", backupPath));
        return exitValue == 0;
    }

    private boolean replaceVolumeWithBackup(KVMStoragePoolManager storagePoolMgr, PrimaryDataStoreTO volumePool, String volumePath, String backupPath, int timeout, File keyFile) {
        return replaceVolumeWithBackup(storagePoolMgr, volumePool, volumePath, backupPath, timeout, false, null, keyFile);
    }

    private boolean replaceVolumeWithBackup(KVMStoragePoolManager storagePoolMgr, PrimaryDataStoreTO volumePool, String volumePath, String backupPath, int timeout, boolean createTargetVolume, Long size, File keyFile) {
        if (List.of(Storage.StoragePoolType.RBD, Storage.StoragePoolType.Linstor).contains(volumePool.getPoolType())) {
            return replaceBlockDeviceWithBackup(storagePoolMgr, volumePool, volumePath, backupPath, timeout, createTargetVolume, size, keyFile);
        }

        if (isEncryptedImage(backupPath)) {
            // A plain copy would leave the volume LUKS-encrypted and unbootable: decrypt while converting.
            List<String> cmd = new ArrayList<>(List.of("qemu-img", "convert", "-O", "qcow2"));
            cmd.addAll(encryptedSourceArgs(backupPath, keyFile));
            cmd.add(volumePath);
            return Script.executeCommandForExitValue(timeout, cmd.toArray(new String[0])) == 0;
        }

        // For NAS-backed incremental backups, the source qcow2 has a backing-file
        // reference to its parent (set by nasbackup.sh's qemu-img rebase). A plain
        // rsync would copy only the differential blocks, leaving a volume that
        // depends on a backing file the primary storage doesn't have. Flatten the
        // chain via qemu-img convert, which follows the backing-file links and
        // produces a single self-contained qcow2.
        if (hasBackingChain(backupPath)) {
            String[] qemuImgCmd = new String[] { Script.getExecutableAbsolutePath("qemu-img"), "convert", "-O", "qcow2", backupPath, volumePath };
            int flattenExit = Script.executeCommandForExitValue(qemuImgCmd);
            return flattenExit == 0;
        }

        String[] rsyncCmd = new String[] { Script.getExecutableAbsolutePath("rsync"), "-az", backupPath, volumePath };
        int exitValue = Script.executeCommandForExitValue(timeout, rsyncCmd);
        return exitValue == 0;
    }

    private boolean hasBackingChain(String qcow2Path) {
        return Script.runSimpleBashScriptForExitValue(
                String.format(QEMU_IMG_HAS_BACKING_COMMAND, qcow2Path)) == 0;
    }

    private boolean replaceBlockDeviceWithBackup(KVMStoragePoolManager storagePoolMgr, PrimaryDataStoreTO volumePool, String volumePath, String backupPath, int timeout, boolean createTargetVolume, Long size, File keyFile) {
        KVMStoragePool volumeStoragePool = storagePoolMgr.getStoragePool(volumePool.getPoolType(), volumePool.getUuid());
        QemuImg qemu;
        try {
            String volumeUuid = getVolumeUuidFromPath(volumePath, volumePool);
            KVMPhysicalDisk disk = null;
            boolean targetExists = true;
            // Let qemu-img skip the backup's zero regions (--target-is-zero) only on a volume that
            // provably reads as zeroes. An in-place restore overwrites a volume that still holds its
            // old data, and a new LINSTOR volume reads as zeroes only on thin or ZFS backed pools.
            boolean targetReadsAsZero = false;
            if (createTargetVolume) {
                if (Storage.StoragePoolType.Linstor.equals(volumePool.getPoolType())) {
                    if (size == null) {
                        throw new CloudRuntimeException("Restore volume size is required for Linstor pool when creating target volume");
                    }
                    disk = volumeStoragePool.createPhysicalDisk(volumeUuid, QemuImg.PhysicalDiskFormat.RAW, Storage.ProvisioningType.THIN, size, null);
                    targetReadsAsZero = volumeStoragePool.newVolumeReadsAsZero(volumeUuid);
                } else {
                    targetExists = false;
                }
            } else {
                if (Storage.StoragePoolType.Linstor.equals(volumePool.getPoolType())) {
                    storagePoolMgr.connectPhysicalDisk(volumePool.getPoolType(), volumePool.getUuid(), volumeUuid, null);
                } else {
                    disk = volumeStoragePool.getPhysicalDisk(volumePath);
                }
            }
            qemu = new QemuImg(timeout, targetReadsAsZero, false);
            qemu.setSkipTargetVolumeCreation(targetExists);
            if (disk != null) {
                logger.debug("Restoring volume: {}", disk.toString());
            }
        } catch (LibvirtException ex) {
            throw new CloudRuntimeException(String.format("Failed to create qemu-img command to restore %s volume with backup", volumePool.getPoolType()), ex);
        }

        QemuImgFile srcBackupFile = null;
        QemuImgFile destVolumeFile = null;
        try {
            srcBackupFile = new QemuImgFile(backupPath, QemuImg.PhysicalDiskFormat.QCOW2);
            String destVolume;
            switch(volumePool.getPoolType()) {
                case Linstor:
                    destVolume = volumePath;
                    break;
                case RBD:
                    destVolume = KVMPhysicalDisk.RBDStringBuilder(volumeStoragePool, volumePath);
                    break;
                default:
                    throw new CloudRuntimeException(String.format("Unsupported storage pool type [%s] for block device restore with backup.", volumePool.getPoolType()));
            }
            destVolumeFile = new QemuImgFile(destVolume, QemuImg.PhysicalDiskFormat.RAW);
            logger.debug("Starting convert backup  {} to volume  {}", backupPath, volumePath);
            if (isEncryptedImage(backupPath)) {
                // QemuImg cannot pass a secret object, so build the decrypting convert directly.
                List<String> cmd = new ArrayList<>(List.of("qemu-img", "convert", "-O", "raw"));
                if (!createTargetVolume) {
                    cmd.add("-n");
                }
                cmd.addAll(encryptedSourceArgs(backupPath, keyFile));
                cmd.add(destVolume);
                if (Script.executeCommandForExitValue(timeout, cmd.toArray(new String[0])) != 0) {
                    logger.error("Failed to convert encrypted backup {} to volume {}", backupPath, volumePath);
                    return false;
                }
                logger.debug("Successfully converted encrypted backup {} to volume  {}", backupPath, volumePath);
                return true;
            }
            qemu.convert(srcBackupFile, destVolumeFile);
            logger.debug("Successfully converted backup {} to volume  {}", backupPath, volumePath);
        } catch (QemuImgException | LibvirtException e) {
            String srcFilename = srcBackupFile != null ? srcBackupFile.getFileName() : null;
            String destFilename = destVolumeFile != null ? maskCephKey(destVolumeFile.getFileName()) : null;
            logger.error("Failed to convert backup {} to volume {}, the error was: {}", srcFilename, destFilename, e.getMessage());
            return false;
        }

        return true;
    }

    private boolean attachVolumeToVm(KVMStoragePoolManager storagePoolMgr, String vmName, PrimaryDataStoreTO volumePool, String volumePath) {
        String deviceToAttachDiskTo = getDeviceToAttachDisk(vmName);
        if (Storage.StoragePoolType.RBD.equals(volumePool.getPoolType())) {
            return attachRbdVolumeToVm(storagePoolMgr, vmName, volumePool, volumePath, deviceToAttachDiskTo);
        }
        List<String> virshCmd = new ArrayList<>();
        virshCmd.add(Script.getExecutableAbsolutePath("virsh"));
        virshCmd.add("attach-disk");
        virshCmd.add(vmName);
        virshCmd.add(volumePath);
        virshCmd.add(deviceToAttachDiskTo);
        virshCmd.add("--driver");
        virshCmd.add("qemu");
        if (!Storage.StoragePoolType.Linstor.equals(volumePool.getPoolType())) {
            virshCmd.add("--subdriver");
            virshCmd.add("qcow2");
        }
        virshCmd.add("--cache");
        virshCmd.add("none");
        int exitValue = Script.executeCommandForExitValue(virshCmd.toArray(new String[0]));
        return exitValue == 0;
    }

    private boolean attachRbdVolumeToVm(KVMStoragePoolManager storagePoolMgr, String vmName, PrimaryDataStoreTO volumePool, String volumePath,
            String deviceToAttachDiskTo) {
        String xmlForRbdDisk = getXmlForRbdDisk(storagePoolMgr, volumePool, volumePath, deviceToAttachDiskTo);
        logger.debug("RBD disk xml to attach: {}", xmlForRbdDisk);
        // The command is executed without a shell, so the XML cannot be piped in through a
        // here-document. Write it to a temporary file and pass virsh the path instead.
        Path xmlFile = null;
        try {
            xmlFile = Files.createTempFile("csrestore-rbd-", ".xml");
            Files.write(xmlFile, xmlForRbdDisk.getBytes(StandardCharsets.UTF_8));
            String[] virshCmd = new String[] { Script.getExecutableAbsolutePath("virsh"), "attach-device", vmName, xmlFile.toString() };
            return Script.executeCommandForExitValue(virshCmd) == 0;
        } catch (IOException e) {
            logger.error("Failed to write the RBD disk XML used to attach volume [{}] to VM [{}]", volumePath, vmName, e);
            return false;
        } finally {
            if (xmlFile != null) {
                try {
                    Files.deleteIfExists(xmlFile);
                } catch (IOException e) {
                    logger.warn("Failed to delete the temporary RBD disk XML file [{}].", xmlFile, e);
                }
            }
        }
    }

    private String getDeviceToAttachDisk(String vmName) {
        String[] domblkCmd = new String[] { Script.getExecutableAbsolutePath("virsh"), "domblklist", "--domain", vmName };
        String[] tailCmd = new String[] { Script.getExecutableAbsolutePath("tail"), "-n", "3" };
        String[] headCmd = new String[] { Script.getExecutableAbsolutePath("head"), "-n", "1" };
        // The commands are executed without a shell, so the awk program must be passed as a plain
        // argument. Keeping the quotes a shell would have stripped makes awk fail with
        // "invalid char" and produce no output.
        String[] awkCmd = new String[] { Script.getExecutableAbsolutePath("awk"), "{print $1}" };
        Pair<Integer, String> result = Script.executePipedCommands(Arrays.asList(domblkCmd, tailCmd, headCmd, awkCmd), 0);
        // executePipedCommands appends a line separator to every line it reads, so the device
        // name has to be trimmed before the last character can be incremented.
        String currentDevice = result.second() == null ? "" : result.second().trim();
        if (result.first() == null || result.first() != 0 || StringUtils.isBlank(currentDevice)) {
            throw new CloudRuntimeException(String.format("Failed to determine the device to attach the restored volume to on VM [%s].", vmName));
        }
        char lastChar = currentDevice.charAt(currentDevice.length() - 1);
        char incrementedChar = (char) (lastChar + 1);
        return currentDevice.substring(0, currentDevice.length() - 1) + incrementedChar;
    }

    private String getXmlForRbdDisk(KVMStoragePoolManager storagePoolMgr, PrimaryDataStoreTO volumePool, String volumePath, String deviceToAttachDiskTo) {
        StringBuilder diskBuilder = new StringBuilder();
        diskBuilder.append("\n<disk ");
        diskBuilder.append(" device='disk'");
        diskBuilder.append(" type='network'");
        diskBuilder.append(">\n");

        diskBuilder.append("<source ");
        diskBuilder.append(" protocol='rbd'");
        diskBuilder.append(" name='" + volumePath + "'");
        diskBuilder.append(">\n");
        for (String sourceHost : volumePool.getHost().split(",")) {
            diskBuilder.append("<host name='");
            diskBuilder.append(sourceHost.replace("[", "").replace("]", ""));
            if (volumePool.getPort() != 0) {
                diskBuilder.append("' port='");
                diskBuilder.append(volumePool.getPort());
            }
            diskBuilder.append("'/>\n");
        }
        diskBuilder.append("</source>\n");
        String authUserName = null;
        final KVMStoragePool primaryPool = storagePoolMgr.getStoragePool(volumePool.getPoolType(), volumePool.getUuid());
        if (primaryPool != null) {
            authUserName = primaryPool.getAuthUserName();
        }
        if (StringUtils.isNotBlank(authUserName)) {
            diskBuilder.append("<auth username='" + authUserName + "'>\n");
            diskBuilder.append("<secret type='ceph' uuid='" + volumePool.getUuid() + "'/>\n");
            diskBuilder.append("</auth>\n");
        }
        diskBuilder.append("<target dev='" + deviceToAttachDiskTo + "'");
        diskBuilder.append(" bus='virtio'");
        diskBuilder.append("/>\n");
        diskBuilder.append("</disk>\n");
        return diskBuilder.toString();
    }
}
