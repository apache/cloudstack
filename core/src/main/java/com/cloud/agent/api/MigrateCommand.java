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

package com.cloud.agent.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.cloud.agent.api.to.DpdkTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.storage.Storage;
import com.cloud.storage.StoragePoolInformation;

public class MigrateCommand extends Command {
    private String vmName;
    private String destinationIp;
    private String migrateIp;
    private Map<String, MigrateDiskInfo> migrateStorage;
    private boolean migrateStorageManaged;
    private boolean migrateNonSharedInc;
    private boolean autoConvergence;
    private String migrationEncryptionPolicy;
    private String hostGuid;
    private boolean windows;
    private VirtualMachineTO virtualMachine;
    private boolean executeInSequence = false;
    private List<MigrateDiskInfo> migrateDiskInfoList = new ArrayList<>();
    private Map<String, DpdkTO> dpdkInterfaceMapping = new HashMap<>();

    private int newVmCpuShares;
    private boolean clvmCrossPoolMigration;

    Map<String, Boolean> vlanToPersistenceMap = new HashMap<>();

    // null means unknown capability, not false
    private Boolean destVlanFilteringEnabled;
    private Boolean destVlanTrunkXmlSupported;
    private Map<String, String> nicBridgeMapping = new HashMap<>();

    public Map<String, DpdkTO> getDpdkInterfaceMapping() {
        return dpdkInterfaceMapping;
    }

    public void setDpdkInterfaceMapping(Map<String, DpdkTO> dpdkInterfaceMapping) {
        this.dpdkInterfaceMapping = dpdkInterfaceMapping;
    }

    public Map<String, Boolean> getVlanToPersistenceMap() {
        return vlanToPersistenceMap;
    }

    public void setVlanToPersistenceMap(Map<String, Boolean> vlanToPersistenceMap) {
        this.vlanToPersistenceMap = vlanToPersistenceMap;
    }

    protected MigrateCommand() {
    }

    public MigrateCommand(String vmName, String destinationIp, boolean windows, VirtualMachineTO virtualMachine, boolean executeInSequence) {
        this.vmName = vmName;
        this.destinationIp = destinationIp;
        this.windows = windows;
        this.virtualMachine = virtualMachine;
        this.executeInSequence = executeInSequence;
    }

    public void setMigrateStorage(Map<String, MigrateDiskInfo> migrateStorage) {
        this.migrateStorage = migrateStorage;
    }

    public Map<String, MigrateDiskInfo> getMigrateStorage() {
        return migrateStorage != null ? new HashMap<>(migrateStorage) : new HashMap<String, MigrateDiskInfo>();
    }

    public boolean isMigrateStorageManaged() {
        return migrateStorageManaged;
    }

    public void setMigrateStorageManaged(boolean migrateStorageManaged) {
        this.migrateStorageManaged = migrateStorageManaged;
    }

    public boolean isMigrateNonSharedInc() {
        return migrateNonSharedInc;
    }

    public void setMigrateNonSharedInc(boolean migrateNonSharedInc) {
        this.migrateNonSharedInc = migrateNonSharedInc;
    }

    public String getMigrationEncryptionPolicy() {
        return migrationEncryptionPolicy;
    }

    public void setMigrationEncryptionPolicy(String migrationEncryptionPolicy) {
        this.migrationEncryptionPolicy = migrationEncryptionPolicy;
    }

    public void setAutoConvergence(boolean autoConvergence) {
        this.autoConvergence = autoConvergence;
    }

    public boolean isAutoConvergence() {
        return autoConvergence;
    }

    public boolean isWindows() {
        return windows;
    }

    public VirtualMachineTO getVirtualMachine() {
        return virtualMachine;
    }

    public String getDestinationIp() {
        return destinationIp;
    }

    public void setMigrateIp(String migrateIp) {
        this.migrateIp = migrateIp;
    }

    public String getMigrateIp() {
        return migrateIp;
    }

    public String getVmName() {
        return vmName;
    }

    public void setHostGuid(String guid) {
        this.hostGuid = guid;
    }

    public String getHostGuid() {
        return this.hostGuid;
    }

    @Override
    public boolean executeInSequence() {
        return executeInSequence;
    }

    public List<MigrateDiskInfo> getMigrateDiskInfoList() {
        return migrateDiskInfoList;
    }

    public void setMigrateDiskInfoList(List<MigrateDiskInfo> migrateDiskInfoList) {
        this.migrateDiskInfoList = migrateDiskInfoList;
    }

    public int getNewVmCpuShares() {
        return newVmCpuShares;
    }

    public void setNewVmCpuShares(int newVmCpuShares) {
        this.newVmCpuShares = newVmCpuShares;
    }

    public boolean isClvmCrossPoolMigration() {
        return clvmCrossPoolMigration;
    }

    public void setClvmCrossPoolMigration(boolean clvmCrossPoolMigration) {
        this.clvmCrossPoolMigration = clvmCrossPoolMigration;
    }

    public Boolean getDestVlanFilteringEnabled() {
        return destVlanFilteringEnabled;
    }

    public void setDestVlanFilteringEnabled(Boolean destVlanFilteringEnabled) {
        this.destVlanFilteringEnabled = destVlanFilteringEnabled;
    }

    public Boolean getDestVlanTrunkXmlSupported() {
        return destVlanTrunkXmlSupported;
    }

    public void setDestVlanTrunkXmlSupported(Boolean destVlanTrunkXmlSupported) {
        this.destVlanTrunkXmlSupported = destVlanTrunkXmlSupported;
    }

    public Map<String, String> getNicBridgeMapping() {
        return nicBridgeMapping;
    }

    public void setNicBridgeMapping(Map<String, String> nicBridgeMapping) {
        this.nicBridgeMapping = nicBridgeMapping;
    }

    public static class MigrateDiskInfo {
        public enum DiskType {
            FILE, BLOCK, NETWORK;

            @Override
            public String toString() {
                return name().toLowerCase();
            }
        }

        public enum DriverType {
            QCOW2, RAW;

            @Override
            public String toString() {
                return name().toLowerCase();
            }
        }

        public enum Source {
            FILE, DEV, NETWORK;

            @Override
            public String toString() {
                return name().toLowerCase();
            }
        }

        private final String serialNumber;
        private final DiskType diskType;
        private final DriverType driverType;
        private final Source source;
        private final String sourceText;
        private final String backingStoreText;
        private boolean isSourceDiskOnStorageFileSystem;
        private Storage.StoragePoolType sourcePoolType;
        private Storage.StoragePoolType destPoolType;
        private StoragePoolInformation destPoolInformation;

        public MigrateDiskInfo(final String serialNumber, final DiskType diskType, final DriverType driverType, final Source source, final String sourceText) {
            this.serialNumber = serialNumber;
            this.diskType = diskType;
            this.driverType = driverType;
            this.source = source;
            this.sourceText = sourceText;
            this.backingStoreText = null;
        }

        public MigrateDiskInfo(final String serialNumber, final DiskType diskType, final DriverType driverType, final Source source, final String sourceText, final String backingStoreText) {
            this.serialNumber = serialNumber;
            this.diskType = diskType;
            this.driverType = driverType;
            this.source = source;
            this.sourceText = sourceText;
            this.backingStoreText = backingStoreText;
        }

        public String getSerialNumber() {
            return serialNumber;
        }

        public DiskType getDiskType() {
            return diskType;
        }

        public DriverType getDriverType() {
            return driverType;
        }

        public Source getSource() {
            return source;
        }

        public String getSourceText() {
            return sourceText;
        }

        public String getBackingStoreText() { return backingStoreText; }

        public boolean isSourceDiskOnStorageFileSystem() {
            return isSourceDiskOnStorageFileSystem;
        }

        public void setSourceDiskOnStorageFileSystem(boolean isDiskOnFileSystemStorage) {
            this.isSourceDiskOnStorageFileSystem = isDiskOnFileSystemStorage;
        }

        public Storage.StoragePoolType getSourcePoolType() {
            return sourcePoolType;
        }

        public void setSourcePoolType(Storage.StoragePoolType sourcePoolType) {
            this.sourcePoolType = sourcePoolType;
        }

        public Storage.StoragePoolType getDestPoolType() {
            return destPoolType;
        }

        public void setDestPoolType(Storage.StoragePoolType destPoolType) {
            this.destPoolType = destPoolType;
        }

        /**
         * Describes the destination pool of a {@link DiskType#NETWORK} disk: the source host cannot look it up, as the
         * pool may belong to a cluster it is not part of. The name is the UUID of the pool, the host holds the
         * (comma separated) monitors and the user info only the user, so that no secret travels with the command.
         */
        public void setDestPoolInformation(StoragePoolInformation destPoolInformation) {
            this.destPoolInformation = destPoolInformation;
        }

        public StoragePoolInformation getDestPoolInformation() {
            return destPoolInformation;
        }
    }

    @Override
    public boolean isReconcile() {
        return true;
    }
}
