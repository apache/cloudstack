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

import static com.cloud.utils.NumbersUtil.toHumanReadableSize;
import static com.cloud.utils.StringUtils.maskCephKey;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.utils.cryptsetup.CryptSetup;
import org.apache.cloudstack.utils.cryptsetup.KeyFile;
import org.apache.cloudstack.utils.rbd.RbdEncryption;
import org.apache.cloudstack.utils.qemu.QemuImageOptions;
import org.apache.cloudstack.utils.qemu.QemuImg;
import org.apache.cloudstack.utils.qemu.QemuImg.PhysicalDiskFormat;
import org.apache.cloudstack.utils.qemu.QemuImgException;
import org.apache.cloudstack.utils.qemu.QemuImgFile;
import org.apache.cloudstack.utils.qemu.QemuObject;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.libvirt.Connect;
import org.libvirt.LibvirtException;
import org.libvirt.Secret;
import org.libvirt.StoragePool;
import org.libvirt.StoragePoolInfo.StoragePoolState;
import org.libvirt.StorageVol;

import com.ceph.rados.IoCTX;
import com.ceph.rados.Rados;
import com.ceph.rados.exceptions.ErrorCode;
import com.ceph.rados.exceptions.RadosException;
import com.ceph.rbd.Rbd;
import com.ceph.rbd.RbdException;
import com.ceph.rbd.RbdImage;
import com.ceph.rbd.jna.RbdImageInfo;
import com.ceph.rbd.jna.RbdSnapInfo;
import com.cloud.exception.InternalErrorException;
import com.cloud.hypervisor.kvm.resource.LibvirtConnection;
import com.cloud.hypervisor.kvm.resource.LibvirtSecretDef;
import com.cloud.hypervisor.kvm.resource.LibvirtSecretDef.Usage;
import com.cloud.hypervisor.kvm.resource.LibvirtStoragePoolDef;
import com.cloud.hypervisor.kvm.resource.LibvirtStoragePoolDef.AuthenticationType;
import com.cloud.hypervisor.kvm.resource.LibvirtStoragePoolDef.PoolType;
import com.cloud.hypervisor.kvm.resource.LibvirtStoragePoolXMLParser;
import com.cloud.hypervisor.kvm.resource.LibvirtStorageVolumeDef;
import com.cloud.hypervisor.kvm.resource.LibvirtStorageVolumeDef.VolumeFormat;
import com.cloud.hypervisor.kvm.resource.LibvirtStorageVolumeXMLParser;
import com.cloud.storage.Storage;
import com.cloud.storage.Storage.StoragePoolType;
import com.cloud.storage.StorageLayer;
import com.cloud.utils.RbdUtils;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import com.cloud.utils.storage.TemplateDownloaderUtil;

public class LibvirtStorageAdaptor implements StorageAdaptor {
    protected Logger logger = LogManager.getLogger(getClass());
    private StorageLayer _storageLayer;
    private String _mountPoint = "/mnt";
    private String _manageSnapshotPath;
    private static final ConcurrentHashMap<String, Integer> storagePoolRefCounts = new ConcurrentHashMap<>();

    private String rbdTemplateSnapName = "cloudstack-base-snap";
    private static final int RBD_FEATURE_LAYERING = 1;
    private static final int RBD_FEATURE_EXCLUSIVE_LOCK = 4;
    private static final int RBD_FEATURE_OBJECT_MAP = 8;
    private static final int RBD_FEATURE_FAST_DIFF = 16;
    private static final int RBD_FEATURE_DEEP_FLATTEN = 32;
    public static final int RBD_FEATURES = RBD_FEATURE_LAYERING + RBD_FEATURE_EXCLUSIVE_LOCK + RBD_FEATURE_OBJECT_MAP + RBD_FEATURE_FAST_DIFF + RBD_FEATURE_DEEP_FLATTEN;
    private int rbdOrder = 0; /* Order 0 means 4MB blocks (the default) */
    /* Size of the LUKS2 header (and keyslots) librbd keeps at the front of an encrypted RBD image with objects of
       up to 16 MiB, see getRbdLuks2HeaderSize(long). The image is made larger than the volume by the size of its
       header, so that the Instance sees the size of the volume, as it does on every other pool type. */
    public static final long LUKS2_HEADER_RESERVE_BYTES = 16L << 20; // 16 MiB
    /* libvirt's VIR_STORAGE_VOL_DELETE_WITH_SNAPSHOTS, not exposed as a constant by libvirt-java */
    private static final int VIR_STORAGE_VOL_DELETE_WITH_SNAPSHOTS = 2;

    /* pool types an encrypted volume can be copied between, see copyEncryptedPhysicalDisk */
    private static final Set<StoragePoolType> ENCRYPTED_COPY_POOL_TYPES = Set.of(StoragePoolType.RBD, StoragePoolType.NetworkFilesystem,
            StoragePoolType.Filesystem, StoragePoolType.SharedMountPoint);
    private static final String SRC_LUKS_SECRET_ID = "srcsec0";
    private static final String DEST_LUKS_SECRET_ID = "destsec0";

    private static final Set<StoragePoolType> QEMU_IMG_MANAGED_POOL_TYPES = Set.of(StoragePoolType.NetworkFilesystem, StoragePoolType.Filesystem, StoragePoolType.SharedMountPoint);

    public LibvirtStorageAdaptor(StorageLayer storage) {
        _storageLayer = storage;
        _manageSnapshotPath = Script.findScript("scripts/storage/qcow2/", "managesnapshot.sh");
    }

    @Override
    public boolean createFolder(String uuid, String path) {
        return createFolder(uuid, path, null);
    }

    @Override
    public boolean createFolder(String uuid, String path, String localPath) {
        String mountPoint = _mountPoint + File.separator + uuid;

        if (localPath != null) {
            logger.debug(String.format("Pool [%s] is of type local or shared mount point; therefore, we will use the local path [%s] to create the folder [%s] (if it does not"
                    + " exist).", uuid, localPath, path));

            mountPoint = localPath;
        }

        File f = new File(mountPoint + File.separator + path);
        if (!f.exists()) {
            f.mkdirs();
        }
        return true;
    }

    @Override
    public KVMPhysicalDisk createDiskFromTemplateBacking(KVMPhysicalDisk template, String name, PhysicalDiskFormat format, long size,
                                                         KVMStoragePool destPool, int timeout, byte[] passphrase) {
        String volumeDesc = String.format("volume [%s], with template backing [%s], in pool [%s] (%s), with size [%s] and encryption is %s", name, template.getName(), destPool.getUuid(),
          destPool.getType(), size, passphrase != null && passphrase.length > 0);

        if (!QEMU_IMG_MANAGED_POOL_TYPES.contains(destPool.getType())) {
            logger.info(String.format("Skipping creation of %s due to pool type is none of the following types %s.", volumeDesc, QEMU_IMG_MANAGED_POOL_TYPES.stream()
              .map(type -> type.toString()).collect(Collectors.joining(", "))));

            return null;
        }

        if (format != PhysicalDiskFormat.QCOW2) {
            logger.info(String.format("Skipping creation of %s due to format [%s] is not [%s].", volumeDesc, format, PhysicalDiskFormat.QCOW2));
            return null;
        }

        logger.info(String.format("Creating %s.", volumeDesc));

        String destPoolLocalPath = destPool.getLocalPath();
        String destPath = String.format("%s%s%s", destPoolLocalPath, destPoolLocalPath.endsWith("/") ? "" : "/", name);

        Map<String, String> options = new HashMap<>();
        List<QemuObject> passphraseObjects = new ArrayList<>();
        try (KeyFile keyFile = new KeyFile(passphrase)) {
            QemuImgFile destFile = new QemuImgFile(destPath, format);
            destFile.setSize(size);
            QemuImgFile backingFile = new QemuImgFile(template.getPath(), template.getFormat());

            if (keyFile.isSet()) {
                passphraseObjects.add(QemuObject.prepareSecretForQemuImg(format, QemuObject.EncryptFormat.LUKS, keyFile.toString(), "sec0", options));
            }
            logger.debug(String.format("Passphrase is staged to keyFile: %s", keyFile.isSet()));

            QemuImg qemu = new QemuImg(timeout);
            qemu.create(destFile, backingFile, options, passphraseObjects);
        } catch (QemuImgException | LibvirtException | IOException e) {
            // why don't we throw an exception here? I guess we fail to find the volume later and that results in a failure returned?
            logger.error(String.format("Failed to create %s in [%s] due to [%s].", volumeDesc, destPath, e.getMessage()), e);
        }

        return null;
    }

    /**
     * Extract downloaded template into installPath, remove compressed file
     */
    public static void extractDownloadedTemplate(String downloadedTemplateFile, KVMStoragePool destPool, String destinationFile) {
        String extractCommand = TemplateDownloaderUtil.getExtractCommandForDownloadedFile(downloadedTemplateFile, destinationFile);
        Script.runSimpleBashScript(extractCommand);
        Script.runSimpleBashScript("rm -f " + downloadedTemplateFile);
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDirectDownloadFile(String templateFilePath, String destTemplatePath, KVMStoragePool destPool, Storage.ImageFormat format, int timeout) {
        File sourceFile = new File(templateFilePath);
        if (!sourceFile.exists()) {
            throw new CloudRuntimeException("Direct download template file " + sourceFile + " does not exist on this host");
        }
        String templateUuid = UUID.randomUUID().toString();
        if (Storage.ImageFormat.ISO.equals(format)) {
            templateUuid += ".iso";
        }
        String destinationFile = destPool.getLocalPath() + File.separator + templateUuid;

        if (destPool.getType() == StoragePoolType.NetworkFilesystem || destPool.getType() == StoragePoolType.Filesystem
            || destPool.getType() == StoragePoolType.SharedMountPoint) {
            if (!Storage.ImageFormat.ISO.equals(format) && TemplateDownloaderUtil.isTemplateExtractable(templateFilePath)) {
                extractDownloadedTemplate(templateFilePath, destPool, destinationFile);
            } else {
                Script.runSimpleBashScript("mv " + templateFilePath + " " + destinationFile);
            }
        } else if (destPool.getType() == StoragePoolType.RBD) {
            String temporaryExtractFilePath = sourceFile.getParent() + File.separator + templateUuid;
            extractDownloadedTemplate(templateFilePath, destPool, temporaryExtractFilePath);
            createTemplateOnRBDFromDirectDownloadFile(temporaryExtractFilePath, templateUuid, destPool, timeout);
        }
        return destPool.getPhysicalDisk(templateUuid);
    }

    private void createTemplateOnRBDFromDirectDownloadFile(String srcTemplateFilePath, String templateUuid, KVMStoragePool destPool, int timeout) {
        try {
            QemuImg.PhysicalDiskFormat srcFileFormat = QemuImg.PhysicalDiskFormat.QCOW2;
            QemuImgFile srcFile = new QemuImgFile(srcTemplateFilePath, srcFileFormat);
            QemuImg qemu = new QemuImg(timeout);
            Map<String, String> info = qemu.info(srcFile);
            Long virtualSize = Long.parseLong(info.get(QemuImg.VIRTUAL_SIZE));
            KVMPhysicalDisk destDisk = new KVMPhysicalDisk(destPool.getSourceDir() + "/" + templateUuid, templateUuid, destPool);
            destDisk.setFormat(PhysicalDiskFormat.RAW);
            destDisk.setSize(virtualSize);
            destDisk.setVirtualSize(virtualSize);
            QemuImgFile destFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(destPool, destDisk.getPath()));
            destFile.setFormat(PhysicalDiskFormat.RAW);
            qemu.convert(srcFile, destFile);
        } catch (LibvirtException | QemuImgException e) {
            String err = String.format("Error creating template from direct download file on pool %s: %s", destPool.getUuid(), e.getMessage());
            logger.error(err, e);
            throw new CloudRuntimeException(err, e);
        }
    }

    public StorageVol getVolume(StoragePool pool, String volName) {
        if (pool == null) {
            logger.debug("LibVirt StoragePool is null (likely CLVM/CLVM_NG virtual pool), cannot lookup volume {} via libvirt", volName);
            return null;
        }

        StorageVol vol = null;

        try {
            vol = pool.storageVolLookupByName(volName);
        } catch (LibvirtException e) {
            logger.debug("Could not find volume " + volName + ": " + e.getMessage());
        }

        /**
         * The volume was not found in the storage pool
         * This can happen when a volume has just been created on a different host and
         * since then the libvirt storage pool has not been refreshed.
         */
        if (vol == null) {
            try {
                logger.debug("Refreshing storage pool " + pool.getName());
                refreshPool(pool);
            } catch (LibvirtException e) {
                logger.debug("Failed to refresh storage pool: " + e.getMessage());
            }

            try {
                vol = pool.storageVolLookupByName(volName);
                if (vol != null) {
                    logger.debug("Found volume " + volName + " in storage pool " + pool.getName() + " after refreshing the pool");
                }
            } catch (LibvirtException e) {
                logger.debug("Volume " + volName + " still not found after pool refresh: " + e.getMessage());
                return null;
            }
        }

        return vol;
    }

    public StorageVol createVolume(Connect conn, StoragePool pool, String uuid, long size, VolumeFormat format) throws LibvirtException {
        LibvirtStorageVolumeDef volDef = new LibvirtStorageVolumeDef(UUID.randomUUID().toString(), size, format, null, null);
        logger.debug(volDef.toString());

        return pool.storageVolCreateXML(volDef.toString(), 0);
    }

    public void storagePoolRefresh(StoragePool pool) {
        try {
            synchronized (getStoragePool(pool.getUUIDString())) {
                refreshPool(pool);
            }
        } catch (LibvirtException e) {
            logger.debug("refresh storage pool failed: " + e.toString());
        }
    }

    private void checkNetfsStoragePoolMounted(String uuid) {
        String targetPath = _mountPoint + File.separator + uuid;
        if (!isStoragePoolMounted(targetPath)) {
            String errMsg = String.format("libvirt failed to mount storage pool %s at %s", uuid, targetPath);
            logger.error(errMsg);
            throw new CloudRuntimeException(errMsg);
        }
    }

    private StoragePool createNetfsStoragePool(PoolType fsType, Connect conn, String uuid, String host, String path, List<String> nfsMountOpts) throws LibvirtException {
        String targetPath = _mountPoint + File.separator + uuid;
        LibvirtStoragePoolDef spd = new LibvirtStoragePoolDef(fsType, uuid, uuid, host, path, targetPath, nfsMountOpts);
        _storageLayer.mkdir(targetPath);
        StoragePool sp = null;
        try {
            logger.debug(spd.toString());
            // check whether the pool is already mounted
            // if the pool is mounted, try to unmount it
            if (isStoragePoolMounted(targetPath)) {
                logger.info("Attempting to unmount old mount at " + targetPath);
                String result = Script.runSimpleBashScript("umount -l " + targetPath);
                if (result == null) {
                    logger.info("Succeeded in unmounting " + targetPath);
                } else {
                    logger.error("Failed in unmounting storage");
                }
            }

            sp = conn.storagePoolCreateXML(spd.toString(), 0);
            return sp;
        } catch (LibvirtException e) {
            logger.error(e.toString());
            throw e;
        }
    }

    private StoragePool createSharedStoragePool(Connect conn, String uuid, String host, String path) {
        String mountPoint = path;
        if (!_storageLayer.exists(mountPoint)) {
            logger.error(mountPoint + " does not exists. Check local.storage.path in agent.properties.");
            return null;
        }
        LibvirtStoragePoolDef spd = new LibvirtStoragePoolDef(PoolType.DIR, uuid, uuid, host, path, path);
        StoragePool sp = null;
        try {
            logger.debug(spd.toString());
            sp = conn.storagePoolCreateXML(spd.toString(), 0);
            return sp;
        } catch (LibvirtException e) {
            logger.error(e.toString());
            if (sp != null) {
                try {
                    if (sp.isPersistent() == 1) {
                        sp.destroy();
                        sp.undefine();
                    } else {
                        sp.destroy();
                    }
                    sp.free();
                } catch (LibvirtException l) {
                    logger.debug("Failed to define shared mount point storage pool with: " + l.toString());
                }
            }
            return null;
        }
    }

    private List<String> getNFSMountOptsFromDetails(StoragePoolType type, Map<String, String> details) {
        List<String> nfsMountOpts = null;
        if (!type.equals(StoragePoolType.NetworkFilesystem) || details == null) {
            return nfsMountOpts;
        }
        if (details.containsKey(ApiConstants.NFS_MOUNT_OPTIONS)) {
            nfsMountOpts = Arrays.asList(details.get(ApiConstants.NFS_MOUNT_OPTIONS).replaceAll("\\s", "").split(","));
        }
        return nfsMountOpts;
    }

    private boolean destroyStoragePoolOnNFSMountOptionsChange(StoragePool sp, Connect conn, List<String> nfsMountOpts) {
        try {
            LibvirtStoragePoolDef poolDef = getStoragePoolDef(conn, sp);
            Set poolNfsMountOpts = poolDef.getNfsMountOpts();
            boolean mountOptsDiffer = false;
            if (poolNfsMountOpts.size() != nfsMountOpts.size()) {
                mountOptsDiffer = true;
            } else {
                for (String nfsMountOpt : nfsMountOpts) {
                    if (!poolNfsMountOpts.contains(nfsMountOpt)) {
                        mountOptsDiffer = true;
                        break;
                    }
                }
            }
            if (mountOptsDiffer) {
                sp.destroy();
                return true;
            }
        } catch (LibvirtException e) {
            logger.error("Failure in destroying the pre-existing storage pool for changing the NFS mount options" + e);
        }
        return false;
    }

    private StoragePool createRBDStoragePool(Connect conn, String uuid, String host, int port, String userInfo, String path) {

        LibvirtStoragePoolDef spd;
        StoragePool sp = null;
        Secret s = null;

        String[] userInfoTemp = userInfo.split(":");
        if (userInfoTemp.length == 2) {
            LibvirtSecretDef sd = new LibvirtSecretDef(Usage.CEPH, uuid);

            sd.setCephName(userInfoTemp[0] + "@" + host + ":" + port + "/" + path);

            try {
                logger.debug(sd.toString());
                s = conn.secretDefineXML(sd.toString());
                s.setValue(Base64.decodeBase64(userInfoTemp[1]));
            } catch (LibvirtException e) {
                logger.error("Failed to define the libvirt secret: " + e.toString());
                if (s != null) {
                    try {
                        s.undefine();
                        s.free();
                    } catch (LibvirtException l) {
                        logger.error("Failed to undefine the libvirt secret: " + l.toString());
                    }
                }
                return null;
            }
            spd = new LibvirtStoragePoolDef(PoolType.RBD, uuid, uuid, host, port, path, userInfoTemp[0], AuthenticationType.CEPH, uuid);
        } else {
            spd = new LibvirtStoragePoolDef(PoolType.RBD, uuid, uuid, host, port, path, "");
        }

        try {
            logger.debug(spd.toString());
            sp = conn.storagePoolCreateXML(spd.toString(), 0);
            return sp;
        } catch (LibvirtException e) {
            logger.error("Failed to create RBD storage pool: " + e.toString());
            if (sp != null) {
                try {
                    if (sp.isPersistent() == 1) {
                        sp.destroy();
                        sp.undefine();
                    } else {
                        sp.destroy();
                    }
                    sp.free();
                } catch (LibvirtException l) {
                    logger.error("Failed to undefine RBD storage pool: " + l.toString());
                }
            }

            if (s != null) {
                try {
                    logger.error("Failed to create the RBD storage pool, cleaning up the libvirt secret");
                    s.undefine();
                    s.free();
                } catch (LibvirtException se) {
                    logger.error("Failed to remove the libvirt secret: " + se.toString());
                }
            }

            return null;
        }
    }

    public StorageVol copyVolume(StoragePool destPool, LibvirtStorageVolumeDef destVol, StorageVol srcVol, int timeout) throws LibvirtException {
        StorageVol vol = destPool.storageVolCreateXML(destVol.toString(), 0);
        String srcPath = srcVol.getKey();
        String destPath = vol.getKey();
        Script.runSimpleBashScript("cp " + srcPath + " " + destPath, timeout);
        return vol;
    }

    public boolean copyVolume(String srcPath, String destPath, String volumeName, int timeout) throws InternalErrorException {
        _storageLayer.mkdirs(destPath);
        if (!_storageLayer.exists(srcPath)) {
            throw new InternalErrorException("volume:" + srcPath + " is not exits");
        }
        String result = Script.runSimpleBashScript("cp " + srcPath + " " + destPath + File.separator + volumeName, timeout);
        return result == null;
    }

    public LibvirtStoragePoolDef getStoragePoolDef(Connect conn, StoragePool pool) throws LibvirtException {
        String poolDefXML = pool.getXMLDesc(0);
        LibvirtStoragePoolXMLParser parser = new LibvirtStoragePoolXMLParser();
        return parser.parseStoragePoolXML(poolDefXML);
    }

    public LibvirtStorageVolumeDef getStorageVolumeDef(Connect conn, StorageVol vol) throws LibvirtException {
        String volDefXML = vol.getXMLDesc(0);
        LibvirtStorageVolumeXMLParser parser = new LibvirtStorageVolumeXMLParser();
        return parser.parseStorageVolumeXML(volDefXML);
    }

    @Override
    public StoragePoolType getStoragePoolType() {
        // This is mapped manually in KVMStoragePoolManager
        return  null;
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid) {
        return this.getStoragePool(uuid, false);
    }

    protected void updateLocalPoolIops(LibvirtStoragePool pool) {
        if (!StoragePoolType.Filesystem.equals(pool.getType()) || StringUtils.isBlank(pool.getLocalPath())) {
            return;
        }
        logger.trace("Updating used IOPS for pool: {}", pool.getName());

        // Run script to get data
        List<String[]> commands = new ArrayList<>();
        commands.add(new String[]{
                Script.getExecutableAbsolutePath("bash"),
                "-c",
                String.format(
                        "%s %s | %s 'NR==2 {print $1}'",
                        Script.getExecutableAbsolutePath("df"),
                        pool.getLocalPath(),
                        Script.getExecutableAbsolutePath("awk")
                )
        });
        String result = Script.executePipedCommands(commands, 1000).second();
        if (StringUtils.isBlank(result)) {
            return;
        }
        result = result.trim();
        commands.add(new String[]{
                Script.getExecutableAbsolutePath("bash"),
                "-c",
                String.format(
                        "%s -z %s 1 2 | %s 'NR==7 {print $2}'",
                        Script.getExecutableAbsolutePath("iostat"),
                        result,
                        Script.getExecutableAbsolutePath("awk")
                )
        });
        result = Script.executePipedCommands(commands, 10000).second();
        logger.trace("Pool used IOPS result: {}", result);
        if (StringUtils.isBlank(result)) {
            return;
        }
        try {
            double doubleValue = Double.parseDouble(result);
            pool.setUsedIops((long) doubleValue);
            logger.debug("Updated used IOPS: {} for pool: {}", pool.getUsedIops(), pool.getName());
        } catch (NumberFormatException e) {
            logger.warn(String.format("Unable to parse retrieved used IOPS: %s for pool: %s", result,
                    pool.getName()));
        }
    }

    @Override
    public KVMStoragePool getStoragePool(String uuid, boolean refreshInfo) {
        logger.info("Trying to fetch storage pool " + uuid + " from libvirt");
        StoragePool storage = null;
        try {
            Connect conn = LibvirtConnection.getConnection();
            storage = conn.storagePoolLookupByUUIDString(uuid);

            LibvirtStoragePoolDef spd = getStoragePoolDef(conn, storage);
            if (spd == null) {
                throw new CloudRuntimeException("Unable to parse the storage pool definition for storage pool " + uuid);
            }

            StoragePoolType type = null;
            if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.NETFS) {
                type = StoragePoolType.NetworkFilesystem;
            } else if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.DIR) {
                type = StoragePoolType.Filesystem;
            } else if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.RBD) {
                type = StoragePoolType.RBD;
            } else if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.LOGICAL) {
                type = StoragePoolType.CLVM;
            } else if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.GLUSTERFS) {
                type = StoragePoolType.Gluster;
            } else if (spd.getPoolType() == LibvirtStoragePoolDef.PoolType.POWERFLEX) {
                type = StoragePoolType.PowerFlex;
            }

            // Activate pool if not running
            if (storage.getInfo().state != StoragePoolState.VIR_STORAGE_POOL_RUNNING) {
                logger.warn("Storage pool " + uuid + " is not in running state. Attempting to start it.");
                storage.create(0);
            }

            LibvirtStoragePool pool = new LibvirtStoragePool(uuid, storage.getName(), type, this, storage);

            if (pool.getType() != StoragePoolType.RBD && pool.getType() != StoragePoolType.PowerFlex)
                pool.setLocalPath(spd.getTargetPath());
            else
                pool.setLocalPath("");

            if (pool.getType() == StoragePoolType.RBD
                    || pool.getType() == StoragePoolType.Gluster) {
                pool.setSourceHost(spd.getSourceHost());
                pool.setSourcePort(spd.getSourcePort());
                pool.setSourceDir(spd.getSourceDir());
                String authUsername = spd.getAuthUserName();
                if (authUsername != null) {
                    Secret secret = conn.secretLookupByUUIDString(spd.getSecretUUID());
                    String secretValue = new String(Base64.encodeBase64(secret.getByteValue()), Charset.defaultCharset());
                    pool.setAuthUsername(authUsername);
                    pool.setAuthSecret(secretValue);
                }
            }
            pool.setAuthSecretUUID(spd.getSecretUUID());

            /**
             * On large (RBD) storage pools it can take up to a couple of minutes
             * for libvirt to refresh the pool.
             *
             * Refreshing a storage pool means that libvirt will have to iterate the whole pool
             * and fetch information of each volume in there
             *
             * It is not always required to refresh a pool. So we can control if we want to or not
             *
             * By default only the getStorageStats call in the LibvirtComputingResource will ask to
             * refresh the pool
             */
            if (refreshInfo) {
                logger.info("Asking libvirt to refresh storage pool " + uuid);
                pool.refresh();
            }

            pool.setCapacity(storage.getInfo().capacity);
            pool.setUsed(storage.getInfo().allocation);
            pool.setAvailable(storage.getInfo().available);

            logger.debug("Successfully refreshed pool {} Capacity: {} Used: {} Available: {}",
                    uuid, toHumanReadableSize(storage.getInfo().capacity),
                    toHumanReadableSize(storage.getInfo().allocation),
                    toHumanReadableSize(storage.getInfo().available));

            updateLocalPoolIops(pool);

            return pool;
        } catch (LibvirtException e) {
            logger.debug("Could not find storage pool " + uuid + " in libvirt");
            throw new CloudRuntimeException(e.toString(), e);
        }
    }

    @Override
    public KVMPhysicalDisk getPhysicalDisk(String volumeUuid, KVMStoragePool pool) {
        LibvirtStoragePool libvirtPool = (LibvirtStoragePool)pool;

        /*
         * An RBD volume is looked up through librbd rather than through libvirt.
         * A volume that was created by another host is not in the libvirt pool
         * cache, so looking it up through libvirt misses and forces a refresh of
         * the whole pool. Refreshing an RBD pool stats every image in it, so that
         * cost grows with the number of volumes in the pool and is paid on every
         * VM start. Every other RBD operation in this class already uses librbd
         * directly.
         */
        if (pool.getType() == StoragePoolType.RBD) {
            return getRbdPhysicalDisk(volumeUuid, libvirtPool);
        }

        try {
            StorageVol vol = getVolume(libvirtPool.getPool(), volumeUuid);
            if (vol == null) {
                throw new CloudRuntimeException("Volume " + volumeUuid + " not found in libvirt pool");
            }

            KVMPhysicalDisk disk;
            LibvirtStorageVolumeDef voldef = getStorageVolumeDef(libvirtPool.getPool().getConnect(), vol);
            disk = new KVMPhysicalDisk(vol.getPath(), vol.getName(), pool);
            disk.setSize(vol.getInfo().allocation);
            disk.setVirtualSize(vol.getInfo().capacity);

            /**
             * libvirt returns format = 'unknow', so we have to force
             * the format to RAW for RBD storage volumes
             */
            if (pool.getType() == StoragePoolType.RBD) {
                disk.setFormat(PhysicalDiskFormat.RAW);
            } else if (voldef.getFormat() == null) {
                File diskDir = new File(disk.getPath());
                if (diskDir.exists() && diskDir.isDirectory()) {
                    disk.setFormat(PhysicalDiskFormat.DIR);
                } else if (volumeUuid.endsWith("tar") || volumeUuid.endsWith(("TAR"))) {
                    disk.setFormat(PhysicalDiskFormat.TAR);
                } else if (volumeUuid.endsWith("raw") || volumeUuid.endsWith(("RAW"))) {
                    disk.setFormat(PhysicalDiskFormat.RAW);
                } else {
                    disk.setFormat(pool.getDefaultFormat());
                }
            } else if (voldef.getFormat() == LibvirtStorageVolumeDef.VolumeFormat.QCOW2) {
                disk.setFormat(PhysicalDiskFormat.QCOW2);
            } else if (voldef.getFormat() == LibvirtStorageVolumeDef.VolumeFormat.RAW) {
                disk.setFormat(PhysicalDiskFormat.RAW);
            }
            return disk;
        } catch (LibvirtException e) {
            logger.debug("Failed to get volume from libvirt: " + e.getMessage());
            throw new CloudRuntimeException(e.toString());
        }
    }

    /**
     * Looks an RBD volume up directly through librbd.
     *
     * The size reported by librbd is used for both the size and the virtual size of
     * the disk, matching what this class already does after converting an image into
     * an RBD volume.
     */
    private KVMPhysicalDisk getRbdPhysicalDisk(String volumeUuid, LibvirtStoragePool pool) {
        Rados r = null;
        IoCTX io = null;
        try {
            r = connectToCeph(pool);

            io = r.ioCtxCreate(pool.getSourceDir());
            Rbd rbd = new Rbd(io);
            // The image is only stat'ed, so it is opened read only and cannot take the exclusive lock.
            RbdImage image = rbd.openReadOnly(volumeUuid);
            try {
                RbdImageInfo rbdInfo = image.stat();
                KVMPhysicalDisk disk = new KVMPhysicalDisk(pool.getSourceDir() + "/" + volumeUuid, volumeUuid, pool);
                disk.setFormat(PhysicalDiskFormat.RAW);
                disk.setSize(rbdInfo.size);
                disk.setVirtualSize(rbdInfo.size);
                return disk;
            } finally {
                closeRbdImage(rbd, image, volumeUuid);
            }
        } catch (RadosException e) {
            logger.error("A Ceph RADOS operation failed (" + e.getReturnValue() + "). The error was: " + e.getMessage()
                    + " - " + ErrorCode.getErrorMessage(e.getReturnValue()));
            throw new CloudRuntimeException(e.toString(), e);
        } catch (RbdException e) {
            logger.error("A Ceph RBD operation failed (" + e.getReturnValue() + "). The error was: " + e.getMessage()
                    + " - " + ErrorCode.getErrorMessage(e.getReturnValue()));
            throw new CloudRuntimeException(e.toString(), e);
        } finally {
            CephUtil.ioCtxDestroyQuietly(r, io);
            CephUtil.shutDownQuietly(r);
        }
    }

    /**
     * Returns the size of the LUKS2 header librbd keeps at the front of an encrypted RBD image with objects of the given
     * size: 16 MiB, or one object if the objects are larger, as librbd starts the data of the image on an object boundary.
     */
    public static long getRbdLuks2HeaderSize(long objectSize) {
        return Math.max(LUKS2_HEADER_RESERVE_BYTES, objectSize);
    }

    /**
     * Returns the size of an encrypted RBD volume as the Instance sees it: the size of its image without the LUKS2 header
     * librbd keeps at the front of the image.
     */
    public static long getEncryptedRbdVolumeSize(KVMStoragePool pool, String image) {
        try {
            Rados r = connectToCeph(pool);
            try {
                IoCTX io = r.ioCtxCreate(pool.getSourceDir());
                try {
                    Rbd rbd = new Rbd(io);
                    // The image is only stat'ed, so it is opened read only: a running Instance holds its exclusive lock.
                    RbdImage rbdImage = rbd.openReadOnly(image);
                    try {
                        RbdImageInfo info = rbdImage.stat();
                        return info.size - getRbdLuks2HeaderSize(info.obj_size);
                    } finally {
                        try {
                            rbd.close(rbdImage);
                        } catch (RbdException ignored) {
                            // the size was read already, a failing close must not hide it
                        }
                    }
                } finally {
                    r.ioCtxDestroy(io);
                }
            } finally {
                r.shutDown();
            }
        } catch (RadosException | RbdException e) {
            throw new CloudRuntimeException(String.format("Failed to get the size of the encrypted RBD volume %s/%s: %s",
                    pool.getSourceDir(), image, e.getMessage()), e);
        }
    }

    /**
     * Makes room for the LUKS2 header in front of the given size in a new RBD image, which was created with room for a
     * header of {@link #LUKS2_HEADER_RESERVE_BYTES}: the image is grown if its objects are larger, as the header then
     * takes one object (see {@link #getRbdLuks2HeaderSize(long)}).
     */
    private void reserveRbdLuks2Header(KVMStoragePool pool, String image, long size) {
        try {
            Rados r = connectToCeph(pool);
            try {
                IoCTX io = r.ioCtxCreate(pool.getSourceDir());
                try {
                    reserveRbdLuks2Header(new Rbd(io), image, size);
                } finally {
                    r.ioCtxDestroy(io);
                }
            } finally {
                r.shutDown();
            }
        } catch (RadosException | RbdException e) {
            throw new CloudRuntimeException(String.format("Failed to make room for the encryption header in RBD image %s/%s: %s",
                    pool.getSourceDir(), image, e.getMessage()), e);
        }
    }

    private void reserveRbdLuks2Header(Rbd rbd, String image, long size) throws RbdException {
        RbdImage rbdImage = rbd.open(image);
        try {
            RbdImageInfo info = rbdImage.stat();
            long imageSize = size + getRbdLuks2HeaderSize(info.obj_size);
            if (info.size < imageSize) {
                logger.debug("Growing RBD image {} to {}, as the encryption header of an image with objects of {} takes one object",
                        image, toHumanReadableSize(imageSize), toHumanReadableSize(info.obj_size));
                rbdImage.resize(imageSize);
            }
        } finally {
            closeRbdImage(rbd, rbdImage, image);
        }
    }

    /**
     * Closes an RBD image without throwing, so that a failure to close cannot discard a
     * successful result or hide the exception that is already on its way out.
     */
    private void closeRbdImage(Rbd rbd, RbdImage image, String volumeUuid) {
        try {
            rbd.close(image);
        } catch (RbdException e) {
            logger.warn("Failed to close RBD image " + volumeUuid + " (" + e.getReturnValue() + "): "
                    + e.getMessage() + " - " + ErrorCode.getErrorMessage(e.getReturnValue()));
        }
    }

    /**
     * adjust refcount
     */
    private int adjustStoragePoolRefCount(String uuid, int adjustment) {
        final String mutexKey = storagePoolRefCounts.keySet().stream()
                .filter(k -> k.equals(uuid))
                .findFirst()
                .orElse(uuid);
        synchronized (mutexKey) {
            // some access on the storagePoolRefCounts.key(mutexKey) element
            int refCount = storagePoolRefCounts.computeIfAbsent(mutexKey, k -> 0);
            refCount += adjustment;
            if (refCount < 1) {
                storagePoolRefCounts.remove(mutexKey);
            } else {
                storagePoolRefCounts.put(mutexKey, refCount);
            }
            return refCount;
        }
    }
    /**
     * Thread-safe increment storage pool usage refcount
     * @param uuid UUID of the storage pool to increment the count
     */
    protected void incStoragePoolRefCount(String uuid) {
        adjustStoragePoolRefCount(uuid, 1);
    }
    /**
     * Thread-safe decrement storage pool usage refcount for the given uuid and return if storage pool still in use.
     * @param uuid UUID of the storage pool to decrement the count
     * @return true if the storage pool is still used, else false.
     */
    protected boolean decStoragePoolRefCount(String uuid) {
        return adjustStoragePoolRefCount(uuid, -1) > 0;
    }

    @Override
    public KVMStoragePool createStoragePool(String name, String host, int port, String path, String userInfo, StoragePoolType type, Map<String, String> details, boolean isPrimaryStorage) {
        logger.info("Attempting to create storage pool {} ({}) in libvirt", name, type);
        StoragePool sp;
        Connect conn;
        try {
            conn = LibvirtConnection.getConnection();
        } catch (LibvirtException e) {
            throw new CloudRuntimeException(e.toString());
        }

        try {
            sp = conn.storagePoolLookupByUUIDString(name);
            if (sp != null && sp.isActive() == 0) {
                sp.undefine();
                sp = null;
                logger.info("Found existing defined storage pool " + name + ". It wasn't running, so we undefined it.");
            }
            if (sp != null) {
                logger.info("Found existing defined storage pool " + name + ", using it.");
            }
        } catch (LibvirtException e) {
            sp = null;
            logger.warn("Storage pool " + name + " was not found running in libvirt. Need to create it.");
        }

        // libvirt strips trailing slashes off of path, we will too in order to match
        // existing paths
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }

        if (sp == null) {
            // see if any existing pool by another name is using our storage path.
            // if anyone is, undefine the pool so we can define it as requested.
            // This should be safe since a pool in use can't be removed, and no
            // volumes are affected by unregistering the pool with libvirt.
            logger.info("Didn't find an existing storage pool " + name + " by UUID, checking for pools with duplicate paths");

            try {
                String[] poolnames = conn.listStoragePools();
                for (String poolname : poolnames) {
                    logger.debug("Checking path of existing pool " + poolname + " against pool we want to create");
                    StoragePool p = conn.storagePoolLookupByName(poolname);
                    LibvirtStoragePoolDef pdef = getStoragePoolDef(conn, p);
                    if (pdef == null) {
                        throw new CloudRuntimeException("Unable to parse the storage pool definition for storage pool " + poolname);
                    }

                    String targetPath = pdef.getTargetPath();
                    if (targetPath != null && targetPath.equals(path)) {
                        logger.debug("Storage pool utilizing path '" + path + "' already exists as pool " + poolname +
                                ", undefining so we can re-define with correct name " + name);
                        if (p.isPersistent() == 1) {
                            p.destroy();
                            p.undefine();
                        } else {
                            p.destroy();
                        }
                    }
                }
            } catch (LibvirtException e) {
                logger.error("Failure in attempting to see if an existing storage pool might be using the path of the pool to be created:" + e);
            }
        }

        List<String> nfsMountOpts = getNFSMountOptsFromDetails(type, details);
        if (sp != null && CollectionUtils.isNotEmpty(nfsMountOpts) &&
            destroyStoragePoolOnNFSMountOptionsChange(sp, conn, nfsMountOpts)) {
            sp = null;
        }

        if (sp == null) {

            logger.debug("Attempting to create storage pool " + name);

            if (type == StoragePoolType.NetworkFilesystem) {
                try {
                    sp = createNetfsStoragePool(PoolType.NETFS, conn, name, host, path, nfsMountOpts);
                } catch (LibvirtException e) {
                    logger.error("Failed to create netfs mount: " + host + ":" + path, e);
                    logger.error(e.getStackTrace());
                    throw new CloudRuntimeException(e.toString());
                }
            } else if (type == StoragePoolType.Gluster) {
                try {
                    sp = createNetfsStoragePool(PoolType.GLUSTERFS, conn, name, host, path, null);
                } catch (LibvirtException e) {
                    logger.error("Failed to create glusterlvm_fs mount: " + host + ":" + path, e);
                    logger.error(e.getStackTrace());
                    throw new CloudRuntimeException(e.toString());
                }
            } else if (type == StoragePoolType.SharedMountPoint || type == StoragePoolType.Filesystem) {
                sp = createSharedStoragePool(conn, name, host, path);
            } else if (type == StoragePoolType.RBD) {
                sp = createRBDStoragePool(conn, name, host, port, userInfo, path);
            }
        } else {
            String targetPath = _mountPoint + File.separator + name;
            if (type == StoragePoolType.NetworkFilesystem && !isPrimaryStorage && !isStoragePoolMounted(targetPath)) {
                String storageMountPoint = host + ":" + path;
                mountNfsStoragePool(storageMountPoint, targetPath, nfsMountOpts);
            }
        }

        if (sp == null) {
            throw new CloudRuntimeException("Failed to create storage pool: " + name);
        }

        try {
            if (!isPrimaryStorage) {
                // only ref count storage pools for secondary storage, as primary storage is assumed
                // to be always mounted, as long the primary storage isn't fully deleted.
                incStoragePoolRefCount(name);
            }
            if (sp.isActive() == 0) {
                logger.debug("Attempting to activate pool " + name);
                sp.create(0);
            }

            if (type == StoragePoolType.NetworkFilesystem) {
                checkNetfsStoragePoolMounted(name);
            }

            return getStoragePool(name);
        } catch (LibvirtException e) {
            decStoragePoolRefCount(name);
            String error = e.toString();
            if (error.contains("Storage source conflict")) {
                throw new CloudRuntimeException("A pool matching this location already exists in libvirt, " +
                        " but has a different UUID/Name. Cannot create new pool without first " + " removing it. Check for inactive pools via 'virsh pool-list --all'. " +
                        error);
            } else {
                throw new CloudRuntimeException(error);
            }
        }
    }

    private boolean isStoragePoolMounted(String path) {
        return Script.runSimpleBashScriptForExitValue("mountpoint -q " + path) == 0;
    }

    private void mountNfsStoragePool(String storageMountPoint, String targetPath, List<String> nfsMountOptions) {
        String mountOptions = CollectionUtils.isNotEmpty(nfsMountOptions) ? String.format("-o %s", String.join(",", nfsMountOptions)) : "";
        logger.debug("Attempting to mount NFS storage [{}] at [{}] with options [{}].", storageMountPoint, targetPath, mountOptions);
        Script.runSimpleBashScript(String.format("mount -t nfs %s %s %s", mountOptions, storageMountPoint, targetPath));
    }

    private boolean destroyStoragePool(Connect conn, String uuid) throws LibvirtException {
        StoragePool sp;
        try {
            sp = conn.storagePoolLookupByUUIDString(uuid);
        } catch (LibvirtException exc) {
            logger.warn("Storage pool " + uuid + " doesn't exist in libvirt. Assuming it is already removed");
            logger.warn(exc.getStackTrace());
            return true;
        }

        if (sp != null) {
            if (sp.isPersistent() == 1) {
                sp.destroy();
                sp.undefine();
            } else {
                sp.destroy();
            }
            sp.free();

            return true;
        } else {
            logger.warn("Storage pool " + uuid + " doesn't exist in libvirt. Assuming it is already removed");
            return false;
        }
    }

    private boolean destroyStoragePoolHandleException(Connect conn, String uuid)
    {
        try {
            return destroyStoragePool(conn, uuid);
        } catch (LibvirtException e) {
            logger.error(String.format("Failed to destroy libvirt pool %s: %s", uuid, e));
        }
        return false;
    }

    @Override
    public boolean deleteStoragePool(String uuid) {
        logger.info("Attempting to remove storage pool " + uuid + " from libvirt");

        // decrement and check if storage pool still in use
        if (decStoragePoolRefCount(uuid)) {
            logger.info(String.format("deleteStoragePool: Storage pool %s still in use", uuid));
            return true;
        }

        Connect conn = null;
        try {
            conn = LibvirtConnection.getConnection();
        } catch (LibvirtException e) {
            throw new CloudRuntimeException(e.toString());
        }

        Secret s = null;

        /*
         * Some storage pools, like RBD also have 'secret' information stored in libvirt
         * Destroy them if they exist
         */
        try {
            s = conn.secretLookupByUUIDString(uuid);
        } catch (LibvirtException e) {
            logger.info("Storage pool " + uuid + " has no corresponding secret. Not removing any secret.");
        }

        try {
            destroyStoragePool(conn, uuid);
            if (s != null) {
                s.undefine();
                s.free();
            }

            logger.info("Storage pool " + uuid + " was successfully removed from libvirt.");

            return true;
        } catch (LibvirtException e) {
            // handle ebusy error when pool is quickly destroyed
            if (e.toString().contains("exit status 16")) {
                String targetPath = _mountPoint + File.separator + uuid;
                    logger.error("deleteStoragePool removed pool from libvirt, but libvirt had trouble unmounting the pool. Trying umount location " + targetPath +
                        " again in a few seconds");
                String result = Script.runSimpleBashScript("sleep 5 && umount " + targetPath);
                if (result == null) {
                    logger.info("Succeeded in unmounting " + targetPath);
                    destroyStoragePoolHandleException(conn, uuid);
                    return true;
                }
                logger.error("Failed to unmount " + targetPath);
            }
            throw new CloudRuntimeException(e.toString(), e);
        }
    }

    /**
     * Creates a physical disk depending on the {@link StoragePoolType}:
     * <ul>
     *     <li>
     *         <b>{@link StoragePoolType#RBD}</b>
     *         <ul>
     *             <li>
     *                 If it is an erasure code pool, utilizes QemuImg to create the physical disk through the method
     *             {@link LibvirtStorageAdaptor#createPhysicalDiskByQemuImg(String, KVMStoragePool, PhysicalDiskFormat, Storage.ProvisioningType, long, byte[])}
     *             </li>
     *             <li>
     *                 Otherwise, utilize Libvirt to create the physical disk through the method
     *                 {@link LibvirtStorageAdaptor#createPhysicalDiskByLibVirt(String, KVMStoragePool, PhysicalDiskFormat, Storage.ProvisioningType, long)}
     *             </li>
     *         </ul>
     *     </li>
     *     <li>
     *         {@link StoragePoolType#NetworkFilesystem}, {@link StoragePoolType#Filesystem} and {@link StoragePoolType#SharedMountPoint}
     *         <ul>
     *             <li>
     *                 If the format is {@link PhysicalDiskFormat#QCOW2} or {@link PhysicalDiskFormat#RAW}, utilizes QemuImg to create the physical disk through the method
     *             {@link LibvirtStorageAdaptor#createPhysicalDiskByQemuImg(String, KVMStoragePool, PhysicalDiskFormat, Storage.ProvisioningType, long, byte[])}
     *             </li>
     *             <li>
     *                 If the format is {@link PhysicalDiskFormat#DIR} or {@link PhysicalDiskFormat#TAR}, utilize Libvirt to create the physical disk through the method
     *                 {@link LibvirtStorageAdaptor#createPhysicalDiskByLibVirt(String, KVMStoragePool, PhysicalDiskFormat, Storage.ProvisioningType, long)}
     *             </li>
     *         </ul>
     *     </li>
     *     <li>
     *         For the rest of the {@link StoragePoolType} types, utilizes the Libvirt method
     *         {@link LibvirtStorageAdaptor#createPhysicalDiskByLibVirt(String, KVMStoragePool, PhysicalDiskFormat, Storage.ProvisioningType, long)}
     *     </li>
     * </ul>
     */
    @Override
    public KVMPhysicalDisk createPhysicalDisk(String name, KVMStoragePool pool,
            PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, byte[] passphrase) {

        logger.info("Attempting to create volume {} ({}) in pool {} with size {}", name, pool.getType().toString(), pool.getUuid(), toHumanReadableSize(size));

        StoragePoolType poolType = pool.getType();
        if (StoragePoolType.RBD.equals(poolType)) {
            Map<String, String> details = pool.getDetails();
            String dataPool = (details == null) ? null : details.get(KVMPhysicalDisk.RBD_DEFAULT_DATA_POOL);

            // Create the raw RBD image first. For encrypted volumes we apply a native librbd LUKS header
            // afterwards via `rbd encryption format` (engine='librbd'). We deliberately do NOT hand the
            // passphrase to qemu-img, which would instead produce a qemu-native LUKS container.
            // librbd keeps the header in the image, in front of the data, so the image of an encrypted volume
            // is larger than the volume by the size of the header: the Instance then sees the size of the volume.
            boolean encrypted = passphrase != null && passphrase.length > 0;
            long imageSize = encrypted ? size + LUKS2_HEADER_RESERVE_BYTES : size;
            KVMPhysicalDisk disk = (dataPool == null) ?
                    createPhysicalDiskByLibVirt(name, pool, PhysicalDiskFormat.RAW, provisioningType, imageSize) :
                    createPhysicalDiskByQemuImg(name, pool, PhysicalDiskFormat.RAW, provisioningType, imageSize, null);

            if (encrypted) {
                reserveRbdLuks2Header(pool, name, size);
                formatRbdImageEncryption(pool, name, passphrase);
                disk.setQemuEncryptFormat(QemuObject.EncryptFormat.LUKS2);
            }
            return disk;
        } else if (QEMU_IMG_MANAGED_POOL_TYPES.contains(poolType)) {
            switch (format) {
                case QCOW2:
                case RAW:
                    return createPhysicalDiskByQemuImg(name, pool, format, provisioningType, size, passphrase);
                case DIR:
                case TAR:
                    return createPhysicalDiskByLibVirt(name, pool, format, provisioningType, size);
                default:
                    throw new CloudRuntimeException("Unexpected disk format is specified.");
            }
        } else {
            return createPhysicalDiskByLibVirt(name, pool, format, provisioningType, size);
        }
    }

    private KVMPhysicalDisk createPhysicalDiskByLibVirt(String name, KVMStoragePool pool,
            PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size) {
        LibvirtStoragePool libvirtPool = (LibvirtStoragePool) pool;
        StoragePool virtPool = libvirtPool.getPool();
        LibvirtStorageVolumeDef.VolumeFormat libvirtformat = LibvirtStorageVolumeDef.VolumeFormat.getFormat(format);

        String volPath = null;
        String volName = null;
        long volAllocation = 0;
        long volCapacity = 0;

        LibvirtStorageVolumeDef volDef = new LibvirtStorageVolumeDef(name,
                size, libvirtformat, null, null);
        logger.debug(volDef.toString());
        try {
            StorageVol vol = virtPool.storageVolCreateXML(volDef.toString(), 0);
            volPath = vol.getPath();
            volName = vol.getName();
            volAllocation = vol.getInfo().allocation;
            volCapacity = vol.getInfo().capacity;
        } catch (LibvirtException e) {
            throw new CloudRuntimeException(e.toString());
        }

        KVMPhysicalDisk disk = new KVMPhysicalDisk(volPath, volName, pool);
        disk.setFormat(format);
        disk.setSize(volAllocation);
        disk.setVirtualSize(volCapacity);
        return disk;
    }


    private KVMPhysicalDisk createPhysicalDiskByQemuImg(String name, KVMStoragePool pool, PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size,
                                                        byte[] passphrase) {
        String volPath;
        String volName = name;
        long virtualSize = 0;
        long actualSize = 0;
        QemuObject.EncryptFormat encryptFormat = null;
        List<QemuObject> passphraseObjects = new ArrayList<>();
        final int timeout = 0;
        QemuImgFile destFile;

        if (StoragePoolType.RBD.equals(pool.getType())) {
            volPath = pool.getSourceDir() + File.separator + name;
            destFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(pool, volPath));
        } else {
            volPath = pool.getLocalPath() + File.separator + name;
            destFile = new QemuImgFile(volPath);
        }

        destFile.setFormat(format);
        destFile.setSize(size);
        Map<String, String> options = new HashMap<String, String>();
        if (QEMU_IMG_MANAGED_POOL_TYPES.contains(pool.getType())) {
            options.put(QemuImg.PREALLOCATION, QemuImg.PreallocationType.getPreallocationType(provisioningType).toString());
        }

        try (KeyFile keyFile = new KeyFile(passphrase)) {
            QemuImg qemu = new QemuImg(timeout);
            if (keyFile.isSet()) {
                passphraseObjects.add(QemuObject.prepareSecretForQemuImg(format, QemuObject.EncryptFormat.LUKS, keyFile.toString(), "sec0", options));

                // make room for encryption header on raw format, use LUKS
                if (format == PhysicalDiskFormat.RAW) {
                    destFile.setSize(destFile.getSize() - (16 << 20));
                    destFile.setFormat(PhysicalDiskFormat.LUKS);
                }

                encryptFormat = QemuObject.EncryptFormat.LUKS;
            }
            qemu.create(destFile, null, options, passphraseObjects);
            Map<String, String> info = qemu.info(destFile);
            virtualSize = Long.parseLong(info.get(QemuImg.VIRTUAL_SIZE));
            actualSize = new File(destFile.getFileName()).length();
        } catch (QemuImgException | LibvirtException | IOException e) {
            throw new CloudRuntimeException(String.format("Failed to create %s due to a failed execution of qemu-img", volPath), e);
        }

        KVMPhysicalDisk disk = new KVMPhysicalDisk(volPath, volName, pool);
        disk.setFormat(format);
        disk.setSize(actualSize);
        disk.setVirtualSize(virtualSize);
        disk.setQemuEncryptFormat(encryptFormat);
        return disk;
    }

    @Override
    public boolean connectPhysicalDisk(String name, KVMStoragePool pool, Map<String, String> details, boolean isVMMigrate) {
        // this is for managed storage that needs to prep disks prior to use

        return true;
    }

    @Override
    public boolean disconnectPhysicalDisk(String uuid, KVMStoragePool pool) {
        // this is for managed storage that needs to cleanup disks after use
        return true;
    }

    @Override
    public boolean disconnectPhysicalDisk(Map<String, String> volumeToDisconnect) {
        // this is for managed storage that needs to cleanup disks after use
        return false;
    }

    @Override
    public boolean disconnectPhysicalDiskByPath(String localPath) {
        // we've only ever cleaned up ISOs that are NFS mounted
        String poolUuid = null;
        if (localPath != null && localPath.startsWith(_mountPoint) && localPath.endsWith(".iso")) {
            String[] token = localPath.split("/");

            if (token.length > 3) {
                poolUuid = token[2];
            }
        } else {
            return false;
        }

        if (poolUuid == null) {
            return false;
        }

        try {
            Connect conn = LibvirtConnection.getConnection();

            conn.storagePoolLookupByUUIDString(poolUuid);

            deleteStoragePool(poolUuid);

            return true;
        } catch (LibvirtException ex) {
            return false;
        } catch (CloudRuntimeException ex) {
            return false;
        }
    }

    @Override
    public boolean deletePhysicalDisk(String uuid, KVMStoragePool pool, Storage.ImageFormat format) {

        logger.info("Attempting to remove volume " + uuid + " from pool " + pool.getUuid());

        LibvirtStoragePool libvirtPool = (LibvirtStoragePool)pool;
        try {
            StorageVol vol = getVolume(libvirtPool.getPool(), uuid);
            if (vol == null) {
                logger.warn("Volume {} not found in libvirt pool {}, it may have been already deleted", uuid, pool.getUuid());
                return true;
            }
            logger.debug("Instructing libvirt to remove volume {} from pool {}", uuid, pool.getUuid());
            if(Storage.ImageFormat.DIR.equals(format)){
                deleteDirVol(libvirtPool, vol);
            } else {
                deleteVol(libvirtPool, vol);
            }
            vol.free();
            return true;
        } catch (LibvirtException e) {
            throw new CloudRuntimeException(e.toString());
        }
    }

    static String maskRbdKey(String message) {
        return message == null ? null : message.replaceAll("key=[^:\\s]*", "key=******");
    }

    public static Rados connectToCeph(KVMStoragePool pool) throws RadosException {
        return connectToCeph(pool, null);
    }

    /**
     * Opens a connected handle to the Ceph cluster of the pool, with the agent's Ceph timeouts applied (see
     * {@link CephUtil}); the caller releases it with {@link CephUtil#shutDownQuietly(Rados)}.
     *
     * @param dataPool the RBD data pool for images created on this handle, or null to leave it unset
     */
    public static Rados connectToCeph(KVMStoragePool pool, String dataPool) throws RadosException {
        return CephUtil.connect(pool.getAuthUserName(), RbdUtils.getRbdMonitors(pool.getSourceHost(), pool.getSourcePort()),
                pool.getAuthSecret(), dataPool);
    }

    protected boolean rbdImageExists(KVMStoragePool pool, String imageName) throws RadosException, RbdException {
        Rados r = connectToCeph(pool);
        try {
            IoCTX io = r.ioCtxCreate(pool.getSourceDir());
            try {
                return Arrays.asList(new Rbd(io).list()).contains(imageName);
            } finally {
                r.ioCtxDestroy(io);
            }
        } finally {
            r.shutDown();
        }
    }

    /**
     * Removes an RBD image left behind by a failed copy, so that it does not make every later copy fail with "File exists"
     */
    protected void removeRbdImageQuietly(KVMStoragePool pool, String imageName) {
        try {
            Rados r = connectToCeph(pool);
            try {
                IoCTX io = r.ioCtxCreate(pool.getSourceDir());
                try {
                    Rbd rbd = new Rbd(io);
                    if (Arrays.asList(rbd.list()).contains(imageName)) {
                        rbd.remove(imageName);
                        logger.info("Removed the incomplete RBD image {}/{} left by the failed copy", pool.getSourceDir(), imageName);
                    }
                } finally {
                    r.ioCtxDestroy(io);
                }
            } finally {
                r.shutDown();
            }
        } catch (RadosException | RbdException e) {
            logger.warn("Failed to remove the incomplete RBD image {}/{} left by the failed copy, remove it manually: {}", pool.getSourceDir(), imageName, e.getMessage());
        }
    }

    /**
     * This function copies a physical disk from Secondary Storage to Primary Storage
     * or from Primary to Primary Storage
     *
     * The first time a template is deployed in Primary Storage it will be copied from
     * Secondary to Primary.
     *
     * If it has been created on Primary Storage, it will be copied on the Primary Storage
     */
    @Override
    public KVMPhysicalDisk createDiskFromTemplate(KVMPhysicalDisk template,
            String name, PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, KVMStoragePool destPool, int timeout, byte[] passphrase) {

        logger.info("Creating volume " + name + " from template " + template.getName() + " in pool " + destPool.getUuid() +
                " (" + destPool.getType().toString() + ") with size " + toHumanReadableSize(size));

        KVMPhysicalDisk disk = null;

        if (destPool.getType() == StoragePoolType.RBD) {
            disk = createDiskFromTemplateOnRBD(template, name, format, provisioningType, size, destPool, timeout, passphrase);
        } else {
            try (KeyFile keyFile = new KeyFile(passphrase)){
                String newUuid = name;
                List<QemuObject> passphraseObjects = new ArrayList<>();
                disk = destPool.createPhysicalDisk(newUuid, format, provisioningType, template.getVirtualSize(), passphrase);
                if (disk == null) {
                    throw new CloudRuntimeException("Failed to create disk from template " + template.getName());
                }

                if (template.getFormat() == PhysicalDiskFormat.TAR) {
                    Script.runSimpleBashScript("tar -x -f " + template.getPath() + " -C " + disk.getPath(), timeout); // TO BE FIXED to aware provisioningType
                } else if (template.getFormat() == PhysicalDiskFormat.DIR) {
                    Script.runSimpleBashScript("mkdir -p " + disk.getPath());
                    Script.runSimpleBashScript("chmod 755 " + disk.getPath());
                    Script.runSimpleBashScript("tar -x -f " + template.getPath() + "/*.tar -C " + disk.getPath(), timeout);
                } else if (format == PhysicalDiskFormat.QCOW2) {
                    QemuImg qemu = new QemuImg(timeout);
                    QemuImgFile destFile = new QemuImgFile(disk.getPath(), format);
                    if (size > template.getVirtualSize()) {
                        destFile.setSize(size);
                    } else {
                        destFile.setSize(template.getVirtualSize());
                    }
                    Map<String, String> options = new HashMap<String, String>();
                    options.put("preallocation", QemuImg.PreallocationType.getPreallocationType(provisioningType).toString());


                    if (keyFile.isSet()) {
                        passphraseObjects.add(QemuObject.prepareSecretForQemuImg(format, QemuObject.EncryptFormat.LUKS, keyFile.toString(), "sec0", options));
                        disk.setQemuEncryptFormat(QemuObject.EncryptFormat.LUKS);
                    }

                    QemuImgFile srcFile = new QemuImgFile(template.getPath(), template.getFormat());
                    Boolean createFullClone = AgentPropertiesFileHandler.getPropertyValue(AgentProperties.CREATE_FULL_CLONE);
                    switch(provisioningType){
                    case THIN:
                        logger.info("Creating volume [{}] {} backing file [{}] as the property [{}] is [{}].", destFile.getFileName(), createFullClone ? "without" : "with",
                                template.getPath(), AgentProperties.CREATE_FULL_CLONE.getName(), createFullClone);
                        if (createFullClone) {
                            qemu.convert(srcFile, destFile, options, passphraseObjects, null, false);
                        } else {
                            qemu.create(destFile, srcFile, options, passphraseObjects);
                        }
                        break;
                    case SPARSE:
                    case FAT:
                        srcFile = new QemuImgFile(template.getPath(), template.getFormat());
                        qemu.convert(srcFile, destFile, options, passphraseObjects, null, false);
                        break;
                    }
                } else if (format == PhysicalDiskFormat.RAW) {
                    PhysicalDiskFormat destFormat = PhysicalDiskFormat.RAW;
                    Map<String, String> options = new HashMap<String, String>();

                    if (keyFile.isSet()) {
                        destFormat = PhysicalDiskFormat.LUKS;
                        disk.setQemuEncryptFormat(QemuObject.EncryptFormat.LUKS);
                        passphraseObjects.add(QemuObject.prepareSecretForQemuImg(destFormat, QemuObject.EncryptFormat.LUKS, keyFile.toString(), "sec0", options));
                    }

                    QemuImgFile sourceFile = new QemuImgFile(template.getPath(), template.getFormat());
                    QemuImgFile destFile = new QemuImgFile(disk.getPath(), destFormat);
                    if (size > template.getVirtualSize()) {
                        destFile.setSize(size);
                    } else {
                        destFile.setSize(template.getVirtualSize());
                    }
                    QemuImg qemu = new QemuImg(timeout);
                    qemu.convert(sourceFile, destFile, options, passphraseObjects, null, false);
                }
            } catch (QemuImgException | LibvirtException | IOException e) {
                throw new CloudRuntimeException(String.format("Failed to create %s due to a failed execution of qemu-img", name), e);
            }
        }

        return disk;
    }

    private KVMPhysicalDisk createDiskFromTemplateOnRBD(KVMPhysicalDisk template,
            String name, PhysicalDiskFormat format, Storage.ProvisioningType provisioningType, long size, KVMStoragePool destPool, int timeout, byte[] passphrase){

        /*
            With RBD you can't run qemu-img convert with an existing RBD image as destination
            qemu-img will exit with the error that the destination already exists.
            So for RBD we don't create the image, but let qemu-img do that for us.

            We then create a KVMPhysicalDisk object that we can return
         */

        KVMStoragePool srcPool = template.getPool();
        Map<String, String> destDetails = destPool.getDetails();
        String dataPool = (destDetails == null) ? null : destDetails.get(KVMPhysicalDisk.RBD_DEFAULT_DATA_POOL);
        KVMPhysicalDisk disk = null;
        String newUuid = name;

        format = PhysicalDiskFormat.RAW;
        disk = new KVMPhysicalDisk(destPool.getSourceDir() + "/" + newUuid, newUuid, destPool);
        disk.setFormat(format);
        if (size > template.getVirtualSize()) {
            disk.setSize(size);
            disk.setVirtualSize(size);
        } else {
            // leave these as they were if size isn't applicable
            disk.setSize(template.getVirtualSize());
            disk.setVirtualSize(disk.getSize());
        }


        if (passphrase != null && passphrase.length > 0) {
            boolean sameClusterRbd = srcPool.getType() == StoragePoolType.RBD
                    && srcPool.getSourceHost().equals(destPool.getSourceHost())
                    && srcPool.getSourceDir().equals(destPool.getSourceDir());
            if (sameClusterRbd) {
                return createEncryptedRootCoWClone(template, destPool, newUuid, disk, passphrase, timeout);
            }
            return createEncryptedRootFullCopy(srcPool, template, destPool, newUuid, disk, passphrase);
        }

        QemuImgFile srcFile;
        QemuImgFile destFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(destPool, disk.getPath()));
        destFile.setFormat(format);

        if (srcPool.getType() != StoragePoolType.RBD) {
            srcFile = new QemuImgFile(template.getPath(), template.getFormat());
            try{
                QemuImg qemu = new QemuImg(timeout);
                qemu.convert(srcFile, destFile);
            } catch (QemuImgException | LibvirtException e) {
                logger.error("Failed to create " + disk.getPath() +
                        " due to a failed executing of qemu-img: " + e.getMessage());
            }
        } else {

            /**
             * We have to find out if the source file is in the same RBD pool and has
             * RBD format 2 before we can do a layering/clone operation on the RBD image
             *
             * This will be the case when the template is already on Primary Storage and
             * we want to copy it
             */

            try {
                if ((srcPool.getSourceHost().equals(destPool.getSourceHost())) && (srcPool.getSourceDir().equals(destPool.getSourceDir()))) {
                    /* We are on the same Ceph cluster, but we require RBD format 2 on the source image */
                    logger.debug("Trying to perform a RBD clone (layering) since we are operating in the same storage pool");

                    Rados r = null;
                    IoCTX io = null;
                    Rbd rbd = null;
                    RbdImage srcImage = null;
                    try {
                        r = connectToCeph(srcPool, dataPool);

                        io = r.ioCtxCreate(srcPool.getSourceDir());
                        rbd = new Rbd(io);
                        // The template is the parent of the clone and is not written to on this path, so it
                        // is opened read only. A read write open registers a watcher on the image header and
                        // lets the image take the exclusive lock, neither of which a clone needs.
                        srcImage = rbd.openReadOnly(template.getName());

                        if (srcImage.isOldFormat()) {
                            /* The source image is RBD format 1, we have to do a regular copy */
                            logger.debug("The source image " + srcPool.getSourceDir() + "/" + template.getName() +
                                    " is RBD format 1. We have to perform a regular copy (" + toHumanReadableSize(disk.getVirtualSize()) + " bytes)");

                            rbd.create(disk.getName(), disk.getVirtualSize(), RBD_FEATURES, rbdOrder);
                            RbdImage destImage = rbd.open(disk.getName());
                            try {
                                logger.debug("Starting to copy " + srcImage.getName() +  " to " + destImage.getName() + " in Ceph pool " + srcPool.getSourceDir());
                                rbd.copy(srcImage, destImage);

                                logger.debug("Finished copying " + srcImage.getName() +  " to " + destImage.getName() + " in Ceph pool " + srcPool.getSourceDir());

                                /*
                                 * rbd_close is where librbd flushes, so closing an image that was just
                                 * written is the last point a lost write can surface. It has to fail the
                                 * copy rather than be logged and forgotten.
                                 */
                                rbd.close(destImage);
                                destImage = null;
                            } finally {
                                CephUtil.closeQuietly(rbd, destImage, disk.getName());
                            }
                        } else {
                            logger.debug("The source image " + srcPool.getSourceDir() + "/" + template.getName()
                                    + " is RBD format 2. We will perform a RBD snapshot+clone (layering)");


                            logger.debug("Checking if RBD snapshot " + srcPool.getSourceDir() + "/" + template.getName()
                                    + "@" + rbdTemplateSnapName + " exists prior to attempting a clone operation.");

                            List<RbdSnapInfo> snaps = srcImage.snapList();
                            logger.debug("Found " + snaps.size() +  " snapshots on RBD image " + srcPool.getSourceDir() + "/" + template.getName());
                            boolean snapFound = false;
                            for (RbdSnapInfo snap : snaps) {
                                if (rbdTemplateSnapName.equals(snap.name)) {
                                    logger.debug("RBD snapshot " + srcPool.getSourceDir() + "/" + template.getName()
                                            + "@" + rbdTemplateSnapName + " already exists.");
                                    snapFound = true;
                                    break;
                                }
                            }

                            if (!snapFound) {
                                /*
                                 * Creating and protecting the base snapshot are writes, so they need a
                                 * writable handle. Only the first clone of a template comes through here;
                                 * every later clone finds the snapshot and keeps the read only handle.
                                 */
                                CephUtil.closeQuietly(rbd, srcImage, template.getName());
                                /*
                                 * The handle is dead once it is closed, and closing it twice frees the same
                                 * native pointer twice. Clear it before the reopen, which can throw.
                                 */
                                srcImage = null;
                                srcImage = rbd.open(template.getName());

                                logger.debug("Creating RBD snapshot " + rbdTemplateSnapName + " on image " + name);
                                srcImage.snapCreate(rbdTemplateSnapName);
                                logger.debug("Protecting RBD snapshot " + rbdTemplateSnapName + " on image " + name);
                                srcImage.snapProtect(rbdTemplateSnapName);
                            }

                            rbd.clone(template.getName(), rbdTemplateSnapName, io, disk.getName(), RBD_FEATURES, rbdOrder);
                            logger.debug("Successfully cloned " + template.getName() + "@" + rbdTemplateSnapName + " to " + disk.getName());
                            /* We also need to resize the image if the VM was deployed with a larger root disk size */
                            if (disk.getVirtualSize() > template.getVirtualSize()) {
                                RbdImage diskImage = rbd.open(disk.getName());
                                try {
                                    diskImage.resize(disk.getVirtualSize());
                                    logger.debug("Resized " + disk.getName() + " to " + toHumanReadableSize(disk.getVirtualSize()));
                                } finally {
                                    CephUtil.closeQuietly(rbd, diskImage, disk.getName());
                                }
                            }

                        }
                    } finally {
                        CephUtil.closeQuietly(rbd, srcImage, template.getName());
                        CephUtil.ioCtxDestroyQuietly(r, io);
                        CephUtil.shutDownQuietly(r);
                    }
                } else {
                    /* The source pool or host is not the same Ceph cluster, we do a simple copy with Qemu-Img */
                    logger.debug("Both the source and destination are RBD, but not the same Ceph cluster. Performing a copy");

                    Rados rSrc = null;
                    Rados rDest = null;
                    IoCTX sIO = null;
                    IoCTX dIO = null;
                    Rbd sRbd = null;
                    Rbd dRbd = null;
                    RbdImage srcImage = null;
                    RbdImage destImage = null;
                    try {
                        rSrc = connectToCeph(srcPool);
                        rDest = connectToCeph(destPool, dataPool);

                        sIO = rSrc.ioCtxCreate(srcPool.getSourceDir());
                        sRbd = new Rbd(sIO);

                        dIO = rDest.ioCtxCreate(destPool.getSourceDir());
                        dRbd = new Rbd(dIO);

                        logger.debug("Creating " + disk.getName() + " on the destination cluster " + rDest.confGet("mon_host") + " in pool " +
                                destPool.getSourceDir());
                        dRbd.create(disk.getName(), disk.getVirtualSize(), RBD_FEATURES, rbdOrder);

                        // The template is only read from on this path, so it is opened read only.
                        srcImage = sRbd.openReadOnly(template.getName());
                        destImage = dRbd.open(disk.getName());

                        logger.debug("Copying " + template.getName() + " from Ceph cluster " + rSrc.confGet("mon_host") + " to " + disk.getName()
                                + " on cluster " + rDest.confGet("mon_host"));
                        sRbd.copy(srcImage, destImage);

                        /*
                         * rbd_close is where librbd flushes, so closing the destination is the last point
                         * a lost write can surface. It has to fail the copy rather than be logged.
                         */
                        dRbd.close(destImage);
                        destImage = null;
                    } finally {
                        CephUtil.closeQuietly(sRbd, srcImage, template.getName());
                        CephUtil.closeQuietly(dRbd, destImage, disk.getName());
                        CephUtil.ioCtxDestroyQuietly(rSrc, sIO);
                        CephUtil.ioCtxDestroyQuietly(rDest, dIO);
                        CephUtil.shutDownQuietly(rSrc);
                        CephUtil.shutDownQuietly(rDest);
                    }
                }
            } catch (RadosException e) {
                logger.error("Failed to perform a RADOS action on the Ceph cluster, the error was: " + e.getMessage());
                disk = null;
            } catch (RbdException e) {
                logger.error("Failed to perform a RBD action on the Ceph cluster, the error was: " + e.getMessage());
                disk = null;
            }
        }

        // Encrypted volumes are handled by the early return above (create empty -> luks2 format ->
        // import template through encryption); the clone/convert path here is for plaintext volumes.
        return disk;
    }

    /**
     * Make sure a snapshot of a template image exists and is protected. Fine if another host creates or protects
     * it at the same time, and if an earlier attempt created it but did not get to protect it.
     */
    private void ensureProtectedSnapshot(RbdImage templateImage, String snapshotName) throws RbdException {
        if (findRbdSnapshot(templateImage, snapshotName) == null) {
            try {
                templateImage.snapCreate(snapshotName);
            } catch (RbdException e) {
                if (findRbdSnapshot(templateImage, snapshotName) == null) {
                    throw e;
                }
            }
        }
        if (!templateImage.snapIsProtected(snapshotName)) {
            try {
                templateImage.snapProtect(snapshotName);
            } catch (RbdException e) {
                if (!templateImage.snapIsProtected(snapshotName)) {
                    throw e;
                }
            }
        }
    }

    /**
     * Prepare the template snapshot encrypted roots are cloned from, once per template per pool: grow the
     * template by the size of the LUKS2 header, rewrite it without holes, take the snapshot and shrink the
     * template back. Nothing to do if the snapshot exists. If this fails before the snapshot is taken, the
     * next deploy from the template starts over.
     *
     * @param timeout limit for the rewrite of the template, which writes its whole virtual size
     * @return the size of the snapshot
     */
    long prepareLuksTemplateSnapshot(RbdImage templateImage, KVMPhysicalDisk template, KVMStoragePool destPool,
            String luksSnapshotName, long timeout) throws RbdException {
        RbdSnapInfo luksSnapshot = findRbdSnapshot(templateImage, luksSnapshotName);
        if (luksSnapshot != null) {
            // it is only taken of a rewritten template, but may have been left unprotected
            ensureProtectedSnapshot(templateImage, luksSnapshotName);
            return luksSnapshot.size;
        }
        // the rewrite below reads the template from its base snapshot, which only the plaintext clone path
        // creates: take it here when the first deploy from this template is encrypted
        ensureProtectedSnapshot(templateImage, rbdTemplateSnapName);
        RbdSnapInfo baseSnapshot = findRbdSnapshot(templateImage, rbdTemplateSnapName);
        if (baseSnapshot == null) {
            throw new RbdException(String.format("Snapshot %s@%s is not there after it was created", template.getName(), rbdTemplateSnapName), -2);
        }
        // The size of the template is the size of its base snapshot: the template itself is grown by the size of the
        // header while a deployment prepares it, which takes as long as the rewrite, and is shrunk back right after,
        // as its unencrypted clones must keep the size of the template.
        long templateSize = baseSnapshot.size;
        long luksSnapshotSize = templateSize + getRbdLuks2HeaderSize(templateImage.stat().obj_size);
        templateImage.resize(luksSnapshotSize);
        try {
            // fill the template's holes first: an encrypted clone reads a hole in its parent as
            // garbage once a guest write copies up the object around it
            createRbdEncryption().copyTemplateDense(destPool.getSourceHost(), destPool.getSourcePort(),
                    destPool.getAuthUserName(), destPool.getAuthSecret(), destPool.getSourceDir(),
                    template.getName(), rbdTemplateSnapName, timeout);
            // a deployment that failed during the rewrite has shrunk the template back
            templateImage.resize(luksSnapshotSize);
            // fine if another deployment prepared the same template in the meantime: clone from its snapshot
            ensureProtectedSnapshot(templateImage, luksSnapshotName);
            RbdSnapInfo preparedSnapshot = findRbdSnapshot(templateImage, luksSnapshotName);
            if (preparedSnapshot == null) {
                throw new RbdException(String.format("Snapshot %s@%s is not there after it was created", template.getName(), luksSnapshotName), -2);
            }
            luksSnapshotSize = preparedSnapshot.size;
        } finally {
            templateImage.resize(templateSize);
        }
        logger.debug("Prepared LUKS-reserved template snapshot {}@{}", template.getName(), luksSnapshotName);
        return luksSnapshotSize;
    }

    /**
     * Seam for unit tests.
     */
    protected RbdEncryption createRbdEncryption() {
        return new RbdEncryption();
    }

    /**
     * Option A (thin CoW encrypted root), used when the template already lives on the same RBD cluster
     * as the destination pool. Per the Ceph "Image Encryption" clone recipe: grow the template base to
     * reserve LUKS2-header space, snapshot+protect that grown state (the template itself is shrunk back),
     * clone from it, apply a LUKS2 header, then resize the clone to the requested size. The inherited
     * (plaintext) template data stays readable through the clone's encryption, and the clone is a thin CoW
     * image (only the header is written).
     *
     * @return the encrypted CoW clone, or {@code null} if the Ceph operations failed
     */
    private KVMPhysicalDisk createEncryptedRootCoWClone(KVMPhysicalDisk template, KVMStoragePool destPool,
            String newUuid, KVMPhysicalDisk disk, byte[] passphrase, long timeout) {
        // not "-luks": templates prepared before carry a snapshot of that name that still has holes
        String luksReservedSnapshotName = rbdTemplateSnapName + "-luks2";
        Rados radosConnection = null;
        IoCTX ioContext = null;
        Rbd rbdClient = null;
        RbdImage templateImage = null;
        long cloneSize;
        try {
            radosConnection = connectToCeph(destPool);
            ioContext = radosConnection.ioCtxCreate(destPool.getSourceDir());
            rbdClient = new Rbd(ioContext);
            templateImage = rbdClient.open(template.getName());
            long luksSnapshotSize = prepareLuksTemplateSnapshot(templateImage, template, destPool, luksReservedSnapshotName, timeout);
            rbdClient.clone(template.getName(), luksReservedSnapshotName, ioContext, newUuid, RBD_FEATURES, rbdOrder);
            RbdImage cloneImage = rbdClient.open(newUuid);
            try {
                cloneSize = luksSnapshotSize - getRbdLuks2HeaderSize(cloneImage.stat().obj_size);
            } finally {
                closeRbdImage(rbdClient, cloneImage, newUuid);
            }
        } catch (RadosException | RbdException e) {
            logger.error("Failed to create encrypted CoW clone {}: {}", newUuid, e.getMessage());
            return null;
        } finally {
            if (rbdClient != null && templateImage != null) {
                try {
                    rbdClient.close(templateImage);
                } catch (RbdException ignored) {
                    // best-effort close of the template handle
                }
            }
            if (radosConnection != null && ioContext != null) {
                radosConnection.ioCtxDestroy(ioContext);
            }
        }
        formatRbdImageEncryption(destPool, newUuid, passphrase);
        if (disk.getVirtualSize() != cloneSize) {
            // the header of the clone follows its own object size, which may differ from the one the snapshot was
            // sized with: grow or shrink the clone to the requested root size (encryption-aware)
            new RbdEncryption().resize(destPool.getSourceHost(), destPool.getSourcePort(),
                    destPool.getAuthUserName(), destPool.getAuthSecret(), destPool.getSourceDir(),
                    newUuid, disk.getVirtualSize(), disk.getVirtualSize() < cloneSize, passphrase);
        }
        disk.setQemuEncryptFormat(QemuObject.EncryptFormat.LUKS2);
        return disk;
    }

    private static RbdSnapInfo findRbdSnapshot(RbdImage image, String snapshotName) throws RbdException {
        for (RbdSnapInfo snapshotInfo : image.snapList()) {
            if (snapshotName.equals(snapshotInfo.name)) {
                return snapshotInfo;
            }
        }
        return null;
    }

    /**
     * Option B (full-copy encrypted root), used when the template is not on the same RBD cluster (e.g. first
     * use from secondary storage). Create an empty image, apply a LUKS2 header, then import the template
     * THROUGH the encryption layer (qemu-img convert -n). Correct but not thin (no CoW).
     *
     * @return the encrypted image, or {@code null} if the Ceph operations failed
     */
    private KVMPhysicalDisk createEncryptedRootFullCopy(KVMStoragePool srcPool, KVMPhysicalDisk template,
            KVMStoragePool destPool, String newUuid, KVMPhysicalDisk disk, byte[] passphrase) {
        long imageSizeWithLuksHeader = disk.getVirtualSize() + LUKS2_HEADER_RESERVE_BYTES;
        Rados radosConnection = null;
        IoCTX ioContext = null;
        try {
            radosConnection = connectToCeph(destPool);
            ioContext = radosConnection.ioCtxCreate(destPool.getSourceDir());
            Rbd rbdClient = new Rbd(ioContext);
            rbdClient.create(newUuid, imageSizeWithLuksHeader, RBD_FEATURES, rbdOrder);
            reserveRbdLuks2Header(rbdClient, newUuid, disk.getVirtualSize());
        } catch (RadosException | RbdException e) {
            logger.error("Failed to create encrypted RBD image {}: {}", newUuid, e.getMessage());
            return null;
        } finally {
            if (radosConnection != null && ioContext != null) {
                radosConnection.ioCtxDestroy(ioContext);
            }
        }
        formatRbdImageEncryption(destPool, newUuid, passphrase);
        boolean sourceIsRbdPool = srcPool.getType() == StoragePoolType.RBD;
        new RbdEncryption().importTemplate(
                sourceIsRbdPool ? srcPool.getSourceDir() : null, sourceIsRbdPool ? template.getName() : null,
                sourceIsRbdPool ? null : template.getPath(), sourceIsRbdPool ? null : template.getFormat().toString(),
                destPool.getSourceHost(), destPool.getSourcePort(), destPool.getAuthUserName(), destPool.getAuthSecret(),
                destPool.getSourceDir(), newUuid, passphrase, CryptSetup.LuksType.LUKS2);
        disk.setQemuEncryptFormat(QemuObject.EncryptFormat.LUKS2);
        return disk;
    }

    /**
     * Apply native librbd LUKS encryption to an existing RBD image via the rbd CLI.
     * Isolated here so the CLI dependency can later be swapped for a native (JNA) librbd binding.
     */
    private void formatRbdImageEncryption(KVMStoragePool pool, String image, byte[] passphrase) {
        new RbdEncryption().format(pool.getSourceHost(), pool.getSourcePort(), pool.getAuthUserName(),
                pool.getAuthSecret(), pool.getSourceDir(), image, passphrase, CryptSetup.LuksType.LUKS2);
    }

    @Override
    public KVMPhysicalDisk createTemplateFromDisk(KVMPhysicalDisk disk, String name, PhysicalDiskFormat format, long size, KVMStoragePool destPool) {
        return null;
    }

    @Override
    public List<KVMPhysicalDisk> listPhysicalDisks(String storagePoolUuid, KVMStoragePool pool) {
        LibvirtStoragePool libvirtPool = (LibvirtStoragePool)pool;
        StoragePool virtPool = libvirtPool.getPool();
        List<KVMPhysicalDisk> disks = new ArrayList<KVMPhysicalDisk>();
        try {
            String[] vols = virtPool.listVolumes();
            for (String volName : vols) {
                KVMPhysicalDisk disk = getPhysicalDisk(volName, pool);
                disks.add(disk);
            }
            return disks;
        } catch (LibvirtException e) {
            throw new CloudRuntimeException(e.toString());
        }
    }

    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout) {
        return copyPhysicalDisk(disk, name, destPool, timeout, null, null, null);
    }

    /**
     * This copies a volume from Primary Storage to Secondary Storage
     *
     * In theory it could also do it the other way around, but the current implementation
     * in ManagementServerImpl shows that the destPool is always a Secondary Storage Pool
     */
    @Override
    public KVMPhysicalDisk copyPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout, byte[] srcPassphrase, byte[] dstPassphrase, Storage.ProvisioningType provisioningType) {

        /**
            With RBD you can't run qemu-img convert with an existing RBD image as destination
            qemu-img will exit with the error that the destination already exists.
            So for RBD we don't create the image, but let qemu-img do that for us.

            We then create a KVMPhysicalDisk object that we can return

            It is however very unlikely that the destPool will be RBD, since it isn't supported
            for Secondary Storage
         */

        KVMStoragePool srcPool = disk.getPool();
        if (ArrayUtils.isNotEmpty(srcPassphrase) && ENCRYPTED_COPY_POOL_TYPES.contains(srcPool.getType())
                && ENCRYPTED_COPY_POOL_TYPES.contains(destPool.getType())) {
            // the volume keeps its passphrase when it is copied to another pool
            return copyEncryptedPhysicalDisk(disk, name, destPool, timeout, srcPassphrase,
                    ArrayUtils.isNotEmpty(dstPassphrase) ? dstPassphrase : srcPassphrase);
        }

        /* Linstor images are always stored as RAW, but Linstor uses qcow2 in DB,
           to support snapshots(backuped) as qcow2 files. */
        PhysicalDiskFormat sourceFormat = srcPool.getType() != StoragePoolType.Linstor ?
                disk.getFormat() : PhysicalDiskFormat.RAW;
        String sourcePath = disk.getPath();

        KVMPhysicalDisk newDisk;
        logger.debug("copyPhysicalDisk: disk size:{}, virtualsize:{} format:{}", toHumanReadableSize(disk.getSize()), toHumanReadableSize(disk.getVirtualSize()), disk.getFormat());
        if (destPool.getType() != StoragePoolType.RBD) {
            if (disk.getFormat() == PhysicalDiskFormat.TAR) {
                newDisk = destPool.createPhysicalDisk(name, PhysicalDiskFormat.DIR, Storage.ProvisioningType.THIN, disk.getVirtualSize(), null);
            } else {
                newDisk = destPool.createPhysicalDisk(name, Storage.ProvisioningType.THIN, disk.getVirtualSize(), null);
            }
        } else {
            newDisk = new KVMPhysicalDisk(destPool.getSourceDir() + "/" + name, name, destPool);
            newDisk.setFormat(PhysicalDiskFormat.RAW);
            newDisk.setSize(disk.getVirtualSize());
            newDisk.setVirtualSize(disk.getSize());
        }

        String destPath = newDisk.getPath();
        PhysicalDiskFormat destFormat = newDisk.getFormat();

        QemuImg qemu;

        try {
            qemu = new QemuImg(timeout);
        } catch (QemuImgException | LibvirtException ex ) {
            throw new CloudRuntimeException("Failed to create qemu-img command", ex);
        }
        QemuImgFile srcFile = null;
        QemuImgFile destFile = null;

        if ((srcPool.getType() != StoragePoolType.RBD) && (destPool.getType() != StoragePoolType.RBD)) {
            if(sourceFormat == PhysicalDiskFormat.TAR && destFormat == PhysicalDiskFormat.DIR) { //LXC template
                Script.runSimpleBashScript("cp "+ sourcePath + " " + destPath);
            } else if (sourceFormat == PhysicalDiskFormat.TAR) {
                Script.runSimpleBashScript("tar -x -f " + sourcePath + " -C " + destPath, timeout);
            } else if (sourceFormat == PhysicalDiskFormat.DIR) {
                Script.runSimpleBashScript("mkdir -p " + destPath);
                Script.runSimpleBashScript("chmod 755 " + destPath);
                Script.runSimpleBashScript("cp -p -r " + sourcePath + "/* " + destPath, timeout);
            } else {
                srcFile = new QemuImgFile(sourcePath, sourceFormat);
                try {
                    Map<String, String> info = qemu.info(srcFile);
                    String backingFile = info.get(QemuImg.BACKING_FILE);
                    // qcow2 templates can just be copied into place
                    if (sourceFormat.equals(destFormat) && PhysicalDiskFormat.QCOW2.equals(destFormat) && backingFile == null && sourcePath.endsWith(".qcow2")) {
                        String result = Script.runSimpleBashScript("cp -f " + sourcePath + " " + destPath, timeout);
                        if (result != null) {
                            throw new CloudRuntimeException("Failed to create disk: " + result);
                        }
                    } else {
                        destFile = new QemuImgFile(destPath, destFormat);
                        try {
                            boolean keepBitmaps = PhysicalDiskFormat.QCOW2.equals(sourceFormat);
                            if (destPool.getType() == StoragePoolType.CLVM) {
                                keepBitmaps = false;
                            }
                            qemu.convert(srcFile, destFile, null, null, null, new QemuImageOptions(srcFile.getFormat(), srcFile.getFileName(), null),
                                    null, false, keepBitmaps, false,
                                    false, null, null);
                            Map<String, String> destInfo = qemu.info(destFile);
                            Long virtualSize = Long.parseLong(destInfo.get(QemuImg.VIRTUAL_SIZE));
                            newDisk.setVirtualSize(virtualSize);
                            newDisk.setSize(virtualSize);
                        } catch (QemuImgException e) {
                            logger.error("Failed to convert [{}] to [{}] due to: [{}].", srcFile.getFileName(), destFile.getFileName(), e.getMessage(), e);
                            newDisk = null;
                        }
                    }
                } catch (QemuImgException e) {
                    logger.error("Failed to fetch the information of file " + srcFile.getFileName() + " the error was: " + e.getMessage());
                    newDisk = null;
                }
            }
        } else if ((srcPool.getType() != StoragePoolType.RBD) && (destPool.getType() == StoragePoolType.RBD)) {
            /**
             * Using qemu-img we copy the QCOW2 disk to RAW (on RBD) directly.
             * To do so it's mandatory that librbd on the system is at least 0.67.7 (Ceph Dumpling)
             */
            logger.debug("The source image is not RBD, but the destination is. We will convert into RBD format 2");
            String rbdDestPath = destPool.getSourceDir() + "/" + name;
            // The copy is made into an image no other operation knows, which is renamed when it is complete: the rename
            // fails if the image exists, so an image created by another operation is neither overwritten nor removed
            String stagingName = name + ".copy-" + UUID.randomUUID();
            boolean destCreatedByCopy = false;
            Rados r = null;
            IoCTX io = null;
            Rbd rbd = null;
            RbdImage image = null;
            try {
                srcFile = new QemuImgFile(sourcePath, sourceFormat);
                String rbdStagingPath = destPool.getSourceDir() + "/" + stagingName;
                destFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(destPool, rbdStagingPath), destFormat);

                if (rbdImageExists(destPool, name)) {
                    // don't touch it: qemu-img can't tell if the existing image is complete
                    logger.error("RBD image {} already exists, it will not be overwritten by the copy of {}", rbdDestPath, srcFile.getFileName());
                    return null;
                }
                destCreatedByCopy = true;

                logger.debug("Starting copy from source image " + srcFile.getFileName() + " to RBD image " + rbdDestPath);
                qemu.convert(srcFile, destFile);
                logger.debug("Successfully converted source image " + srcFile.getFileName() + " to RBD image " + rbdDestPath);

                /* We have to stat the RBD image to see how big it became afterwards */
                r = connectToCeph(destPool);
                logger.debug("Successfully connected to Ceph cluster at " + r.confGet("mon_host"));

                io = r.ioCtxCreate(destPool.getSourceDir());
                rbd = new Rbd(io);

                image = rbd.open(stagingName);
                RbdImageInfo rbdInfo = image.stat();
                newDisk.setSize(rbdInfo.size);
                newDisk.setVirtualSize(rbdInfo.size);
                logger.debug("After copy the resulting RBD image " + rbdDestPath + " is " + toHumanReadableSize(rbdInfo.size) + " bytes long");
                rbd.close(image);
                image = null;
                // fails, and leaves the image of the other operation alone, if it has been created in the meantime
                rbd.rename(stagingName, name);
                destCreatedByCopy = false;
            } catch (QemuImgException | LibvirtException e) {
                String srcFilename = srcFile != null ? srcFile.getFileName() : null;
                String destFilename = destFile != null ? maskCephKey(destFile.getFileName()) : null;
                logger.error(String.format("Failed to convert from %s to %s the error was: %s", srcFilename, destFilename, e.getMessage()));
                newDisk = null;
            } catch (RadosException e) {
                logger.error("A Ceph RADOS operation failed (" + e.getReturnValue() + "). The error was: " + e.getMessage());
                newDisk = null;
            } catch (RbdException e) {
                logger.error("A Ceph RBD operation failed (" + e.getReturnValue() + "). The error was: " + e.getMessage());
                newDisk = null;
            } finally {
                CephUtil.closeQuietly(rbd, image, stagingName);
                CephUtil.ioCtxDestroyQuietly(r, io);
                CephUtil.shutDownQuietly(r);
                // the staging image is removed only once this operation's handle on it is released
                if (destCreatedByCopy) {
                    removeRbdImageQuietly(destPool, stagingName);
                }
            }
        } else {
            /**
             We let Qemu-Img do the work here. Although we could work with librbd and have that do the cloning
             it doesn't benefit us. It's better to keep the current code in place which works
             */
            srcFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(srcPool, sourcePath));
            srcFile.setFormat(sourceFormat);
            if (destPool.getType() == StoragePoolType.RBD) {
                destFile = new QemuImgFile(KVMPhysicalDisk.RBDStringBuilder(destPool, destPath));
            } else {
                destFile = new QemuImgFile(destPath);
            }
            destFile.setFormat(destFormat);

            try {
                qemu.convert(srcFile, destFile);
            } catch (QemuImgException | LibvirtException e) {
                logger.error("Failed to convert " + maskCephKey(srcFile.getFileName()) + " to " + maskCephKey(destFile.getFileName()) + " the error was: " + e.getMessage());
                newDisk = null;
            }
        }

        if (newDisk == null) {
            throw new CloudRuntimeException("Failed to copy " + disk.getPath() + " to " + name);
        }

        return newDisk;
    }

    /**
     * Copies an encrypted volume to another pool. The data is read through the encryption of the source and written
     * through the encryption of the destination, which is created up front: an RBD image gets a native librbd LUKS2
     * header, a volume on a file based pool is a qemu LUKS encrypted QCOW2 file. Copying the encrypted data as is
     * would not do: the destination may need another kind of encryption than the source, and an encrypted RBD clone
     * reads the data it inherits from its (plaintext) parent unencrypted. Any backing chain of the source (an RBD
     * parent or a QCOW2 backing file) is flattened into the destination.
     */
    private KVMPhysicalDisk copyEncryptedPhysicalDisk(KVMPhysicalDisk disk, String name, KVMStoragePool destPool, int timeout,
            byte[] srcPassphrase, byte[] dstPassphrase) {
        KVMStoragePool srcPool = disk.getPool();
        boolean srcOnRbd = srcPool.getType() == StoragePoolType.RBD;
        boolean destOnRbd = destPool.getType() == StoragePoolType.RBD;
        // the size of the disk as seen by the Instance: an RBD image keeps its LUKS2 header in front of the data
        long guestSize = srcOnRbd ? getEncryptedRbdVolumeSize(srcPool, disk.getName()) : disk.getVirtualSize();
        logger.debug("Copying encrypted volume {} from pool {} to {} in pool {}, with a size of {}", disk.getPath(), srcPool.getUuid(),
                name, destPool.getUuid(), toHumanReadableSize(guestSize));

        KVMPhysicalDisk newDisk = destPool.createPhysicalDisk(name, destOnRbd ? PhysicalDiskFormat.RAW : PhysicalDiskFormat.QCOW2,
                Storage.ProvisioningType.THIN, guestSize, dstPassphrase);

        List<Path> cephAuthFiles = new ArrayList<>();
        try (KeyFile srcKeyFile = new KeyFile(srcPassphrase); KeyFile destKeyFile = new KeyFile(dstPassphrase)) {
            QemuImageOptions srcImageOpts = encryptedImageOptions(srcPool, disk.getName(), disk.getPath(),
                    disk.getFormat() == PhysicalDiskFormat.QCOW2 ? PhysicalDiskFormat.QCOW2 : PhysicalDiskFormat.LUKS, SRC_LUKS_SECRET_ID, cephAuthFiles);
            srcImageOpts.setImageOptsFlag(true);
            QemuImageOptions destImageOpts = encryptedImageOptions(destPool, name, newDisk.getPath(), PhysicalDiskFormat.QCOW2,
                    DEST_LUKS_SECRET_ID, cephAuthFiles);

            QemuImgFile srcFile = new QemuImgFile(disk.getPath(), srcOnRbd ? PhysicalDiskFormat.RAW : disk.getFormat());
            List<QemuObject> secrets = List.of(createSecretObject(SRC_LUKS_SECRET_ID, srcKeyFile), createSecretObject(DEST_LUKS_SECRET_ID, destKeyFile));
            new QemuImg(timeout).convert(srcFile, null, null, null, secrets, srcImageOpts, destImageOpts, null, false, false, false, false, null, null);
        } catch (IOException | QemuImgException | LibvirtException e) {
            logger.error("Failed to copy encrypted volume {} to {} in pool {}: {}", disk.getPath(), name, destPool.getUuid(), e.getMessage());
            try {
                destPool.deletePhysicalDisk(name, destOnRbd ? Storage.ImageFormat.RAW : Storage.ImageFormat.QCOW2);
            } catch (Exception ex) {
                logger.warn("Failed to remove {} from pool {} after the failed copy: {}", name, destPool.getUuid(), ex.getMessage());
            }
            throw new CloudRuntimeException(String.format("Failed to copy encrypted volume %s to %s", disk.getPath(), name), e);
        } finally {
            for (Path file : cephAuthFiles) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    logger.warn("Failed to remove temporary file {}: {}", file, e.getMessage());
                }
            }
        }

        newDisk.setFormat(destOnRbd ? PhysicalDiskFormat.RAW : PhysicalDiskFormat.QCOW2);
        newDisk.setVirtualSize(guestSize);
        newDisk.setQemuEncryptFormat(destOnRbd ? QemuObject.EncryptFormat.LUKS2 : QemuObject.EncryptFormat.LUKS);
        return newDisk;
    }

    /**
     * qemu image options addressing an encrypted volume: an RBD image (with librbd LUKS2 encryption, authenticated through
     * a temporary ceph.conf and keyring that are added to {@code cephAuthFiles}) or a file of the given format.
     */
    private QemuImageOptions encryptedImageOptions(KVMStoragePool pool, String rbdImage, String filePath, PhysicalDiskFormat fileFormat,
            String secretId, List<Path> cephAuthFiles) throws IOException {
        if (pool.getType() != StoragePoolType.RBD) {
            return new QemuImageOptions(fileFormat, filePath, secretId);
        }
        Path keyring = Files.createTempFile("cs-ceph-", ".keyring", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        cephAuthFiles.add(keyring);
        Files.writeString(keyring, "[client." + pool.getAuthUserName() + "]\n\tkey = " + pool.getAuthSecret() + "\n");
        Path conf = Files.createTempFile("cs-ceph-", ".conf", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        cephAuthFiles.add(conf);
        String monHost = RbdUtils.getRbdMonitors(pool.getSourceHost(), pool.getSourcePort());
        Files.writeString(conf, "[global]\nmon_host = " + monHost + "\nkeyring = " + keyring + "\n");

        Map<String, String> options = new HashMap<>();
        options.put("driver", "rbd");
        options.put("pool", pool.getSourceDir());
        options.put("image", rbdImage);
        options.put("conf", conf.toString());
        if (pool.getAuthUserName() != null) {
            options.put("user", pool.getAuthUserName());
        }
        options.put("encrypt.format", CryptSetup.LuksType.LUKS2.toString());
        options.put("encrypt.key-secret", secretId);
        return new QemuImageOptions(options);
    }

    private QemuObject createSecretObject(String secretId, KeyFile keyFile) {
        Map<QemuObject.ObjectParameter, String> params = new EnumMap<>(QemuObject.ObjectParameter.class);
        params.put(QemuObject.ObjectParameter.ID, secretId);
        params.put(QemuObject.ObjectParameter.FILE, keyFile.toString());
        return new QemuObject(QemuObject.ObjectType.SECRET, params);
    }

    @Override
    public boolean refresh(KVMStoragePool pool) {
        LibvirtStoragePool libvirtPool = (LibvirtStoragePool)pool;
        StoragePool virtPool = libvirtPool.getPool();
        try {
            refreshPool(virtPool);
        } catch (LibvirtException e) {
            return false;
        }
        return true;
    }

    @Override
    public boolean deleteStoragePool(KVMStoragePool pool) {
        return deleteStoragePool(pool.getUuid());
    }

    private void refreshPool(StoragePool pool) throws LibvirtException {
        pool.refresh(0);
        return;
    }

    private void deleteVol(LibvirtStoragePool pool, StorageVol vol) throws LibvirtException {
        /**
         * RBD volumes can have snapshots, and libvirt refuses to remove a volume while
         * they exist. VIR_STORAGE_VOL_DELETE_WITH_SNAPSHOTS tells the RBD storage backend
         * to unprotect and remove any snapshots before removing the volume itself.
         *
         * libvirt-java has no named constant for this flag (added upstream in libvirt 1.2.20,
         * commit 3c7590e0a4), so it's passed as a raw flag value here.
         */
        int flags = 0;
        if (pool.getType() == StoragePoolType.RBD) {
            flags |= VIR_STORAGE_VOL_DELETE_WITH_SNAPSHOTS;
        }
        vol.delete(flags);
    }


    private void deleteDirVol(LibvirtStoragePool pool, StorageVol vol) throws LibvirtException {
        Script.runSimpleBashScript("rm -r --interactive=never " + vol.getPath());
    }
}
