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

import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.cloud.vm.VirtualMachine;
import org.apache.cloudstack.storage.configdrive.ConfigDrive;
import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.commons.collections.MapUtils;
import org.libvirt.Connect;
import org.libvirt.LibvirtException;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.PrepareForMigrationAnswer;
import com.cloud.agent.api.PrepareForMigrationCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.DpdkTO;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.exception.InternalErrorException;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.InterfaceDef.GuestNetType;
import com.cloud.hypervisor.kvm.resource.VifDriver;
import com.cloud.hypervisor.kvm.storage.KVMStoragePoolManager;
import com.cloud.hypervisor.kvm.storage.KVMStorageProcessor;
import com.cloud.network.Networks;
import com.cloud.resource.CommandWrapper;
import com.cloud.resource.ResourceWrapper;
import com.cloud.storage.Storage;
import com.cloud.storage.Volume;
import com.cloud.utils.exception.CloudRuntimeException;

@ResourceWrapper(handles =  PrepareForMigrationCommand.class)
public final class LibvirtPrepareForMigrationCommandWrapper extends CommandWrapper<PrepareForMigrationCommand, Answer, LibvirtComputingResource> {


    @Override
    public Answer execute(final PrepareForMigrationCommand command, final LibvirtComputingResource libvirtComputingResource) {
        final VirtualMachineTO vm = command.getVirtualMachine();

        if (command.isRollback()) {
            logger.info("Handling rollback for PrepareForMigration of VM {}", vm.getName());
            return handleRollback(command, libvirtComputingResource);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Preparing host for migrating " + vm);
        }

        final NicTO[] nics = vm.getNics();

        Map<String, DpdkTO> dpdkInterfaceMapping = new HashMap<>();
        Map<String, String> nicBridgeMapping = new HashMap<>();
        Map<String, Boolean> nicVlanFilteringMapping = new HashMap<>();

        boolean skipDisconnect = false;

        final KVMStoragePoolManager storagePoolMgr = libvirtComputingResource.getStoragePoolMgr();
        try {
            final LibvirtUtilitiesHelper libvirtUtilitiesHelper = libvirtComputingResource.getLibvirtUtilitiesHelper();

            final Connect conn = libvirtUtilitiesHelper.getConnectionByVmName(vm.getName());

            for (final NicTO nic : nics) {
                VifDriver vifDriver = libvirtComputingResource.getVifDriver(nic.getType(), nic.getName());
                LibvirtVMDef.InterfaceDef interfaceDef = vifDriver.plug(nic, null, "", vm.getExtraConfig());
                libvirtComputingResource.setInterfaceDefQueueSettings(vm.getDetails(), vm.getCpus(), interfaceDef, nic.getMultiqueueNumber(), vm.getType() == VirtualMachine.Type.DomainRouter);
                if (interfaceDef != null && interfaceDef.getNetType() == GuestNetType.VHOSTUSER) {
                    DpdkTO to = new DpdkTO(interfaceDef.getDpdkOvsPath(), interfaceDef.getDpdkSourcePort(), interfaceDef.getInterfaceMode());
                    dpdkInterfaceMapping.put(nic.getMac(), to);
                    logger.debug("Configured DPDK interface for VM {}", vm.getName());
                }
                if (nic.getBroadcastType() == Networks.BroadcastDomainType.Vlan && interfaceDef != null) {
                    nicBridgeMapping.put(nic.getMac(), interfaceDef.getBrName());
                    nicVlanFilteringMapping.put(nic.getMac(), libvirtComputingResource.isBridgeVlanFilteringEnabled(interfaceDef.getBrName()));
                }
            }

            /* setup disks, e.g for iso */
            final DiskTO[] volumes = vm.getDisks();
            for (final DiskTO volume : volumes) {
                final DataTO data = volume.getData();

                if (volume.getType() == Volume.Type.ISO) {
                    if (data != null && data.getPath() != null && data.getPath().startsWith(ConfigDrive.CONFIGDRIVEDIR)) {
                        libvirtComputingResource.getVolumePath(conn, volume, vm.isConfigDriveOnHostCache());
                    } else {
                        libvirtComputingResource.getVolumePath(conn, volume);
                    }
                }

                if (data instanceof VolumeObjectTO) {
                    final VolumeObjectTO volumeObjectTO = (VolumeObjectTO)data;

                    if (volumeObjectTO.requiresEncryption()) {
                        Answer refusal = refuseIfDestinationCannotHotplugEncryptedRbd(command, vm, volume, volumeObjectTO, libvirtComputingResource);
                        if (refusal != null) {
                            return refusal;
                        }

                        String secretConsumer = volumeObjectTO.getPath();
                        if (volume.getDetails() != null && volume.getDetails().containsKey(DiskTO.SECRET_CONSUMER_DETAIL)) {
                            secretConsumer = volume.getDetails().get(DiskTO.SECRET_CONSUMER_DETAIL);
                        }
                        String secretUuid = libvirtComputingResource.createLibvirtVolumeSecret(conn, secretConsumer, volumeObjectTO.getPassphrase());
                        logger.debug(String.format("Created libvirt secret %s for disk %s", secretUuid, volumeObjectTO.getPath()));
                        volumeObjectTO.clearPassphrase();
                    } else {
                        logger.debug(String.format("disk %s has no passphrase or encryption", volumeObjectTO));
                    }
                }
            }

            skipDisconnect = true;

            if (!storagePoolMgr.connectPhysicalDisksViaVmSpec(vm, true)) {
                return new PrepareForMigrationAnswer(command, "failed to connect physical disks to host");
            }

            // Activate CLVM volumes in shared mode on destination host for live migration
            try {
                List<LibvirtVMDef.DiskDef> disks = libvirtComputingResource.getDisks(conn, vm.getName());
                LibvirtComputingResource.modifyClvmVolumesStateForMigration(
                    disks,
                    vm,
                    LibvirtComputingResource.ClvmVolumeState.SHARED
                );
            } catch (Exception e) {
                logger.warn("Failed to activate CLVM volumes in shared mode on destination for VM {}: {}",
                    vm.getName(), e.getMessage(), e);
            }

            logger.info("Successfully prepared destination host for migration of VM {}", vm.getName());
            return createPrepareForMigrationAnswer(command, dpdkInterfaceMapping, nicBridgeMapping, nicVlanFilteringMapping, libvirtComputingResource, vm);
        } catch (final LibvirtException | CloudRuntimeException | InternalErrorException | URISyntaxException e) {
            if (MapUtils.isNotEmpty(dpdkInterfaceMapping)) {
                for (DpdkTO to : dpdkInterfaceMapping.values()) {
                    removeDpdkPort(to.getPort());
                }
            }
            return new PrepareForMigrationAnswer(command, e.toString());
        } finally {
            if (!skipDisconnect) {
                storagePoolMgr.disconnectPhysicalDisksViaVmSpec(vm);
            }
        }
    }

    protected PrepareForMigrationAnswer createPrepareForMigrationAnswer(PrepareForMigrationCommand command, Map<String, DpdkTO> dpdkInterfaceMapping,
                                                                        Map<String, String> nicBridgeMapping,
                                                                        Map<String, Boolean> nicVlanFilteringMapping,
                                                                        LibvirtComputingResource libvirtComputingResource, VirtualMachineTO vm) {
        PrepareForMigrationAnswer answer = new PrepareForMigrationAnswer(command);

        if (MapUtils.isNotEmpty(dpdkInterfaceMapping)) {
            logger.debug(String.format("Setting DPDK interface for the migration of VM [%s].", vm));
            answer.setDpdkInterfaceMapping(dpdkInterfaceMapping);
        }

        if (MapUtils.isNotEmpty(nicBridgeMapping)) {
            answer.setNicBridgeMapping(nicBridgeMapping);
        }

        if (MapUtils.isNotEmpty(nicVlanFilteringMapping)) {
            answer.setNicVlanFilteringMapping(nicVlanFilteringMapping);
        }

        int newCpuShares = libvirtComputingResource.calculateCpuShares(vm);
        logger.debug(String.format("Setting CPU shares to [%s] for the migration of VM [%s].", newCpuShares, vm));
        answer.setNewVmCpuShares(newCpuShares);

        return answer;
    }

    /**
     * Refuses the migration if {@code volumeObjectTO} is encrypted, lands on RBD, and this (destination) host's
     * libvirt is too old to hot-plug an encrypted RBD volume (checked before its libvirt secret is even created).
     * Prefers {@link DiskTO#MIGRATION_DEST_POOL_TYPE} over the volume's own pool, which still reports its source
     * pool here if it is migrating to a new one.
     *
     * @return a failed {@link PrepareForMigrationAnswer}, or {@code null} if the migration may proceed.
     */
    protected Answer refuseIfDestinationCannotHotplugEncryptedRbd(PrepareForMigrationCommand command, VirtualMachineTO vm, DiskTO volume,
            VolumeObjectTO volumeObjectTO, LibvirtComputingResource libvirtComputingResource) {
        String destPoolTypeDetail = volume.getDetails() != null ? volume.getDetails().get(DiskTO.MIGRATION_DEST_POOL_TYPE) : null;
        Storage.StoragePoolType destPoolType = destPoolTypeDetail != null ? Storage.StoragePoolType.valueOf(destPoolTypeDetail)
                : volumeObjectTO.getDataStore() instanceof PrimaryDataStoreTO ? ((PrimaryDataStoreTO) volumeObjectTO.getDataStore()).getPoolType() : null;
        if (!Storage.StoragePoolType.RBD.equals(destPoolType)
                || libvirtComputingResource.getHypervisorLibvirtVersion() >= KVMStorageProcessor.MIN_LIBVIRT_VERSION_FOR_RBD_ENCRYPTED_HOTPLUG) {
            return null;
        }
        return new PrepareForMigrationAnswer(command, String.format("Libvirt version %s required on this host to migrate Instance %s into an"
                        + " encrypted RBD volume, but version %s detected. Stop the Instance to migrate it, or upgrade libvirt on this host.",
                LibvirtComputingResource.prettyVersion(KVMStorageProcessor.MIN_LIBVIRT_VERSION_FOR_RBD_ENCRYPTED_HOTPLUG), vm.getName(),
                LibvirtComputingResource.prettyVersion(libvirtComputingResource.getHypervisorLibvirtVersion())));
    }

    private Answer handleRollback(PrepareForMigrationCommand command, LibvirtComputingResource libvirtComputingResource) {
        KVMStoragePoolManager storagePoolMgr = libvirtComputingResource.getStoragePoolMgr();
        VirtualMachineTO vmTO = command.getVirtualMachine();

        logger.info("Rolling back PrepareForMigration for VM {}: disconnecting physical disks", vmTO.getName());
        if (!storagePoolMgr.disconnectPhysicalDisksViaVmSpec(vmTO)) {
            return new PrepareForMigrationAnswer(command, "failed to disconnect physical disks from host");
        }

        return new PrepareForMigrationAnswer(command);
    }
}
