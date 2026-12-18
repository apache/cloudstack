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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.utils.exception.CloudRuntimeException;
import com.linbit.linstor.api.ApiConsts;
import com.linbit.linstor.api.ApiException;
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.ApiCallRc;
import com.linbit.linstor.api.model.ApiCallRcList;
import com.linbit.linstor.api.model.CbtExtent;
import com.linbit.linstor.api.model.CbtExtents;
import com.linbit.linstor.api.model.CbtSession;
import com.linbit.linstor.api.model.CbtSessionStart;
import com.linbit.linstor.api.model.CbtSessionVolume;
import com.linbit.linstor.api.model.CreateMultiSnapshotRequest;
import com.linbit.linstor.api.model.Snapshot;

@RunWith(MockitoJUnitRunner.class)
public class LinstorBackupSnapshotTest {

    private DevelopersApi api;
    private LinstorBackupSnapshot snapshot;
    private String snapshotName;
    private File extentsFile;

    @Before
    public void setUp() throws IOException {
        api = mock(DevelopersApi.class);
        snapshot = spy(new LinstorBackupSnapshot(api, "node-a", Arrays.asList("cs-vol-0", "cs-vol-1")));
        snapshot.sessionFinishRetryMillis = 0;
        snapshot.deviceWaitMillis = 0;
        snapshotName = snapshot.getSnapshotName();
        extentsFile = File.createTempFile("extents", ".txt");
    }

    @After
    public void tearDown() {
        extentsFile.delete();
    }

    private static ApiCallRcList answers(long retCode, String message) {
        ApiCallRc rc = new ApiCallRc();
        rc.setRetCode(retCode);
        rc.setMessage(message);
        ApiCallRcList list = new ApiCallRcList();
        list.add(rc);
        return list;
    }

    private static ApiCallRcList success() {
        return answers(ApiConsts.MASK_SUCCESS, "ok");
    }

    private static ApiCallRcList error(String message) {
        return answers(ApiConsts.MASK_ERROR, message);
    }

    private static CbtSession session(String device, String cbtId) {
        CbtSessionVolume volume = new CbtSessionVolume();
        volume.setVolumeNumber(0);
        volume.setDevicePath(device);
        CbtSession session = new CbtSession();
        session.setCbtId(cbtId);
        session.setVolumes(Collections.singletonList(volume));
        return session;
    }

    private static CbtExtent extent(long start, long length, Boolean dirty) {
        CbtExtent extent = new CbtExtent();
        extent.setStart(start);
        extent.setLength(length);
        extent.setDirty(dirty);
        return extent;
    }

    private static CbtExtents page(String baseCbtId, Long nextOffset, CbtExtent... extents) {
        CbtExtents page = new CbtExtents();
        page.setBaseCbtId(baseCbtId);
        page.setNextOffset(nextOffset);
        page.setExtents(Arrays.asList(extents));
        return page;
    }

    private void createSnapshot() throws ApiException {
        when(api.createMultiSnapshot(any())).thenReturn(success());
        snapshot.create();
    }

    @Test
    public void snapshotNameIsAValidLinstorName() {
        Assert.assertTrue(snapshotName, snapshotName.matches("cs-bksnap-[0-9a-f]{32}"));
        Assert.assertTrue(snapshotName.length() <= 48);
    }

    @Test
    public void createTakesOneCbtSnapshotOfAllResources() throws ApiException {
        createSnapshot();

        ArgumentCaptor<CreateMultiSnapshotRequest> request = ArgumentCaptor.forClass(CreateMultiSnapshotRequest.class);
        verify(api).createMultiSnapshot(request.capture());
        List<Snapshot> snapshots = request.getValue().getSnapshots();
        Assert.assertEquals(2, snapshots.size());
        for (int i = 0; i < 2; i++) {
            Assert.assertEquals("cs-vol-" + i, snapshots.get(i).getResourceName());
            Assert.assertEquals(snapshotName, snapshots.get(i).getName());
            Assert.assertEquals(Collections.singletonList("CBT"), snapshots.get(i).getFlags());
        }
    }

    @Test
    public void createFailsOnErrorAnswer() throws ApiException {
        when(api.createMultiSnapshot(any())).thenReturn(error("CBT is not supported"));

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, snapshot::create);
        Assert.assertTrue(e.getMessage().contains("CBT is not supported"));
    }

    @Test
    public void createFailsOnHttpError() throws ApiException {
        when(api.createMultiSnapshot(any())).thenThrow(new ApiException(500, "boom"));

        Assert.assertThrows(CloudRuntimeException.class, snapshot::create);
    }

    @Test
    public void openStartsASessionPerResourceOnThisNode() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionStart(eq("cs-vol-0"), eq(snapshotName), any())).thenReturn(session("/dev/drbd1100", "cbt-a"));
        when(api.snapshotCbtSessionStart(eq("cs-vol-1"), eq(snapshotName), any())).thenReturn(session("/dev/drbd1101", "cbt-b"));
        doReturn(true).when(snapshot).deviceExists(any());

        List<KVMBackupSnapshot.Volume> volumes = snapshot.open();

        Assert.assertEquals(2, volumes.size());
        Assert.assertEquals("/dev/drbd1100", volumes.get(0).getDevicePath());
        Assert.assertEquals("cbt-a", volumes.get(0).getChangeId());
        Assert.assertEquals("/dev/drbd1101", volumes.get(1).getDevicePath());
        Assert.assertEquals("cbt-b", volumes.get(1).getChangeId());
        ArgumentCaptor<CbtSessionStart> start = ArgumentCaptor.forClass(CbtSessionStart.class);
        verify(api, times(2)).snapshotCbtSessionStart(anyString(), eq(snapshotName), start.capture());
        Assert.assertEquals("node-a", start.getValue().getNode());
    }

    @Test
    public void openFailsWhenSessionCannotBeStarted() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionStart(anyString(), anyString(), any())).thenThrow(new ApiException(500, "boom"));

        Assert.assertThrows(CloudRuntimeException.class, snapshot::open);
    }

    @Test
    public void openFailsWhenDeviceDoesNotAppear() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionStart(anyString(), anyString(), any())).thenReturn(session("/dev/drbd1100", "cbt-a"));
        doReturn(false).when(snapshot).deviceExists(any());

        CloudRuntimeException e = Assert.assertThrows(CloudRuntimeException.class, snapshot::open);
        Assert.assertTrue(e.getMessage().contains("/dev/drbd1100"));
    }

    @Test
    public void writeChangedExtentsWritesTheDirtyExtentsOfAllPages() throws ApiException, IOException {
        // An extent without the dirty flag counts as changed.
        when(api.snapshotCbtSessionExtents("cs-vol-1", snapshotName, 0, 0L, 10000, "dirty"))
                .thenReturn(page("cbt-a", 7L, extent(0, 4096, true), extent(4096, 8192, false)));
        when(api.snapshotCbtSessionExtents("cs-vol-1", snapshotName, 0, 7L, 10000, "dirty"))
                .thenReturn(page("cbt-a", null, extent(12288, 1099511627776L, null)));

        Assert.assertTrue(snapshot.writeChangedExtents(1, "cbt-a", extentsFile.getPath()));

        Assert.assertEquals(Arrays.asList("0 4096", "12288 1099511627776"), Files.readAllLines(extentsFile.toPath()));
    }

    private static CbtExtent zeroExtent(long start, long length, Boolean zero) {
        CbtExtent extent = extent(start, length, null);
        extent.setZero(zero);
        return extent;
    }

    @Test
    public void writeUnwrittenExtentsWritesTheZeroExtentsOfAllPages() throws ApiException, IOException {
        // Only an extent flagged as zero was never written.
        when(api.snapshotCbtSessionExtents("cs-vol-1", snapshotName, 0, 0L, 10000, "zero"))
                .thenReturn(page(null, 7L, zeroExtent(0, 4096, false), zeroExtent(4096, 8192, true)));
        when(api.snapshotCbtSessionExtents("cs-vol-1", snapshotName, 0, 7L, 10000, "zero"))
                .thenReturn(page(null, null, zeroExtent(12288, 4096, null), zeroExtent(16384, 1099511627776L, true)));

        Assert.assertTrue(snapshot.writeUnwrittenExtents(1, extentsFile.getPath()));

        Assert.assertEquals(Arrays.asList("4096 8192", "16384 1099511627776"), Files.readAllLines(extentsFile.toPath()));
    }

    @Test
    public void writeUnwrittenExtentsRefusesWithoutARecordOfThem() throws ApiException {
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 0L, 10000, "zero"))
                .thenThrow(new ApiException(500, "a full backup is required"));

        Assert.assertFalse(snapshot.writeUnwrittenExtents(0, extentsFile.getPath()));

        Assert.assertFalse(extentsFile.exists());
    }

    @Test
    public void writeChangedExtentsWritesAnEmptyFileWithoutChanges() throws ApiException, IOException {
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 0L, 10000, "dirty"))
                .thenReturn(page("cbt-a", null, extent(0, 1 << 30, false)));

        Assert.assertTrue(snapshot.writeChangedExtents(0, "cbt-a", extentsFile.getPath()));

        Assert.assertTrue(extentsFile.exists());
        Assert.assertEquals(0, extentsFile.length());
    }

    @Test
    public void writeChangedExtentsRefusesChangesSinceAnotherSnapshot() throws ApiException {
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 0L, 10000, "dirty"))
                .thenReturn(page("cbt-other", null, extent(0, 4096, true)));

        Assert.assertFalse(snapshot.writeChangedExtents(0, "cbt-a", extentsFile.getPath()));

        Assert.assertFalse(extentsFile.exists());
    }

    @Test
    public void writeChangedExtentsRefusesWhenALaterPageHasAnotherBase() throws ApiException {
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 0L, 10000, "dirty"))
                .thenReturn(page("cbt-a", 5L, extent(0, 4096, true)));
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 5L, 10000, "dirty"))
                .thenReturn(page("cbt-other", null, extent(4096, 4096, true)));

        Assert.assertFalse(snapshot.writeChangedExtents(0, "cbt-a", extentsFile.getPath()));

        Assert.assertFalse(extentsFile.exists());
    }

    @Test
    public void writeChangedExtentsRefusesWhenTrackingIsNotUsable() throws ApiException {
        when(api.snapshotCbtSessionExtents("cs-vol-0", snapshotName, 0, 0L, 10000, "dirty"))
                .thenThrow(new ApiException(500, "a full backup is required"));

        Assert.assertFalse(snapshot.writeChangedExtents(0, "cbt-a", extentsFile.getPath()));

        Assert.assertFalse(extentsFile.exists());
    }

    @Test
    public void deleteFinishesTheSessionBeforeDeletingEachSnapshot() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionFinish(anyString(), eq(snapshotName))).thenReturn(success());
        when(api.resourceSnapshotDelete(anyString(), eq(snapshotName), any(), any())).thenReturn(success());

        snapshot.delete();

        InOrder inOrder = Mockito.inOrder(api);
        for (String rscName : Arrays.asList("cs-vol-0", "cs-vol-1")) {
            inOrder.verify(api).snapshotCbtSessionFinish(rscName, snapshotName);
            inOrder.verify(api).resourceSnapshotDelete(rscName, snapshotName, Collections.emptyList(), null);
        }
    }

    @Test
    public void deleteDoesNothingBeforeCreate() {
        snapshot.delete();

        verifyNoInteractions(api);
    }

    @Test
    public void deleteCleansUpAfterAFailedCreate() throws ApiException {
        when(api.createMultiSnapshot(any())).thenReturn(error("no space"));
        Assert.assertThrows(CloudRuntimeException.class, snapshot::create);
        // neither a session nor, for the second resource, a snapshot exists
        when(api.snapshotCbtSessionFinish(anyString(), eq(snapshotName))).thenThrow(new ApiException(404, "not found"));
        when(api.resourceSnapshotDelete(eq("cs-vol-0"), eq(snapshotName), any(), any())).thenReturn(success());
        when(api.resourceSnapshotDelete(eq("cs-vol-1"), eq(snapshotName), any(), any()))
                .thenThrow(new ApiException(404, "not found"));

        snapshot.delete();

        verify(api).resourceSnapshotDelete("cs-vol-0", snapshotName, Collections.emptyList(), null);
        verify(api).resourceSnapshotDelete("cs-vol-1", snapshotName, Collections.emptyList(), null);
    }

    @Test
    public void deleteRetriesFinishingASessionWhoseDeviceIsStillInUse() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionFinish(eq("cs-vol-0"), eq(snapshotName)))
                .thenReturn(error("still in use")).thenReturn(success());
        when(api.snapshotCbtSessionFinish(eq("cs-vol-1"), eq(snapshotName))).thenReturn(success());
        when(api.resourceSnapshotDelete(anyString(), eq(snapshotName), any(), any())).thenReturn(success());

        snapshot.delete();

        verify(api, times(2)).snapshotCbtSessionFinish("cs-vol-0", snapshotName);
        verify(api).resourceSnapshotDelete("cs-vol-0", snapshotName, Collections.emptyList(), null);
    }

    @Test
    public void deleteKeepsTheSnapshotOfAnUnfinishedSessionAndGoesOn() throws ApiException {
        createSnapshot();
        when(api.snapshotCbtSessionFinish(eq("cs-vol-0"), eq(snapshotName))).thenReturn(error("still in use"));
        when(api.snapshotCbtSessionFinish(eq("cs-vol-1"), eq(snapshotName))).thenReturn(success());
        when(api.resourceSnapshotDelete(eq("cs-vol-1"), eq(snapshotName), any(), any())).thenReturn(error("busy"));

        snapshot.delete();

        verify(api, times(3)).snapshotCbtSessionFinish("cs-vol-0", snapshotName);
        verify(api, never()).resourceSnapshotDelete(eq("cs-vol-0"), anyString(), any(), any());
        verify(api).resourceSnapshotDelete("cs-vol-1", snapshotName, Collections.emptyList(), null);
    }
}
