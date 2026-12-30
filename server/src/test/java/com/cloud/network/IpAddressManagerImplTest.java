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
package com.cloud.network;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.util.Collections;

import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.messagebus.MessageBus;
import org.apache.cloudstack.framework.messagebus.PublishScope;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.dc.DataCenter;
import com.cloud.dc.Vlan.VlanType;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.network.IpAddress.State;
import com.cloud.network.addr.PublicIp;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetrisProviderDao;
import com.cloud.network.dao.NsxProviderDao;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.User;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.db.TransactionLegacy;
import com.cloud.utils.exception.CloudRuntimeException;

@RunWith(MockitoJUnitRunner.class)
public class IpAddressManagerImplTest {

    @Mock
    IPAddressDao ipAddressDao;
    @Mock
    AccountDao accountDao;
    @Mock
    NetrisProviderDao netrisProviderDao;
    @Mock
    NsxProviderDao nsxProviderDao;
    @Mock
    MessageBus messageBus;

    @Spy
    @InjectMocks
    IpAddressManagerImpl ipAddressManager = new IpAddressManagerImpl();

    private Method assignIpAddressWithLock;

    @Before
    public void setUp() throws Exception {
        assignIpAddressWithLock = IpAddressManagerImpl.class.getDeclaredMethod("assignIpAddressWithLock", IPAddressVO.class);
        assignIpAddressWithLock.setAccessible(true);
    }

    private IPAddressVO invoke(IPAddressVO candidate) throws Exception {
        return (IPAddressVO) assignIpAddressWithLock.invoke(ipAddressManager, candidate);
    }

    @Test
    public void testBusyIpLockRollsBackAndOnlyPublishesOnSuccessfulRetry() throws Exception {
        AccountVO owner = Mockito.mock(AccountVO.class);
        User user = Mockito.mock(User.class);
        DataCenter zone = Mockito.mock(DataCenter.class);
        Mockito.when(owner.getId()).thenReturn(2L);
        Mockito.when(zone.getId()).thenReturn(1L);
        Mockito.when(accountDao.acquireInLockTable(2L)).thenReturn(owner);
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(30L);
        PublicIp ip = new PublicIp(candidate, null, 1L);
        Mockito.doReturn(ip).when(ipAddressManager).fetchNewPublicIp(1L, null, null, owner, VlanType.VirtualNetwork,
                null, false, false, null, null, false, null, null, false);
        Mockito.when(ipAddressDao.acquireInLockTable(30L, 0)).thenReturn(null, candidate);

        // Use the real transaction boundary with a JDBC connection that records commits and rollbacks.
        Connection connection = Mockito.mock(Connection.class);
        Mockito.when(connection.isValid(Mockito.anyInt())).thenReturn(true);
        CallContext.register(user, owner);
        try (TransactionLegacy txn = TransactionLegacy.open("allocate-ip-and-lock")) {
            short databaseId = txn.getDatabaseId();
            txn.transitToUserManagedConnection(connection);
            try {
                InOrder order = Mockito.inOrder(ipAddressDao, connection, messageBus);
                Assert.assertThrows(CloudRuntimeException.class, () -> ipAddressManager.allocateIpAndLock(owner, owner, user, zone));
                order.verify(ipAddressDao).acquireInLockTable(30L, 0);
                order.verify(connection).rollback();
                Mockito.verify(connection, Mockito.never()).commit();
                Mockito.verifyNoInteractions(messageBus);

                Assert.assertSame(candidate, ipAddressManager.allocateIpAndLock(owner, owner, user, zone));
                order.verify(ipAddressDao).acquireInLockTable(30L, 0);
                order.verify(connection).commit();
                order.verify(messageBus).publish(Mockito.any(), Mockito.eq(IpAddressManager.MESSAGE_ASSIGN_IPADDR_EVENT),
                        Mockito.eq(PublishScope.LOCAL), Mockito.same(candidate));
                Mockito.verify(ipAddressDao, Mockito.never()).releaseFromLockTable(30L);
            } finally {
                txn.transitToAutoManagedConnection(databaseId);
            }
        } finally {
            CallContext.unregister();
        }
    }

    @Test
    public void testAssignAllocatesWhenRowLockedReadIsFree() throws Exception {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(2L);
        IPAddressVO lockedRow = Mockito.mock(IPAddressVO.class);
        Mockito.when(lockedRow.getState()).thenReturn(State.Free);
        Mockito.when(ipAddressDao.lockRow(2L, true)).thenReturn(lockedRow);
        Mockito.when(ipAddressDao.update(Mockito.eq(2L), Mockito.eq(candidate))).thenReturn(true);

        IPAddressVO result = invoke(candidate);

        Assert.assertSame(candidate, result);
        Mockito.verify(ipAddressDao).lockRow(2L, true);
        Mockito.verify(candidate).setState(State.Allocating);
        Mockito.verify(ipAddressDao).update(2L, candidate);
    }

    @Test
    public void testAssignReturnsNullWhenRowLockedReadIsNotFree() throws Exception {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(2L);
        IPAddressVO lockedRow = Mockito.mock(IPAddressVO.class);
        Mockito.when(lockedRow.getState()).thenReturn(State.Allocating);
        Mockito.when(ipAddressDao.lockRow(2L, true)).thenReturn(lockedRow);

        IPAddressVO result = invoke(candidate);

        Assert.assertNull(result);
        Mockito.verify(ipAddressDao).lockRow(2L, true);
        Mockito.verify(candidate, Mockito.never()).setState(State.Allocating);
        Mockito.verify(ipAddressDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any(IPAddressVO.class));
    }

    @Test
    public void testAssignReturnsNullWhenRowIsGone() throws Exception {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(2L);
        Mockito.when(ipAddressDao.lockRow(2L, true)).thenReturn(null);

        IPAddressVO result = invoke(candidate);

        Assert.assertNull(result);
        Mockito.verify(ipAddressDao, Mockito.never()).update(Mockito.anyLong(), Mockito.any(IPAddressVO.class));
    }

    @Test
    public void testFetchNewPublicIpRetriesWhenTheFirstPickIsTakenConcurrently() throws Exception {
        IPAddressVO taken = Mockito.mock(IPAddressVO.class);
        IPAddressVO allocated = Mockito.mock(IPAddressVO.class);
        PublicIp expected = Mockito.mock(PublicIp.class);

        Mockito.doReturn(Collections.singletonList(taken)).when(ipAddressManager).listAvailablePublicIps(
                Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyBoolean(), Mockito.anyBoolean(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
        Mockito.doReturn(null).doReturn(allocated).when(ipAddressManager).assignAndAllocateIpAddressEntry(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyList());
        Mockito.doReturn(expected).when(ipAddressManager).buildPublicIp(allocated);

        PublicIp result = ipAddressManager.fetchNewPublicIp(1L, null, null, Mockito.mock(Account.class),
                VlanType.DirectAttached, null, false, true, true, null, null, true, null, null, false);

        Assert.assertSame(expected, result);
        Mockito.verify(ipAddressManager, Mockito.times(2)).assignAndAllocateIpAddressEntry(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testAssignReturnsNullWhenTheUpdateFails() throws Exception {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(2L);
        IPAddressVO lockedRow = Mockito.mock(IPAddressVO.class);
        Mockito.when(lockedRow.getState()).thenReturn(State.Free);
        Mockito.when(ipAddressDao.lockRow(2L, true)).thenReturn(lockedRow);
        Mockito.when(ipAddressDao.update(2L, candidate)).thenReturn(false);

        Assert.assertNull(invoke(candidate));
    }

    @Test
    public void testAssignAndAllocateReturnsNullWhenEveryCandidateIsTaken() {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        Mockito.when(candidate.getId()).thenReturn(2L);
        Mockito.when(candidate.getState()).thenReturn(State.Free);
        Mockito.when(ipAddressDao.lockRow(2L, true)).thenReturn(null);

        IPAddressVO result = ipAddressManager.assignAndAllocateIpAddressEntry(Mockito.mock(Account.class), VlanType.DirectAttached,
                null, false, true, true, null, null, Collections.singletonList(candidate));

        Assert.assertNull(result);
    }

    private void stubListAvailablePublicIps(IPAddressVO candidate) throws Exception {
        Mockito.doReturn(Collections.singletonList(candidate)).when(ipAddressManager).listAvailablePublicIps(
                Mockito.anyLong(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyBoolean(), Mockito.anyBoolean(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean());
    }

    @Test
    public void testFetchNewPublicIpGivesUpAfterTheMaximumAttempts() throws Exception {
        stubListAvailablePublicIps(Mockito.mock(IPAddressVO.class));
        Mockito.doReturn(null).when(ipAddressManager).assignAndAllocateIpAddressEntry(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyList());

        Assert.assertThrows(InsufficientAddressCapacityException.class, () -> ipAddressManager.fetchNewPublicIp(1L, null, null,
                Mockito.mock(Account.class), VlanType.DirectAttached, null, false, true, true, null, null, true, null, null, false));

        Mockito.verify(ipAddressManager, Mockito.times(IpAddressManagerImpl.MAX_PUBLIC_IP_ALLOCATION_ATTEMPTS)).assignAndAllocateIpAddressEntry(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyList());
    }

    @Test
    public void testFetchNewPublicIpWithoutAssignReturnsTheFirstCandidate() throws Exception {
        IPAddressVO candidate = Mockito.mock(IPAddressVO.class);
        PublicIp expected = Mockito.mock(PublicIp.class);
        stubListAvailablePublicIps(candidate);
        Mockito.doReturn(expected).when(ipAddressManager).buildPublicIp(candidate);

        PublicIp result = ipAddressManager.fetchNewPublicIp(1L, null, null, Mockito.mock(Account.class),
                VlanType.DirectAttached, null, false, false, false, null, null, true, null, null, false);

        Assert.assertSame(expected, result);
        Mockito.verify(ipAddressManager, Mockito.never()).assignAndAllocateIpAddressEntry(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(),
                Mockito.anyBoolean(), Mockito.any(), Mockito.any(), Mockito.anyList());
    }
}
