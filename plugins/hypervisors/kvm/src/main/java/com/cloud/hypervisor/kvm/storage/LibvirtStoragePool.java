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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.utils.reflectiontostringbuilderutils.ReflectionToStringBuilderUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joda.time.Duration;
import org.libvirt.StoragePool;

import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;

import com.cloud.agent.api.to.HostTO;
import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import com.cloud.ha.HighAvailabilityManager;
import com.cloud.hypervisor.kvm.resource.KVMHABase.HAStoragePool;
import com.cloud.hypervisor.kvm.storage.clvm.ClvmSanlockHaChecker;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.clvm.ClvmPoolManager;
import com.cloud.utils.RbdUtils;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.OutputInterpreter;
import com.cloud.utils.script.Script;

public class LibvirtStoragePool implements KVMStoragePool {
    /** The environment variable which gives the Ceph key to the RBD heartbeat and VM-activity scripts. */
    protected static final String RBD_KEY_ENVIRONMENT_VARIABLE = "CEPH_KEY";
    /** The time the RBD heartbeat script has to tell whether the Python bindings of librados and librbd are installed. */
    protected static final long BINDINGS_CHECK_TIMEOUT_IN_MS = 30000;

    protected Logger logger = LogManager.getLogger(getClass());
    protected String uuid;
    protected long capacity;
    protected long used;
    protected Long capacityIops;
    protected Long usedIops;
    protected long available;
    protected String name;
    protected String localPath;
    protected PhysicalDiskFormat defaultFormat;
    protected StoragePoolType type;
    protected StorageAdaptor _storageAdaptor;
    protected StoragePool _pool;
    protected String authUsername;
    protected String authSecret;
    protected String authSecretUUID;
    protected String sourceHost;
    protected int sourcePort;
    protected String sourceDir;
    protected Map<String, String> details;

    public LibvirtStoragePool(String uuid, String name, StoragePoolType type, StorageAdaptor adaptor, StoragePool pool) {
        this.uuid = uuid;
        this.name = name;
        this.type = type;
        this._storageAdaptor = adaptor;
        this.capacity = 0;
        this.used = 0;
        this.available = 0;
        this._pool = pool;
    }

    public void setCapacity(long capacity) {
        this.capacity = capacity;
    }

    @Override
    public long getCapacity() {
        return this.capacity;
    }

    public void setUsed(long used) {
        this.used = used;
    }

    @Override
    public long getUsed() {
        return this.used;
    }

    @Override
    public Long getCapacityIops() {
        return capacityIops;
    }

    public void setCapacityIops(Long capacityIops) {
        this.capacityIops = capacityIops;
    }

    @Override
    public Long getUsedIops() {
        return usedIops;
    }

    public void setUsedIops(Long usedIops) {
        this.usedIops = usedIops;
    }

    @Override
    public long getAvailable() {
        return this.available;
    }

    public void setAvailable(long available) {
        this.available = available;
    }

    public StoragePoolType getStoragePoolType() {
        return this.type;
    }

    public String getName() {
        return this.name;
    }

    @Override
    public String getUuid() {
        return this.uuid;
    }

    @Override
    public PhysicalDiskFormat getDefaultFormat() {
        if (getStoragePoolType() == StoragePoolType.CLVM || getStoragePoolType() == StoragePoolType.RBD || getStoragePoolType() == StoragePoolType.PowerFlex) {
            return PhysicalDiskFormat.RAW;
        } else {
            return PhysicalDiskFormat.QCOW2;
        }
    }

    @Override
    public KVMPhysicalDisk createPhysicalDisk(String name,
            PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, byte[] passphrase) {
        return this._storageAdaptor
                .createPhysicalDisk(name, this, format, provisioningType, size, passphrase);
    }

    @Override
    public KVMPhysicalDisk createPhysicalDisk(String name, Storage.ProvisioningType provisioningType, long size, byte[] passphrase) {
        return this._storageAdaptor.createPhysicalDisk(name, this,
                this.getDefaultFormat(), provisioningType, size, passphrase);
    }

    @Override
    public KVMPhysicalDisk getPhysicalDisk(String volumeUid) {
        KVMPhysicalDisk disk = null;
        String volumeUuid = volumeUid;
        if ( volumeUid.contains("/") ) {
            String[] tokens = volumeUid.split("/");
            volumeUuid = tokens[tokens.length -1];
        }
        try {
            disk = this._storageAdaptor.getPhysicalDisk(volumeUuid, this);
        } catch (CloudRuntimeException e) {
            if ((this.getStoragePoolType() != StoragePoolType.NetworkFilesystem) && (this.getStoragePoolType() != StoragePoolType.Filesystem)) {
                throw e;
            }
        }

        if (disk != null) {
            return disk;
        }
        logger.debug("find volume bypass libvirt volumeUid " + volumeUid);
        //For network file system or file system, try to use java file to find the volume, instead of through libvirt. BUG:CLOUDSTACK-4459
        String localPoolPath = this.getLocalPath();
        File f = resolvePhysicalDiskFile(localPoolPath, volumeUid, volumeUuid);
        if (!f.exists()) {
            logger.debug("volume: " + volumeUid + " not exist on storage pool");
            throw new CloudRuntimeException("Can't find volume:" + volumeUuid);
        }
        disk = new KVMPhysicalDisk(f.getPath(), volumeUuid, this);
        disk.setFormat(PhysicalDiskFormat.QCOW2);
        disk.setSize(f.length());
        disk.setVirtualSize(f.length());
        logger.debug("find volume bypass libvirt disk " + disk.toString());
        return disk;
    }

    File resolvePhysicalDiskFile(String localPoolPath, String volumeUid, String volumeUuid) {
        File poolPath = new File(localPoolPath);
        if (volumeUid.contains("/") && !new File(volumeUid).isAbsolute()) {
            File nestedVolume = new File(poolPath, volumeUid);
            if (isFileInStoragePool(poolPath, nestedVolume)) {
                return nestedVolume;
            }
            logger.warn(String.format("Relative volume path [%s] resolves outside storage pool [%s]. Falling back to volume name lookup.",
                    volumeUid, localPoolPath));
        }
        return new File(poolPath, volumeUuid);
    }

    private boolean isFileInStoragePool(File poolPath, File volumePath) {
        try {
            String canonicalPoolPath = poolPath.getCanonicalPath();
            String canonicalVolumePath = volumePath.getCanonicalPath();
            return canonicalVolumePath.equals(canonicalPoolPath) ||
                    canonicalVolumePath.startsWith(canonicalPoolPath + File.separator);
        } catch (IOException e) {
            logger.warn(String.format("Unable to resolve storage pool path [%s] or volume path [%s].",
                    poolPath, volumePath), e);
            return false;
        }
    }

    @Override
    public boolean connectPhysicalDisk(String name, Map<String, String> details) {
        return true;
    }

    @Override
    public boolean disconnectPhysicalDisk(String uuid) {
        return true;
    }

    @Override
    public boolean deletePhysicalDisk(String uuid, Storage.ImageFormat format) {
        return this._storageAdaptor.deletePhysicalDisk(uuid, this, format);
    }

    @Override
    public List<KVMPhysicalDisk> listPhysicalDisks() {
        return this._storageAdaptor.listPhysicalDisks(this.uuid, this);
    }

    @Override
    public boolean refresh() {
        return this._storageAdaptor.refresh(this);
    }

    @Override
    public boolean isExternalSnapshot() {
        if (this.type == StoragePoolType.CLVM || this.type == StoragePoolType.CLVM_NG || type == StoragePoolType.RBD) {
            return true;
        }
        return false;
    }

    @Override
    public String getLocalPath() {
        return this.localPath;
    }

    public void setLocalPath(String localPath) {
        this.localPath = localPath;
    }

    @Override
    public String getAuthUserName() {
        return this.authUsername;
    }

    public void setAuthUsername(String authUsername) {
        this.authUsername = authUsername;
    }

    @Override
    public String getAuthSecret() {
        return this.authSecret;
    }

    public void setAuthSecret(String authSecret) {
        this.authSecret = authSecret;
    }

    @Override
    public String getSourceHost() {
        return this.sourceHost;
    }

    public void setSourceHost(String host) {
        this.sourceHost = host;
    }

    @Override
    public int getSourcePort() {
        return this.sourcePort;
    }

    public void setSourcePort(int port) {
        this.sourcePort = port;
    }

    @Override
    public String getSourceDir() {
        return this.sourceDir;
    }

    public void setSourceDir(String dir) {
        this.sourceDir = dir;
    }

    @Override
    public StoragePoolType getType() {
        return this.type;
    }

    public void setType(StoragePoolType type) {
        this.type = type;
    }

    @Override
    public String getAuthSecretUUID() {
        return authSecretUUID;
    }

    public void setAuthSecretUUID(String authSecretUUID) {
        this.authSecretUUID = authSecretUUID;
    }

    public StoragePool getPool() {
        return this._pool;
    }

    public void setPool(StoragePool pool) {
        this._pool = pool;
    }


    @Override
    public boolean delete() {
        try {
            return this._storageAdaptor.deleteStoragePool(this);
        } catch (Exception e) {
            logger.debug("Failed to delete storage pool", e);
        }
        return false;
    }

    @Override
    public boolean createFolder(String path) {
        return this._storageAdaptor.createFolder(this.uuid, path, this.type == StoragePoolType.Filesystem ? this.localPath : null);
    }

    @Override
    public boolean supportsConfigDriveIso() {
        if (this.type == StoragePoolType.NetworkFilesystem) {
            return true;
        }
        return false;
    }

    @Override
    public Map<String, String> getDetails() {
        return this.details;
    }

    public void setDetails(Map<String, String> details) {
        this.details = details;
    }

    @Override
    public boolean isPoolSupportHA() {
        return HighAvailabilityManager.LIBVIRT_STORAGE_POOL_TYPES_WITH_HA_SUPPORT.contains(type);
    }

    public String getHearthBeatPath() {
        if (StoragePoolType.NetworkFilesystem.equals(type)) {
            return findKvmHaScript("kvmheartbeat.sh");
        } else if (StoragePoolType.SharedMountPoint.equals(type)) {
            return findKvmHaScript("kvmsmpheartbeat.sh");
        } else if (StoragePoolType.RBD.equals(type)) {
            return findKvmHaScript("kvmheartbeat_rbd.py");
        }
        return null;
    }

    private String findKvmHaScript(String scriptName) {
        String kvmScriptsDir = AgentPropertiesFileHandler.getPropertyValue(AgentProperties.KVM_SCRIPTS_DIR);
        String scriptPath = Script.findScript(kvmScriptsDir, scriptName);
        if (scriptPath == null) {
            throw new CloudRuntimeException(String.format("Unable to find script '%s' in directory: %s", scriptName, kvmScriptsDir));
        }
        return scriptPath;
    }

    private Boolean hasClvmHostLease(HostTO host) {
        return ClvmSanlockHaChecker.isHostLeaseAlive(ClvmStorageAdaptor.getVgName(getLocalPath()), host.getSanlockHostId());
    }

    private Boolean hasClvmVolumeLeases(HAStoragePool pool, HostTO host) {
        Map<String, List<String>> volumesByPool = host.getClvmVolumesByPool();
        if (volumesByPool == null) {
            return hasClvmHostLease(host);
        }
        return hasClvmVolumeLeases(host, volumesByPool.get(pool.getPoolUUID()));
    }

    private Boolean hasClvmVolumeLeases(HostTO host, String volumePaths) {
        return hasClvmVolumeLeases(host, StringUtils.isBlank(volumePaths) ? null : Arrays.asList(volumePaths.split(",")));
    }

    private Boolean hasClvmVolumeLeases(HostTO host, List<String> volumePaths) {
        return ClvmSanlockHaChecker.areHostVolumeLeasesAlive(ClvmStorageAdaptor.getVgName(getLocalPath()), host.getSanlockHostId(), volumePaths);
    }

    /**
     * Returns the environment of a heartbeat/VM-activity check script: for a RBD storage pool with cephx, the
     * Ceph key, which is not an argument of the script as it would be visible in the process list.
     */
    protected Map<String, String> getHeartBeatScriptEnvironment() {
        // the key is only given with its user, as addRbdConnectionArgs requires
        if (StoragePoolType.RBD.equals(type) && StringUtils.isNotBlank(authUsername) && StringUtils.isNotBlank(authSecret)) {
            return Map.of(RBD_KEY_ENVIRONMENT_VARIABLE, authSecret);
        }
        return null;
    }

    /**
     * Adds the Ceph cluster connection details (monitors, pool and, if cephx is enabled, the user; the key is in
     * {@link #getHeartBeatScriptEnvironment()}) to a heartbeat/VM-activity check {@link Script} for a RBD storage pool. Mirrors the "mon_host"/"id"/"key"
     * options that qemu itself uses to talk to RBD (see {@link KVMPhysicalDisk#RBDStringBuilder}).
     */
    protected void addRbdConnectionArgs(Script cmd) {
        boolean hasUser = StringUtils.isNotBlank(authUsername);
        boolean hasSecret = StringUtils.isNotBlank(authSecret);
        if (hasUser != hasSecret) {
            throw new CloudRuntimeException(String.format("The Ceph user and key must be either both set or both unset for the storage pool %s", uuid));
        }
        String monitors = StringUtils.isBlank(sourceHost) ? "" : RbdUtils.getRbdMonitors(sourceHost, sourcePort);
        if (monitors.isEmpty()) {
            throw new CloudRuntimeException(String.format("The storage pool %s has no Ceph monitors", uuid));
        }
        cmd.add("-s", monitors);
        cmd.add("-o", sourceDir);
        if (hasUser) {
            cmd.add("-n", authUsername);
        }
    }

    /**
     * Adds the arguments identifying the storage to a heartbeat/VM-activity check {@link Script}:
     * the Ceph connection details for a RBD pool, or the NFS server, path and mount point otherwise.
     */
    private void addPoolConnectionArgs(Script cmd, HAStoragePool pool) {
        if (StoragePoolType.RBD.equals(type)) {
            addRbdConnectionArgs(cmd);
        } else {
            cmd.add("-i", pool.getPoolIp());
            cmd.add("-p", pool.getPoolMountSourcePath());
            cmd.add("-m", pool.getMountDestPath());
        }
    }

    /**
     * Adds the volumes of the host to a VM-activity check {@link Script}. For a RBD storage pool they are given in
     * a file, as they can be too many for an argument of a command (the limit is 128 KiB, about 3500 volumes),
     * which would also be written to the log, with all the volumes, at each check. Otherwise, or if the file can not
     * be written, they are an argument.
     *
     * @return the file, which has to be deleted after the script ran, or null if there is none
     */
    protected File addVolumeListArgs(Script cmd, String volumes) {
        if (StoragePoolType.RBD.equals(type)) {
            File volumeListFile = null;
            try {
                volumeListFile = File.createTempFile("kvmha-volumes-", ".txt");
                Files.write(volumeListFile.toPath(), volumes.getBytes(StandardCharsets.UTF_8));
                cmd.add("-U", volumeListFile.getAbsolutePath());
                return volumeListFile;
            } catch (IOException e) {
                logger.warn("Unable to write the list of volumes to a file, giving it to the script as an argument: {}", e.getMessage());
                if (volumeListFile != null && !volumeListFile.delete()) {
                    logger.debug("Unable to delete the file {}", volumeListFile);
                }
            }
        }
        cmd.add("-u", volumes);
        return null;
    }

    public String createHeartBeatCommand(HAStoragePool primaryStoragePool, String heartBeatHostId, boolean hostValidation) {
        if (ClvmPoolManager.isClvmPoolType(type)) {
            return null;
        }
        Script cmd = new Script(primaryStoragePool.getPool().getHearthBeatPath(), HeartBeatUpdateTimeoutInMs, logger);
        addPoolConnectionArgs(cmd, primaryStoragePool);

        if (hostValidation) {
            cmd.add("-h", heartBeatHostId);
        } else {
            cmd.add("-c");
        }

        return cmd.execute(new OutputInterpreter.OutputLogger(logger), getHeartBeatScriptEnvironment());
    }

    @Override
    public String toString() {
        return String.format("LibvirtStoragePool %s", ReflectionToStringBuilderUtils.reflectOnlySelectedFields(this, "uuid", "path"));
    }

    @Override
    public String getStorageNodeId() {
        return null;
    }

    /**
     * The heartbeat of a host on an RBD pool is named by the GUID of the host, which stays the same if the host
     * gets a new IP address. On the other pool types it is named by the private IP address of the host.
     */
    @Override
    public String getHeartBeatHostId(String hostPrivateIp, String hostGuid) {
        if (!StoragePoolType.RBD.equals(type)) {
            return hostPrivateIp;
        }
        if (StringUtils.isBlank(hostGuid)) {
            throw new CloudRuntimeException(String.format("The host %s has no GUID, which names its heartbeat on the RBD storage pool %s", hostPrivateIp, uuid));
        }
        return hostGuid;
    }

    protected String getHeartBeatHostId(HostTO host) {
        return getHeartBeatHostId(host.getPrivateNetwork().getIp(), host.getGuid());
    }

    /**
     * A RBD pool has no shared mount point to look at, so its script checks the watchers of the volumes, instead of the
     * files of the volumes as the script of the other pools.
     */
    @Override
    public String getVmActivityCheckPath(String defaultVmActivityCheckPath) {
        if (StoragePoolType.RBD.equals(type)) {
            return Script.findScript(AgentPropertiesFileHandler.getPropertyValue(AgentProperties.KVM_SCRIPTS_DIR), "kvmvmactivity_rbd.py");
        }
        return defaultVmActivityCheckPath;
    }

    /**
     * The RBD scripts need the Python bindings of librados and librbd, which the agent packages only suggest: a host
     * without them can neither write its heartbeat (and would be fenced because of that), nor check the one of another host.
     */
    @Override
    public String getHeartBeatPrerequisiteError() {
        if (!StoragePoolType.RBD.equals(type)) {
            return null;
        }
        try {
            Script cmd = new Script(getHearthBeatPath(), BINDINGS_CHECK_TIMEOUT_IN_MS, logger);
            cmd.add("--check-bindings");
            // a result of the script is the error, which is its output
            return cmd.execute(new OutputInterpreter.OutputLogger(logger));
        } catch (CloudRuntimeException e) {
            return e.getMessage();
        }
    }

    @Override
    public Boolean hasHeartBeat(HAStoragePool pool, HostTO host) {
        if (ClvmPoolManager.isClvmPoolType(type)) {
            return hasClvmVolumeLeases(pool, host);
        }
        String heartBeatHostId = getHeartBeatHostId(host);
        Script cmd = new Script(getHearthBeatPath(), HeartBeatCheckerTimeoutInMs, logger);
        addPoolConnectionArgs(cmd, pool);
        cmd.add("-h", heartBeatHostId);
        cmd.add("-r");
        cmd.add("-t", String.valueOf(HeartBeatUpdateFreqInMs / 1000));
        if (StoragePoolType.RBD.equals(type)) {
            // a heartbeat which is alive can be as old as the interval and the time which the agent lets a write take
            cmd.add("-w", String.valueOf(HeartBeatUpdateTimeoutInMs / 1000));
        }
        OutputInterpreter.OneLineParser parser = new OutputInterpreter.OneLineParser();
        String result = cmd.execute(parser, getHeartBeatScriptEnvironment());
        String parsedLine = parser.getLine();

        logger.debug("Checking heart beat for host {} with KVMHAChecker [{command=\"{}\", result: \"{}\", log: \"{}\", pool: \"{}\"}].", heartBeatHostId, cmd.toString(), result, parsedLine, pool.getPoolIp());

        if (result == null && parsedLine.contains("DEAD")) {
            logger.warn("Checking heart beat for host {} with KVMHAChecker command [{}] returned [{}]. The host is considered dead, which may trigger HA actions, such as fencing it and restarting its VMs on other hosts.", heartBeatHostId, cmd.toString(), parsedLine);
            return false;
        } else {
            logger.debug("Checking heart beat for host {} with KVMHAChecker command [{}] succeeded.", heartBeatHostId, cmd.toString());
            return true;
        }
    }

    @Override
    public Boolean hasVmActivity(HAStoragePool pool, HostTO host, Duration activityScriptTimeout, String volumeUUIDListString, String vmActivityCheckPath, long duration) {
        if (ClvmPoolManager.isClvmPoolType(type)) {
            return hasClvmVolumeLeases(host, volumeUUIDListString);
        }
        String heartBeatHostId = getHeartBeatHostId(host);
        Script cmd = new Script(vmActivityCheckPath, activityScriptTimeout.getStandardSeconds(), logger);
        addPoolConnectionArgs(cmd, pool);
        cmd.add("-h", heartBeatHostId);
        File volumeListFile = addVolumeListArgs(cmd, volumeUUIDListString);
        if (StoragePoolType.RBD.equals(type)) {
            // the age up to which a heartbeat counts as fresh depends on how often it is written
            cmd.add("-i", String.valueOf(HeartBeatUpdateFreqInMs / 1000));
            cmd.add("-w", String.valueOf(HeartBeatUpdateTimeoutInMs / 1000));
        }
        cmd.add("-t", String.valueOf(System.currentTimeMillis() / 1000));
        cmd.add("-d", String.valueOf(duration));
        OutputInterpreter.OneLineParser parser = new OutputInterpreter.OneLineParser();

        String result;
        try {
            result = cmd.execute(parser, getHeartBeatScriptEnvironment());
        } finally {
            if (volumeListFile != null && !volumeListFile.delete()) {
                logger.debug("Unable to delete the file {}", volumeListFile);
            }
        }
        String parsedLine = parser.getLine();

        logger.debug("Checking VM activity for host {} with KVMHAVMActivityChecker [{command=\"{}\", result: \"{}\", log: \"{}\", pool: \"{}\"}].", heartBeatHostId, cmd.toString(), result, parsedLine, pool.getPoolIp());

        if (result == null && parsedLine.contains("DEAD")) {
            logger.warn("Checking VM activity for host {} with KVMHAVMActivityChecker command [{}] returned [{}]. The host is considered dead, which may trigger HA actions, such as fencing it and restarting its VMs on other hosts.", heartBeatHostId, cmd.toString(), parsedLine);
            return false;
        } else {
            logger.debug("Checking VM activity for host {} with KVMHAVMActivityChecker command [{}] succeeded.", heartBeatHostId, cmd.toString());
            return true;
        }
    }
}
