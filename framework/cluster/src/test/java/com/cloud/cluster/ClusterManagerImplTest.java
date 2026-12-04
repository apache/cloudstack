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

package com.cloud.cluster;

import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import org.apache.cloudstack.management.ManagementServerHost.State;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.InOrder;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.cluster.dao.ManagementServerHostPeerDao;
import com.cloud.utils.DateUtil;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;

@RunWith(MockitoJUnitRunner.class)
public class ClusterManagerImplTest {
    @InjectMocks
    ClusterManagerImpl clusterManager = createManager();

    // Give this test a server ID without starting CloudStack
    private static ClusterManagerImpl createManager() {
        try (MockedStatic<ManagementServerNode> node = Mockito.mockStatic(ManagementServerNode.class)) {
            node.when(ManagementServerNode::getManagementServerId).thenReturn(123L);
            return new ClusterManagerImpl();
        }
    }

    @Test
    public void testGetSelfNodeIP() {
        String ip = "1.2.3.4";
        ReflectionTestUtils.setField(clusterManager, "_clusterNodeIP", ip);
        Assert.assertEquals(ip, clusterManager.getSelfNodeIP());
    }
    // Clean old copies after a new registration and before heartbeat jobs start
    @Test
    public void newRegistrationCleansStaleDuplicates() {
        checkRegistration(false, false, false);
    }

    // Updating the saved ID record must also clean old copies
    @Test
    public void existingRegistrationCleansStaleDuplicates() {
        checkRegistration(true, false, false);
    }

    // A failed new registration must never remove other server records
    @Test
    public void failedNewRegistrationSkipsCleanup() {
        checkRegistration(false, true, false);
    }

    // A failed update must never remove other server records
    @Test
    public void failedRegistrationUpdateSkipsCleanup() {
        checkRegistration(true, true, false);
    }

    // Cleanup failure must stop startup before heartbeat jobs are started
    @Test
    public void failedCleanupStopsStartup() {
        checkRegistration(true, false, true);
    }

    @SuppressWarnings("unchecked")
    private void checkRegistration(boolean existing, boolean registrationFails, boolean cleanupFails) {
        ManagementServerHostDao dao = Mockito.mock(ManagementServerHostDao.class);
        ManagementServerHostPeerDao peers = Mockito.mock(ManagementServerHostPeerDao.class);
        ClusterServiceAdapter adapter = Mockito.mock(ClusterServiceAdapter.class);
        ScheduledExecutorService heartbeat = Mockito.mock(ScheduledExecutorService.class);
        ExecutorService notifications = Mockito.mock(ExecutorService.class);
        ReflectionTestUtils.setField(clusterManager, "_mshostDao", dao);
        ReflectionTestUtils.setField(clusterManager, "_mshostPeerDao", peers);
        ReflectionTestUtils.setField(clusterManager, "_currentServiceAdapter", adapter);
        ReflectionTestUtils.setField(clusterManager, "_heartbeatScheduler", heartbeat);
        ReflectionTestUtils.setField(clusterManager, "_notificationExecutor", notifications);
        ReflectionTestUtils.setField(clusterManager, "_clusterNodeIP", "192.0.2.1");
        Date now = new Date(1000000);
        Date cutoff = new Date(now.getTime() - ClusterManager.HeartbeatThreshold.value());
        ManagementServerHostVO host = new ManagementServerHostVO(123L, 1L, "192.0.2.1", 0, now);
        host.setId(7L);
        host.setState(State.Down);
        Mockito.when(dao.findByMsid(123L)).thenReturn(existing ? host : null);
        if (registrationFails) {
            if (existing) {
                Mockito.doThrow(new CloudRuntimeException("Registration failed")).when(dao).update(Mockito.eq(7L),
                        Mockito.anyLong(), Mockito.anyString(), Mockito.nullable(String.class), Mockito.eq("192.0.2.1"),
                        Mockito.anyInt(), Mockito.eq(now), Mockito.eq(State.Up));
            } else {
                Mockito.when(dao.persist(Mockito.any(ManagementServerHostVO.class)))
                        .thenThrow(new CloudRuntimeException("Registration failed"));
            }
        } else if (!existing) {
            Mockito.when(dao.persist(Mockito.any(ManagementServerHostVO.class))).thenAnswer(invocation -> {
                ManagementServerHostVO saved = invocation.getArgument(0);
                saved.setId(7L);
                return saved;
            });
        }
        if (cleanupFails) {
            Mockito.when(dao.removeStaleDuplicates(123L, "192.0.2.1", cutoff))
                    .thenThrow(new CloudRuntimeException("Cleanup failed"));
        }
        try (MockedStatic<Transaction> transactions = Mockito.mockStatic(Transaction.class);
                MockedStatic<DateUtil> dates = Mockito.mockStatic(DateUtil.class);
                MockedStatic<NetUtils> network = Mockito.mockStatic(NetUtils.class)) {
            dates.when(DateUtil::currentGMTTime).thenReturn(now);
            network.when(NetUtils::getCanonicalHostName).thenReturn("test-management-server");
            transactions.when(() -> Transaction.execute(Mockito.any(TransactionCallback.class)))
                    .thenAnswer(invocation -> ((TransactionCallback<ManagementServerHostVO>) invocation.getArgument(0))
                            .doInTransaction(Mockito.mock(TransactionStatus.class)));
            if (registrationFails || cleanupFails) {
                Assert.assertThrows(CloudRuntimeException.class, clusterManager::start);
                Mockito.verifyNoInteractions(heartbeat, notifications, peers);
                if (registrationFails) {
                    Mockito.verify(dao, Mockito.never()).removeStaleDuplicates(Mockito.anyLong(), Mockito.anyString(), Mockito.any(Date.class));
                }
            } else {
                Assert.assertTrue(clusterManager.start());
                InOrder order = Mockito.inOrder(dao, peers, heartbeat);
                if (existing) {
                    order.verify(dao).update(Mockito.eq(7L), Mockito.anyLong(), Mockito.anyString(), Mockito.nullable(String.class),
                            Mockito.eq("192.0.2.1"), Mockito.anyInt(), Mockito.eq(now), Mockito.eq(State.Up));
                } else {
                    order.verify(dao).persist(Mockito.any(ManagementServerHostVO.class));
                }
                order.verify(dao).removeStaleDuplicates(123L, "192.0.2.1", cutoff);
                order.verify(peers).clearPeerInfo(7L);
                order.verify(heartbeat).scheduleAtFixedRate(Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.anyLong(),
                        Mockito.eq(java.util.concurrent.TimeUnit.MILLISECONDS));
            }
        }
    }

}
