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

import java.io.File;
import java.util.List;
import java.util.Map;

import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef;
import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;
import org.joda.time.Duration;

import com.cloud.agent.api.to.HostTO;
import com.cloud.hypervisor.kvm.resource.KVMHABase.HAStoragePool;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;

public interface KVMStoragePool {

    long HeartBeatUpdateTimeoutInMs = AgentPropertiesFileHandler.getPropertyValue(AgentProperties.HEARTBEAT_UPDATE_TIMEOUT);
    long HeartBeatUpdateFreqInMs = AgentPropertiesFileHandler.getPropertyValue(AgentProperties.KVM_HEARTBEAT_UPDATE_FREQUENCY);
    long HeartBeatCheckerTimeoutInMs = AgentPropertiesFileHandler.getPropertyValue(AgentProperties.KVM_HEARTBEAT_CHECKER_TIMEOUT);

    default KVMPhysicalDisk createPhysicalDisk(String volumeUuid, PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, Long usableSize, byte[] passphrase) {
        return createPhysicalDisk(volumeUuid, format, provisioningType, size, passphrase);
    }

    KVMPhysicalDisk createPhysicalDisk(String volumeUuid, PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, byte[] passphrase);

    KVMPhysicalDisk createPhysicalDisk(String volumeUuid, Storage.ProvisioningType provisioningType, long size, byte[] passphrase);

    boolean connectPhysicalDisk(String volumeUuid, Map<String, String> details);

    KVMPhysicalDisk getPhysicalDisk(String volumeUuid);

    boolean disconnectPhysicalDisk(String volumeUuid);

    boolean deletePhysicalDisk(String volumeUuid, Storage.ImageFormat format);

    List<KVMPhysicalDisk> listPhysicalDisks();

    String getUuid();

    long getCapacity();

    long getUsed();

    default Long getCapacityIops() {
        return null;
    }

    default Long getUsedIops() {
        return null;
    }

    long getAvailable();

    boolean refresh();

    boolean isExternalSnapshot();

    String getLocalPath();

    String getSourceHost();

    String getSourceDir();

    int getSourcePort();

    String getAuthUserName();

    String getAuthSecret();

    StoragePoolType getType();

    boolean delete();

    PhysicalDiskFormat getDefaultFormat();

    boolean createFolder(String path);

    boolean supportsConfigDriveIso();

    Map<String, String> getDetails();

    default String getLocalPathFor(String relativePath) {
        return String.format("%s%s%s", getLocalPath(), File.separator, relativePath);
    }

    boolean isPoolSupportHA();

    String getHearthBeatPath();

    String createHeartBeatCommand(HAStoragePool primaryStoragePool, String hostPrivateIp, boolean hostValidation);

    String getStorageNodeId();

    Boolean hasHeartBeat(HAStoragePool pool, HostTO host);

    Boolean hasVmActivity(HAStoragePool pool, HostTO host, Duration activityScriptTimeout, String volumeUUIDListString, String vmActivityCheckPath, long duration);

    default LibvirtVMDef.DiskDef.BlockIOSize getSupportedLogicalBlockSize() {
        return null;
    }

    default LibvirtVMDef.DiskDef.BlockIOSize getSupportedPhysicalBlockSize() {
        return null;
    }

    default void customizeLibvirtDiskDef(LibvirtVMDef.DiskDef disk) {
    }

    /**
     * Whether the volume {@code volumeUuid}, freshly created in this pool, already reads as zeroes,
     * so a copy onto it may skip zero regions (qemu-img --target-is-zero). Says nothing about a
     * volume that has been written to: that still holds its old data.
     */
    default boolean newVolumeReadsAsZero(String volumeUuid) {
        return false;
    }

    /**
     * Creates the scratch space for a pull-mode backup of the running VM {@code vmName} on this host: one
     * block device per entry of {@code sizes}, at least that many bytes large. libvirt formats each device
     * as the copy-before-write target of one disk, keeping the guest data the backup has not read yet.
     *
     * @return the name to pass to {@link #deleteBackupScratch(String)} and the device paths, in the order
     *         of {@code sizes}
     */
    default Pair<String, List<String>> createBackupScratch(String vmName, List<Long> sizes) {
        throw new CloudRuntimeException(String.format("Storage pool %s of type %s cannot provide backup scratch space",
                getUuid(), getType()));
    }

    /**
     * Removes scratch space created by {@link #createBackupScratch(String, List)}. Only valid once the
     * backup job has ended and libvirt has released the devices.
     */
    default void deleteBackupScratch(String name) {
        throw new CloudRuntimeException(String.format("Storage pool %s of type %s cannot provide backup scratch space",
                getUuid(), getType()));
    }

    /**
     * Prepares a snapshot of volumes for a backup of them, see {@link KVMBackupSnapshot}. Nothing is taken or
     * created yet.
     *
     * @param volumes the volumes with their storage pools, named like for
     *                {@link KVMStoragePoolManager#connectPhysicalDisk}
     * @return null if the storage cannot take such a snapshot of all these volumes
     */
    default KVMBackupSnapshot prepareBackupSnapshot(List<Pair<KVMStoragePool, String>> volumes) {
        return null;
    }
}
