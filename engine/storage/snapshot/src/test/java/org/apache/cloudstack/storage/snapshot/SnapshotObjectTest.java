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
package org.apache.cloudstack.storage.snapshot;

import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.ObjectInDataStoreStateMachine;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.SnapshotDataStoreVO;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.storage.DataStoreRole;
import com.cloud.storage.SnapshotVO;

@RunWith(MockitoJUnitRunner.class)
public class SnapshotObjectTest {

    private static final long PARENT_SNAPSHOT_ID = 2L;

    @Mock
    SnapshotDataStoreDao snapshotStoreDao;

    @Mock
    SnapshotDataFactory snapshotFactory;

    @Mock
    DataStore store;

    @Mock
    SnapshotVO snapshotVO;

    SnapshotObject snapshotObject;

    @Before
    public void setUp() {
        snapshotObject = new SnapshotObject();
        snapshotObject.configure(snapshotVO, store);
        snapshotObject.snapshotStoreDao = snapshotStoreDao;
        snapshotObject.snapshotFactory = snapshotFactory;
    }

    @Test
    public void testGetCorrectIncrementalParentNoRefsReturnsNull() {
        Mockito.when(snapshotStoreDao.findBySnapshotId(PARENT_SNAPSHOT_ID)).thenReturn(Collections.emptyList());

        Assert.assertNull(snapshotObject.getCorrectIncrementalParent(PARENT_SNAPSHOT_ID));
    }

    @Test
    public void testGetCorrectIncrementalParentPrefersCheckpointBearingRef() {
        SnapshotDataStoreVO refWithoutCheckpoint = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(refWithoutCheckpoint.getKvmCheckpointPath()).thenReturn(null);
        SnapshotDataStoreVO refWithCheckpoint = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(refWithCheckpoint.getKvmCheckpointPath()).thenReturn("checkpoints/2/5/uuid");
        Mockito.when(refWithCheckpoint.getDataStoreId()).thenReturn(5L);
        Mockito.when(refWithCheckpoint.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.when(snapshotStoreDao.findBySnapshotId(PARENT_SNAPSHOT_ID)).thenReturn(List.of(refWithoutCheckpoint, refWithCheckpoint));

        SnapshotInfo parentInfo = Mockito.mock(SnapshotInfo.class);
        Mockito.when(snapshotFactory.getSnapshot(PARENT_SNAPSHOT_ID, 5L, DataStoreRole.Image)).thenReturn(parentInfo);

        Assert.assertEquals(parentInfo, snapshotObject.getCorrectIncrementalParent(PARENT_SNAPSHOT_ID));
        Mockito.verify(parentInfo).setKvmIncrementalSnapshot(true);
    }

    @Test
    public void testGetCorrectIncrementalParentFallsBackToPlainParentWithoutCheckpointRefs() {
        SnapshotDataStoreVO refWithoutCheckpoint = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(refWithoutCheckpoint.getKvmCheckpointPath()).thenReturn(null);
        Mockito.when(snapshotStoreDao.findBySnapshotId(PARENT_SNAPSHOT_ID)).thenReturn(List.of(refWithoutCheckpoint));

        SnapshotInfo parentInfo = Mockito.mock(SnapshotInfo.class);
        Mockito.when(snapshotFactory.getSnapshot(PARENT_SNAPSHOT_ID, store)).thenReturn(parentInfo);

        Assert.assertEquals(parentInfo, snapshotObject.getCorrectIncrementalParent(PARENT_SNAPSHOT_ID));
        Mockito.verify(parentInfo, Mockito.never()).setKvmIncrementalSnapshot(Mockito.anyBoolean());
    }

    private SnapshotDataStoreVO mockRef(long physicalSize) {
        SnapshotDataStoreVO ref = Mockito.mock(SnapshotDataStoreVO.class);
        Mockito.when(ref.getPhysicalSize()).thenReturn(physicalSize);
        return ref;
    }

    private static final ObjectInDataStoreStateMachine.State READY = ObjectInDataStoreStateMachine.State.Ready;
    private static final ObjectInDataStoreStateMachine.State HIDDEN = ObjectInDataStoreStateMachine.State.Hidden;

    @Test
    public void testGetPhysicalSizeOnPrimaryPrefersImageRefOverPrimaryRef() {
        Mockito.when(snapshotVO.getId()).thenReturn(1L);
        Mockito.when(store.getRole()).thenReturn(DataStoreRole.Primary);
        SnapshotDataStoreVO imageRef = mockRef(1510473728L);
        Mockito.when(snapshotStoreDao.findBySnapshotIdAndDataStoreRoleAndInStates(1L, DataStoreRole.Image, READY)).thenReturn(imageRef);

        Assert.assertEquals(1510473728L, snapshotObject.getPhysicalSize());
        Mockito.verify(snapshotStoreDao, Mockito.never()).findByStoreSnapshotInStates(Mockito.any(), Mockito.anyLong(), Mockito.anyLong(), Mockito.any());
    }

    @Test
    public void testGetPhysicalSizeOnPrimaryWithoutImageRefUsesReadyPrimaryRef() {
        Mockito.when(snapshotVO.getId()).thenReturn(1L);
        Mockito.when(store.getRole()).thenReturn(DataStoreRole.Primary);
        Mockito.when(store.getId()).thenReturn(2L);
        SnapshotDataStoreVO primaryRef = mockRef(8589934592L);
        Mockito.when(snapshotStoreDao.findByStoreSnapshotInStates(DataStoreRole.Primary, 2L, 1L, READY)).thenReturn(primaryRef);

        Assert.assertEquals(8589934592L, snapshotObject.getPhysicalSize());
    }

    @Test
    public void testGetPhysicalSizeWithChainUsesHiddenRef() {
        Mockito.when(snapshotVO.getId()).thenReturn(1L);
        Mockito.when(store.getRole()).thenReturn(DataStoreRole.Image);
        Mockito.when(store.getId()).thenReturn(3L);
        SnapshotDataStoreVO hiddenRef = mockRef(524288L);
        Mockito.when(snapshotStoreDao.findByStoreSnapshotInStates(DataStoreRole.Image, 3L, 1L, READY, HIDDEN)).thenReturn(hiddenRef);

        Assert.assertEquals(524288L, snapshotObject.getPhysicalSize(true));
        Assert.assertEquals(0L, snapshotObject.getPhysicalSize());
    }

    @Test
    public void testGetPhysicalSizeWithChainOnPrimaryUsesHiddenImageRef() {
        Mockito.when(snapshotVO.getId()).thenReturn(1L);
        Mockito.when(store.getRole()).thenReturn(DataStoreRole.Primary);
        SnapshotDataStoreVO hiddenRef = mockRef(524288L);
        Mockito.when(snapshotStoreDao.findBySnapshotIdAndDataStoreRoleAndInStates(1L, DataStoreRole.Image, READY, HIDDEN)).thenReturn(hiddenRef);

        Assert.assertEquals(524288L, snapshotObject.getPhysicalSize(true));
    }

    @Test
    public void testGetPhysicalSizeWithoutRefReturnsZero() {
        Mockito.when(snapshotVO.getId()).thenReturn(1L);
        Mockito.when(store.getRole()).thenReturn(DataStoreRole.Image);

        Assert.assertEquals(0L, snapshotObject.getPhysicalSize());
        Assert.assertEquals(0L, snapshotObject.getPhysicalSize(true));
    }
}
