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
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.libvirt.LibvirtException;

import com.cloud.agent.api.to.DiskTO;
import com.cloud.host.Host;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.ProvisioningType;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.OutputInterpreter;
import com.cloud.utils.script.Script;

/**
 * Serves {@link StoragePoolType#OntapFC} pools.
 *
 * <p>A volume is a LUN addressed as {@code /<targetWwpn>/<lunWwid>}. Unlike iSCSI there is no session to log in
 * to: once the ONTAP igroup maps the host's WWPNs, the LUN is visible on the fabric. This adaptor therefore:
 * <ol>
 *   <li>discovers the host's online FC WWPNs for {@code host.fc.wwpns} (ONTAP-only, no change to
 *       {@code LibvirtComputingResource});</li>
 *   <li>rescans only the SCSI hosts that are backed by an FC HBA, so new LUNs appear without touching
 *       iSCSI or local SCSI hosts;</li>
 *   <li>waits, with a bounded poll, for the {@code /dev/disk/by-id/wwn-0x<naa>} device to appear;</li>
 *   <li>on release, removes only that LUN's SCSI paths (or its own multipath map and slaves).</li>
 * </ol>
 *
 * <p>This must stay in the {@code com.cloud.hypervisor.kvm.storage} package: {@link KVMStoragePoolManager}
 * discovers adaptors by a Reflections scan of that package alone, and an unregistered type silently
 * falls back to {@link LibvirtStorageAdaptor} rather than failing at startup.
 */
public class OntapFcStorageAdaptor implements StorageAdaptor {

    protected Logger logger = LogManager.getLogger(getClass());
    private static final Map<String, KVMStoragePool> MAP_STORAGE_UUID_TO_STORAGE_POOL = new HashMap<>();

    private static final String SYS_FC_HOST = "/sys/class/fc_host";
    private static final String SYS_SCSI_HOST = "/sys/class/scsi_host";
    private static final String SYS_BLOCK = "/sys/block";
    private static final String DEV_BY_ID = "/dev/disk/by-id";
    private static final String FC_HOST_PREFIX = "host";
    private static final String PORT_NAME = "port_name";
    private static final String PORT_STATE = "port_state";
    private static final String PORT_STATE_ONLINE = "Online";
    private static final String SCSI_RESCAN_ALL_CHANNELS_TARGETS_LUNS = "- - -";

    private static final String WWN_NAME_PREFIX = "wwn-0x";

    /**
     * A LUN WWID is NetApp's NAA prefix (type 6, OUI 00a098, vendor nibble 0) followed by the hex of
     * a 12-character serial: 32 hex digits.
     * Anchoring on the prefix is what stops this adaptor claiming another vendor's WWN device
     * when KVMStoragePoolManager.disconnectPhysicalDiskByPath scans every adaptor.
     */
    private static final String NETAPP_NAA_PREFIX = "600a0980";
    private static final Pattern LUN_WWID = Pattern.compile(NETAPP_NAA_PREFIX + "[0-9a-f]{24}");
    private static final Pattern WWPN_HEX = Pattern.compile("[0-9a-f]{16}");

    private static final int DEVICE_WAIT_TRIES = 15;
    private static final long DEVICE_WAIT_INTERVAL_MS = 1000L;

    private final Path fcHostRoot;
    private final Path scsiHostRoot;
    private final Path sysBlockRoot;
    private final Path byIdRoot;
    private final int waitTries;
    private final long waitIntervalMs;

    public OntapFcStorageAdaptor() {
        this(Paths.get(SYS_FC_HOST), Paths.get(SYS_SCSI_HOST), Paths.get(SYS_BLOCK), Paths.get(DEV_BY_ID),
                DEVICE_WAIT_TRIES, DEVICE_WAIT_INTERVAL_MS);
    }

    /** Test seam: lets the sysfs roots, the poll bound and the poll interval be controlled. */
    OntapFcStorageAdaptor(Path fcHostRoot, Path scsiHostRoot, Path sysBlockRoot, Path byIdRoot,
                          int waitTries, long waitIntervalMs) {
        this.fcHostRoot = fcHostRoot;
        this.scsiHostRoot = scsiHostRoot;
        this.sysBlockRoot = sysBlockRoot;
        this.byIdRoot = byIdRoot;
        this.waitTries = waitTries;
        this.waitIntervalMs = waitIntervalMs;
    }

    @Override
    public StoragePoolType getStoragePoolType() {
        return StoragePoolType.OntapFC;
    }

    /**
     * Creates the pool and reports the host's online FC WWPNs in its details as {@code host.fc.wwpns}.
     * A host without an online FC port still gets a pool; the missing WWPNs are logged and the failure
     * surfaces later, with a clear message, when the igroup is built in grantAccess.
     */
    @Override
    public KVMStoragePool createStoragePool(String uuid, String host, int port, String path, String userInfo,
                                            StoragePoolType storagePoolType, Map<String, String> details, boolean isPrimaryStorage) {
        List<String> wwpns = discoverOnlineFcWwpns(fcHostRoot);
        if (wwpns.isEmpty()) {
            logger.warn("No online FC ports found for ONTAP FC pool {}; {} will not be reported", uuid, Host.HOST_FC_WWPNS);
        }
        Map<String, String> poolDetails = wwpns.isEmpty()
                ? Collections.emptyMap()
                : Collections.singletonMap(Host.HOST_FC_WWPNS, String.join(",", wwpns));

        OntapFcStoragePool storagePool = new OntapFcStoragePool(uuid, host, port, storagePoolType, this, poolDetails);
        MAP_STORAGE_UUID_TO_STORAGE_POOL.put(uuid, storagePool);
        return storagePool;
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid) {
        return MAP_STORAGE_UUID_TO_STORAGE_POOL.get(uuid);
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid, boolean refreshInfo) {
        return MAP_STORAGE_UUID_TO_STORAGE_POOL.get(uuid);
    }

    @Override
    public boolean deleteStoragePool(String uuid) {
        return MAP_STORAGE_UUID_TO_STORAGE_POOL.remove(uuid) != null;
    }

    @Override
    public boolean deleteStoragePool(KVMStoragePool pool) {
        return deleteStoragePool(pool.getUuid());
    }

    @Override
    public KVMPhysicalDisk getPhysicalDisk(String volumeUuid, KVMStoragePool pool) {
        String devicePath = getDeviceById(getLunWwid(volumeUuid));

        KVMPhysicalDisk physicalDisk = new KVMPhysicalDisk(devicePath, volumeUuid, pool);
        physicalDisk.setFormat(PhysicalDiskFormat.RAW);

        long deviceSize = getDeviceSize(devicePath);

        physicalDisk.setSize(deviceSize);
        physicalDisk.setVirtualSize(deviceSize);

        return physicalDisk;
    }

    @Override
    public boolean connectPhysicalDisk(String volumePath, KVMStoragePool pool, Map<String, String> details, boolean isVMMigrate) {
        String lunWwid = getLunWwid(volumePath);
        rescanFcHosts();
        if (isMultipathdRunning()) {
            // Ask multipathd to pick up the new path so the map is built before the bounded wait below.
            String reload = runCommand("multipath", "-r");
            if (reload != null) {
                logger.warn("multipath -r returned: {}", reload);
            }
        }

        String devicePath = getDeviceById(lunWwid);
        if (!waitForDeviceToAppear(devicePath)) {
            logger.warn("FC device for LUN {} at {} did not become available after {} attempts",
                    lunWwid, volumePath, waitTries);
            return false;
        }
        return true;
    }

    @Override
    public boolean disconnectPhysicalDisk(String volumePath, KVMStoragePool pool) {
        return disconnectLun(getLunWwid(volumePath));
    }

    @Override
    public boolean disconnectPhysicalDisk(Map<String, String> volumeToDisconnect) {
        String path = volumeToDisconnect.get(DiskTO.IQN);
        if (path == null) {
            return false;
        }
        return disconnectLun(getLunWwid(path));
    }

    /**
     * Claims only the by-id devices this adaptor hands out, and only when the device is backed by an FC HBA.
     *
     * Returning false for anything else is required by the {@link StorageAdaptor} contract:
     * {@code KVMStoragePoolManager.disconnectPhysicalDiskByPath} scans every adaptor and stops at the first
     * one that claims the path. iSCSI-backed devices are therefore left to the iSCSI adaptor.
     */
    @Override
    public boolean disconnectPhysicalDiskByPath(String localPath) {
        if (!isOntapDevicePath(localPath)) {
            return false;
        }

        String kernelDevice = resolveKernelDevice(localPath);
        if (kernelDevice == null) {
            logger.info("Device {} is already gone, nothing to disconnect", localPath);
            return true;
        }

        if (!isFcBacked(kernelDevice)) {
            logger.debug("Device {} ({}) is not backed by an FC HBA, not claiming it", localPath, kernelDevice);
            return false;
        }

        return disconnectLun(localPath.substring(byIdWwnPrefix().length()));
    }

    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout) {
        return copyPhysicalDisk(disk, name, destPool, timeout, null, null, null);
    }

    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk srcDisk, String destVolumeUuid, KVMStoragePool destPool,
                                            int timeout, byte[] srcPassphrase, byte[] destPassphrase, ProvisioningType provisioningType) {
        KVMStoragePool srcPool = srcDisk.getPool();
        QemuImgFile srcFile = srcPool.getType() == StoragePoolType.RBD
                ? new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(srcPool, srcDisk.getPath()), srcDisk.getFormat())
                : new QemuImgFile(srcDisk.getPath(), srcDisk.getFormat());

        KVMPhysicalDisk destDisk = destPool.getPhysicalDisk(destVolumeUuid);
        QemuImgFile destFile = new QemuImgFile(destDisk.getPath(), destDisk.getFormat());

        try {
            new QemuImg(timeout).convert(srcFile, destFile);

            // A small template can still be sitting in the page cache when convert returns. The LUN
            // is disconnected right after a copy, so without an explicit flush that data would never
            // reach the array and the copy would be reported successful while the LUN stayed empty.
            flushToDevice(destDisk.getPath());
        } catch (QemuImgException | LibvirtException ex) {
            String msg = "Failed to copy data from " + srcDisk.getPath() + " to " + destDisk.getPath()
                    + ". The error was the following: " + ex.getMessage();
            logger.error(msg);
            throw new CloudRuntimeException(msg);
        }

        return destPool.getPhysicalDisk(destVolumeUuid);
    }

    @Override
    public boolean refresh(KVMStoragePool pool) {
        return true;
    }

    @Override
    public KVMPhysicalDisk createPhysicalDisk(String volumeUuid, KVMStoragePool pool, PhysicalDiskFormat format,
                                              ProvisioningType provisioningType, long size, byte[] passphrase) {
        throw new UnsupportedOperationException("Creating a physical disk is not supported; ONTAP LUNs are provisioned by the management server.");
    }

    @Override
    public boolean deletePhysicalDisk(String volumeUuid, KVMStoragePool pool, Storage.ImageFormat format) {
        throw new UnsupportedOperationException("Deleting a physical disk is not supported; ONTAP LUNs are removed by the management server.");
    }

    @Override
    public List<KVMPhysicalDisk> listPhysicalDisks(String storagePoolUuid, KVMStoragePool pool) {
        throw new UnsupportedOperationException("Listing disks is not supported for this configuration.");
    }

    @Override
    public KVMPhysicalDisk createDiskFromTemplate(KVMPhysicalDisk template, String name, PhysicalDiskFormat format,
                                                  ProvisioningType provisioningType, long size, KVMStoragePool destPool,
                                                  int timeout, byte[] passphrase) {
        throw new UnsupportedOperationException("Creating a disk from a template is not supported for this configuration.");
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDisk(KVMPhysicalDisk disk, String name, PhysicalDiskFormat format, long size, KVMStoragePool destPool) {
        throw new UnsupportedOperationException("Creating a template from a disk is not supported for this configuration.");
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
    public KVMPhysicalDisk createDiskFromTemplateBacking(KVMPhysicalDisk template, String name, PhysicalDiskFormat format,
                                                         long size, KVMStoragePool destPool, int timeout, byte[] passphrase) {
        return null;
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDirectDownloadFile(String templateFilePath, String destTemplatePath,
                                                                KVMStoragePool destPool, Storage.ImageFormat format, int timeout) {
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // HBA discovery
    // ---------------------------------------------------------------------------------------------

    /**
     * Returns the normalized WWPNs of every online FC port, sorted and de-duplicated.
     * Offline ports and ports whose sysfs value is not a WWPN are skipped.
     */
    List<String> discoverOnlineFcWwpns(Path root) {
        if (!Files.isDirectory(root)) {
            logger.warn("FC host root {} does not exist; no FC ports discovered", root);
            return Collections.emptyList();
        }

        Set<String> wwpns = new TreeSet<>();
        try (DirectoryStream<Path> hostDirs = Files.newDirectoryStream(root, FC_HOST_PREFIX + "*")) {
            for (Path hostDir : hostDirs) {
                if (!PORT_STATE_ONLINE.equalsIgnoreCase(readSysfsValue(hostDir.resolve(PORT_STATE)))) {
                    continue;
                }
                String wwpn = normalizeWwpn(readSysfsValue(hostDir.resolve(PORT_NAME)));
                if (wwpn == null) {
                    logger.warn("Ignoring FC port {}: its port_name is not a WWPN", hostDir);
                    continue;
                }
                wwpns.add(wwpn);
            }
        } catch (IOException ex) {
            logger.warn("Unable to enumerate FC ports under {}: {}", root, ex.getMessage());
            return Collections.emptyList();
        }
        return new ArrayList<>(wwpns);
    }

    /**
     * Converts a sysfs WWPN such as {@code 0x10000000c9aabb01} (or {@code 10:00:00:00:c9:aa:bb:01}) into the
     * colon-separated lower-case form used everywhere else. Returns null when the value is not a WWPN.
     */
    static String normalizeWwpn(String raw) {
        if (raw == null) {
            return null;
        }
        String hex = raw.trim().toLowerCase(Locale.ROOT).replace(":", "");
        if (hex.startsWith("0x")) {
            hex = hex.substring(2);
        }
        if (!WWPN_HEX.matcher(hex).matches()) {
            return null;
        }
        StringBuilder wwpn = new StringBuilder(23);
        for (int i = 0; i < hex.length(); i += 2) {
            if (i > 0) {
                wwpn.append(':');
            }
            wwpn.append(hex, i, i + 2);
        }
        return wwpn.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // Rescan, wait and teardown
    // ---------------------------------------------------------------------------------------------

    /**
     * Asks the kernel to rescan the SCSI host behind each FC HBA. Only {@code scsi_host} entries that have a
     * matching {@code fc_host} are written, so iSCSI, virtual and local SCSI hosts are never rescanned.
     */
    void rescanFcHosts() {
        List<String> fcHostNames = listFcHostNames();
        for (String name : fcHostNames) {
            Path scan = scsiHostRoot.resolve(name).resolve("scan");
            if (!Files.exists(scan)) {
                logger.debug("No scan entry for FC-backed SCSI host {}", name);
                continue;
            }
            writeSysfsValue(scan, SCSI_RESCAN_ALL_CHANNELS_TARGETS_LUNS);
        }
    }

    private List<String> listFcHostNames() {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(fcHostRoot)) {
            return names;
        }
        try (DirectoryStream<Path> hostDirs = Files.newDirectoryStream(fcHostRoot, FC_HOST_PREFIX + "*")) {
            for (Path hostDir : hostDirs) {
                names.add(hostDir.getFileName().toString());
            }
        } catch (IOException ex) {
            logger.warn("Unable to enumerate FC hosts under {}: {}", fcHostRoot, ex.getMessage());
        }
        return names;
    }

    /**
     * Releases one LUN. Multipath LUNs have their own map flushed and only their own slaves removed;
     * plain FC paths have their own SCSI device removed. Sibling LUNs are never touched.
     */
    boolean disconnectLun(String lunWwid) {
        String devicePath = getDeviceById(lunWwid);
        String kernelDevice = resolveKernelDevice(devicePath);

        if (kernelDevice == null) {
            logger.info("Device {} for LUN {} is already gone; nothing to disconnect", devicePath, lunWwid);
            return true;
        }
        if (!isFcBacked(kernelDevice)) {
            logger.warn("Refusing to remove device {} for LUN {}: it is not backed by an FC HBA", kernelDevice, lunWwid);
            return false;
        }

        if (isDmDevice(kernelDevice)) {
            if (!mapBelongsToLun(kernelDevice, lunWwid)) {
                logger.warn("Refusing to flush multipath map {} for LUN {}: its WWID does not match", kernelDevice, lunWwid);
                return false;
            }
            String mapName = readSysfsValue(sysBlockRoot.resolve(kernelDevice).resolve("dm").resolve("name"));
            if (mapName == null) {
                logger.warn("Unable to read the multipath map name of {} for LUN {}", kernelDevice, lunWwid);
                return false;
            }
            String flushResult = runCommand("multipath", "-f", mapName);
            if (flushResult != null) {
                // The slaves are left in place: removing them under a live map would fail I/O for the other paths.
                logger.warn("multipath -f {} failed for LUN {}: {}", mapName, lunWwid, flushResult);
                return false;
            }
            for (String slave : listSlaves(kernelDevice)) {
                removeScsiDevice(slave);
            }
        } else {
            removeScsiDevice(kernelDevice);
        }

        if (!waitForDeviceToDisappear(devicePath)) {
            logger.warn("FC device for LUN {} is still present after {} attempts", lunWwid, waitTries);
            return false;
        }
        logger.info("Released FC LUN {}", lunWwid);
        return true;
    }

    /**
     * A device is FC-backed when every underlying SCSI disk sits under an {@code hostN} that is a real FC HBA.
     * For a multipath device the underlying disks are its slaves.
     */
    private boolean isFcBacked(String kernelDevice) {
        List<String> disks = isDmDevice(kernelDevice) ? listSlaves(kernelDevice) : Collections.singletonList(kernelDevice);
        if (disks.isEmpty()) {
            return false;
        }
        for (String disk : disks) {
            if (!isFcScsiDisk(disk)) {
                return false;
            }
        }
        return true;
    }

    private boolean isFcScsiDisk(String kernelDisk) {
        try {
            Path deviceLink = sysBlockRoot.resolve(kernelDisk).resolve("device");
            if (!Files.exists(deviceLink)) {
                return false;
            }
            for (Path element : deviceLink.toRealPath()) {
                String name = element.toString();
                if (name.startsWith(FC_HOST_PREFIX) && name.substring(FC_HOST_PREFIX.length()).matches("\\d+")
                        && Files.isDirectory(fcHostRoot.resolve(name))) {
                    return true;
                }
            }
        } catch (IOException ex) {
            logger.debug("Unable to resolve the SCSI path of {}: {}", kernelDisk, ex.getMessage());
        }
        return false;
    }

    private boolean isDmDevice(String kernelDevice) {
        return Files.isDirectory(sysBlockRoot.resolve(kernelDevice).resolve("dm"));
    }

    private boolean mapBelongsToLun(String kernelDevice, String lunWwid) {
        String uuid = readSysfsValue(sysBlockRoot.resolve(kernelDevice).resolve("dm").resolve("uuid"));
        return uuid != null && uuid.endsWith(lunWwid);
    }

    /** @return the kernel names of the SCSI disks under a device-mapper device, or an empty list */
    private List<String> listSlaves(String kernelDevice) {
        List<String> slaves = new ArrayList<>();
        File[] entries = sysBlockRoot.resolve(kernelDevice).resolve("slaves").toFile().listFiles();
        if (entries != null) {
            for (File entry : entries) {
                slaves.add(entry.getName());
            }
        }
        Collections.sort(slaves);
        return slaves;
    }

    /**
     * Removes a single SCSI device from the kernel through sysfs. The kernel removes the device's udev
     * aliases once it processes the delete.
     */
    private void removeScsiDevice(String kernelDevice) {
        Path deleteFile = sysBlockRoot.resolve(kernelDevice).resolve("device").resolve("delete");
        if (!Files.exists(deleteFile)) {
            logger.warn("No sysfs delete entry for device {}; cannot remove it", kernelDevice);
            return;
        }
        writeSysfsValue(deleteFile, "1");
        logger.info("Removed SCSI device {} via sysfs", kernelDevice);
    }

    private boolean waitForDeviceToAppear(String devicePath) {
        for (int attempt = 0; attempt < waitTries; attempt++) {
            if (getDeviceSize(devicePath) > 0) {
                return true;
            }
            if (attempt + 1 < waitTries && !sleepBetweenAttempts()) {
                return false;
            }
        }
        return false;
    }

    private boolean waitForDeviceToDisappear(String devicePath) {
        for (int attempt = 0; attempt < waitTries; attempt++) {
            if (getDeviceSize(devicePath) == 0) {
                return true;
            }
            if (attempt + 1 < waitTries && !sleepBetweenAttempts()) {
                return false;
            }
        }
        return false;
    }

    private boolean sleepBetweenAttempts() {
        try {
            Thread.sleep(waitIntervalMs);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean isMultipathdRunning() {
        return runCommand("multipathd", "show", "status") == null;
    }

    /**
     * Runs an external command. Returns null on success, or the command output describing the failure.
     * Kept as a single seam so the teardown and poll logic can be tested without a host.
     */
    protected String runCommand(String... command) {
        Script script = new Script(true, command[0], 0, logger);
        for (int i = 1; i < command.length; i++) {
            script.add(command[i]);
        }
        return script.execute();
    }

    /**
     * @return the device size in bytes, or 0 if the device is absent or not a block device
     */
    protected long getDeviceSize(String devicePath) {
        Path path = Paths.get(devicePath);

        if (!Files.exists(path)) {
            logger.debug("Device does not exist yet: {}", devicePath);
            return 0L;
        }
        if (Files.isRegularFile(path)) {
            // A plain file here means something wrote to the device name before the LUN appeared;
            // treating it as a disk would silently back a volume with local storage.
            logger.warn("Found a regular file at {} where a block device was expected; it must be removed manually", devicePath);
            return 0L;
        }

        Script command = new Script(true, "blockdev", 0, logger);
        command.add("--getsize64", devicePath);

        OutputInterpreter.OneLineParser parser = new OutputInterpreter.OneLineParser();
        String result = command.execute(parser);

        if (result != null) {
            logger.warn("Unable to get the size of device {}: {}", devicePath, result);
            return 0L;
        }

        try {
            return Long.parseLong(parser.getLine().trim());
        } catch (NumberFormatException | NullPointerException ex) {
            logger.warn("Unable to parse the size of device {}", devicePath);
            return 0L;
        }
    }

    private void flushToDevice(String devicePath) {
        Script flush = new Script(true, "blockdev", 0, logger);
        flush.add("--flushbufs", devicePath);
        String flushResult = flush.execute();
        if (flushResult != null) {
            logger.warn("blockdev --flushbufs on {} returned: {}", devicePath, flushResult);
        }
        new Script(true, "sync", 0, logger).execute();
        logger.debug("Flushed buffers to {}", devicePath);
    }

    // ---------------------------------------------------------------------------------------------
    // Sysfs and device-path helpers
    // ---------------------------------------------------------------------------------------------

    private String resolveKernelDevice(String devicePath) {
        try {
            Path link = Paths.get(devicePath);
            if (!Files.exists(link)) {
                return null;
            }
            return link.toRealPath().getFileName().toString();
        } catch (IOException ex) {
            logger.debug("Unable to resolve {}: {}", devicePath, ex.getMessage());
            return null;
        }
    }

    private String readSysfsValue(Path path) {
        try {
            if (!Files.exists(path)) {
                return null;
            }
            String value = new String(Files.readAllBytes(path)).trim();
            return value.isEmpty() ? null : value;
        } catch (IOException ex) {
            logger.debug("Unable to read {}: {}", path, ex.getMessage());
            return null;
        }
    }

    private void writeSysfsValue(Path path, String value) {
        try (FileWriter writer = new FileWriter(path.toFile())) {
            writer.write(value);
        } catch (IOException ex) {
            logger.warn("Failed to write '{}' to {}: {}", value, path, ex.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Volume path handling
    // ---------------------------------------------------------------------------------------------

    /**
     * True only for {@code <byIdRoot>/wwn-0x<NetApp NAA>}. Partitions and other vendors' WWNs do not match.
     */
    boolean isOntapDevicePath(String localPath) {
        return localPath != null
                && localPath.startsWith(byIdWwnPrefix())
                && LUN_WWID.matcher(localPath.substring(byIdWwnPrefix().length())).matches();
    }

    private String byIdWwnPrefix() {
        return byIdRoot.toString() + "/" + WWN_NAME_PREFIX;
    }

    private String getDeviceById(String lunWwid) {
        return byIdWwnPrefix() + lunWwid;
    }

    private String getLunWwid(String volumePath) {
        return parseVolumePath(volumePath)[1];
    }

    /**
     * Splits and validates a {@code /<targetWwpn>/<lunWwid>} volume path.
     *
     * @return {@code {normalizedTargetWwpn, lunWwid}}
     * @throws CloudRuntimeException when the path is malformed, the WWPN is invalid, or the WWID is not a NetApp LUN
     */
    String[] parseVolumePath(String volumePath) {
        String[] components = volumePath == null ? new String[0] : volumePath.split("/");
        if (components.length != 3 || !components[0].isEmpty()) {
            throw wrongPathFormat(volumePath);
        }

        String targetWwpn = normalizeWwpn(components[1].trim());
        String lunWwid = components[2].trim();
        if (targetWwpn == null || !LUN_WWID.matcher(lunWwid).matches()) {
            throw wrongPathFormat(volumePath);
        }
        return new String[] {targetWwpn, lunWwid};
    }

    private CloudRuntimeException wrongPathFormat(String volumePath) {
        String message = "Wrong format for ONTAP FC path: " + volumePath
                + ". It should be formatted as '/targetWwpn/lunWwid' with a NetApp LUN WWID.";
        logger.warn(message);
        return new CloudRuntimeException(message);
    }
}
