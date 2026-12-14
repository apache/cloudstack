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

package org.apache.cloudstack.kms;

import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventTypes;
import com.cloud.event.EventVO;
import com.cloud.storage.Snapshot;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.db.GlobalLock;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.framework.kms.KMSException;
import org.apache.cloudstack.framework.kms.KMSProvider;
import org.apache.cloudstack.framework.kms.KeyPurpose;
import org.apache.cloudstack.framework.kms.WrappedKey;
import org.apache.cloudstack.kms.dao.HSMProfileDao;
import org.apache.cloudstack.kms.dao.KMSKekVersionDao;
import org.apache.cloudstack.kms.dao.KMSKeyDao;
import org.apache.cloudstack.kms.dao.KMSWrappedKeyDao;
import org.apache.cloudstack.secret.PassphraseVO;
import org.apache.cloudstack.secret.dao.PassphraseDao;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@code migrateVolumesToKMS}, and for repairing the keys it used to wrap as the base64 text of the
 * legacy passphrase instead of its raw bytes.
 */
@RunWith(MockitoJUnitRunner.class)
public class KMSManagerImplMigrationTest {

    private static final Long PASSPHRASE_ID = 7L;
    private static final Long WRAPPED_KEY_ID = 5L;
    private static final Long VOLUME_ID = 3L;
    private static final Long KMS_KEY_ID = 10L;
    private static final Long HSM_PROFILE_ID = 20L;
    private static final Long KEK_VERSION_ID = 30L;
    private static final String KEK_LABEL = "kek-label";

    @Spy
    @InjectMocks
    private KMSManagerImpl kmsManager;

    @Mock
    private KMSKeyDao kmsKeyDao;

    @Mock
    private KMSKekVersionDao kmsKekVersionDao;

    @Mock
    private KMSWrappedKeyDao kmsWrappedKeyDao;

    @Mock
    private HSMProfileDao hsmProfileDao;

    @Mock
    private VolumeDao volumeDao;

    @Mock
    private SnapshotDao snapshotDao;

    @Mock
    private PassphraseDao passphraseDao;

    @Mock
    private KMSProvider kmsProvider;

    private MockedStatic<ActionEventUtils> actionEventUtils;

    private ExecutorService executor;

    @Before
    public void setUp() {
        actionEventUtils = Mockito.mockStatic(ActionEventUtils.class);
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "kms-test");
            t.setDaemon(true);
            return t;
        });
        ReflectionTestUtils.setField(kmsManager, "kmsOperationExecutor", executor);
        doReturn(5).when(kmsManager).getOperationTimeoutSec();
        doReturn(0).when(kmsManager).getRetryCount();
        doReturn(0).when(kmsManager).getRetryDelayMs();
    }

    @After
    public void tearDown() {
        actionEventUtils.close();
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /**
     * The raw bytes are wrapped, so that the base64 text handed to qemu stays the same passphrase.
     * The volume key isn't left behind in the passphrase table.
     */
    @Test
    public void testMigrateVolumeToKmsKey_WrapsRawPassphraseAndRemovesLegacyRow() {
        byte[] passphrase = legacyPassphrase();
        VolumeVO volume = mockLegacyVolume(passphrase);
        AtomicReference<byte[]> wrappedPlainKey = mockWrap();
        when(kmsWrappedKeyDao.persist(any(KMSWrappedKeyVO.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(volumeDao.listIncludingRemovedByPassphraseId(PASSPHRASE_ID)).thenReturn(List.of());

        assertTrue(kmsManager.migrateVolumeToKmsKey(kmsProvider, volume, mockKmsKey(), mockKekVersion()));

        assertArrayEquals(passphrase, wrappedPlainKey.get());
        ArgumentCaptor<KMSWrappedKeyVO> wrappedKeyCaptor = ArgumentCaptor.forClass(KMSWrappedKeyVO.class);
        verify(kmsWrappedKeyDao).persist(wrappedKeyCaptor.capture());
        assertEquals("AES/GCM/NoPadding", wrappedKeyCaptor.getValue().getWrapAlgorithm());
        verify(volume).setPassphraseId(null);
        verify(passphraseDao).remove(PASSPHRASE_ID);
        verifyKmsKeyEvent(EventVO.LEVEL_INFO, EventTypes.EVENT_KMS_KEY_WRAP);
    }

    /**
     * A failed wrap is recorded as an event on the KMS key, and the volume keeps its legacy passphrase.
     */
    @Test
    public void testMigrateVolumeToKmsKey_RecordsFailedWrap() {
        VolumeVO volume = mockLegacyVolume(legacyPassphrase());
        when(kmsProvider.wrapKey(any(byte[].class), eq(KeyPurpose.VOLUME_ENCRYPTION), eq(KEK_LABEL), eq(HSM_PROFILE_ID)))
                .thenThrow(KMSException.wrapUnwrapFailed("HSM unreachable"));

        assertThrows(KMSException.class,
                () -> kmsManager.migrateVolumeToKmsKey(kmsProvider, volume, mockKmsKey(), mockKekVersion()));

        verify(volume, never()).setPassphraseId(null);
        verify(passphraseDao, never()).remove(anyLong());
        verifyKmsKeyEvent(EventVO.LEVEL_ERROR, EventTypes.EVENT_KMS_KEY_WRAP);
    }

    @Test
    public void testMigrateVolumeToKmsKey_KeepsLegacyRowUsedByAnotherVolume() {
        VolumeVO volume = mockLegacyVolume(legacyPassphrase());
        mockWrap();
        when(kmsWrappedKeyDao.persist(any(KMSWrappedKeyVO.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(volumeDao.listIncludingRemovedByPassphraseId(PASSPHRASE_ID)).thenReturn(List.of(mock(VolumeVO.class)));

        assertTrue(kmsManager.migrateVolumeToKmsKey(kmsProvider, volume, mockKmsKey(), mockKekVersion()));

        verify(passphraseDao, never()).remove(anyLong());
    }

    /**
     * The key holds the base64 text of the passphrase; it is rewrapped with its raw bytes.
     */
    @Test
    public void testRepairKeyFormatBatch_RewrapsKeyMigratedAsBase64Text() {
        byte[] passphrase = legacyPassphrase();
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        mockActiveVersionInDatabaseProfile();
        doReturn(Base64.getEncoder().encode(passphrase)).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        mockKmsKeyVO();
        AtomicReference<byte[]> wrappedPlainKey = mockWrap();
        VolumeVO volume = mockVolumeCreated(new Date(0));
        when(volumeDao.listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(volume));
        when(volumeDao.findByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(volume));

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(passphrase, wrappedPlainKey.get());
        assertArrayEquals(new byte[]{1, 2, 3}, wrappedKey.getWrappedBlob());
        assertEquals("AES/GCM/NoPadding", wrappedKey.getWrapAlgorithm());
        assertFalse(wrappedKey.isFormatCheckPending());
        InOrder lockedSave = inOrder(kmsWrappedKeyDao);
        lockedSave.verify(kmsWrappedKeyDao).lockRow(WRAPPED_KEY_ID, true);
        lockedSave.verify(kmsWrappedKeyDao).update(WRAPPED_KEY_ID, wrappedKey);
        verifyKmsKeyEvent(EventVO.LEVEL_INFO, EventTypes.EVENT_KMS_KEY_WRAP);
    }

    /**
     * A storage migration that started while the key was being rewrapped added a copy that got the wrong passphrase
     * the key gave, so the repaired key isn't saved. The check before the save runs under the lock on the key's row.
     */
    @Test
    public void testRepairKeyFormatBatch_KeepsKeyWhenVolumeIsAddedDuringRewrap() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        mockActiveVersionInDatabaseProfile();
        doReturn(Base64.getEncoder().encode(legacyPassphrase())).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        mockKmsKeyVO();
        mockWrap();
        VolumeVO copy = mockVolumeCreated(new Date(wrappedKey.getCreated().getTime() + 60_000));
        when(volumeDao.listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(), List.of(copy));

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        assertEquals("AES/CBC/PKCS5Padding", wrappedKey.getWrapAlgorithm());
        assertFalse(wrappedKey.isFormatCheckPending());
        InOrder lockedCheck = inOrder(kmsWrappedKeyDao, volumeDao);
        lockedCheck.verify(volumeDao).listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID);
        lockedCheck.verify(kmsWrappedKeyDao).lockRow(WRAPPED_KEY_ID, true);
        lockedCheck.verify(volumeDao).listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID);
        verify(volumeDao, never()).findByKmsWrappedKeyId(anyLong());
        actionEventUtils.verify(() -> ActionEventUtils.onCompletedActionEvent(anyLong(), anyLong(),
                eq(EventVO.LEVEL_INFO), eq(EventTypes.EVENT_KMS_KEY_WRAP), eq(true), anyString(), anyLong(),
                anyString(), anyLong()), never());
    }

    @Test
    public void testRepairKeyFormatBatch_OnlyClearsFlagOfNativeKey() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doReturn(new byte[32]).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        assertFalse(wrappedKey.isFormatCheckPending());
        verify(kmsWrappedKeyDao).update(WRAPPED_KEY_ID, wrappedKey);
        verify(kmsProvider, never()).wrapKey(any(byte[].class), any(KeyPurpose.class), any(), any());
    }

    /**
     * The key stays flagged, so it is retried in a later run.
     */
    @Test
    public void testRepairKeyFormatBatch_KeepsFlagWhenKeyCantBeUnwrapped() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doThrow(KMSException.wrapUnwrapFailed("HSM unreachable")).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);

        assertFalse(runRepairKeyFormatBatch());

        assertTrue(wrappedKey.isFormatCheckPending());
        verify(kmsWrappedKeyDao, never()).update(anyLong(), any(KMSWrappedKeyVO.class));
    }

    /**
     * The volume is e.g. the copy made by a storage migration before the upgrade, encrypted with the wrong passphrase
     * the key gives now.
     */
    @Test
    public void testRepairKeyFormatBatch_SkipsKeyUsedByVolumeCreatedAfterMigration() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doReturn(Base64.getEncoder().encode(legacyPassphrase())).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        VolumeVO volume = mockVolumeCreated(new Date(wrappedKey.getCreated().getTime() + 60_000));
        when(volumeDao.listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(volume));

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        assertFalse(wrappedKey.isFormatCheckPending());
        verify(kmsProvider, never()).wrapKey(any(byte[].class), any(KeyPurpose.class), any(), any());
    }

    /**
     * The times are stored to the second only, so a volume created in the same second as the key may be such a copy.
     */
    @Test
    public void testRepairKeyFormatBatch_SkipsKeyUsedByVolumeCreatedInTheSameSecond() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doReturn(Base64.getEncoder().encode(legacyPassphrase())).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        VolumeVO volume = mockVolumeCreated(new Date(wrappedKey.getCreated().getTime()));
        when(volumeDao.listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(volume));

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        verify(kmsProvider, never()).wrapKey(any(byte[].class), any(KeyPurpose.class), any(), any());
    }

    /**
     * The copy is gone, but its snapshot is still encrypted with the wrong passphrase the key gives now.
     */
    @Test
    public void testRepairKeyFormatBatch_SkipsKeyNeededBySnapshotOfRemovedVolumeCreatedAfterMigration() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doReturn(Base64.getEncoder().encode(legacyPassphrase())).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        mockRemovedVolumeCreatedAfterMigration(wrappedKey, Snapshot.State.BackedUp);

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        assertFalse(wrappedKey.isFormatCheckPending());
        verify(kmsProvider, never()).wrapKey(any(byte[].class), any(KeyPurpose.class), any(), any());
    }

    /**
     * The volume is e.g. the copy of a failed storage migration: nothing encrypted with the wrong passphrase the key
     * gives now is left.
     */
    @Test
    public void testRepairKeyFormatBatch_RewrapsKeyOfRemovedVolumeWithoutSnapshots() {
        byte[] passphrase = legacyPassphrase();
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        mockActiveVersionInDatabaseProfile();
        doReturn(Base64.getEncoder().encode(passphrase)).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        mockKmsKeyVO();
        AtomicReference<byte[]> wrappedPlainKey = mockWrap();
        mockRemovedVolumeCreatedAfterMigration(wrappedKey, Snapshot.State.Destroyed);

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(passphrase, wrappedPlainKey.get());
        assertArrayEquals(new byte[]{1, 2, 3}, wrappedKey.getWrappedBlob());
        assertFalse(wrappedKey.isFormatCheckPending());
    }

    /**
     * The key is left as it was and stays flagged, so it is retried in a later run.
     */
    @Test
    public void testRepairKeyFormatBatch_KeepsFlagWhenKeyCantBeRewrapped() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        mockActiveVersionInDatabaseProfile();
        doReturn(Base64.getEncoder().encode(legacyPassphrase())).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);
        mockKmsKeyVO();
        when(kmsProvider.wrapKey(any(byte[].class), eq(KeyPurpose.VOLUME_ENCRYPTION), eq(KEK_LABEL), eq(HSM_PROFILE_ID)))
                .thenThrow(KMSException.wrapUnwrapFailed("HSM unreachable"));

        assertFalse(runRepairKeyFormatBatch());

        assertArrayEquals(new byte[]{9}, wrappedKey.getWrappedBlob());
        assertTrue(wrappedKey.isFormatCheckPending());
        verify(kmsWrappedKeyDao, never()).update(anyLong(), any(KMSWrappedKeyVO.class));
        verifyKmsKeyEvent(EventVO.LEVEL_ERROR, EventTypes.EVENT_KMS_KEY_WRAP);
    }

    /**
     * Nothing is left to repair, so the repair doesn't keep retrying it.
     */
    @Test
    public void testRepairKeyFormatBatch_ClearsFlagOfKeyThatIsGone() {
        KMSWrappedKeyVO wrappedKey = flaggedWrappedKey();
        doThrow(KMSException.kekNotFound("KMS key not found for wrapped key: 5")).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);

        assertFalse(runRepairKeyFormatBatch());

        assertFalse(wrappedKey.isFormatCheckPending());
        verify(kmsWrappedKeyDao).update(WRAPPED_KEY_ID, wrappedKey);
    }

    /**
     * The lock shared with the rewrap worker isn't held through more failing unwraps.
     */
    @Test
    public void testRepairKeyFormatBatch_StopsAtFirstFailure() {
        KMSWrappedKeyVO failingKey = new KMSWrappedKeyVO(KMS_KEY_ID, KEK_VERSION_ID, 1L, new byte[]{9});
        failingKey.setId(WRAPPED_KEY_ID);
        failingKey.setFormatCheckPending(true);
        KMSWrappedKeyVO nextKey = new KMSWrappedKeyVO(KMS_KEY_ID, KEK_VERSION_ID, 1L, new byte[]{9});
        nextKey.setId(6L);
        nextKey.setFormatCheckPending(true);
        when(kmsWrappedKeyDao.listFormatCheckPending(eq(0L), anyInt())).thenReturn(List.of(failingKey, nextKey));
        doThrow(KMSException.wrapUnwrapFailed("HSM unreachable")).when(kmsManager).unwrapKey(WRAPPED_KEY_ID);

        assertFalse(runRepairKeyFormatBatch());

        verify(kmsManager, never()).unwrapKey(6L);
    }

    @Test
    public void testRepairKeyFormatBatch_DoneWhenNoKeyIsFlagged() {
        when(kmsWrappedKeyDao.listFormatCheckPending(eq(0L), anyInt())).thenReturn(List.of());

        assertTrue(runRepairKeyFormatBatch());
    }

    @Test
    public void testDecodeLegacyMigratedKey() {
        byte[] passphrase = legacyPassphrase();
        assertArrayEquals(passphrase, KMSManagerImpl.decodeLegacyMigratedKey(Base64.getEncoder().encode(passphrase)));
        assertNull("A DEK created by KMS", KMSManagerImpl.decodeLegacyMigratedKey(new byte[32]));
        assertNull("64 bytes that aren't base64 text", KMSManagerImpl.decodeLegacyMigratedKey(new byte[64]));
    }

    /**
     * Verifies that one event of the type and level was recorded on KMS key 10.
     */
    private void verifyKmsKeyEvent(String level, String eventType) {
        actionEventUtils.verify(() -> ActionEventUtils.onCompletedActionEvent(anyLong(), anyLong(), eq(level),
                eq(eventType), eq(true), anyString(), eq(KMS_KEY_ID), eq(ApiCommandResourceType.KmsKey.toString()),
                anyLong()));
    }

    private boolean runRepairKeyFormatBatch() {
        try (MockedStatic<GlobalLock> globalLock = Mockito.mockStatic(GlobalLock.class)) {
            GlobalLock lock = mock(GlobalLock.class);
            globalLock.when(() -> GlobalLock.getInternLock("kms.rewrap.worker")).thenReturn(lock);
            when(lock.lock(5)).thenReturn(true);
            return kmsManager.repairKeyFormatBatch();
        }
    }

    private static byte[] legacyPassphrase() {
        byte[] passphrase = new byte[48];
        for (int i = 0; i < passphrase.length; i++) {
            passphrase[i] = (byte) (i * 7);
        }
        return passphrase;
    }

    /**
     * A legacy encrypted volume whose passphrase row holds the base64 text of the given passphrase.
     */
    private VolumeVO mockLegacyVolume(byte[] passphrase) {
        PassphraseVO passphraseVO = mock(PassphraseVO.class);
        when(passphraseVO.getPassphraseString()).thenReturn(Base64.getEncoder().encodeToString(passphrase));
        when(passphraseDao.findById(PASSPHRASE_ID)).thenReturn(passphraseVO);

        VolumeVO volume = mock(VolumeVO.class);
        when(volume.getAccountId()).thenReturn(2L);
        when(volume.getPassphraseId()).thenReturn(PASSPHRASE_ID);
        return volume;
    }

    private VolumeVO mockVolumeCreated(Date created) {
        VolumeVO volume = mock(VolumeVO.class);
        when(volume.getCreated()).thenReturn(created);
        return volume;
    }

    /**
     * A removed volume that uses wrapped key 5, was created after it and has one snapshot in the given state.
     */
    private void mockRemovedVolumeCreatedAfterMigration(KMSWrappedKeyVO wrappedKey, Snapshot.State snapshotState) {
        VolumeVO volume = mockVolumeCreated(new Date(wrappedKey.getCreated().getTime() + 60_000));
        when(volume.getId()).thenReturn(VOLUME_ID);
        when(volume.getRemoved()).thenReturn(new Date());
        when(volumeDao.listIncludingRemovedByKmsWrappedKeyId(WRAPPED_KEY_ID)).thenReturn(List.of(volume));
        SnapshotVO snapshot = mock(SnapshotVO.class);
        when(snapshot.getState()).thenReturn(snapshotState);
        when(snapshotDao.listByVolumeId(VOLUME_ID)).thenReturn(List.of(snapshot));
    }

    private KMSKey mockKmsKey() {
        KMSKey kmsKey = mock(KMSKey.class);
        when(kmsKey.getAccountId()).thenReturn(2L);
        when(kmsKey.getId()).thenReturn(KMS_KEY_ID);
        return kmsKey;
    }

    /**
     * KMS key 10 of wrapped key 5, as the repair looks it up to rewrap the key.
     */
    private void mockKmsKeyVO() {
        KMSKeyVO kmsKey = mock(KMSKeyVO.class);
        when(kmsKey.getId()).thenReturn(KMS_KEY_ID);
        when(kmsKey.getPurpose()).thenReturn(KeyPurpose.VOLUME_ENCRYPTION);
        when(kmsKeyDao.findById(KMS_KEY_ID)).thenReturn(kmsKey);
    }

    private KMSKekVersionVO mockKekVersion() {
        KMSKekVersionVO version = mock(KMSKekVersionVO.class);
        Mockito.lenient().when(version.getId()).thenReturn(KEK_VERSION_ID);
        Mockito.lenient().when(version.getStatus()).thenReturn(KMSKekVersionVO.Status.Active);
        Mockito.lenient().when(version.getKekLabel()).thenReturn(KEK_LABEL);
        Mockito.lenient().when(version.getHsmProfileId()).thenReturn(HSM_PROFILE_ID);
        return version;
    }

    private void mockActiveVersionInDatabaseProfile() {
        KMSKekVersionVO version = mockKekVersion();
        when(kmsKekVersionDao.getActiveVersion(KMS_KEY_ID)).thenReturn(version);
        HSMProfileVO profile = mock(HSMProfileVO.class);
        when(profile.getProtocol()).thenReturn("database");
        when(hsmProfileDao.findById(HSM_PROFILE_ID)).thenReturn(profile);
        doReturn(kmsProvider).when(kmsManager).getKMSProvider("database");
    }

    /**
     * Wrapped key 5, existing at the upgrade and not checked yet.
     */
    private KMSWrappedKeyVO flaggedWrappedKey() {
        KMSWrappedKeyVO wrappedKey = new KMSWrappedKeyVO(KMS_KEY_ID, KEK_VERSION_ID, 1L, new byte[]{9});
        wrappedKey.setId(WRAPPED_KEY_ID);
        wrappedKey.setWrapAlgorithm("AES/CBC/PKCS5Padding");
        wrappedKey.setFormatCheckPending(true);
        when(kmsWrappedKeyDao.listFormatCheckPending(eq(0L), anyInt())).thenReturn(List.of(wrappedKey));
        return wrappedKey;
    }

    /**
     * Makes the provider wrap with AES/GCM/NoPadding, recording the plain key it got.
     */
    private AtomicReference<byte[]> mockWrap() {
        AtomicReference<byte[]> plainKey = new AtomicReference<>();
        WrappedKey wrappedKey = mock(WrappedKey.class);
        when(wrappedKey.getWrappedKeyMaterial()).thenReturn(new byte[]{1, 2, 3});
        when(wrappedKey.getAlgorithm()).thenReturn("AES/GCM/NoPadding");
        when(kmsProvider.wrapKey(any(byte[].class), eq(KeyPurpose.VOLUME_ENCRYPTION), eq(KEK_LABEL), eq(HSM_PROFILE_ID)))
                .thenAnswer(invocation -> {
                    plainKey.set(((byte[]) invocation.getArgument(0)).clone());
                    return wrappedKey;
                });
        return plainKey;
    }
}
