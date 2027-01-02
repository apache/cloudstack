/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.cloudstack.storage.listener;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.ModifyStoragePoolAnswer;
import com.cloud.agent.api.StoragePoolInfo;
import com.cloud.alert.AlertManager;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.storage.StoragePoolHostVO;
import com.cloud.storage.dao.StoragePoolHostDao;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.service.model.ProtocolType;
import org.apache.cloudstack.storage.utils.OntapStorageConstants;

@ExtendWith(MockitoExtension.class)
class OntapHostListenerTest {

    private static final long HOST_ID = 1L;
    private static final long POOL_ID = 2L;
    private static final String LOCAL_PATH = "/mnt/ontap/vol1";

    @Mock
    private AgentManager agentMgr;
    @Mock
    private AlertManager alertMgr;
    @Mock
    private PrimaryDataStoreDao storagePoolDao;
    @Mock
    private HostDao hostDao;
    @Mock
    private StoragePoolHostDao storagePoolHostDao;
    @Mock
    private StoragePoolDetailsDao storagePoolDetailsDao;

    @Mock
    private HostVO host;
    @Mock
    private StoragePoolVO pool;

    private OntapHostListener listener;

    @BeforeEach
    void setUp() {
        listener = new OntapHostListener();
        ReflectionTestUtils.setField(listener, "_agentMgr", agentMgr);
        ReflectionTestUtils.setField(listener, "_alertMgr", alertMgr);
        ReflectionTestUtils.setField(listener, "_storagePoolDao", storagePoolDao);
        ReflectionTestUtils.setField(listener, "_hostDao", hostDao);
        ReflectionTestUtils.setField(listener, "storagePoolHostDao", storagePoolHostDao);
        ReflectionTestUtils.setField(listener, "_storagePoolDetailsDao", storagePoolDetailsDao);
    }

    private void setupValidHostAndPool() {
        when(hostDao.findById(HOST_ID)).thenReturn(host);
        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(storagePoolDao.findById(POOL_ID)).thenReturn(pool);
        when(storagePoolDetailsDao.listDetailsKeyPairs(POOL_ID)).thenReturn(poolDetails(ProtocolType.ISCSI.name()));
    }

    private Map<String, String> poolDetails(String protocol) {
        Map<String, String> details = new HashMap<>();
        details.put("svmName", "svm1");
        if (protocol != null) {
            details.put(OntapStorageConstants.PROTOCOL, protocol);
        }
        return details;
    }

    private StoragePoolInfo mockPoolInfo(long capacityBytes) {
        StoragePoolInfo poolInfo = mock(StoragePoolInfo.class);
        when(poolInfo.getLocalPath()).thenReturn(LOCAL_PATH);
        when(poolInfo.getCapacityBytes()).thenReturn(capacityBytes);
        return poolInfo;
    }

    private ModifyStoragePoolAnswer mockSuccessfulAnswer(long capacityBytes, long availableBytes) {
        StoragePoolInfo poolInfo = mockPoolInfo(capacityBytes);
        when(poolInfo.getAvailableBytes()).thenReturn(availableBytes);
        return mockSuccessfulAnswer(poolInfo);
    }

    private ModifyStoragePoolAnswer mockSuccessfulAnswer(StoragePoolInfo poolInfo) {
        ModifyStoragePoolAnswer answer = mock(ModifyStoragePoolAnswer.class);
        when(answer.getResult()).thenReturn(true);
        when(answer.getPoolInfo()).thenReturn(poolInfo);
        return answer;
    }

    // ---------------------------------------------------------------
    // hostConnect
    // ---------------------------------------------------------------

    @Test
    void hostConnectReturnsFalseWhenHostNotFound() {
        when(hostDao.findById(HOST_ID)).thenReturn(null);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(storagePoolDao, never()).findById(anyLong());
    }

    @Test
    void hostConnectReturnsFalseWhenHypervisorIsNotKvm() {
        when(hostDao.findById(HOST_ID)).thenReturn(host);
        when(host.getHypervisorType()).thenReturn(HypervisorType.XenServer);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(storagePoolDao, never()).findById(anyLong());
    }

    @Test
    void hostConnectReturnsFalseWhenPoolNotFound() {
        when(hostDao.findById(HOST_ID)).thenReturn(host);
        when(host.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(storagePoolDao.findById(POOL_ID)).thenReturn(null);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(agentMgr, never()).easySend(anyLong(), any(Command.class));
    }

    @Test
    void hostConnectReturnsFalseWhenPoolDetailsAreEmpty() {
        setupValidHostAndPool();
        when(storagePoolDetailsDao.listDetailsKeyPairs(POOL_ID)).thenReturn(new HashMap<>());

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(agentMgr, never()).easySend(anyLong(), any(Command.class));
    }

    @Test
    void hostConnectReturnsFalseWhenPoolDetailsLackProtocol() {
        setupValidHostAndPool();
        when(storagePoolDetailsDao.listDetailsKeyPairs(POOL_ID)).thenReturn(poolDetails(null));

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(agentMgr, never()).easySend(anyLong(), any(Command.class));
    }

    @Test
    void hostConnectPersistsNewStoragePoolHostAndUpdatesCapacityWhenNoExistingRef() {
        setupValidHostAndPool();
        when(storagePoolHostDao.findByPoolHost(POOL_ID, HOST_ID)).thenReturn(null);
        ModifyStoragePoolAnswer answer = mockSuccessfulAnswer(1000L, 400L);
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertTrue(listener.hostConnect(HOST_ID, POOL_ID));

        verify(storagePoolHostDao).persist(any(StoragePoolHostVO.class));
        verify(storagePoolHostDao, never()).update(anyLong(), any(StoragePoolHostVO.class));
        verify(pool).setCapacityBytes(1000L);
        verify(pool).setUsedBytes(600L);
        verify(storagePoolDao).update(anyLong(), eq(pool));
    }

    @Test
    void hostConnectUpdatesExistingStoragePoolHostRef() {
        setupValidHostAndPool();
        StoragePoolHostVO existing = mock(StoragePoolHostVO.class);
        when(existing.getId()).thenReturn(5L);
        when(storagePoolHostDao.findByPoolHost(POOL_ID, HOST_ID)).thenReturn(existing);
        ModifyStoragePoolAnswer answer = mockSuccessfulAnswer(1000L, 400L);
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertTrue(listener.hostConnect(HOST_ID, POOL_ID));

        verify(existing).setLocalPath(LOCAL_PATH);
        verify(storagePoolHostDao).update(5L, existing);
        verify(storagePoolHostDao, never()).persist(any(StoragePoolHostVO.class));
    }

    @Test
    void hostConnectDoesNotUpdatePoolCapacityWhenCapacityBytesIsZero() {
        setupValidHostAndPool();
        when(storagePoolHostDao.findByPoolHost(POOL_ID, HOST_ID)).thenReturn(null);
        ModifyStoragePoolAnswer answer = mockSuccessfulAnswer(mockPoolInfo(0L));
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertTrue(listener.hostConnect(HOST_ID, POOL_ID));

        verify(pool, never()).setCapacityBytes(anyLong());
        verify(storagePoolDao, never()).update(anyLong(), any(StoragePoolVO.class));
    }

    @Test
    void hostConnectReturnsFalseWhenAnswerIsNull() {
        setupValidHostAndPool();
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(null);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(alertMgr, never()).sendAlert(any(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    void hostConnectSendsAlertContainingHostWhenAnswerResultIsFalse() {
        setupValidHostAndPool();
        when(host.toString()).thenReturn("Host {id=1, name=kvm-host-1}");
        ModifyStoragePoolAnswer answer = mock(ModifyStoragePoolAnswer.class);
        when(answer.getResult()).thenReturn(false);
        when(answer.getDetails()).thenReturn("agent could not mount volume");
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        ArgumentCaptor<String> subjectCaptor = ArgumentCaptor.forClass(String.class);
        verify(alertMgr).sendAlert(eq(AlertManager.AlertType.ALERT_TYPE_HOST), anyLong(), any(),
                subjectCaptor.capture(), anyString());
        assertTrue(subjectCaptor.getValue().contains("Host {id=1, name=kvm-host-1}"));
    }

    @Test
    void hostConnectReturnsFalseWhenAnswerIsNotModifyStoragePoolAnswer() {
        setupValidHostAndPool();
        Answer answer = mock(Answer.class);
        when(answer.getResult()).thenReturn(true);
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(alertMgr, never()).sendAlert(any(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    void hostConnectReturnsFalseWhenPoolInfoIsNull() {
        setupValidHostAndPool();
        ModifyStoragePoolAnswer answer = mock(ModifyStoragePoolAnswer.class);
        when(answer.getResult()).thenReturn(true);
        when(answer.getPoolInfo()).thenReturn(null);
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenReturn(answer);

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));

        verify(storagePoolHostDao, never()).persist(any(StoragePoolHostVO.class));
    }

    @Test
    void hostConnectReturnsFalseWhenAgentThrowsException() {
        setupValidHostAndPool();
        when(agentMgr.easySend(eq(HOST_ID), any(Command.class))).thenThrow(new CloudRuntimeException("agent unreachable"));

        assertFalse(listener.hostConnect(HOST_ID, POOL_ID));
    }

    // ---------------------------------------------------------------
    // hostDisconnected
    // ---------------------------------------------------------------

    @Test
    void hostDisconnectedIsANoOp() {
        assertFalse(listener.hostDisconnected(HOST_ID, POOL_ID));

        verifyNoInteractions(hostDao, storagePoolDao, agentMgr, alertMgr);
    }

    // ---------------------------------------------------------------
    // hostAboutToBeRemoved
    // ---------------------------------------------------------------

    @Test
    void hostAboutToBeRemovedReturnsTrueWhenHostNotFound() {
        when(hostDao.findById(HOST_ID)).thenReturn(null);

        assertTrue(listener.hostAboutToBeRemoved(HOST_ID));

        verify(storagePoolHostDao, never()).listByHostId(anyLong());
    }

    @Test
    void hostAboutToBeRemovedReturnsTrueWhenHostHasNoPools() {
        when(hostDao.findById(HOST_ID)).thenReturn(host);
        when(storagePoolHostDao.listByHostId(HOST_ID)).thenReturn(Collections.emptyList());

        assertTrue(listener.hostAboutToBeRemoved(HOST_ID));

        verify(storagePoolDao, never()).findById(anyLong());
    }

    @Test
    void hostAboutToBeRemovedSkipsNonNfsPools() {
        when(hostDao.findById(HOST_ID)).thenReturn(host);
        StoragePoolHostVO ref = mock(StoragePoolHostVO.class);
        when(ref.getPoolId()).thenReturn(POOL_ID);
        when(storagePoolHostDao.listByHostId(HOST_ID)).thenReturn(List.of(ref));
        when(storagePoolDao.findById(POOL_ID)).thenReturn(pool);
        when(pool.getId()).thenReturn(POOL_ID);
        when(storagePoolDetailsDao.listDetailsKeyPairs(POOL_ID)).thenReturn(poolDetails(ProtocolType.ISCSI.name()));

        assertTrue(listener.hostAboutToBeRemoved(HOST_ID));

        verify(storagePoolDetailsDao).listDetailsKeyPairs(POOL_ID);
        verify(host, never()).getStorageIpAddress();
    }

    // ---------------------------------------------------------------
    // Trivial no-op overrides
    // ---------------------------------------------------------------

    @Test
    void hostRemovedAlwaysReturnsFalse() {
        assertFalse(listener.hostRemoved(HOST_ID, 99L));
    }

    @Test
    void hostEnabledAlwaysReturnsFalse() {
        assertFalse(listener.hostEnabled(HOST_ID));
    }

    @Test
    void hostAddedAlwaysReturnsFalse() {
        assertFalse(listener.hostAdded(HOST_ID));
    }
}
