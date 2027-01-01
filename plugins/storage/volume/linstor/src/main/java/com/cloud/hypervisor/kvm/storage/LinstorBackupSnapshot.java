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

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.apache.cloudstack.storage.datastore.util.LinstorUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.utils.exception.CloudRuntimeException;
import com.linbit.linstor.api.ApiConsts;
import com.linbit.linstor.api.ApiException;
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.ApiCallRcList;
import com.linbit.linstor.api.model.CbtExtent;
import com.linbit.linstor.api.model.CbtExtents;
import com.linbit.linstor.api.model.CbtSession;
import com.linbit.linstor.api.model.CbtSessionStart;
import com.linbit.linstor.api.model.CbtSessionVolume;
import com.linbit.linstor.api.model.CreateMultiSnapshotRequest;
import com.linbit.linstor.api.model.Snapshot;

/**
 * A multi snapshot of the resources of a VM with DRBD changed block tracking (CBT): taking it also makes DRBD
 * start tracking the changes for the next one. A CBT session per resource restores its snapshot into a read-only
 * temporary resource on this node, diskless if the node has no copy of the snapshot, and lists the extents that
 * changed since the previous CBT snapshot of the resource and the ones that were never written.
 */
public class LinstorBackupSnapshot implements KVMBackupSnapshot {
    private static final Logger LOGGER = LogManager.getLogger(LinstorBackupSnapshot.class);

    static final String SNAPSHOT_PREFIX = "cs-bksnap-";
    private static final String EXTENTS_MODE_DIRTY = "dirty";
    private static final String EXTENTS_MODE_ZERO = "zero";
    private static final int EXTENTS_PAGE_SIZE = 10000;
    private static final int SESSION_FINISH_ATTEMPTS = 3;
    private static final int HTTP_NOT_FOUND = 404;

    private final DevelopersApi api;
    private final String nodeName;
    private final List<String> rscNames;
    private final String snapshotName;
    private boolean created;
    long deviceWaitMillis = 10000;
    long sessionFinishRetryMillis = 2000;

    LinstorBackupSnapshot(DevelopersApi api, String nodeName, List<String> rscNames) {
        this.api = api;
        this.nodeName = nodeName;
        this.rscNames = rscNames;
        this.snapshotName = SNAPSHOT_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    String getSnapshotName() {
        return snapshotName;
    }

    @Override
    public void create() {
        CreateMultiSnapshotRequest multiSnapshot = new CreateMultiSnapshotRequest();
        for (String rscName : rscNames) {
            Snapshot snapshot = new Snapshot();
            snapshot.setName(snapshotName);
            snapshot.setResourceName(rscName);
            snapshot.setFlags(Collections.singletonList(ApiConsts.FLAG_CBT));
            multiSnapshot.addSnapshotsItem(snapshot);
        }
        // a failed request can leave snapshots of some of the resources behind
        created = true;
        try {
            ApiCallRcList answers = api.createMultiSnapshot(multiSnapshot);
            if (answers.hasError()) {
                throw new CloudRuntimeException(String.format("Linstor: unable to take CBT snapshot %s of %s: %s",
                        snapshotName, rscNames, LinstorUtil.getBestErrorMessage(answers)));
            }
        } catch (ApiException apiEx) {
            throw new CloudRuntimeException(String.format("Linstor: unable to take CBT snapshot %s of %s: %s",
                    snapshotName, rscNames, apiEx.getBestMessage()), apiEx);
        }
        LOGGER.info("Linstor: took CBT snapshot {} of {}", snapshotName, rscNames);
    }

    @Override
    public List<Volume> open() {
        List<Volume> volumes = new ArrayList<>();
        for (String rscName : rscNames) {
            try {
                CbtSessionStart sessionStart = new CbtSessionStart();
                sessionStart.setNode(nodeName);
                CbtSession session = api.snapshotCbtSessionStart(rscName, snapshotName, sessionStart);
                CbtSessionVolume sessionVolume = session.getVolumes().stream()
                        .filter(vlm -> vlm.getVolumeNumber() == 0)
                        .findFirst()
                        .orElseThrow(() -> new CloudRuntimeException(
                                String.format("Linstor: CBT session of %s/%s has no volume 0", rscName, snapshotName)));
                LOGGER.info("Linstor: started CBT session of {}/{} on {}: {}",
                        rscName, snapshotName, nodeName, sessionVolume.getDevicePath());
                waitForDevice(sessionVolume.getDevicePath());
                volumes.add(new Volume(sessionVolume.getDevicePath(), session.getCbtId()));
            } catch (ApiException apiEx) {
                throw new CloudRuntimeException(String.format("Linstor: unable to start the CBT session of %s/%s on %s: %s",
                        rscName, snapshotName, nodeName, apiEx.getBestMessage()), apiEx);
            }
        }
        return volumes;
    }

    private void waitForDevice(String devicePath) {
        final Path device = Paths.get(devicePath);
        final long deadline = System.currentTimeMillis() + deviceWaitMillis;
        while (!deviceExists(device)) {
            if (System.currentTimeMillis() >= deadline) {
                throw new CloudRuntimeException(
                        String.format("Linstor: device %s of CBT snapshot %s did not appear", devicePath, snapshotName));
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudRuntimeException("Interrupted while waiting for " + devicePath, e);
            }
        }
    }

    boolean deviceExists(Path device) {
        return Files.exists(device);
    }

    /**
     * The extents are only the changes since the snapshot of the last backup if DRBD tracked them since exactly
     * that snapshot. It did not if another CBT snapshot was taken since, e.g. for a backup that failed, if the
     * session reads a copy that was added since, or if the tracking was lost.
     */
    @Override
    public boolean writeChangedExtents(int volumeIndex, String baseChangeId, String file) {
        final String rscName = rscNames.get(volumeIndex);
        final Path path = Paths.get(file);
        long extents = 0;
        long changedBytes = 0;
        try (BufferedWriter out = Files.newBufferedWriter(path)) {
            Long offset = 0L;
            do {
                CbtExtents page = api.snapshotCbtSessionExtents(
                        rscName, snapshotName, 0, offset, EXTENTS_PAGE_SIZE, EXTENTS_MODE_DIRTY);
                if (baseChangeId == null || !baseChangeId.equals(page.getBaseCbtId())) {
                    LOGGER.info("Linstor: {}/{} tracked the changes since {}, not since the last backup's {}",
                            rscName, snapshotName, page.getBaseCbtId(), baseChangeId);
                    return discard(path);
                }
                for (CbtExtent extent : page.getExtents()) {
                    if (Boolean.FALSE.equals(extent.isDirty())) {
                        continue;
                    }
                    out.write(extent.getStart() + " " + extent.getLength());
                    out.newLine();
                    extents++;
                    changedBytes += extent.getLength();
                }
                offset = page.getNextOffset();
            } while (offset != null);
        } catch (ApiException apiEx) {
            LOGGER.info("Linstor: {}/{} has no changed extents to rely on: {}",
                    rscName, snapshotName, apiEx.getBestMessage());
            return discard(path);
        } catch (IOException e) {
            discard(path);
            throw new CloudRuntimeException(String.format("Linstor: unable to write the changed extents of %s/%s to %s: %s",
                    rscName, snapshotName, file, e.getMessage()), e);
        }
        LOGGER.info("Linstor: {}/{} changed in {} extents, {} bytes, since {}",
                rscName, snapshotName, extents, changedBytes, baseChangeId);
        return true;
    }

    /**
     * DRBD records which ranges of a volume were never written since it was created. It does not for every
     * volume, e.g. with drbd-utils older than 9.36.0.
     */
    @Override
    public boolean writeUnwrittenExtents(int volumeIndex, String file) {
        final String rscName = rscNames.get(volumeIndex);
        final Path path = Paths.get(file);
        long extents = 0;
        long unwrittenBytes = 0;
        try (BufferedWriter out = Files.newBufferedWriter(path)) {
            Long offset = 0L;
            do {
                CbtExtents page = api.snapshotCbtSessionExtents(
                        rscName, snapshotName, 0, offset, EXTENTS_PAGE_SIZE, EXTENTS_MODE_ZERO);
                for (CbtExtent extent : page.getExtents()) {
                    if (!Boolean.TRUE.equals(extent.isZero())) {
                        continue;
                    }
                    out.write(extent.getStart() + " " + extent.getLength());
                    out.newLine();
                    extents++;
                    unwrittenBytes += extent.getLength();
                }
                offset = page.getNextOffset();
            } while (offset != null);
        } catch (ApiException apiEx) {
            LOGGER.info("Linstor: {}/{} has no record of the never written extents: {}",
                    rscName, snapshotName, apiEx.getBestMessage());
            return discard(path);
        } catch (IOException e) {
            discard(path);
            throw new CloudRuntimeException(String.format("Linstor: unable to write the never written extents of %s/%s to %s: %s",
                    rscName, snapshotName, file, e.getMessage()), e);
        }
        LOGGER.info("Linstor: {}/{} was never written in {} extents, {} bytes", rscName, snapshotName, extents, unwrittenBytes);
        return true;
    }

    private static boolean discard(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("Linstor: unable to delete {}: {}", path, e.getMessage());
        }
        return false;
    }

    @Override
    public void delete() {
        if (!created) {
            return;
        }
        for (String rscName : rscNames) {
            // the snapshot can only be deleted once its session is finished
            String error = finishSession(rscName);
            if (error == null) {
                error = deleteSnapshot(rscName);
            }
            if (error != null) {
                LOGGER.warn("Linstor: {}, finish the CBT session and delete snapshot {} of {} manually",
                        error, snapshotName, rscName);
            }
        }
    }

    /**
     * @return null if the session is finished or there is none, else the error
     */
    private String finishSession(String rscName) {
        String error = null;
        for (int attempt = 1; attempt <= SESSION_FINISH_ATTEMPTS; attempt++) {
            try {
                ApiCallRcList answers = api.snapshotCbtSessionFinish(rscName, snapshotName);
                if (!answers.hasError()) {
                    return null;
                }
                error = LinstorUtil.getBestErrorMessage(answers);
            } catch (ApiException apiEx) {
                if (apiEx.getCode() == HTTP_NOT_FOUND) {
                    return null;
                }
                error = apiEx.getBestMessage();
            }
            // the device of the session may still be closing
            LOGGER.debug("Linstor: unable to finish the CBT session of {}/{} (attempt {}): {}",
                    rscName, snapshotName, attempt, error);
            if (attempt < SESSION_FINISH_ATTEMPTS) {
                try {
                    Thread.sleep(sessionFinishRetryMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return String.format("unable to finish the CBT session of %s/%s: %s", rscName, snapshotName, error);
    }

    /**
     * @return null if the snapshot is deleted or there is none, else the error
     */
    private String deleteSnapshot(String rscName) {
        try {
            ApiCallRcList answers = api.resourceSnapshotDelete(rscName, snapshotName, Collections.emptyList(), null);
            if (!answers.hasError()) {
                LOGGER.info("Linstor: deleted CBT snapshot {}/{}", rscName, snapshotName);
                return null;
            }
            return String.format("unable to delete snapshot %s/%s: %s",
                    rscName, snapshotName, LinstorUtil.getBestErrorMessage(answers));
        } catch (ApiException apiEx) {
            if (apiEx.getCode() == HTTP_NOT_FOUND) {
                return null;
            }
            return String.format("unable to delete snapshot %s/%s: %s", rscName, snapshotName, apiEx.getBestMessage());
        }
    }
}
