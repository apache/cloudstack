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

package com.cloud.configuration;

import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.Vlan;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.HostPodDao;
import com.cloud.network.Networks;
import com.cloud.network.dao.NetrisProviderDao;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.NsxProviderDao;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.resourcelimit.CheckedReservation;
import com.cloud.user.Account;
import com.cloud.user.AccountVO;
import com.cloud.user.User;
import com.cloud.user.dao.AccountDao;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import org.apache.cloudstack.api.command.admin.vlan.CreateVlanIpRangeCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.messagebus.MessageBus;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class VlanIpRangeReservationTest {
    @InjectMocks
    private ConfigurationManagerImpl manager;
    @Mock private NetworkDao networkDao;
    @Mock private DataCenterDao zoneDao;
    @Mock private PhysicalNetworkDao physicalNetworkDao;
    @Mock private AccountDao accountDao;
    @Mock private HostPodDao podDao;
    @Mock private NsxProviderDao nsxProviderDao;
    @Mock private NetrisProviderDao netrisProviderDao;
    @Mock private MessageBus messageBus;

    private CreateVlanIpRangeCmd cmd;
    private Account owner;

    @Before
    public void setUp() {
        cmd = Mockito.mock(CreateVlanIpRangeCmd.class);
        Mockito.when(cmd.getNetworkID()).thenReturn(2L);
        Mockito.when(cmd.getAccountName()).thenReturn("owner");
        Mockito.when(cmd.getDomainId()).thenReturn(1L);
        Mockito.when(cmd.getProjectId()).thenReturn(null);
        Mockito.when(cmd.isForVirtualNetwork()).thenReturn(true);
        Mockito.when(cmd.getVlan()).thenReturn("566");
        AccountVO ownerRecord = Mockito.mock(AccountVO.class);
        owner = ownerRecord;
        Mockito.when(owner.getId()).thenReturn(2L);
        Mockito.when(accountDao.findActiveAccount("owner", 1L)).thenReturn(ownerRecord);
        NetworkVO network = Mockito.mock(NetworkVO.class);
        Mockito.when(networkDao.findById(2L)).thenReturn(network);
        Mockito.when(network.getDataCenterId()).thenReturn(1L);
        Mockito.when(network.getPhysicalNetworkId()).thenReturn(3L);
        Mockito.when(network.getTrafficType()).thenReturn(Networks.TrafficType.Public);
        Mockito.when(network.getSpecifyIpRanges()).thenReturn(true);
        Mockito.when(physicalNetworkDao.findById(3L)).thenReturn(Mockito.mock(PhysicalNetworkVO.class));
        DataCenterVO zone = Mockito.mock(DataCenterVO.class);
        Mockito.when(zoneDao.findById(1L)).thenReturn(zone);
        Mockito.when(zone.getNetworkType()).thenReturn(DataCenter.NetworkType.Advanced);
        CallContext.register(Mockito.mock(User.class), Mockito.mock(Account.class));
    }

    @After
    public void tearDown() {
        CallContext.unregister();
    }

    @Test
    public void ipv6OnlyRangeDoesNotReserveIpv4Addresses() throws Exception {
        Mockito.when(cmd.getIp6Gateway()).thenReturn("fc00:2024:9:7::1");
        Mockito.when(cmd.getIp6Cidr()).thenReturn("fc00:2024:9:7::/64");
        verifyReservation(0L);
    }

    @Test
    public void ipv4RangeStillReservesAllAddresses() throws Exception {
        Mockito.when(cmd.getStartIp()).thenReturn("192.0.2.10");
        Mockito.when(cmd.getEndIp()).thenReturn("192.0.2.19");
        verifyReservation(10L);
    }

    @Test
    public void dualStackRangeReservesOnlyItsIpv4Addresses() throws Exception {
        Mockito.when(cmd.getStartIp()).thenReturn("192.0.2.10");
        Mockito.when(cmd.getEndIp()).thenReturn("192.0.2.19");
        Mockito.when(cmd.getIp6Gateway()).thenReturn("fc00:2024:9:7::1");
        Mockito.when(cmd.getIp6Cidr()).thenReturn("fc00:2024:9:7::/64");
        verifyReservation(10L);
    }

    @Test
    public void omittedIpv4EndAddressReservesOneAddress() throws Exception {
        Mockito.when(cmd.getStartIp()).thenReturn("192.0.2.10");
        verifyReservation(1L);
    }

    private void verifyReservation(long expectedAmount) throws Exception {
        Vlan vlan = Mockito.mock(Vlan.class);
        try (MockedStatic<GlobalLock> locks = Mockito.mockStatic(GlobalLock.class);
                MockedStatic<Transaction> transactions = Mockito.mockStatic(Transaction.class);
                MockedConstruction<CheckedReservation> reservations = Mockito.mockConstruction(CheckedReservation.class,
                        (reservation, context) -> {
                            Assert.assertSame(owner, context.arguments().get(0));
                            Assert.assertEquals(expectedAmount, context.arguments().get(5));
                        })) {
            locks.when(() -> GlobalLock.getInternLock("CommitVlan")).thenReturn(Mockito.mock(GlobalLock.class));
            transactions.when(() -> Transaction.execute(Mockito.<TransactionCallback<Vlan>>any())).thenReturn(vlan);

            Assert.assertSame(vlan, manager.createVlanAndPublicIpRange(cmd));
            Assert.assertEquals(1, reservations.constructed().size());
        }
    }
}
