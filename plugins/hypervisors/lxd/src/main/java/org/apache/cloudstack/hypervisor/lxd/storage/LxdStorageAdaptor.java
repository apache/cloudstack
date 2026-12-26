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

package org.apache.cloudstack.hypervisor.lxd.storage;

import org.apache.cloudstack.hypervisor.lxd.client.LxdClient;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Storage Adaptor for LXD / Incus ZFS, Directory, and BTRFS Storage Pools.
 * Supports volume creation, deletion, resizing, cloning, pool stats, and snapshot lifecycle management.
 */
public class LxdStorageAdaptor {
    private static final Logger s_logger = LogManager.getLogger(LxdStorageAdaptor.class);

    private final String poolName;
    private final String poolType; // zfs, dir, btrfs
    private final LxdClient client;
    private String clientBinary = "lxc";

    public LxdStorageAdaptor(String poolName, String poolType) {
        this(poolName, poolType, null);
    }

    public LxdStorageAdaptor(String poolName, String poolType, LxdClient client) {
        this.poolName = StringUtils.isNotBlank(poolName) ? poolName : "default";
        this.poolType = StringUtils.isNotBlank(poolType) ? poolType : "dir";
        this.client = client;
        detectBinary();
        s_logger.info("Initialized LXD Storage Adaptor (Pool: {}, Type: {}, Binary: {}, RemoteREST: {})",
                this.poolName, this.poolType, clientBinary, client != null && client.isRemoteRestMode());
    }

    private void detectBinary() {
        if (new File("/usr/bin/incus").exists() || new File("/usr/local/bin/incus").exists()) {
            clientBinary = "incus";
        } else {
            clientBinary = "lxc";
        }
    }

    protected boolean executeStorageCli(String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(clientBinary);
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        try {
            Process proc = pb.start();
            proc.getOutputStream().close();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            if (!proc.waitFor(120, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                s_logger.error("LXD storage command '{} {}' timed out", clientBinary, String.join(" ", args));
                return false;
            }
            if (proc.exitValue() != 0) {
                s_logger.error("LXD storage command '{} {}' failed (exit {}): {}", clientBinary, String.join(" ", args), proc.exitValue(), out.toString().trim());
                return false;
            }
            return true;
        } catch (Exception e) {
            s_logger.error("LXD storage command '{} {}' exception: {}", clientBinary, String.join(" ", args), e.getMessage());
            return false;
        }
    }

    public static String normalizePoolName(String rawName) {
        if (StringUtils.isBlank(rawName)) {
            return "default";
        }
        String trimmed = rawName.trim().replaceAll("/+$", "");
        int lastSlash = trimmed.lastIndexOf('/');
        String candidate = lastSlash >= 0 ? trimmed.substring(lastSlash + 1) : trimmed;
        return StringUtils.isNotBlank(candidate) ? candidate : "default";
    }

    public static String normalizeDriver(String rawDriver, String fallbackDriver) {
        if (StringUtils.isBlank(rawDriver)) {
            return StringUtils.isNotBlank(fallbackDriver) ? fallbackDriver : "dir";
        }
        String lower = rawDriver.trim().toLowerCase();
        if ("sharedmountpoint".equals(lower) || "filesystem".equals(lower) || "networkfilesystem".equals(lower)) {
            return StringUtils.isNotBlank(fallbackDriver) ? fallbackDriver : "dir";
        }
        return lower;
    }

    public boolean createPool(String name, String driver, String source) {
        String targetPool = normalizePoolName(StringUtils.isNotBlank(name) ? name : poolName);
        String targetDriver = normalizeDriver(driver, poolType);
        s_logger.info("Creating LXD storage pool '{}' (driver: {}, source: {})", targetPool, targetDriver, source);
        if (client != null && client.isRemoteRestMode()) {
            return client.createStoragePool(targetPool, targetDriver, source);
        }
        if (StringUtils.isNotBlank(source)) {
            return executeStorageCli("storage", "create", targetPool, targetDriver, "source=" + source);
        }
        return executeStorageCli("storage", "create", targetPool, targetDriver);
    }

    public boolean deletePool(String name) {
        String targetPool = normalizePoolName(StringUtils.isNotBlank(name) ? name : poolName);
        s_logger.info("Deleting LXD storage pool '{}'", targetPool);
        if (client != null && client.isRemoteRestMode()) {
            return client.deleteStoragePool(targetPool);
        }
        return executeStorageCli("storage", "delete", targetPool);
    }

    public boolean createVolume(String volumeName, long sizeBytes) {
        if (StringUtils.isBlank(volumeName)) {
            return false;
        }
        s_logger.info("Creating volume '{}' of size {} bytes in LXD pool '{}'", volumeName, sizeBytes, poolName);
        if (client != null && client.isRemoteRestMode()) {
            return client.createStorageVolume(poolName, volumeName, sizeBytes);
        }
        if (sizeBytes > 0) {
            return executeStorageCli("storage", "volume", "create", poolName, volumeName, "size=" + sizeBytes);
        }
        return executeStorageCli("storage", "volume", "create", poolName, volumeName);
    }

    public boolean deleteVolume(String volumeName) {
        if (StringUtils.isBlank(volumeName)) {
            return false;
        }
        s_logger.info("Deleting volume '{}' from LXD pool '{}'", volumeName, poolName);
        if (client != null && client.isRemoteRestMode()) {
            return client.deleteStorageVolume(poolName, volumeName);
        }
        return executeStorageCli("storage", "volume", "delete", poolName, volumeName);
    }

    public boolean resizeVolume(String volumeName, long newSizeBytes) {
        if (StringUtils.isBlank(volumeName) || newSizeBytes <= 0) {
            return false;
        }
        s_logger.info("Resizing volume '{}' to {} bytes in LXD pool '{}'", volumeName, newSizeBytes, poolName);
        if (client != null && client.isRemoteRestMode()) {
            return client.resizeStorageVolume(poolName, volumeName, newSizeBytes);
        }
        return executeStorageCli("storage", "volume", "set", poolName, volumeName, "size=" + newSizeBytes);
    }

    public boolean cloneVolume(String sourceVolume, String targetVolume) {
        if (StringUtils.isBlank(sourceVolume) || StringUtils.isBlank(targetVolume)) {
            return false;
        }
        s_logger.info("Cloning volume '{}' -> '{}' in LXD pool '{}'", sourceVolume, targetVolume, poolName);
        if (client != null && client.isRemoteRestMode()) {
            return client.copyStorageVolume(poolName, sourceVolume, targetVolume);
        }
        return executeStorageCli("storage", "volume", "copy", poolName + "/" + sourceVolume, poolName + "/" + targetVolume);
    }

    public boolean createSnapshot(String volumeName, String snapshotName) {
        if (StringUtils.isBlank(volumeName) || StringUtils.isBlank(snapshotName)) {
            return false;
        }
        s_logger.info("Creating volume snapshot '{}/{}@{}'", poolName, volumeName, snapshotName);
        if (client != null && client.isRemoteRestMode()) {
            return client.createStorageSnapshot(poolName, volumeName, snapshotName);
        }
        return executeStorageCli("storage", "volume", "snapshot", poolName, volumeName, snapshotName);
    }

    public boolean deleteSnapshot(String volumeName, String snapshotName) {
        if (StringUtils.isBlank(volumeName) || StringUtils.isBlank(snapshotName)) {
            return false;
        }
        s_logger.info("Deleting volume snapshot '{}/{}@{}'", poolName, volumeName, snapshotName);
        if (client != null && client.isRemoteRestMode()) {
            return client.deleteStorageSnapshot(poolName, volumeName, snapshotName);
        }
        return executeStorageCli("storage", "volume", "delete", poolName, volumeName + "/" + snapshotName);
    }

    public boolean restoreSnapshot(String volumeName, String snapshotName) {
        if (StringUtils.isBlank(volumeName) || StringUtils.isBlank(snapshotName)) {
            return false;
        }
        s_logger.info("Restoring volume snapshot '{}/{}@{}'", poolName, volumeName, snapshotName);
        if (client != null && client.isRemoteRestMode()) {
            return client.restoreStorageSnapshot(poolName, volumeName, snapshotName);
        }
        return executeStorageCli("storage", "volume", "restore", poolName, volumeName, snapshotName);
    }

    public long[] getPoolStats() {
        if (client != null && client.isRemoteRestMode()) {
            long[] restStats = client.getStoragePoolStatsRest(poolName);
            if (restStats != null) {
                return restStats;
            }
        }
        long total = 0L;
        long used = 0L;
        ProcessBuilder pb = new ProcessBuilder(clientBinary, "storage", "info", poolName, "--bytes");
        pb.redirectErrorStream(false);
        try {
            Process proc = pb.start();
            proc.getOutputStream().close();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            if (proc.waitFor(30, TimeUnit.SECONDS) && proc.exitValue() == 0) {
                for (String line : out.toString().split("\\r?\\n")) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("space used:")) {
                        used = parseLongSafe(trimmed.substring("space used:".length()).trim());
                    } else if (trimmed.startsWith("total space:")) {
                        total = parseLongSafe(trimmed.substring("total space:".length()).trim());
                    }
                }
            }
        } catch (Exception e) {
            s_logger.warn("Failed to query LXD storage info for pool '{}': {}", poolName, e.getMessage());
        }
        if (total == 0L) {
            File root = new File("/");
            total = root.getTotalSpace();
            used = Math.max(0L, total - root.getUsableSpace());
        }
        return new long[] {total, used};
    }

    private long parseLongSafe(String val) {
        try {
            return Long.parseLong(val.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public String getPoolName() {
        return poolName;
    }

    public String getPoolType() {
        return poolType;
    }
}
