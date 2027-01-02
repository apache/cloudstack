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
package com.cloud.hypervisor.kvm.resource.wrapper;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.FreezeThawVMCommand;
import com.cloud.agent.api.VMSnapshotTO;
import com.cloud.agent.api.storage.CreateDiskOnlyVmSnapshotAnswer;
import com.cloud.agent.api.storage.CreateDiskOnlyVmSnapshotCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef;
import com.cloud.hypervisor.kvm.storage.clvm.ClvmBackingChain;
import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import com.cloud.utils.Pair;
import com.cloud.vm.VirtualMachine;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.utils.qemu.QemuCommand;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.commons.lang3.StringUtils;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.cloud.storage.Volume;

@ResourceWrapper(handles = CreateDiskOnlyVmSnapshotCommand.class)
public class LibvirtCreateDiskOnlyVMSnapshotCommandWrapper extends CommandWrapper<CreateDiskOnlyVmSnapshotCommand, Answer, LibvirtComputingResource> {
    protected static final String NVRAM_SNAPSHOT_DIR = ".cloudstack-vm-snapshot-nvram";
    protected static final String MEMORY_SNAPSHOT_DIR = ".cloudstack-vm-snapshot-memory";
    private static final long MEMORY_SNAPSHOT_OVERHEAD_BYTES = 128L * 1024 * 1024;

    private static final String SNAPSHOT_XML = "<domainsnapshot>\n" +
            "<name>%s</name>\n" +
            "<memory snapshot='no'/>\n" +
            "<disks> \n" +
            "%s" +
            "</disks> \n" +
            "</domainsnapshot>";

    private static final String TAG_DISK_SNAPSHOT = "<disk name='%s' snapshot='external'>\n" +
            "<source file='%s'/>\n" +
            "</disk>\n";

    @Override
    public Answer execute(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) {
        VirtualMachine.State state = cmd.getVmState();

        if (VirtualMachine.State.Running.equals(state)) {
            return takeDiskOnlyVmSnapshotOfRunningVm(cmd, resource);
        }

        return takeDiskOnlyVmSnapshotOfStoppedVm(cmd, resource);
    }

    protected Answer takeDiskOnlyVmSnapshotOfRunningVm(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) {
        String vmName = cmd.getVmName();
        logger.info("Taking disk-only VM snapshot of running VM [{}].", vmName);

        Domain dm = null;
        String nvramSnapshotPath = null;
        String memorySnapshotPath = null;
        boolean suspendedByThisWrapper = false;
        boolean filesystemsFrozenByThisWrapper = false;
        CreateDiskOnlyVmSnapshotAnswer answer = null;
        String postSnapshotCleanupIssue = null;
        Map<String, KVMStoragePool> blockDeltaVolumesAndPools = new HashMap<>();
        try {
            LibvirtUtilitiesHelper libvirtUtilitiesHelper = resource.getLibvirtUtilitiesHelper();
            Connect conn = libvirtUtilitiesHelper.getConnection();
            List<VolumeObjectTO> volumeObjectTOS = cmd.getVolumeTOs();
            List<LibvirtVMDef.DiskDef> disks = resource.getDisks(conn, vmName);

            dm = resource.getDomain(conn, vmName);

            if (dm == null) {
                answer = new CreateDiskOnlyVmSnapshotAnswer(cmd, false,
                        String.format("Creation of disk-only VM Snapshot failed as we could not find the VM [%s].", vmName), null, null);
                return answer;
            }

            VMSnapshotTO target = cmd.getTarget();
            blockDeltaVolumesAndPools = createBlockDeltas(cmd, resource, disks);
            String memoryDevicePath = null;
            if (cmd.isSnapshotMemory()) {
                memorySnapshotPath = getMemorySnapshotRelativePath(target.getId());
                memoryDevicePath = resource.getStoragePoolMgr().createVmSnapshotMemoryFile(getRootVolumePool(cmd, resource), memorySnapshotPath, getMemorySnapshotSize(dm));
            }
            Pair<String, Map<String, Long>> snapshotXmlAndVolumeToNewPathMap = resource.createSnapshotXmlAndNewVolumePathMap(cmd.getVolumeTosAndNewPaths(), disks,
                    target.getSnapshotName(), memoryDevicePath);
            if (shouldFreezeVmFilesystemsForSnapshot(cmd)) {
                // The guest-agent freeze flushes guest filesystems; suspend below prevents concurrent UEFI NVRAM writes.
                freezeVmFilesystems(dm, vmName);
                filesystemsFrozenByThisWrapper = true;
                verifyVmFilesystemsFrozen(dm, vmName);
            }
            if (shouldSuspendVmForSnapshot(cmd)) {
                suspendedByThisWrapper = suspendVmIfNeeded(dm);
            }
            nvramSnapshotPath = backupNvramIfNeeded(cmd, resource);

            dm.snapshotCreateXML(snapshotXmlAndVolumeToNewPathMap.first(),
                    getFlagsToUseForRunningVmSnapshotCreation(target, filesystemsFrozenByThisWrapper, !blockDeltaVolumesAndPools.isEmpty(), cmd.isSnapshotMemory()));
            if (cmd.isSnapshotMemory()) {
                resource.getStoragePoolMgr().releaseVmSnapshotMemoryFile(getRootVolumePool(cmd, resource), memorySnapshotPath);
            }

            postSnapshotCleanupIssue = recoverVmAfterSnapshot(dm, vmName, suspendedByThisWrapper, filesystemsFrozenByThisWrapper, postSnapshotCleanupIssue);
            filesystemsFrozenByThisWrapper = false;
            suspendedByThisWrapper = false;

            answer = new CreateDiskOnlyVmSnapshotAnswer(cmd, true, null, snapshotXmlAndVolumeToNewPathMap.second(), nvramSnapshotPath, memorySnapshotPath);
        } catch (LibvirtException | IOException | QemuImgException e) {
            String errorMsg = String.format("Creation of disk-only VM snapshot for VM [%s] failed due to %s.", vmName, e.getMessage());
            logger.error(errorMsg, e);
            cleanupNvramSnapshotIfNeeded(cmd, resource, nvramSnapshotPath);
            cleanupMemorySnapshotIfNeeded(cmd, resource, memorySnapshotPath);
            deleteBlockDeltas(cmd, resource, blockDeltaVolumesAndPools);
            if (StringUtils.contains(e.getMessage(), "QEMU guest agent is not connected")) {
                errorMsg = "QEMU guest agent is not connected. If the VM has been recently started, it might connect soon. Otherwise the VM does not have the" +
                        " guest agent installed; thus the QuiesceVM parameter is not supported.";
                answer = new CreateDiskOnlyVmSnapshotAnswer(cmd, false, errorMsg, null, null);
            } else {
                answer = new CreateDiskOnlyVmSnapshotAnswer(cmd, false, e.getMessage(), null, null);
            }
        } finally {
            if (dm != null) {
                postSnapshotCleanupIssue = recoverVmAfterSnapshot(dm, vmName, suspendedByThisWrapper, filesystemsFrozenByThisWrapper, postSnapshotCleanupIssue);
                try {
                    dm.free();
                } catch (LibvirtException l) {
                    logger.trace("Ignoring libvirt error.", l);
                }
            }
        }

        if (answer != null && StringUtils.isNotBlank(postSnapshotCleanupIssue)) {
            answer = new CreateDiskOnlyVmSnapshotAnswer(cmd, answer.getResult(),
                    appendSnapshotOperationIssue(answer.getDetails(), postSnapshotCleanupIssue), answer.getMapVolumeToSnapshotSize(), answer.getNvramSnapshotPath(),
                    answer.getMemorySnapshotPath());
        }
        return answer;
    }

    protected Answer takeDiskOnlyVmSnapshotOfStoppedVm(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) {
        String vmName = cmd.getVmName();
        logger.info("Taking disk-only VM snapshot of stopped VM [{}].", vmName);

        Map<String, Long> mapVolumeToSnapshotSize = new HashMap<>();
        String nvramSnapshotPath = null;

        List<VolumeObjectTO> volumeObjectTos = cmd.getVolumeTOs();
        KVMStoragePoolManager storagePoolMgr = resource.getStoragePoolMgr();
        try {
            nvramSnapshotPath = backupNvramIfNeeded(cmd, resource);
            for (Pair<VolumeObjectTO, String> volumeObjectTOAndNewPath : cmd.getVolumeTosAndNewPaths()) {
                VolumeObjectTO volumeObjectTO = volumeObjectTOAndNewPath.first();
                PrimaryDataStoreTO primaryDataStoreTO = (PrimaryDataStoreTO) volumeObjectTO.getDataStore();
                KVMStoragePool kvmStoragePool = storagePoolMgr.getStoragePool(primaryDataStoreTO.getPoolType(), primaryDataStoreTO.getUuid());

                String currentDeltaFullPath = kvmStoragePool.getLocalPathFor(volumeObjectTO.getPath());

                logger.debug("Creating new delta for volume [{}] as part of the disk-only VM snapshot process for VM [{}].", volumeObjectTO.getUuid(), vmName);
                storagePoolMgr.createVmSnapshotDelta(kvmStoragePool, volumeObjectTOAndNewPath.second(), currentDeltaFullPath);

                mapVolumeToSnapshotSize.put(volumeObjectTO.getUuid(), getFileSize(currentDeltaFullPath));
            }
        } catch (LibvirtException | QemuImgException | IOException | RuntimeException e) {
            logger.error("Exception while creating disk-only VM snapshot for VM [{}]. Deleting leftover deltas.", vmName, e);
            for (Pair<VolumeObjectTO, String> volumeObjectTOAndNewPath : cmd.getVolumeTosAndNewPaths()) {
                VolumeObjectTO volumeObjectTO = volumeObjectTOAndNewPath.first();
                PrimaryDataStoreTO primaryDataStoreTO = (PrimaryDataStoreTO) volumeObjectTO.getDataStore();
                KVMStoragePool kvmStoragePool = storagePoolMgr.getStoragePool(primaryDataStoreTO.getPoolType(), primaryDataStoreTO.getUuid());

                try {
                    storagePoolMgr.deleteVmSnapshotDelta(kvmStoragePool, volumeObjectTOAndNewPath.second());
                } catch (IOException | RuntimeException ex) {
                    logger.warn("Tried to delete leftover snapshot at [{}] failed.", volumeObjectTOAndNewPath.second(), ex);
                }
            }
            cleanupNvramSnapshotIfNeeded(cmd, resource, nvramSnapshotPath);
            return new Answer(cmd, e);
        }

        return new CreateDiskOnlyVmSnapshotAnswer(cmd, true, null, mapVolumeToSnapshotSize, nvramSnapshotPath);
    }

    /** Libvirt reuses existing files for all disks or none, so one block disk means pre-creating every delta. */
    protected Map<String, KVMStoragePool> createBlockDeltas(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, List<LibvirtVMDef.DiskDef> disks)
            throws QemuImgException, LibvirtException {
        Map<String, KVMStoragePool> created = new HashMap<>();
        KVMStoragePoolManager storagePoolMgr = resource.getStoragePoolMgr();
        if (!usesBlockDeltas(cmd, storagePoolMgr)) {
            return created;
        }
        try {
            for (Pair<VolumeObjectTO, String> volumeAndNewPath : cmd.getVolumeTosAndNewPaths()) {
                PrimaryDataStoreTO dataStore = (PrimaryDataStoreTO) volumeAndNewPath.first().getDataStore();
                KVMStoragePool pool = storagePoolMgr.getStoragePool(dataStore.getPoolType(), dataStore.getUuid());
                String backingPath = resource.getDiskWithPathOfVolumeObjectTO(disks, volumeAndNewPath.first()).getDiskPath();
                storagePoolMgr.createVmSnapshotDelta(pool, volumeAndNewPath.second(), backingPath);
                created.put(volumeAndNewPath.second(), pool);
            }
        } catch (QemuImgException | LibvirtException | RuntimeException e) {
            deleteBlockDeltas(cmd, resource, created);
            throw e;
        }
        return created;
    }

    protected boolean usesBlockDeltas(CreateDiskOnlyVmSnapshotCommand cmd, KVMStoragePoolManager storagePoolMgr) {
        return cmd.getVolumeTOs().stream()
                .map(volume -> (PrimaryDataStoreTO) volume.getDataStore())
                .anyMatch(store -> storagePoolMgr.usesBlockVmSnapshotDeltas(storagePoolMgr.getStoragePool(store.getPoolType(), store.getUuid())));
    }

    protected void deleteBlockDeltas(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, Map<String, KVMStoragePool> deltasAndPools) {
        for (Map.Entry<String, KVMStoragePool> deltaAndPool : deltasAndPools.entrySet()) {
            try {
                resource.getStoragePoolMgr().deleteVmSnapshotDelta(deltaAndPool.getValue(), deltaAndPool.getKey());
            } catch (IOException | RuntimeException e) {
                logger.warn("Failed to delete leftover delta [{}] of VM [{}].", deltaAndPool.getKey(), cmd.getVmName(), e);
            }
        }
    }

    protected int getFlagsToUseForRunningVmSnapshotCreation(VMSnapshotTO target, boolean filesystemsFrozenByThisWrapper, boolean reuseExternal, boolean snapshotMemory) {
        int flags = target.getQuiescevm() && !filesystemsFrozenByThisWrapper && !snapshotMemory ? Domain.SnapshotCreateFlags.QUIESCE : 0;
        flags += reuseExternal ? Domain.SnapshotCreateFlags.REUSE_EXT : 0;
        flags += snapshotMemory ? 0 : Domain.SnapshotCreateFlags.DISK_ONLY;
        flags += Domain.SnapshotCreateFlags.ATOMIC +
                Domain.SnapshotCreateFlags.NO_METADATA;
        return flags;
    }

    protected long getFileSize(String path) {
        return ClvmBackingChain.getFileSize(path);
    }

    protected String backupNvramIfNeeded(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) throws IOException, LibvirtException {
        if (!cmd.isUefiEnabled()) {
            return null;
        }

        String activeNvramPath = resource.getUefiNvramPath(cmd.getVmUuid());
        if (StringUtils.isBlank(activeNvramPath) || !Files.exists(Path.of(activeNvramPath))) {
            throw new IOException(String.format("Unable to find the active UEFI NVRAM file for VM [%s].", cmd.getVmName()));
        }

        String nvramSnapshotPath = getNvramSnapshotRelativePath(cmd.getTarget().getId());
        resource.getStoragePoolMgr().saveVmSnapshotSidecar(getRootVolumePool(cmd, resource), nvramSnapshotPath, Path.of(activeNvramPath));
        return nvramSnapshotPath;
    }

    protected void cleanupNvramSnapshotIfNeeded(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, String nvramSnapshotPath) {
        if (StringUtils.isBlank(nvramSnapshotPath)) {
            return;
        }

        try {
            resource.getStoragePoolMgr().deleteVmSnapshotSidecar(getRootVolumePool(cmd, resource), nvramSnapshotPath);
        } catch (Exception e) {
            logger.warn("Failed to clean up temporary NVRAM snapshot [{}] for VM [{}].", nvramSnapshotPath, cmd.getVmName(), e);
        }
    }

    protected void cleanupMemorySnapshotIfNeeded(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource, String memorySnapshotPath) {
        if (StringUtils.isBlank(memorySnapshotPath)) {
            return;
        }

        try {
            resource.getStoragePoolMgr().deleteVmSnapshotSidecar(getRootVolumePool(cmd, resource), memorySnapshotPath);
        } catch (Exception e) {
            logger.warn("Failed to clean up temporary memory snapshot [{}] for VM [{}].", memorySnapshotPath, cmd.getVmName(), e);
        }
    }

    protected KVMStoragePool getRootVolumePool(CreateDiskOnlyVmSnapshotCommand cmd, LibvirtComputingResource resource) {
        PrimaryDataStoreTO primaryDataStoreTO = (PrimaryDataStoreTO) getRootVolume(cmd.getVolumeTOs()).getDataStore();
        return resource.getStoragePoolMgr().getStoragePool(primaryDataStoreTO.getPoolType(), primaryDataStoreTO.getUuid());
    }

    protected long getMemorySnapshotSize(Domain dm) throws LibvirtException {
        return dm.getInfo().maxMem * 1024 + MEMORY_SNAPSHOT_OVERHEAD_BYTES;
    }

    protected String getMemorySnapshotRelativePath(Long vmSnapshotId) {
        return String.format("%s/%s.img", MEMORY_SNAPSHOT_DIR, vmSnapshotId);
    }

    protected String getNvramSnapshotRelativePath(Long vmSnapshotId) {
        return String.format("%s/%s.fd", NVRAM_SNAPSHOT_DIR, vmSnapshotId);
    }

    protected VolumeObjectTO getRootVolume(List<VolumeObjectTO> volumeObjectTos) {
        return volumeObjectTos.stream()
                .filter(volumeObjectTO -> Volume.Type.ROOT.equals(volumeObjectTO.getVolumeType()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unable to locate the root volume while handling the VM snapshot."));
    }

    protected boolean shouldSuspendVmForSnapshot(CreateDiskOnlyVmSnapshotCommand cmd) {
        return cmd.isUefiEnabled() && !cmd.isSnapshotMemory();
    }

    protected boolean shouldFreezeVmFilesystemsForSnapshot(CreateDiskOnlyVmSnapshotCommand cmd) {
        return cmd.isUefiEnabled() && cmd.getTarget().getQuiescevm() && !cmd.isSnapshotMemory();
    }

    protected boolean suspendVmIfNeeded(Domain domain) throws LibvirtException {
        if (domain.getInfo().state == org.libvirt.DomainInfo.DomainState.VIR_DOMAIN_PAUSED) {
            return false;
        }

        domain.suspend();
        return true;
    }

    protected void freezeVmFilesystems(Domain domain, String vmName) throws LibvirtException, IOException {
        String result = getResultOfQemuCommand(FreezeThawVMCommand.FREEZE, domain);
        if (isQemuAgentErrorResponse(result)) {
            throw new IOException(String.format("Failed to freeze VM [%s] filesystems before taking the disk-only VM snapshot. Result: %s", vmName, result));
        }
    }

    protected void verifyVmFilesystemsFrozen(Domain domain, String vmName) throws LibvirtException, IOException {
        String status = getResultOfQemuCommand(FreezeThawVMCommand.STATUS, domain);
        if (StringUtils.isBlank(status)) {
            throw new IOException(String.format("Failed to verify VM [%s] filesystem freeze state before taking the disk-only VM snapshot. Result: %s", vmName, status));
        }

        JsonObject statusObject;
        try {
            JsonElement statusElement = new JsonParser().parse(status);
            if (!statusElement.isJsonObject()) {
                throw new IOException(String.format("Failed to verify VM [%s] filesystem freeze state before taking the disk-only VM snapshot. Result: %s", vmName, status));
            }
            statusObject = statusElement.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException(String.format("Failed to verify VM [%s] filesystem freeze state before taking the disk-only VM snapshot. Result: %s", vmName, status), e);
        }

        if (statusObject.has("error")) {
            throw new IOException(String.format("Failed to verify VM [%s] filesystem freeze state before taking the disk-only VM snapshot. Result: %s", vmName, status));
        }

        JsonElement returnElement = statusObject.get("return");
        if (returnElement == null || !returnElement.isJsonPrimitive() || !returnElement.getAsJsonPrimitive().isString()) {
            throw new IOException(String.format("Failed to verify VM [%s] filesystem freeze state before taking the disk-only VM snapshot. Result: %s", vmName, status));
        }

        String statusResult = returnElement.getAsString();
        if (!FreezeThawVMCommand.FREEZE.equals(statusResult)) {
            throw new IOException(String.format("Failed to freeze VM [%s] filesystems before taking the disk-only VM snapshot. Status: %s", vmName, statusResult));
        }
    }

    protected boolean thawVmFilesystemsIfNeeded(Domain domain, String vmName, boolean filesystemsFrozenByThisWrapper) {
        if (!filesystemsFrozenByThisWrapper) {
            return true;
        }
        return thawVmFilesystemsIfNeeded(domain, vmName);
    }

    protected boolean thawVmFilesystemsIfNeeded(Domain domain, String vmName) {
        try {
            String result = getResultOfQemuCommand(FreezeThawVMCommand.THAW, domain);
            if (isQemuAgentErrorResponse(result)) {
                logger.warn("Failed to thaw VM [{}] filesystems after taking the disk-only VM snapshot. Result: {}", vmName, result);
                return false;
            }
            return true;
        } catch (LibvirtException e) {
            logger.warn("Failed to thaw VM [{}] filesystems after taking the disk-only VM snapshot.", vmName, e);
            return false;
        }
    }

    protected boolean isQemuAgentErrorResponse(String result) {
        if (StringUtils.isBlank(result) || result.startsWith("error")) {
            return true;
        }

        try {
            JsonElement resultElement = new JsonParser().parse(result);
            return resultElement.isJsonObject() && resultElement.getAsJsonObject().has("error");
        } catch (RuntimeException e) {
            return false;
        }
    }

    protected String getResultOfQemuCommand(String cmd, Domain domain) throws LibvirtException {
        if (cmd.equals(FreezeThawVMCommand.FREEZE)) {
            return domain.qemuAgentCommand(QemuCommand.buildQemuCommand(QemuCommand.AGENT_FREEZE, null), 10, 0);
        } else if (cmd.equals(FreezeThawVMCommand.THAW)) {
            return domain.qemuAgentCommand(QemuCommand.buildQemuCommand(QemuCommand.AGENT_THAW, null), 10, 0);
        } else if (cmd.equals(FreezeThawVMCommand.STATUS)) {
            return domain.qemuAgentCommand(QemuCommand.buildQemuCommand(QemuCommand.AGENT_FREEZE_STATUS, null), 10, 0);
        }
        return null;
    }

    protected boolean resumeVmIfNeeded(Domain domain, String vmName, boolean suspendedByThisWrapper) {
        if (!suspendedByThisWrapper) {
            return true;
        }
        return resumeVmIfNeeded(domain, vmName);
    }

    protected boolean resumeVmIfNeeded(Domain domain, String vmName) {
        try {
            if (domain.getInfo().state == org.libvirt.DomainInfo.DomainState.VIR_DOMAIN_PAUSED) {
                domain.resume();
            }
            return true;
        } catch (LibvirtException e) {
            logger.warn("Failed to resume VM [{}] after taking the disk-only VM snapshot.", vmName, e);
            return false;
        }
    }

    protected String recoverVmAfterSnapshot(Domain domain, String vmName, boolean suspendedByThisWrapper, boolean filesystemsFrozenByThisWrapper, String currentIssue) {
        if (suspendedByThisWrapper && !resumeVmIfNeeded(domain, vmName)) {
            currentIssue = appendSnapshotOperationIssue(currentIssue,
                    String.format("VM [%s] could not be resumed after taking the disk-only snapshot. Guest may still be paused.", vmName));
        }
        if (filesystemsFrozenByThisWrapper && !thawVmFilesystemsIfNeeded(domain, vmName)) {
            currentIssue = appendSnapshotOperationIssue(currentIssue,
                    String.format("VM [%s] filesystems could not be thawed after taking the disk-only snapshot. Guest may still be frozen.", vmName));
        }
        return currentIssue;
    }

    protected String appendSnapshotOperationIssue(String currentIssue, String newIssue) {
        if (StringUtils.isBlank(newIssue)) {
            return currentIssue;
        }
        if (StringUtils.isBlank(currentIssue)) {
            return newIssue;
        }
        return currentIssue + " " + newIssue;
    }
}
