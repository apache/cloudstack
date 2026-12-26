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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import javax.annotation.Nonnull;

import com.cloud.storage.Storage;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import org.apache.cloudstack.storage.datastore.util.LinstorConfigurationManager;
import org.apache.cloudstack.storage.datastore.util.LinstorImportHelper;
import org.apache.cloudstack.storage.datastore.util.LinstorUtil;
import org.apache.cloudstack.storage.volume.VolumeOnStorageTO;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.libvirt.LibvirtException;

import com.cloud.utils.storage.TemplateDownloaderUtil;
import com.google.gson.stream.JsonWriter;
import com.linbit.linstor.api.ApiClient;
import com.linbit.linstor.api.ApiConsts;
import com.linbit.linstor.api.ApiException;
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.ApiCallRc;
import com.linbit.linstor.api.model.ApiCallRcList;
import com.linbit.linstor.api.model.AutoPlaceRequest;
import com.linbit.linstor.api.model.AutoSelectFilter;
import com.linbit.linstor.api.model.CbtExtent;
import com.linbit.linstor.api.model.CbtExtents;
import com.linbit.linstor.api.model.LayerType;
import com.linbit.linstor.api.model.Node;
import com.linbit.linstor.api.model.Properties;
import com.linbit.linstor.api.model.Resource;
import com.linbit.linstor.api.model.ResourceConnectionModify;
import com.linbit.linstor.api.model.ResourceCreate;
import com.linbit.linstor.api.model.ResourceDefinition;
import com.linbit.linstor.api.model.ResourceDefinitionCreate;
import com.linbit.linstor.api.model.ResourceDefinitionModify;
import com.linbit.linstor.api.model.ResourceGroupSpawn;
import com.linbit.linstor.api.model.ResourceMakeAvailable;
import com.linbit.linstor.api.model.ResourceWithVolumes;
import com.linbit.linstor.api.model.Volume;
import com.linbit.linstor.api.model.VolumeDefinition;
import com.linbit.linstor.api.model.VolumeDefinitionCreate;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class LinstorStorageAdaptor implements StorageAdaptor {
    protected Logger logger = LogManager.getLogger(getClass());
    private static final Map<String, KVMStoragePool> MapStorageUuidToStoragePool = new HashMap<>();
    static final String BACKUP_SCRATCH_PREFIX = "cs-bkscratch-";
    static final String BACKUP_SCRATCH_VM_PROP = "Aux/cs-backup-vm";
    private static final long DEVICE_WAIT_MS = 10000;
    private static final int CBT_EXTENTS_PAGE_SIZE = 10000;
    // Controllers this agent has already removed its leftover backup scratch from, see deleteLeftoverBackupScratch().
    private static final Set<String> BackupScratchSweptControllers = ConcurrentHashMap.newKeySet();
    private final String localNodeName;

    DevelopersApi getLinstorAPI(KVMStoragePool pool) {
        // Use a fresh client per pool so a self-signed/insecure pool can't weaken the TLS settings
        // of another pool sharing this agent.
        ApiClient client = new ApiClient();
        client.setBasePath(pool.getSourceHost());
        // The agent has no access to the per-pool API token config; fall back to the auth.json file
        // on the host (/var/lib/linstor.d/auth.json), or stay unauthenticated if it is absent.
        client.setAccessTokenWithFallback(null);
        if (pool instanceof LinstorStoragePool && ((LinstorStoragePool) pool).isInsecureSsl()) {
            client.setInsecureSsl();
        }
        client.discoverHttps();
        return new DevelopersApi(client);
    }

    @Override
    public Storage.StoragePoolType getStoragePoolType() {
        return Storage.StoragePoolType.Linstor;
    }

    private static String getLinstorRscName(String name) {
        return LinstorUtil.RSC_PREFIX + name;
    }

    private void logLinstorAnswer(@Nonnull ApiCallRc answer) {
        if (answer.isError()) {
            logger.error(answer.getMessage());
        } else if (answer.isWarning()) {
            logger.warn(answer.getMessage());
        } else if (answer.isInfo()) {
            logger.info(answer.getMessage());
        }
    }

    private void logLinstorAnswers(@Nonnull ApiCallRcList answers) {
        answers.forEach(this::logLinstorAnswer);
    }

    private void checkLinstorAnswersThrow(@Nonnull ApiCallRcList answers) {
        answers.forEach(this::logLinstorAnswer);
        if (answers.hasError())
        {
            String errMsg = answers.stream()
                .filter(ApiCallRc::isError)
                .findFirst()
                .map(ApiCallRc::getMessage).orElse("Unknown linstor error");
            throw new CloudRuntimeException(errMsg);
        }
    }

    private void handleLinstorApiAnswers(ApiCallRcList answers, String excMessage) {
        answers.forEach(this::logLinstorAnswer);
        if (answers.hasError()) {
            throw new CloudRuntimeException(excMessage);
        }
    }

    public LinstorStorageAdaptor() {
        localNodeName = LinstorStoragePool.getHostname();
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid) {
        return MapStorageUuidToStoragePool.get(uuid);
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid, boolean refreshInfo) {
        logger.debug("Linstor getStoragePool: " + uuid + " -> " + refreshInfo);
        return MapStorageUuidToStoragePool.get(uuid);
    }

    @Override
    public KVMPhysicalDisk getPhysicalDisk(String name, KVMStoragePool pool)
    {
        logger.debug("Linstor: getPhysicalDisk for " + name);
        if (name == null) {
            return null;
        }

        final DevelopersApi api = getLinstorAPI(pool);
        try {
            final String rscName = getLinstorRscName(name);

            List<VolumeDefinition> volumeDefs = api.volumeDefinitionList(rscName, null, null);
            final long size = volumeDefs.isEmpty() ? 0 : volumeDefs.get(0).getSizeKib() * 1024;

            String devicePath = LinstorUtil.findDevicePath(api, rscName).orElse(null);
            if (devicePath == null) {
                // Not active on any node, e.g. a shared storage pool resource that was deactivated
                // everywhere. The VM start builds the domain XML from this disk before
                // connectPhysicalDisk runs, so make it available here to get the device Linstor reports.
                logger.info("Linstor: {} has no active device, making it available on {}", rscName, localNodeName);
                makeResourceAvailable(api, rscName, false);
                devicePath = LinstorUtil.getDevicePath(api, rscName);
            }
            final KVMPhysicalDisk kvmDisk = new KVMPhysicalDisk(devicePath, name, pool);
            kvmDisk.setFormat(QemuImg.PhysicalDiskFormat.RAW);
            kvmDisk.setSize(size);
            kvmDisk.setVirtualSize(size);
            return kvmDisk;
        } catch (ApiException apiEx) {
            logger.error(apiEx);
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    public List<VolumeOnStorageTO> getVolumesForImport(
            LinstorStoragePool pool, String path) {
        return LinstorImportHelper.getVolumesForImport(
                getLinstorAPI(pool), pool.getResourceGroup(), path);
    }

    @Override
    public KVMStoragePool createStoragePool(String name, String host, int port, String path, String userInfo,
                                            Storage.StoragePoolType type, Map<String, String> details, boolean isPrimaryStorage)
    {
        logger.debug("Linstor createStoragePool: name: '{}', host: '{}', path: {}, userinfo: {}", name, host, path, userInfo);
        // The management server ships the per-pool config in the details map; the controller TLS
        // verification can be disabled here for self-signed certificates. The ConfigKey default is only
        // applied on the management server (via valueIn()) and is NOT shipped in the details, so when the
        // detail is absent we must fall back to that default here too - otherwise a pool without an
        // explicit setting would verify the certificate on the agent while the MS thinks it is disabled.
        final String insecureSslDetail = details != null ? details.get(LinstorConfigurationManager.InsecureSsl.key()) : null;
        boolean insecureSsl = insecureSslDetail != null
                ? Boolean.parseBoolean(insecureSslDetail)
                : Boolean.parseBoolean(LinstorConfigurationManager.InsecureSsl.defaultValue());
        LinstorStoragePool storagePool = new LinstorStoragePool(name, host, port, userInfo, type, this, insecureSsl);

        // Pools are registered again whenever the agent reconnects, but only the first registration of a
        // controller precedes every backup that could be using its scratch space.
        if (BackupScratchSweptControllers.add(host)) {
            deleteLeftoverBackupScratch(storagePool);
        }
        MapStorageUuidToStoragePool.put(name, storagePool);

        return storagePool;
    }

    @Override
    public boolean deleteStoragePool(String uuid) {
        return MapStorageUuidToStoragePool.remove(uuid) != null;
    }

    @Override
    public boolean deleteStoragePool(KVMStoragePool pool) {
        return deleteStoragePool(pool.getUuid());
    }

    private void makeResourceAvailable(DevelopersApi api, String rscName, boolean diskfull) throws ApiException
    {
        ResourceMakeAvailable rma = new ResourceMakeAvailable();
        rma.diskful(diskfull);
        ApiCallRcList answers = api.resourceMakeAvailableOnNode(rscName, localNodeName, rma);
        handleLinstorApiAnswers(answers,
            String.format("Linstor: Unable to make resource %s available on node: %s", rscName, localNodeName));
        waitForLocalDevice(api, rscName);
    }

    /**
     * Waits until the device of resource {@code rscName} exists on this node. Making a resource available
     * returns before udev has created its /dev/drbd/by-res link, so opening the device right away can fail
     * with "No such file or directory".
     */
    private void waitForLocalDevice(DevelopersApi api, String rscName) throws ApiException {
        List<ResourceWithVolumes> resources = api.viewResources(Collections.singletonList(localNodeName),
                Collections.singletonList(rscName), Collections.emptyList(), null, null, null);
        if (resources.isEmpty() || resources.get(0).getVolumes().isEmpty()) {
            throw new CloudRuntimeException(String.format("Linstor: resource %s has no volumes on %s",
                    rscName, localNodeName));
        }
        waitForDevice(LinstorUtil.getDevicePathFromResource(resources.get(0)));
    }

    void waitForDevice(String device) {
        long deadline = System.currentTimeMillis() + DEVICE_WAIT_MS;
        while (!Files.exists(Paths.get(device))) {
            if (System.currentTimeMillis() > deadline) {
                throw new CloudRuntimeException(String.format("Linstor: device %s did not appear within %d ms",
                        device, DEVICE_WAIT_MS));
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudRuntimeException("Linstor: interrupted while waiting for device " + device, e);
            }
        }
    }

    /**
     * Creates the scratch space of a pull-mode backup as one resource with a volume per size. The resource
     * definition is created in the pool's resource group, so the group's properties and storage pool selection
     * apply; spawning it from the group would limit the volumes to the group's volume groups.
     *
     * Copy-before-write runs inline with the guest's writes, so the scratch is placed on a storage pool of this
     * node if there is one, as a plain STORAGE resource: it only lives for one backup and needs no replication.
     * Otherwise, e.g. on a compute node without storage, it is a single DRBD replica on another node that this
     * node attaches diskless.
     *
     * The agent deletes the scratch once the backup has ended. If it never gets there, e.g. because the agent
     * crashed or the host went down, it deletes the leftover the next time it starts, see
     * {@link #deleteLeftoverBackupScratch(KVMStoragePool)}; the {@value #BACKUP_SCRATCH_VM_PROP} property
     * names the VM.
     */
    public Pair<String, List<String>> createBackupScratch(KVMStoragePool pool, String vmName, List<Long> sizes) {
        final LinstorStoragePool lpool = (LinstorStoragePool) pool;
        final DevelopersApi api = getLinstorAPI(pool);
        // LINSTOR caps resource names at 48 characters.
        final String rscName = BACKUP_SCRATCH_PREFIX + UUID.randomUUID().toString().replace("-", "");
        logger.info("Linstor: creating backup scratch {} for VM {} with volume sizes {}", rscName, vmName, sizes);
        try {
            ResourceDefinition rd = new ResourceDefinition();
            rd.setName(rscName);
            rd.setResourceGroupName(lpool.getResourceGroup());
            Properties props = new Properties();
            props.put(BACKUP_SCRATCH_VM_PROP, vmName);
            rd.setProps(props);
            ResourceDefinitionCreate rdCreate = new ResourceDefinitionCreate();
            rdCreate.setResourceDefinition(rd);
            checkLinstorAnswersThrow(api.resourceDefinitionCreate(rdCreate));
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }

        try {
            for (int vlmNr = 0; vlmNr < sizes.size(); vlmNr++) {
                VolumeDefinition vd = new VolumeDefinition();
                vd.setVolumeNumber(vlmNr);
                vd.setSizeKib((sizes.get(vlmNr) + 1023) / 1024);
                VolumeDefinitionCreate vdCreate = new VolumeDefinitionCreate();
                vdCreate.setVolumeDefinition(vd);
                checkLinstorAnswersThrow(api.volumeDefinitionCreate(rscName, vdCreate));
            }
            placeBackupScratch(api, rscName);
            return new Pair<>(rscName, getBackupScratchDevices(api, rscName));
        } catch (ApiException | CloudRuntimeException ex) {
            try {
                deleteBackupScratch(pool, rscName);
            } catch (CloudRuntimeException deleteEx) {
                logger.warn("Linstor: unable to delete backup scratch {}, delete it manually: {}",
                        rscName, deleteEx.getMessage());
            }
            if (ex instanceof ApiException) {
                throw new CloudRuntimeException(((ApiException) ex).getBestMessage(), ex);
            }
            throw (CloudRuntimeException) ex;
        }
    }

    private void placeBackupScratch(DevelopersApi api, String rscName) throws ApiException {
        String localError;
        try {
            // A failed placement usually comes back as an HTTP error rather than as error answers.
            ApiCallRcList answers = api.resourceAutoplace(rscName, backupScratchPlacement(
                    Collections.singletonList(localNodeName), LayerType.STORAGE));
            if (!answers.hasError()) {
                logLinstorAnswers(answers);
                return;
            }
            localError = LinstorUtil.getBestErrorMessage(answers);
        } catch (ApiException apiEx) {
            localError = apiEx.getBestMessage();
        }
        logger.info("Linstor: cannot place backup scratch {} on {} ({}), attaching a replica on another node diskless",
                rscName, localNodeName, localError);
        checkLinstorAnswersThrow(api.resourceAutoplace(rscName, backupScratchPlacement(
                Collections.emptyList(), LayerType.DRBD, LayerType.STORAGE)));
        makeResourceAvailable(api, rscName, false);
    }

    private static AutoPlaceRequest backupScratchPlacement(List<String> nodeNames, LayerType... layers) {
        List<String> layerStack = Arrays.stream(layers).map(LayerType::toString).collect(Collectors.toList());
        AutoSelectFilter filter = new AutoSelectFilter();
        filter.setPlaceCount(1);
        filter.setNodeNameList(nodeNames);
        filter.setLayerStack(layerStack);
        filter.setDisklessOnRemaining(false);
        AutoPlaceRequest request = new AutoPlaceRequest();
        request.setSelectFilter(filter);
        request.setLayerList(Arrays.asList(layers));
        request.setDisklessOnRemaining(false);
        return request;
    }

    /**
     * The device paths of the scratch volumes on this node, in volume number order, once udev has created them.
     */
    private List<String> getBackupScratchDevices(DevelopersApi api, String rscName) throws ApiException {
        List<ResourceWithVolumes> resources = api.viewResources(Collections.singletonList(localNodeName),
                Collections.singletonList(rscName), Collections.emptyList(), null, null, null);
        if (resources.isEmpty()) {
            throw new CloudRuntimeException(String.format("Linstor: backup scratch %s has no resource on %s",
                    rscName, localNodeName));
        }
        ResourceWithVolumes rsc = resources.get(0);
        boolean drbd = rsc.getLayerObject().getDrbd() != null;
        List<String> devices = rsc.getVolumes().stream()
                .sorted(Comparator.comparing(Volume::getVolumeNumber))
                .map(vlm -> drbd ? String.format("/dev/drbd/by-res/%s/%d", rscName, vlm.getVolumeNumber())
                        : vlm.getDevicePath())
                .collect(Collectors.toList());
        for (String device : devices) {
            waitForDevice(device);
        }
        return devices;
    }

    /**
     * Deletes the backup scratch resources an earlier run of this agent left on this node, e.g. because it
     * crashed or was restarted during a backup. Called when the first pool of a controller is registered,
     * before any backup can use it, so none of them can belong to a running backup. A scratch always has a
     * resource on the node whose agent created it, diskless if its data lives on another node. Failures are
     * logged only: a leftover must not keep the pool from being registered.
     */
    void deleteLeftoverBackupScratch(KVMStoragePool pool) {
        final DevelopersApi api = getLinstorAPI(pool);
        try {
            Map<String, ResourceDefinition> scratchRds = LinstorUtil.getRDListStartingWith(api, BACKUP_SCRATCH_PREFIX)
                    .stream().collect(Collectors.toMap(ResourceDefinition::getName, rd -> rd));
            if (scratchRds.isEmpty()) {
                return;
            }
            List<String> leftovers = api.viewResources(Collections.singletonList(localNodeName),
                    new ArrayList<>(scratchRds.keySet()), Collections.emptyList(), null, null, null)
                    .stream().map(Resource::getName).distinct().collect(Collectors.toList());
            for (String rscName : leftovers) {
                Properties props = scratchRds.get(rscName).getProps();
                String vmName = props != null ? props.get(BACKUP_SCRATCH_VM_PROP) : null;
                logger.warn("Linstor: deleting backup scratch {} of VM {} left behind on {}", rscName, vmName,
                        localNodeName);
                try {
                    deleteBackupScratch(pool, rscName);
                } catch (CloudRuntimeException e) {
                    // Typically after a crash during a backup: the VM's pull-mode backup job outlived the agent
                    // and still holds the scratch devices.
                    logger.warn("Linstor: unable to delete leftover backup scratch {}: {}. If VM {} still has a backup "
                            + "job, end it with 'virsh domjobabort {}', then delete the resource definition manually.",
                            rscName, e.getMessage(), vmName, vmName);
                }
            }
        } catch (ApiException apiEx) {
            logger.warn("Linstor: unable to look for leftover backup scratch on {}: {}", localNodeName,
                    apiEx.getBestMessage());
        } catch (CloudRuntimeException e) {
            logger.warn("Linstor: unable to look for leftover backup scratch on {}: {}", localNodeName, e.getMessage());
        }
    }

    public void deleteBackupScratch(KVMStoragePool pool, String rscName) {
        logger.info("Linstor: deleting backup scratch {}", rscName);
        try {
            checkLinstorAnswersThrow(getLinstorAPI(pool).resourceDefinitionDelete(rscName));
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    /**
     * Writes the extents of a CBT snapshot, as listed by its CBT session in the mode of the source, see
     * {@link KVMStoragePool#writeExtents(Map, String)}. In mode dirty, fails if the changes are not relative to the
     * snapshot of the last backup anymore.
     */
    public void writeExtents(KVMStoragePool pool, Map<String, String> source, String file) {
        final String rscName = source.get(LinstorUtil.CBT_EXTENTS_RESOURCE);
        final String snapshotName = source.get(LinstorUtil.CBT_EXTENTS_SNAPSHOT);
        final String mode = source.get(LinstorUtil.CBT_EXTENTS_MODE);
        final String baseCbtId = source.get(LinstorUtil.CBT_EXTENTS_BASE_CBT_ID);
        final boolean dirtyMode = LinstorUtil.CBT_EXTENTS_MODE_DIRTY.equals(mode);
        final DevelopersApi api = getLinstorAPI(pool);
        long extents = 0;
        long dirtyBytes = 0;
        long zeroBytes = 0;
        try (JsonWriter out = new JsonWriter(Files.newBufferedWriter(Paths.get(file)))) {
            out.beginArray();
            Long offset = 0L;
            do {
                CbtExtents page = api.snapshotCbtSessionExtents(
                        rscName, snapshotName, 0, offset, CBT_EXTENTS_PAGE_SIZE, mode);
                if (dirtyMode && !Objects.equals(baseCbtId, page.getBaseCbtId())) {
                    throw new CloudRuntimeException(String.format("Linstor: the changes of %s/%s are relative to %s, not %s",
                            rscName, snapshotName, page.getBaseCbtId(), baseCbtId));
                }
                for (CbtExtent extent : page.getExtents()) {
                    out.beginObject().name("start").value(extent.getStart()).name("length").value(extent.getLength());
                    if (extent.isDirty() != null) {
                        out.name("dirty").value(extent.isDirty());
                    }
                    if (extent.isZero() != null) {
                        out.name("zero").value(extent.isZero());
                    }
                    out.endObject();
                    extents++;
                    dirtyBytes += Boolean.TRUE.equals(extent.isDirty()) ? extent.getLength() : 0;
                    zeroBytes += Boolean.TRUE.equals(extent.isZero()) ? extent.getLength() : 0;
                }
                offset = page.getNextOffset();
            } while (offset != null);
            out.endArray();
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(String.format("Linstor: unable to list the extents of %s/%s: %s",
                    rscName, snapshotName, apiEx.getBestMessage()), apiEx);
        } catch (IOException e) {
            throw new CloudRuntimeException(String.format("Linstor: unable to write the extents of %s/%s to %s: %s",
                    rscName, snapshotName, file, e.getMessage()), e);
        }
        if (dirtyMode) {
            logger.info("Linstor: {} extents of {}/{}, {} bytes changed since {}, {} bytes never written",
                    extents, rscName, snapshotName, dirtyBytes, baseCbtId, zeroBytes);
        } else {
            logger.info("Linstor: {} extents of {}/{}, {} bytes never written", extents, rscName, snapshotName, zeroBytes);
        }
    }

    /**
     * createPhysicalDisk will check if the resource wasn't yet created and do so, also it will make sure
     * it is accessible from this node (MakeAvailable).
     */
    @Override
    public KVMPhysicalDisk createPhysicalDisk(String name, KVMStoragePool pool, QemuImg.PhysicalDiskFormat format,
                                              Storage.ProvisioningType provisioningType, long size, byte[] passphrase)
    {
        logger.debug("Linstor.createPhysicalDisk: {};{}", name, format);
        final String rscName = getLinstorRscName(name);
        LinstorStoragePool lpool = (LinstorStoragePool) pool;
        final DevelopersApi api = getLinstorAPI(pool);

        try {
            ResourceDefinition resourceDefinition = LinstorUtil.findResourceDefinition(
                    api, rscName, lpool.getResourceGroup());

            if (resourceDefinition == null) {
                ResourceGroupSpawn rgSpawn = new ResourceGroupSpawn();
                rgSpawn.setResourceDefinitionName(rscName);
                rgSpawn.addVolumeSizesItem(size / 1024); // linstor uses KiB

                logger.info("Linstor: Spawn resource " + rscName);
                ApiCallRcList answers = api.resourceGroupSpawn(lpool.getResourceGroup(), rgSpawn);
                handleLinstorApiAnswers(answers, "Linstor: Unable to spawn resource.");
            }

            String foundRscName = resourceDefinition != null ? resourceDefinition.getName() : rscName;

            makeResourceAvailable(api, foundRscName, false);

            // query linstor for the device path
            List<ResourceWithVolumes> resources = api.viewResources(
                Collections.singletonList(localNodeName),
                Collections.singletonList(foundRscName),
                Collections.emptyList(),
                null,
                null,
                null);

            if (!resources.isEmpty() && !resources.get(0).getVolumes().isEmpty()) {
                final String devPath = LinstorUtil.getDevicePathFromResource(resources.get(0));
                logger.info("Linstor: Created drbd device: " + devPath);
                final String diskName = foundRscName.substring(LinstorUtil.RSC_PREFIX.length());
                final KVMPhysicalDisk kvmDisk = new KVMPhysicalDisk(devPath, diskName, pool);
                kvmDisk.setFormat(QemuImg.PhysicalDiskFormat.RAW);
                long allocatedKib = resources.get(0).getVolumes().get(0).getAllocatedSizeKib() != null ?
                        resources.get(0).getVolumes().get(0).getAllocatedSizeKib() : 0;
                kvmDisk.setSize(allocatedKib >= 0 ? allocatedKib * 1024 : 0);
                kvmDisk.setVirtualSize(size);
                return kvmDisk;
            } else {
                logger.error("Linstor: viewResources didn't return resources or volumes.");
                throw new CloudRuntimeException("Linstor: viewResources didn't return resources or volumes.");
            }
        } catch (ApiException apiEx) {
            logger.error("Linstor.createPhysicalDisk: ApiException: {}", apiEx.getBestMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    private void setAllowTwoPrimariesOnRD(DevelopersApi api, String rscName) throws ApiException {
        ResourceDefinitionModify rdm = new ResourceDefinitionModify();
        Properties props = new Properties();
        props.put("DrbdOptions/Net/allow-two-primaries", "yes");
        props.put("DrbdOptions/Net/protocol", "C");
        rdm.setOverrideProps(props);
        ApiCallRcList answers = api.resourceDefinitionModify(rscName, rdm);
        if (answers.hasError()) {
            logger.error(String.format("Unable to set protocol C and 'allow-two-primaries' on %s", rscName));
            // do not fail here as adding allow-two-primaries property is only a problem while live migrating
        }
    }

    private void setAllowTwoPrimariesOnRc(DevelopersApi api, String rscName, String inUseNode) throws ApiException {
        ResourceConnectionModify rcm = new ResourceConnectionModify();
        Properties props = new Properties();
        props.put("DrbdOptions/Net/allow-two-primaries", "yes");
        props.put("DrbdOptions/Net/protocol", "C");
        rcm.setOverrideProps(props);
        ApiCallRcList answers = api.resourceConnectionModify(rscName, inUseNode, localNodeName, rcm);
        if (answers.hasError()) {
            logger.error(String.format(
                    "Unable to set protocol C and 'allow-two-primaries' on %s/%s/%s",
                    inUseNode, localNodeName, rscName));
            // do not fail here as adding allow-two-primaries property is only a problem while live migrating
        }
    }

    /**
     * Checks if the given resource is in use by drbd on any host and
     * if so set the drbd option allow-two-primaries
     * @param api linstor api object
     * @param rscName resource name to set allow-two-primaries if in use
     * @throws ApiException if any problem connecting to the Linstor controller
     */
    private void allow2PrimariesIfInUse(DevelopersApi api, String rscName) throws ApiException {
        logger.debug("enabling allow-two-primaries");
        String inUseNode = LinstorUtil.isResourceInUse(api, rscName);
        if (inUseNode != null && !inUseNode.equalsIgnoreCase(localNodeName)) {
            // allow 2 primaries for live migration, should be removed by disconnect on the other end

            // if non hyperconverged setup, we have to set allow-two-primaries on the resource-definition
            // as there is no resource connection between diskless nodes.
            if (LinstorUtil.areResourcesDiskless(api, rscName, Arrays.asList(inUseNode, localNodeName))) {
                setAllowTwoPrimariesOnRD(api, rscName);
            } else {
                setAllowTwoPrimariesOnRc(api, rscName, inUseNode);
            }
        }
    }

    private boolean usesDrbd(DevelopersApi api, String rscName) throws ApiException {
        List<ResourceWithVolumes> rscs = api.viewResources(
                Collections.emptyList(),
                Collections.singletonList(rscName),
                null,
                null,
                null,
                null);

        for (ResourceWithVolumes rsc : rscs) {
            if (rsc.getLayerObject().getDrbd() != null) {
                return true;
            }
        }
        return false;
    }


    private String findCorrectTemplateName(DevelopersApi api, String rscName, KVMStoragePool pool ) {
        String templateName = rscName;
        LinstorStoragePool lpool = (LinstorStoragePool) pool;
        try {
            ResourceDefinition resourceDefinition = LinstorUtil.findResourceDefinition(
                    api, rscName, lpool.getResourceGroup());
            templateName = resourceDefinition != null ? resourceDefinition.getName() : rscName;
        } catch (ApiException e) {
            logger.error("Error finding resource definition for {}", rscName);
        }
        return templateName;
    }

    @Override
    public boolean connectPhysicalDisk(
            String volumePath, KVMStoragePool pool, Map<String, String> details, boolean isVMMigration)
    {
        logger.debug("Linstor: connectPhysicalDisk {}:{} -> {}", pool.getUuid(), volumePath, details);
        if (volumePath == null) {
            logger.warn("volumePath is null, ignoring");
            return false;
        }

        final DevelopersApi api = getLinstorAPI(pool);
        final boolean liveMigrateApi;
        String rscName;
        boolean usesDrbd = false;
        try
        {
            liveMigrateApi = LinstorUtil.supportsLiveMigrateApi(api);
            rscName = findCorrectTemplateName(api, getLinstorRscName(volumePath), pool);

            if (liveMigrateApi) {
                // controller >= 1.29 prepares the live migration itself:
                // dual-primary for DRBD, activation on both nodes for shared storage pools
                ResourceMakeAvailable rma = new ResourceMakeAvailable();
                if (isVMMigration) {
                    // only set when needed: older controllers reject the unknown property
                    rma.autoManageDualPrimary(true);
                }
                ApiCallRcList answers = api.resourceMakeAvailableOnNode(rscName, localNodeName, rma);
                checkLinstorAnswersThrow(answers);
            } else {
                usesDrbd = usesDrbd(api, rscName);

                if (isVMMigration && !usesDrbd) {
                    // create the resource on the new node, noop if already exists
                    ResourceCreate rc = new ResourceCreate();
                    Resource rsc = new Resource();
                    rsc.setNodeName(localNodeName);
                    rc.setResource(rsc);
                    ApiCallRcList answers = api.resourceCreateOnNode(rscName, localNodeName, rc);
                    checkLinstorAnswersThrow(answers);
                    // activate resource if there already was an inactive resource here
                    answers = api.activateRsc(rscName, localNodeName);
                    checkLinstorAnswersThrow(answers);
                } else {
                    // DRBD resources just work with a diskless and don't have the activate/deactivate concept
                    ResourceMakeAvailable rma = new ResourceMakeAvailable();
                    ApiCallRcList answers = api.resourceMakeAvailableOnNode(rscName, localNodeName, rma);
                    checkLinstorAnswersThrow(answers);
                }
            }
            waitForLocalDevice(api, rscName);
        } catch (ApiException apiEx) {
            logger.error(apiEx);
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }

        if (!liveMigrateApi && isVMMigration && usesDrbd) {
            try {
                allow2PrimariesIfInUse(api, rscName);
            } catch (ApiException apiEx) {
                logger.error(apiEx);
                // do not fail here as adding allow-two-primaries property is only a problem while live migrating
            }
        }
        return true;
    }

    private void removeTwoPrimariesRDProps(DevelopersApi api, String rscName, List<String> deleteProps)
            throws ApiException {
        ResourceDefinitionModify rdm = new ResourceDefinitionModify();
        rdm.deleteProps(deleteProps);
        ApiCallRcList answers = api.resourceDefinitionModify(rscName, rdm);
        if (answers.hasError()) {
            logger.error(
                    String.format("Failed to remove 'protocol' and 'allow-two-primaries' on %s: %s",
                            rscName, LinstorUtil.getBestErrorMessage(answers)));
            // do not fail here as removing allow-two-primaries property isn't fatal
        }
    }

    private void removeTwoPrimariesRcProps(DevelopersApi api, String rscName, String inUseNode, List<String> deleteProps)
            throws ApiException {
        ResourceConnectionModify rcm = new ResourceConnectionModify();
        rcm.deleteProps(deleteProps);
        ApiCallRcList answers = api.resourceConnectionModify(rscName, localNodeName, inUseNode, rcm);
        if (answers.hasError()) {
            logger.error("Failed to remove 'protocol' and 'allow-two-primaries' on {}/{}/{}: {}",
                            localNodeName,
                            inUseNode,
                            rscName, LinstorUtil.getBestErrorMessage(answers));
            // do not fail here as removing allow-two-primaries property isn't fatal
        }
    }

    private void removeTwoPrimariesProps(DevelopersApi api, String inUseNode, String rscName) throws ApiException {
        List<String> deleteProps = new ArrayList<>();
        deleteProps.add("DrbdOptions/Net/allow-two-primaries");
        deleteProps.add("DrbdOptions/Net/protocol");

        removeTwoPrimariesRDProps(api, rscName, deleteProps);
        removeTwoPrimariesRcProps(api, rscName, inUseNode, deleteProps);
    }

    /**
     * Revert a make-available after e.g. a live migration: removes dual-primary settings and
     * deletes the resource on this node if that is possible without losing data
     * (diskless or a redundant shared storage pool copy; tiebreaker and diskful resources are kept).
     * No-op if the resource isn't deployed here, so it is safe to call on every disconnect.
     */
    private void unmakeAvailable(DevelopersApi api, String rscName) {
        try {
            ApiCallRcList answers = api.resourceUnmakeAvailableOnNode(rscName, localNodeName);
            if (answers.hasError()) {
                // e.g. FAIL_IN_USE: the resource is still in use on this node and is kept
                logger.warn("Linstor: unmake-available {} on {}: {}",
                        rscName, localNodeName, LinstorUtil.getBestErrorMessage(answers));
            } else {
                logLinstorAnswers(answers);
            }
        } catch (ApiException apiEx) {
            logger.error(apiEx.getBestMessage());
            // do not fail here, cleaning up after a disconnect isn't fatal
        }
    }

    private void deleteUnusedSharedResources(DevelopersApi api, Resource nodeRsc) {
        try {
            List<Resource> rscs = api.resourceList(nodeRsc.getName(), null, null);
            if (rscs != null && rscs.stream()
                    .filter(rsc -> rsc.getFlags() == null || !rsc.getFlags().contains(ApiConsts.FLAG_RSC_INACTIVE))
                    .count() > 1) {
                api.resourceDelete(nodeRsc.getName(), localNodeName, true);
            }
        } catch (ApiException apiEx) {
            logger.error(apiEx.getBestMessage());
        }
    }

    private boolean tryDisconnectLinstor(String volumePath, KVMStoragePool pool)
    {
        if (volumePath == null) {
            return false;
        }

        logger.debug("Linstor: Using storage pool: {}", pool.getUuid());
        final DevelopersApi api = getLinstorAPI(pool);

        Optional<ResourceWithVolumes> optRsc;
        try
        {
            List<ResourceWithVolumes> resources = api.viewResources(
                    Collections.singletonList(localNodeName),
                    null,
                    null,
                    null,
                    null,
                    null);

            optRsc = getResourceByPathOrName(resources, volumePath);
        } catch (ApiException apiEx) {
            // couldn't query linstor controller
            logger.error(apiEx.getBestMessage());
            return false;
        }


        if (optRsc.isPresent()) {
            Resource rsc = optRsc.get();

            final boolean liveMigrateApi;
            try {
                liveMigrateApi = LinstorUtil.supportsLiveMigrateApi(api);
            } catch (ApiException apiEx) {
                // don't guess the API level: the connect may have used the other one
                logger.error("Linstor: unable to query controller version, not disconnecting {}: {}",
                        rsc.getName(), apiEx.getBestMessage());
                return false;
            }

            if (liveMigrateApi) {
                unmakeAvailable(api, rsc.getName());
            // if it is a non DRBD resource(shared) we need to check if we are the last active one
            // on live migrate, we can have 2 active resources at the same time
            } else if (rsc.getLayerObject().getDrbd() == null) {
                deleteUnusedSharedResources(api, rsc);
            } else {
                try {
                    String inUseNode = LinstorUtil.isResourceInUse(api, rsc.getName());
                    if (inUseNode != null && !inUseNode.equalsIgnoreCase(localNodeName)) {
                        removeTwoPrimariesProps(api, inUseNode, rsc.getName());
                    }
                } catch (ApiException apiEx) {
                    logger.error(apiEx.getBestMessage());
                    // do not fail here as removing allow-two-primaries property or deleting diskless isn't fatal
                }

                try {
                    // if diskless resource remove it, in the worst case it will be transformed to a tiebreaker
                    if (rsc.getFlags() != null &&
                            rsc.getFlags().contains(ApiConsts.FLAG_DRBD_DISKLESS) &&
                            !rsc.getFlags().contains(ApiConsts.FLAG_TIE_BREAKER)) {
                        ApiCallRcList delAnswers = api.resourceDelete(rsc.getName(), localNodeName, true);
                        logLinstorAnswers(delAnswers);
                    }
                } catch (ApiException apiEx) {
                    logger.error(apiEx.getBestMessage());
                    // do not fail here as removing allow-two-primaries property or deleting diskless isn't fatal
                }
            }

            return true;
        }

        logger.warn("Linstor: Couldn't find resource for this path: {}", volumePath);
        return false;
    }

    @Override
    public boolean disconnectPhysicalDisk(String volumePath, KVMStoragePool pool)
    {
        logger.debug("Linstor: disconnectPhysicalDisk {}:{}", pool.getUuid(), volumePath);
        if (MapStorageUuidToStoragePool.containsValue(pool)) {
            return tryDisconnectLinstor(volumePath, pool);
        }
        return false;
    }

    @Override
    public boolean disconnectPhysicalDisk(Map<String, String> volumeToDisconnect)
    {
        // as of now this is only relevant for iscsi targets
        logger.info("Linstor: disconnectPhysicalDisk(Map<String, String> volumeToDisconnect) called?");
        return false;
    }

    private Optional<ResourceWithVolumes> getResourceByPathOrName(
            final List<ResourceWithVolumes> resources, String path) {
        return resources.stream()
            .filter(rsc -> getLinstorRscName(path).equalsIgnoreCase(rsc.getName()) ||
                    path.equals(LinstorUtil.formatDrbdByResDevicePath(rsc.getName())) ||
                    rsc.getVolumes().stream().anyMatch(v -> path.equals(v.getDevicePath())))
            .findFirst();
    }

    /**
     * disconnectPhysicalDiskByPath is called after e.g. a live migration.
     * The problem is we have no idea just from the path to which linstor-controller
     * this resource would belong to. But as it should be highly unlikely that someone
     * uses more than one linstor-controller to manage resource on the same kvm host.
     * We will just take the first stored storagepool.
     */
    @Override
    public boolean disconnectPhysicalDiskByPath(String localPath)
    {
        // get first storage pool from the map, as we don't know any better:
        Optional<KVMStoragePool> optFirstPool = MapStorageUuidToStoragePool.values().stream().findFirst();
        if (optFirstPool.isPresent())
        {
            logger.debug("Linstor: disconnectPhysicalDiskByPath " + localPath);
            final KVMStoragePool pool = optFirstPool.get();

            return tryDisconnectLinstor(localPath, pool);
        }
        return false;
    }

    /**
     * Decrements the aux property key for template resource and deletes or just deletes if not template resource.
     * @param api
     * @param rscName
     * @param rscGrpName
     * @return
     * @throws ApiException
     */
    private boolean deRefOrDeleteResource(DevelopersApi api, String rscName, String rscGrpName) throws ApiException {
        boolean deleted = false;
        List<ResourceDefinition> existingRDs = LinstorUtil.getRDListStartingWith(api, rscName);
        for (ResourceDefinition rd : existingRDs) {
            int expectedProps = 0; // if it is a non template resource, we don't expect any _cs-template-for- prop
            String propKey = LinstorUtil.getTemplateForAuxPropKey(rscGrpName);
            if (rd.getProps().containsKey(propKey)) {
                ResourceDefinitionModify rdm = new ResourceDefinitionModify();
                rdm.deleteProps(Collections.singletonList(propKey));
                api.resourceDefinitionModify(rd.getName(), rdm);
                expectedProps = 1;
            }

            // if there is only one template-for property left for templates, the template isn't needed anymore
            // or if it isn't a template anyway, it will not have this Aux property
            // _cs-template-for- properties work like a ref-count.
            long remainingTemplateRefs = rd.getProps().keySet().stream()
                    .filter(key -> key.startsWith("Aux/" + LinstorUtil.CS_TEMPLATE_FOR_PREFIX))
                    .count();
            if (remainingTemplateRefs == expectedProps) {
                // Surface the legacy case where a resource has zero `_cs-template-for-` aux
                // properties even though we never decremented one — that's a template predating
                // the ref-count convention, or a stale orphan. Logging before deletion lets
                // operators audit how many such orphans existed at upgrade time.
                if (expectedProps == 0) {
                    logger.info("Linstor: deleting resource {} which has no _cs-template-for- aux properties " +
                                    "(legacy template predating the ref-count convention, or a stale orphan). " +
                                    "Resource group context: {}", rd.getName(), rscGrpName);
                }
                ApiCallRcList answers = api.resourceDefinitionDelete(rd.getName());
                checkLinstorAnswersThrow(answers);
                deleted = true;

                // LINSTOR can return success here while the resource lingers in DELETING state
                // on the controller (down peer, lost quorum, etc.). Confirm it's actually gone
                // — if not, log a WARN so operators can clear it manually. Don't throw: the
                // CloudStack-side accounting has already moved on.
                if (!LinstorUtil.waitForResourceDefinitionDeleted(api, rd.getName(),
                        LinstorUtil.DEFAULT_RD_DELETE_VERIFY_TIMEOUT_MILLIS)) {
                    logger.warn("Linstor: resource {} still present {}ms after delete returned success — " +
                            "may be stuck in DELETING. Check the LINSTOR controller (linstor resource list).",
                            rd.getName(), LinstorUtil.DEFAULT_RD_DELETE_VERIFY_TIMEOUT_MILLIS);
                }
            }
        }
        return deleted;
    }

    @Override
    public boolean deletePhysicalDisk(String name, KVMStoragePool pool, Storage.ImageFormat format)
    {
        logger.debug("Linstor: deletePhysicalDisk " + name);
        final DevelopersApi api = getLinstorAPI(pool);
        final String rscName = getLinstorRscName(name);
        final LinstorStoragePool linstorPool = (LinstorStoragePool) pool;
        String rscGrpName = linstorPool.getResourceGroup();

        try {
            return deRefOrDeleteResource(api, rscName, rscGrpName);
        } catch (ApiException apiEx) {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    @Override
    public KVMPhysicalDisk createDiskFromTemplate(
        KVMPhysicalDisk template,
        String name,
        QemuImg.PhysicalDiskFormat format,
        Storage.ProvisioningType provisioningType,
        long size,
        KVMStoragePool destPool,
        int timeout,
        byte[] passphrase)
    {
        logger.info("Linstor: createDiskFromTemplate");
        return copyPhysicalDisk(template, name, destPool, timeout);
    }

    @Override
    public List<KVMPhysicalDisk> listPhysicalDisks(String storagePoolUuid, KVMStoragePool pool)
    {
        logger.debug("Linstor: listPhysicalDisks for pool {}", storagePoolUuid);
        final DevelopersApi api = getLinstorAPI(pool);
        final LinstorStoragePool linstorPool = (LinstorStoragePool) pool;
        final String rscGroup = linstorPool.getResourceGroup();
        List<KVMPhysicalDisk> disks = new ArrayList<>();
        try {
            List<ResourceDefinition> rscDfns = LinstorUtil.getRDListStartingWith(api, LinstorUtil.RSC_PREFIX);
            for (ResourceDefinition rscDfn : rscDfns) {
                if (rscGroup != null && !rscGroup.equalsIgnoreCase(rscDfn.getResourceGroupName())) {
                    continue;
                }
                String name = rscDfn.getName().substring(LinstorUtil.RSC_PREFIX.length());
                try {
                    disks.add(getPhysicalDisk(name, pool));
                } catch (Exception e) {
                    logger.warn("Linstor: skipping resource {} while listing pool {}: {}",
                            rscDfn.getName(), storagePoolUuid, e.getMessage());
                }
            }
        } catch (ApiException apiEx) {
            logger.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
        return disks;
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDisk(
        KVMPhysicalDisk disk,
        String name,
        QemuImg.PhysicalDiskFormat format,
        long size,
        KVMStoragePool destPool)
    {
        throw new UnsupportedOperationException("Copying a template from disk is not supported in this configuration.");
    }

    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout) {
        return copyPhysicalDisk(disk, name, destPool, timeout, null, null, null);
    }

    /**
     * Checks if the given disk is the SystemVM template, by checking its properties file in the same directory.
     * The initial systemvm template resource isn't created on the management server, but
     * we now need to know if the systemvm template is used, while copying.
     * @param disk
     * @return True if it is the systemvm template disk, else false.
     */
    private static boolean isSystemTemplate(KVMPhysicalDisk disk) {
        Path diskPath = Paths.get(disk.getPath());
        Path propFile = diskPath.getParent().resolve("template.properties");
        if (Files.exists(propFile)) {
            java.util.Properties templateProps = new java.util.Properties();
            try (FileInputStream in = new FileInputStream(propFile.toFile())) {
                templateProps.load(in);
                String desc = templateProps.getProperty("description");
                if (desc != null && desc.startsWith("SystemVM Template")) {
                    return true;
                }
            } catch (IOException e) {
                return false;
            }
        }
        return false;
    }

    /**
     * Conditionally sets the correct aux properties for templates or basic resources.
     * @param api
     * @param srcDisk
     * @param destPool
     * @param name
     */
    private void setRscDfnAuxProperties(
            DevelopersApi api, KVMPhysicalDisk srcDisk, KVMStoragePool destPool, String name) {
        // if it is the initial systemvm disk copy, we need to apply the _cs-template-for property.
        if (isSystemTemplate(srcDisk)) {
            applyAuxProps(api, name, "SystemVM Template", null);
            LinstorStoragePool linPool = (LinstorStoragePool) destPool;
            final String rscName = getLinstorRscName(name);
            try {
                LinstorUtil.setAuxTemplateForProperty(api, rscName, linPool.getResourceGroup());
            } catch (ApiException apiExc) {
                logger.error("Error setting aux template for property for {}", rscName);
                logLinstorAnswers(apiExc.getApiCallRcList());
            }
        } else {
            applyAuxProps(api, name, srcDisk.getDispName(), srcDisk.getVmName());
        }
    }

    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPools, int timeout, byte[] srcPassphrase, byte[] destPassphrase, Storage.ProvisioningType provisioningType)
    {
        logger.debug("Linstor.copyPhysicalDisk: {} -> {}", disk.getPath(), name);
        final QemuImg.PhysicalDiskFormat sourceFormat = disk.getFormat();
        final String sourcePath = disk.getPath();

        final QemuImgFile srcFile = new QemuImgFile(sourcePath, sourceFormat);

        final KVMPhysicalDisk dstDisk = destPools.createPhysicalDisk(
            name, QemuImg.PhysicalDiskFormat.RAW, provisioningType, disk.getVirtualSize(), null);

        final DevelopersApi api = getLinstorAPI(destPools);
        setRscDfnAuxProperties(api, disk, destPools, dstDisk.getName());

        logger.debug("Linstor.copyPhysicalDisk: dstPath: {}", dstDisk.getPath());
        final QemuImgFile destFile = new QemuImgFile(dstDisk.getPath());
        destFile.setFormat(dstDisk.getFormat());
        destFile.setSize(disk.getVirtualSize());

        boolean zeroedDevice = LinstorUtil.resourceSupportZeroBlocks(destPools, getLinstorRscName(dstDisk.getName()));
        try {
            final QemuImg qemu = new QemuImg(timeout, zeroedDevice, true);
            qemu.convert(srcFile, destFile);
        } catch (QemuImgException | LibvirtException e) {
            logger.error(e);
            destPools.deletePhysicalDisk(name, Storage.ImageFormat.RAW);
            throw new CloudRuntimeException("Failed to copy " + disk.getPath() + " to " + name);
        }

        return dstDisk;
    }

    @Override
    public boolean refresh(KVMStoragePool pool)
    {
        logger.debug("Linstor: refresh");
        return true;
    }

    @Override
    public boolean createFolder(String uuid, String path) {
        return createFolder(uuid, path, null);
    }

    @Override
    public boolean createFolder(String uuid, String path, String localPath) {
        throw new UnsupportedOperationException("A folder cannot be created in this configuration.");
    }

    @Override
    public KVMPhysicalDisk createDiskFromTemplateBacking(
        KVMPhysicalDisk template,
        String name,
        QemuImg.PhysicalDiskFormat format,
        long size,
        KVMStoragePool destPool,
        int timeout, byte[] passphrase)
    {
        logger.debug("Linstor: createDiskFromTemplateBacking");
        return null;
    }

    private void fileExistsOrThrow(String templateFilePath) {
        File sourceFile = new File(templateFilePath);
        if (!sourceFile.exists()) {
            throw new CloudRuntimeException("Direct download template file " + sourceFile +
                    " does not exist on this host");
        }
    }

    private String getFinalDirectDownloadPath(String templateFilePath, KVMStoragePool destPool) {
        String finalSourcePath = templateFilePath;
        if (TemplateDownloaderUtil.isTemplateExtractable(templateFilePath)) {
            finalSourcePath = templateFilePath.substring(0, templateFilePath.lastIndexOf('.'));
            LibvirtStorageAdaptor.extractDownloadedTemplate(templateFilePath, destPool, finalSourcePath);
        }
        return finalSourcePath;
    }

    private void applyAuxProps(DevelopersApi api, String csPath, String csName, String csVMName) {
        final String rscName = getLinstorRscName(csPath);
        try {
            LinstorUtil.applyAuxProps(api, rscName, csName, csVMName);
        } catch (ApiException apiExc) {
            logger.error(String.format("Error setting aux properties for %s", rscName));
            logLinstorAnswers(apiExc.getApiCallRcList());
        }
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDirectDownloadFile(String templateFilePath, String destTemplatePath,
                                                                KVMStoragePool destPool, Storage.ImageFormat format,
                                                                int timeout)
    {
        logger.debug("Linstor: createTemplateFromDirectDownloadFile");

        fileExistsOrThrow(templateFilePath);
        String name = UUID.randomUUID().toString();

        String finalSourcePath = getFinalDirectDownloadPath(templateFilePath, destPool);

        File finalSourceFile = new File(finalSourcePath);
        final KVMPhysicalDisk dstDisk = destPool.createPhysicalDisk(
                name, QemuImg.PhysicalDiskFormat.RAW, Storage.ProvisioningType.THIN, finalSourceFile.length(), null);

        final DevelopersApi api = getLinstorAPI(destPool);
        applyAuxProps(api, name, finalSourceFile.getName(), null);

        Script.runSimpleBashScript(
                String.format("dd if=\"%s\" of=\"%s\" bs=64k conv=nocreat,sparse oflag=direct",
                        finalSourcePath, dstDisk.getPath()));

        Script.runSimpleBashScript("rm " + finalSourcePath);
        return dstDisk;
    }

    public long getCapacity(LinstorStoragePool pool) {
        final String rscGroupName = pool.getResourceGroup();
        // Agent side: no per-pool token config; fall back to the host's auth.json (or unauthenticated).
        return LinstorUtil.getCapacityBytes(pool.getSourceHost(), rscGroupName, null, pool.isInsecureSsl());
    }

    public long getAvailable(LinstorStoragePool pool) {
        DevelopersApi linstorApi = getLinstorAPI(pool);
        final String rscGroupName = pool.getResourceGroup();
        try {
            final long free = LinstorUtil.getFreeCapacityBytes(linstorApi, rscGroupName);
            logger.debug("Linstor: getAvailable() -> " + free);
            return free;
        } catch (ApiException apiEx) {
            logger.error(apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    public long getUsed(LinstorStoragePool pool) {
        DevelopersApi linstorApi = getLinstorAPI(pool);
        final String rscGroupName = pool.getResourceGroup();
        try {
            final long used = LinstorUtil.getUsedCapacityBytes(linstorApi, rscGroupName);
            logger.debug("Linstor: getUsed() -> " + used);
            return used;
        } catch (ApiException apiEx) {
            logger.error(apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    public boolean isNodeOnline(LinstorStoragePool pool, String nodeName) {
        DevelopersApi linstorApi = getLinstorAPI(pool);
        try {
            List<Node> node = linstorApi.nodeList(Collections.singletonList(nodeName), Collections.emptyList(), null, null);
            if (node == null || node.isEmpty()) {
                return false;
            }

            return Node.ConnectionStatusEnum.ONLINE.equals(node.get(0).getConnectionStatus());
        } catch (ApiException apiEx) {
            logger.error(apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }
}
