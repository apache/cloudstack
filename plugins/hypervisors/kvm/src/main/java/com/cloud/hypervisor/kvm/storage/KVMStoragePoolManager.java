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

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import org.apache.cloudstack.storage.to.PrimaryDataStoreTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.libvirt.LibvirtException;
import org.reflections.Reflections;

import com.ceph.rados.exceptions.RadosException;
import com.ceph.rbd.RbdException;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.ha.HighAvailabilityManager;
import com.cloud.hypervisor.kvm.resource.KVMHABase;
import com.cloud.hypervisor.kvm.resource.KVMHABase.PoolType;
import com.cloud.hypervisor.kvm.resource.KVMHAMonitor;
import com.cloud.storage.StoragePoolInformation;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.StorageLayer;
import com.cloud.storage.Volume;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.UuidUtils;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VirtualMachine;

public class KVMStoragePoolManager {
    protected Logger logger = LogManager.getLogger(getClass());

    private static final int RBD_ENOENT = -2;

    private KVMHAMonitor _haMonitor;
    private final Map<String, StoragePoolInformation> _storagePools = new ConcurrentHashMap<String, StoragePoolInformation>();
    private final Map<String, StorageAdaptor> _storageMapper = new HashMap<String, StorageAdaptor>();

    private StorageAdaptor getStorageAdaptor(StoragePoolType type) {
        // type can be null: LibVirtComputingResource:3238
        if (type == null) {
            return _storageMapper.get("libvirt");
        }
        StorageAdaptor adaptor = _storageMapper.get(type.toString());
        if (adaptor == null) {
            // LibvirtStorageAdaptor is selected by default
            adaptor = _storageMapper.get("libvirt");
        }
        return adaptor;
    }

    private void addStoragePool(String uuid, StoragePoolInformation pool) {
        synchronized (_storagePools) {
            // Insert on first registration; on subsequent calls (e.g. ModifyStoragePoolCommand)
            // overwrite when new details are present so config changes are reflected
            if (!_storagePools.containsKey(uuid) || MapUtils.isNotEmpty(pool.getDetails())) {
                _storagePools.put(uuid, pool);
            }
        }
    }

    public KVMStoragePoolManager(StorageLayer storagelayer, KVMHAMonitor monitor) {
        this._haMonitor = monitor;
        this._storageMapper.put("libvirt", new LibvirtStorageAdaptor(storagelayer));
        // Register CLVM/CLVM_NG adaptor explicitly for both types (one shared instance)
        ClvmStorageAdaptor clvmAdaptor = new ClvmStorageAdaptor(storagelayer);
        this._storageMapper.put(StoragePoolType.CLVM.toString(), clvmAdaptor);
        this._storageMapper.put(StoragePoolType.CLVM_NG.toString(), clvmAdaptor);
        // add other storage adaptors manually here

        // add any adaptors that wish to register themselves via call to adaptor.getStoragePoolType()
        Reflections reflections = new Reflections("com.cloud.hypervisor.kvm.storage");
        Set<Class<? extends StorageAdaptor>> storageAdaptorClasses = reflections.getSubTypesOf(StorageAdaptor.class);
        for (Class<? extends StorageAdaptor> storageAdaptorClass : storageAdaptorClasses) {
            logger.debug("Checking pool type for adaptor " + storageAdaptorClass.getName());
            if (Modifier.isAbstract(storageAdaptorClass.getModifiers()) || storageAdaptorClass.isInterface()) {
                logger.debug("Skipping registration of abstract class / interface " + storageAdaptorClass.getName());
                continue;
            }
            if (storageAdaptorClass == LibvirtStorageAdaptor.class || storageAdaptorClass == ClvmStorageAdaptor.class) {
                logger.debug("Skipping re-registration of explicitly registered adaptor: {}", storageAdaptorClass.getSimpleName());
                continue;
            }
            try {
                Constructor<?> storageLayerConstructor = Arrays.stream(storageAdaptorClass.getConstructors())
                        .filter(c -> c.getParameterCount() == 1)
                        .filter(c -> c.getParameterTypes()[0].isAssignableFrom(StorageLayer.class))
                        .findFirst().orElse(null);
                StorageAdaptor adaptor;

                if (storageLayerConstructor == null) {
                    adaptor = storageAdaptorClass.getDeclaredConstructor().newInstance();
                } else {
                    adaptor = (StorageAdaptor) storageLayerConstructor.newInstance(storagelayer);
                }

                StoragePoolType storagePoolType = adaptor.getStoragePoolType();
                if (storagePoolType != null) {
                    if (this._storageMapper.containsKey(storagePoolType.toString())) {
                        logger.warn(String.format("Duplicate StorageAdaptor type %s, not loading %s", storagePoolType, storageAdaptorClass.getName()));
                    } else {
                        logger.info(String.format("Adding storage adaptor for %s", storageAdaptorClass.getName()));
                        this._storageMapper.put(storagePoolType.toString(), adaptor);
                    }
                }
            } catch (Exception ex) {
                throw new CloudRuntimeException("Failed to set up storage adaptors", ex);
            }
        }

        for (Map.Entry<String, StorageAdaptor> adaptors : this._storageMapper.entrySet()) {
            logger.debug("Registered a StorageAdaptor for " + adaptors.getKey());
        }
    }

    /**
     * Returns true if physical disk copy functionality supported.
     */
    public boolean supportsPhysicalDiskCopy(StoragePoolType type) {
        return getStorageAdaptor(type).supportsPhysicalDiskCopy(type);
    }

    public boolean connectPhysicalDisk(StoragePoolType type, String poolUuid, String volPath, Map<String, String> details) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        KVMStoragePool pool = adaptor.getStoragePool(poolUuid);

        return adaptor.connectPhysicalDisk(volPath, pool, details, false);
    }

    public boolean connectPhysicalDisksViaVmSpec(VirtualMachineTO vmSpec, boolean isVMMigrate) {
        boolean result = false;

        final String vmName = vmSpec.getName();

        List<DiskTO> disks = Arrays.asList(vmSpec.getDisks());

        for (DiskTO disk : disks) {
            if (disk.getType() == Volume.Type.ISO) {
                result = true;
                continue;
            }

            VolumeObjectTO vol = (VolumeObjectTO)disk.getData();
            PrimaryDataStoreTO store = (PrimaryDataStoreTO)vol.getDataStore();
            if (!store.isManaged() && VirtualMachine.State.Migrating.equals(vmSpec.getState())) {
                result = true;
                continue;
            }

            KVMStoragePool pool = getStoragePool(store.getPoolType(), store.getUuid());
            StorageAdaptor adaptor = getStorageAdaptor(pool.getType());

            result = adaptor.connectPhysicalDisk(vol.getPath(), pool, disk.getDetails(), isVMMigrate);

            if (!result) {
                logger.error("Failed to connect disks via Instance spec for Instance: " + vmName + " volume:" + vol.toString());
                return result;
            }
        }

        return result;
    }

    public boolean disconnectPhysicalDisk(Map<String, String> volumeToDisconnect) {
        logger.debug(String.format("Disconnect physical disks using volume map: %s", volumeToDisconnect.toString()));
        if (MapUtils.isEmpty(volumeToDisconnect)) {
            return false;
        }

        if (volumeToDisconnect.get(DiskTO.PROTOCOL_TYPE) != null) {
            String poolType = volumeToDisconnect.get(DiskTO.PROTOCOL_TYPE);
            StorageAdaptor adaptor = _storageMapper.get(poolType);
            if (adaptor != null) {
                logger.info(String.format("Disconnecting physical disk using the storage adaptor found for pool type: %s", poolType));
                return adaptor.disconnectPhysicalDisk(volumeToDisconnect);
            }

            logger.debug(String.format("Couldn't find the storage adaptor for pool type: %s to disconnect the physical disk, trying with others", poolType));
        }

        for (Map.Entry<String, StorageAdaptor> set : _storageMapper.entrySet()) {
            StorageAdaptor adaptor = set.getValue();

            if (adaptor.disconnectPhysicalDisk(volumeToDisconnect)) {
                logger.debug(String.format("Disconnected physical disk using the storage adaptor for pool type: %s", set.getKey()));
                return true;
            }
        }

        return false;
    }

    public boolean disconnectPhysicalDiskByPath(String path) {
        logger.debug(String.format("Disconnect physical disk by path: %s", path));
        for (Map.Entry<String, StorageAdaptor> set : _storageMapper.entrySet()) {
            StorageAdaptor adaptor = set.getValue();

            if (adaptor.disconnectPhysicalDiskByPath(path)) {
                logger.debug(String.format("Disconnected physical disk by local path: %s, using the storage adaptor for pool type: %s", path, set.getKey()));
                return true;
            }
        }

        return false;
    }

    public boolean disconnectPhysicalDisksViaVmSpec(VirtualMachineTO vmSpec) {
        if (vmSpec == null) {
            /* CloudStack often tries to stop VMs that shouldn't be running, to ensure a known state,
               for example if we lose communication with the agent and the VM is brought up elsewhere.
               We may not know about these yet. This might mean that we can't use the vmspec map, because
               when we restart the agent we lose all of the info about running VMs. */

            logger.debug("disconnectPhysicalDiskViaVmSpec: Attempted to stop a VM that is not yet in our hash map");

            return true;
        }

        boolean result = true;

        final String vmName = vmSpec.getName();

        List<DiskTO> disks = Arrays.asList(vmSpec.getDisks());

        for (DiskTO disk : disks) {
            if (disk.getType() != Volume.Type.ISO) {
                logger.debug("Disconnecting disk " + disk.getPath());

                VolumeObjectTO vol = (VolumeObjectTO)disk.getData();
                PrimaryDataStoreTO store = (PrimaryDataStoreTO)vol.getDataStore();

                KVMStoragePool pool = getStoragePool(store.getPoolType(), store.getUuid());

                if (pool == null) {
                    logger.error("Pool " + store.getUuid() + " of type " + store.getPoolType() + " was not found, skipping disconnect logic");
                    continue;
                }

                StorageAdaptor adaptor = getStorageAdaptor(pool.getType());

                // if a disk fails to disconnect, still try to disconnect remaining

                boolean subResult = adaptor.disconnectPhysicalDisk(vol.getPath(), pool);

                if (!subResult) {
                    logger.error("Failed to disconnect disks via Instance spec for Instance: " + vmName + " volume:" + vol.toString());

                    result = false;
                }
            }
        }

        return result;
    }

    public KVMStoragePool getStoragePool(StoragePoolType type, String uuid) {
        return this.getStoragePool(type, uuid, false, true);
    }

    public synchronized KVMStoragePool getStoragePool(StoragePoolType type, String uuid, boolean refreshInfo, boolean addDetails) {

        StorageAdaptor adaptor = getStorageAdaptor(type);
        KVMStoragePool pool = null;
        try {
            pool = adaptor.getStoragePool(uuid, refreshInfo);
        } catch (Exception e) {
            StoragePoolInformation info = _storagePools.get(uuid);
            if (info != null) {
                pool = createStoragePool(info.getName(), info.getHost(), info.getPort(), info.getPath(), info.getUserInfo(), info.getPoolType(), info.getDetails(), info.isType());
            } else {
                throw new CloudRuntimeException("Could not fetch storage pool " + uuid + " from libvirt due to " + e.getMessage());
            }
        }

        if (pool instanceof LibvirtStoragePool && addDetails) {
            LibvirtStoragePool libvirtPool = (LibvirtStoragePool) pool;
            addPoolDetails(uuid, libvirtPool);
            ((LibvirtStoragePool) pool).setType(type);
            updatePoolTypeIfApplicable(libvirtPool, pool, type, uuid);
        }

        return pool;
    }

    private void updatePoolTypeIfApplicable(LibvirtStoragePool libvirtPool, KVMStoragePool pool,
                                            StoragePoolType type, String uuid) {
        StoragePoolType correctType = type;
        if (correctType == null || correctType == StoragePoolType.CLVM) {
            StoragePoolInformation info = _storagePools.get(uuid);
            if (info != null && info.getPoolType() != null) {
                correctType = info.getPoolType();
            }
        }

        if (correctType != null && correctType != pool.getType() &&
                (correctType == StoragePoolType.CLVM || correctType == StoragePoolType.CLVM_NG) &&
                (pool.getType() == StoragePoolType.CLVM || pool.getType() == StoragePoolType.CLVM_NG)) {
            logger.debug("Correcting pool type from {} to {} for pool {} based on caller/cached information",
                    pool.getType(), correctType, uuid);
            libvirtPool.setType(correctType);
        }
    }

    /**
     * As the class {@link LibvirtStoragePool} is constrained to the {@link org.libvirt.StoragePool} class, there is no way of saving a generic parameter such as the details, hence,
     * this method was created to always make available the details of libvirt primary storages for when they are needed.
     */
    private void addPoolDetails(String uuid, LibvirtStoragePool pool) {
        StoragePoolInformation storagePoolInformation = _storagePools.get(uuid);
        if (storagePoolInformation == null) {
            logger.warn("No cached StoragePoolInformation found for pool UUID {}, pool details will not be set.", uuid);
            return;
        }
        Map<String, String> details = storagePoolInformation.getDetails();

        if (MapUtils.isNotEmpty(details)) {
            logger.trace("Adding the details {} to the pool with UUID {}.", details, uuid);
            pool.setDetails(details);
        }
    }

    public KVMStoragePool getStoragePoolByURI(String uri) {
        URI storageUri = null;

        try {
            logger.debug("Get storage pool by uri: " + uri);
            storageUri = new URI(uri);
        } catch (URISyntaxException e) {
            throw new CloudRuntimeException(e.toString());
        }

        String sourcePath = null;
        String uuid = null;
        String sourceHost = "";
        StoragePoolType protocol = null;
        List<String> acceptedSchemes = List.of("nfs", "networkfilesystem", "filesystem");
        if (storageUri.getScheme() == null || !acceptedSchemes.contains(storageUri.getScheme().toLowerCase())) {
            throw new CloudRuntimeException("Empty or unsupported storage pool uri scheme");
        }

        final String scheme = storageUri.getScheme().toLowerCase();
        sourcePath = storageUri.getPath();
        sourcePath = sourcePath.replace("//", "/");
        sourceHost = storageUri.getHost();
        uuid = UuidUtils.nameUUIDFromBytes(new String(sourceHost + sourcePath).getBytes()).toString();
        protocol = scheme.equals("filesystem") ? StoragePoolType.Filesystem: StoragePoolType.NetworkFilesystem;

        // storage registers itself through here
        return createStoragePool(uuid, sourceHost, 0, sourcePath, "", protocol, null, false);
    }

    public KVMPhysicalDisk getPhysicalDisk(StoragePoolType type, String poolUuid, String volName) {
        int cnt = 0;
        int retries = 100;
        KVMPhysicalDisk vol = null;
        //harden get volume, try cnt times to get volume, in case volume is created on other host
        //Poll more frequently and return immediately once disk is found
        String errMsg = "";
        while (cnt < retries) {
            try {
                KVMStoragePool pool = getStoragePool(type, poolUuid);
                vol = pool.getPhysicalDisk(volName);
                if (vol != null) {
                    return vol;
                }
            } catch (Exception e) {
                if (isCephErrorOtherThanNotFound(e)) {
                    /*
                     * The loop waits for a volume created on another host to appear. A Ceph
                     * operation that timed out or failed is not that, and retrying it would
                     * hold this command for as many failed Ceph operations as there are retries.
                     */
                    logger.warn("Failed to find volume:" + volName + " due to " + e.toString() + ", not retrying a Ceph error", e);
                    throw e instanceof CloudRuntimeException ? (CloudRuntimeException) e : new CloudRuntimeException(e.toString(), e);
                }
                logger.debug("Failed to find volume:" + volName + " due to " + e.toString() + ", retry:" + cnt);
                errMsg = e.toString();
            }

            sleepBeforeRetry(3000);
            cnt++;
        }

        KVMStoragePool pool = getStoragePool(type, poolUuid);
        vol = pool.getPhysicalDisk(volName);
        if (vol == null) {
            throw new CloudRuntimeException(errMsg);
        } else {
            return vol;
        }
    }

    void sleepBeforeRetry(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            logger.debug("[ignored] interrupted while waiting for a volume to appear.");
        }
    }

    /**
     * Whether the cause chain carries a Ceph error other than librbd's -ENOENT, which is what
     * opening an image that does not exist (yet) returns, and so the only one worth waiting on.
     * A librados error, including -ENOENT for a pool that is gone, or one without an errno, is not.
     */
    static boolean isCephErrorOtherThanNotFound(Throwable e) {
        for (Throwable t : ExceptionUtils.getThrowableList(e)) {
            if (t instanceof RadosException) {
                return true;
            }
            if (t instanceof RbdException && ((RbdException) t).getReturnValue() != RBD_ENOENT) {
                return true;
            }
        }
        return false;
    }

    public KVMStoragePool createStoragePool(String name, String host, int port, String path, String userInfo, StoragePoolType type) {
        // primary storage registers itself through here
        return createStoragePool(name, host, port, path, userInfo, type, null, true);
    }

    /**
     * Primary Storage registers itself through here
     */
    public KVMStoragePool createStoragePool(String name, String host, int port, String path, String userInfo, StoragePoolType type, Map<String, String> details) {
        return createStoragePool(name, host, port, path, userInfo, type, details, true);
    }

    //Note: due to bug CLOUDSTACK-4459, createStoragepool can be called in parallel, so need to be synced.
    private synchronized KVMStoragePool createStoragePool(String name, String host, int port, String path, String userInfo, StoragePoolType type, Map<String, String> details, boolean primaryStorage) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        KVMStoragePool pool = adaptor.createStoragePool(name, host, port, path, userInfo, type, details, primaryStorage);
        if (pool instanceof LibvirtStoragePool) {
            ((LibvirtStoragePool) pool).setType(type);
        }

        // LibvirtStorageAdaptor-specific statement
        if (pool.isPoolSupportHA() && primaryStorage) {
            String heartBeatPrerequisiteError = pool.getHeartBeatPrerequisiteError();
            if (heartBeatPrerequisiteError == null) {
                KVMHABase.HAStoragePool storagePool = new KVMHABase.HAStoragePool(pool, host, path, PoolType.PrimaryStorage);
                _haMonitor.addStoragePool(storagePool);
            } else {
                // without the heartbeat the host would fail to write it at each cycle, and would be fenced
                logger.error("The storage pool {} is not monitored for HA on this host, as its heartbeat can not be used: {}", pool.getUuid(), heartBeatPrerequisiteError);
            }
        }
        StoragePoolInformation info = new StoragePoolInformation(name, host, port, path, userInfo, type, details, primaryStorage);
        addStoragePool(pool.getUuid(), info);
        return pool;
    }

    public boolean disconnectPhysicalDisk(StoragePoolType type, String poolUuid, String volPath) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        KVMStoragePool pool = adaptor.getStoragePool(poolUuid);

        return adaptor.disconnectPhysicalDisk(volPath, pool);
    }

    public synchronized boolean deleteStoragePool(StoragePoolType type, String uuid) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        return deleteStoragePoolWithoutHaMonitoring(type, uuid, () -> adaptor.deleteStoragePool(uuid));
    }

    public boolean deleteStoragePool(StoragePoolType type, String uuid, Map<String, String> details) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        return deleteStoragePoolWithoutHaMonitoring(type, uuid, () -> {
            if (type == StoragePoolType.NetworkFilesystem) {
                return adaptor.deleteStoragePool(uuid);
            }
            // the other pool types, also RBD and SharedMountPoint, keep the delete which takes the details: it does not
            // destroy the libvirt pool of a pool which is still used by the VMs, e.g. in maintenance of the pool
            return adaptor.deleteStoragePool(uuid, details);
        });
    }

    /**
     * Deletes a storage pool after it is no longer monitored for HA. The monitor writes the heartbeats while it holds its lock,
     * so none is on going when the pool is unregistered, and none is written while the pool is removed, which could fail
     * and fence the host. If the pool is not deleted (the delete does not succeed or throws) it is still there, so it is
     * monitored for HA again: the heartbeat of the host on it must go on, and it stays known to the manager as well.
     * The types with HA support are libvirt storage pools: the delete of the libvirt adaptor returns true if libvirt has no such
     * pool (it is already removed) and throws if the pool can not be removed, so for these types a delete which is not
     * successful means that the pool is still there. For the other types a delete which does not succeed means that the adaptor has no such pool, so it is forgotten as before.
     */
    private boolean deleteStoragePoolWithoutHaMonitoring(StoragePoolType type, String uuid, BooleanSupplier delete) {
        boolean haSupported = HighAvailabilityManager.LIBVIRT_STORAGE_POOL_TYPES_WITH_HA_SUPPORT.contains(type);
        KVMHABase.HAStoragePool haPool = null;
        if (haSupported) {
            haPool = _haMonitor.getStoragePool(uuid);
            _haMonitor.unregisterStoragePool(uuid);
        }
        boolean deleteStatus = false;
        try {
            deleteStatus = delete.getAsBoolean();
        } finally {
            if (!deleteStatus && haPool != null) {
                logger.warn("The storage pool {} was not deleted, so it is monitored for HA again.", uuid);
                _haMonitor.addStoragePool(haPool);
            }
        }
        if (deleteStatus || !haSupported) {
            synchronized (_storagePools) {
                _storagePools.remove(uuid);
            }
        }
        return deleteStatus;
    }

    public KVMPhysicalDisk createDiskFromTemplate(KVMPhysicalDisk template, String name, Storage.ProvisioningType provisioningType,
                                                    KVMStoragePool destPool, int timeout, byte[] passphrase) {
        return createDiskFromTemplate(template, name, provisioningType, destPool, template.getSize(), timeout, passphrase);
    }

    public KVMPhysicalDisk createDiskFromTemplate(KVMPhysicalDisk template, String name, Storage.ProvisioningType provisioningType,
                                                    KVMStoragePool destPool, long size, int timeout, byte[] passphrase) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());

        // LibvirtStorageAdaptor-specific statement
        if (destPool.getType() == StoragePoolType.RBD) {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.RAW, provisioningType,
                    size, destPool, timeout, passphrase);
        } else if (destPool.getType() == StoragePoolType.CLVM) {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.RAW, provisioningType,
                    size, destPool, timeout, passphrase);
        } else if (destPool.getType() == StoragePoolType.CLVM_NG) {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.QCOW2, provisioningType,
                    size, destPool, timeout, passphrase);
        } else if (template.getFormat() == PhysicalDiskFormat.DIR) {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.DIR, provisioningType,
                    size, destPool, timeout, passphrase);
        } else if (destPool.getType() == StoragePoolType.PowerFlex || destPool.getType() == StoragePoolType.Linstor) {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.RAW, provisioningType,
                    size, destPool, timeout, passphrase);
        } else {
            return adaptor.createDiskFromTemplate(template, name,
                    PhysicalDiskFormat.QCOW2, provisioningType,
                    size, destPool, timeout, passphrase);
        }
    }

    public KVMPhysicalDisk createTemplateFromDisk(KVMPhysicalDisk disk, String name, PhysicalDiskFormat format, long size, KVMStoragePool destPool) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());
        return adaptor.createTemplateFromDisk(disk, name, format, size, destPool);
    }

    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());
        return adaptor.copyPhysicalDisk(disk, name, destPool, timeout, null, null, null);
    }

    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout, byte[] srcPassphrase, byte[] dstPassphrase, Storage.ProvisioningType provisioningType) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());
        return adaptor.copyPhysicalDisk(disk, name, destPool, timeout, srcPassphrase, dstPassphrase, provisioningType);
    }

    public KVMPhysicalDisk createDiskWithTemplateBacking(KVMPhysicalDisk template, String name, PhysicalDiskFormat format, long size,
                                                         KVMStoragePool destPool, int timeout, byte[] passphrase) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());
        return adaptor.createDiskFromTemplateBacking(template, name, format, size, destPool, timeout, passphrase);
    }

    public KVMPhysicalDisk createPhysicalDiskFromDirectDownloadTemplate(String templateFilePath, String destTemplatePath, KVMStoragePool destPool, Storage.ImageFormat format, int timeout) {
        StorageAdaptor adaptor = getStorageAdaptor(destPool.getType());
        return adaptor.createTemplateFromDirectDownloadFile(templateFilePath, destTemplatePath, destPool, format, timeout);
    }

    public void createTemplateOnClvmNg(String templatePath, String templateUuid, int timeout, KVMStoragePool pool) {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        adaptor.createTemplate(templatePath, templateUuid, timeout, pool);
    }

    public boolean usesBlockVmSnapshotDeltas(KVMStoragePool pool) {
        return getStorageAdaptor(pool.getType()).usesBlockVmSnapshotDeltas(pool);
    }

    public void createVmSnapshotDelta(KVMStoragePool pool, String deltaName, String backingPath) throws QemuImgException, LibvirtException {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        if (adaptor.usesBlockVmSnapshotDeltas(pool)) {
            adaptor.createVmSnapshotDelta(deltaName, backingPath, pool);
            return;
        }
        new QemuImg(0).create(new QemuImgFile(pool.getLocalPathFor(deltaName), QemuImg.PhysicalDiskFormat.QCOW2),
                new QemuImgFile(backingPath, QemuImg.PhysicalDiskFormat.QCOW2));
    }

    public void activateVmSnapshotDelta(KVMStoragePool pool, String deltaPath) {
        getStorageAdaptor(pool.getType()).activateVmSnapshotDelta(pool, deltaPath);
    }

    public void activateVmSnapshotDeltaImage(KVMStoragePool pool, String deltaPath) {
        getStorageAdaptor(pool.getType()).activateVmSnapshotDeltaImage(pool, deltaPath);
    }

    public void releaseVmSnapshotDelta(KVMStoragePool pool, String deltaPath) {
        getStorageAdaptor(pool.getType()).releaseVmSnapshotDelta(pool, deltaPath);
    }

    public void releaseVmSnapshotLayers(KVMStoragePool pool, String oldDeltaPath, String newDeltaPath) {
        getStorageAdaptor(pool.getType()).releaseVmSnapshotLayers(pool, oldDeltaPath, newDeltaPath);
    }

    public boolean vmSnapshotDeltaExists(KVMStoragePool pool, String deltaName) {
        return getStorageAdaptor(pool.getType()).vmSnapshotDeltaExists(pool, deltaName);
    }

    public void deleteVmSnapshotDelta(KVMStoragePool pool, String deltaName) throws IOException {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        if (adaptor.usesBlockVmSnapshotDeltas(pool)) {
            if (!adaptor.deletePhysicalDisk(deltaName, pool, Storage.ImageFormat.QCOW2)) {
                throw new IOException("Failed to delete VM snapshot delta " + deltaName + " from pool " + pool.getUuid());
            }
            return;
        }
        Files.deleteIfExists(Path.of(pool.getLocalPathFor(deltaName)));
    }

    public void saveVmSnapshotSidecar(KVMStoragePool pool, String relativePath, Path source) throws IOException {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        if (adaptor.usesBlockVmSnapshotDeltas(pool)) {
            adaptor.saveVmSnapshotSidecar(pool, relativePath, source);
            return;
        }
        Path target = Path.of(pool.getLocalPathFor(relativePath));
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    public Path getVmSnapshotSidecarPath(KVMStoragePool pool, String relativePath) throws IOException {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        if (adaptor.usesBlockVmSnapshotDeltas(pool)) {
            return adaptor.materializeVmSnapshotSidecar(pool, relativePath);
        }
        return Path.of(pool.getLocalPathFor(relativePath));
    }

    public void releaseVmSnapshotSidecarPath(KVMStoragePool pool, Path sidecarPath) throws IOException {
        if (usesBlockVmSnapshotDeltas(pool)) {
            Files.deleteIfExists(sidecarPath);
        }
    }

    public String createVmSnapshotMemoryFile(KVMStoragePool pool, String relativePath, long size) throws IOException {
        return getStorageAdaptor(pool.getType()).createVmSnapshotMemoryFile(pool, relativePath, size);
    }

    public String activateVmSnapshotMemoryFile(KVMStoragePool pool, String relativePath) throws IOException {
        return getStorageAdaptor(pool.getType()).activateVmSnapshotMemoryFile(pool, relativePath);
    }

    public void releaseVmSnapshotMemoryFile(KVMStoragePool pool, String relativePath) throws IOException {
        getStorageAdaptor(pool.getType()).releaseVmSnapshotMemoryFile(pool, relativePath);
    }

    public void deleteVmSnapshotSidecar(KVMStoragePool pool, String relativePath) throws IOException {
        StorageAdaptor adaptor = getStorageAdaptor(pool.getType());
        if (adaptor.usesBlockVmSnapshotDeltas(pool)) {
            adaptor.deleteVmSnapshotSidecar(pool, relativePath);
            return;
        }
        Files.deleteIfExists(Path.of(pool.getLocalPathFor(relativePath)));
    }

    public Ternary<Boolean, Map<String, String>, String> prepareStorageClient(StoragePoolType type, String uuid, Map<String, String> details) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        return adaptor.prepareStorageClient(uuid, details);
    }

    public Pair<Boolean, String> unprepareStorageClient(StoragePoolType type, String uuid, Map<String, String> details) {
        StorageAdaptor adaptor = getStorageAdaptor(type);
        return adaptor.unprepareStorageClient(uuid, details);
    }
}
