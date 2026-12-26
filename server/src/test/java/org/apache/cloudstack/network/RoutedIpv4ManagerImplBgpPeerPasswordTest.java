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

package org.apache.cloudstack.network;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Field;
import java.util.Map;

import org.apache.cloudstack.api.command.admin.network.bgp.CreateBgpPeerCmd;
import org.apache.cloudstack.api.command.admin.network.bgp.UpdateBgpPeerCmd;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.network.dao.BgpPeerDao;
import org.apache.cloudstack.network.dao.BgpPeerDetailsDao;
import org.apache.cloudstack.network.dao.BgpPeerNetworkMapDao;
import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.AccountManager;

@RunWith(MockitoJUnitRunner.class)
public class RoutedIpv4ManagerImplBgpPeerPasswordTest {

    private static final long ZONE_ID = 1L;
    private static final long BGP_PEER_ID = 9L;
    private static final String IP4 = "192.0.2.1";

    @Spy
    @InjectMocks
    RoutedIpv4ManagerImpl routedIpv4Manager = new RoutedIpv4ManagerImpl();

    @Mock
    BgpPeerDao bgpPeerDao;
    @Mock
    BgpPeerDetailsDao bgpPeerDetailsDao;
    @Mock
    BgpPeerNetworkMapDao bgpPeerNetworkMapDao;
    @Mock
    AccountManager accountManager;
    @Mock
    BgpPeerVO bgpPeer;

    @Before
    public void setUp() throws Exception {
        // Another test class turns the routed gate off through reflection; turn it back on.
        Field f = ConfigKey.class.getDeclaredField("_defaultValue");
        f.setAccessible(true);
        f.set(RoutedIpv4Manager.RoutedNetworkVpcEnabled, "true");
        ReflectionTestUtils.setField(RoutedIpv4Manager.RoutedNetworkVpcEnabled, "_value", null);
    }

    private CreateBgpPeerCmd createCmd(String password) {
        CreateBgpPeerCmd cmd = new CreateBgpPeerCmd();
        ReflectionTestUtils.setField(cmd, "zoneId", ZONE_ID);
        ReflectionTestUtils.setField(cmd, "ip4Address", IP4);
        ReflectionTestUtils.setField(cmd, "asNumber", 65010L);
        ReflectionTestUtils.setField(cmd, "password", password);
        return cmd;
    }

    private UpdateBgpPeerCmd updateCmd(String password) {
        UpdateBgpPeerCmd cmd = new UpdateBgpPeerCmd();
        ReflectionTestUtils.setField(cmd, "id", BGP_PEER_ID);
        ReflectionTestUtils.setField(cmd, "password", password);
        Mockito.when(bgpPeerDao.findById(BGP_PEER_ID)).thenReturn(bgpPeer);
        Mockito.when(bgpPeer.getDataCenterId()).thenReturn(ZONE_ID);
        // Lenient: a rejected password stops the update before the peer's AS number and addresses are read.
        Mockito.lenient().when(bgpPeer.getAsNumber()).thenReturn(65010L);
        Mockito.lenient().when(bgpPeer.getIp4Address()).thenReturn(IP4);
        return cmd;
    }

    private void assertCreateRejected(String password) {
        try {
            routedIpv4Manager.createBgpPeer(createCmd(password));
            Assert.fail("createBgpPeer accepted password " + password);
        } catch (InvalidParameterValueException e) {
            verify(bgpPeerDao, never()).persist(any(BgpPeerVO.class), any(Map.class));
        }
    }

    private void assertUpdateRejected(String password) {
        try {
            routedIpv4Manager.updateBgpPeer(updateCmd(password));
            Assert.fail("updateBgpPeer accepted password " + password);
        } catch (InvalidParameterValueException e) {
            verify(bgpPeerDao, never()).update(Mockito.anyLong(), any(BgpPeerVO.class));
        }
    }

    @Test
    public void createBgpPeerRejectsPasswordWithSpace() {
        assertCreateRejected("two words");
    }

    @Test
    public void createBgpPeerRejectsPasswordOver80Characters() {
        assertCreateRejected(StringUtils.repeat('a', 81));
    }

    @Test
    public void createBgpPeerRejectsNonAsciiPassword() {
        assertCreateRejected("café");
    }

    @Test
    public void createBgpPeerAccepts80CharacterPassword() {
        routedIpv4Manager.createBgpPeer(createCmd(StringUtils.repeat('a', 80)));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerAcceptsPasswordWithSymbols() {
        routedIpv4Manager.createBgpPeer(createCmd("Xq7!pa$$w0rd#%&*"));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerAcceptsNoPassword() {
        routedIpv4Manager.createBgpPeer(createCmd(null));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerStoresEmptyPasswordAsNull() {
        routedIpv4Manager.createBgpPeer(createCmd(""));
        ArgumentCaptor<BgpPeerVO> peer = ArgumentCaptor.forClass(BgpPeerVO.class);
        verify(bgpPeerDao).persist(peer.capture(), any(Map.class));
        Assert.assertNull(peer.getValue().getPassword());
    }

    @Test
    public void updateBgpPeerRejectsPasswordWithTab() {
        assertUpdateRejected("two\twords");
    }

    @Test
    public void updateBgpPeerRejectsPasswordOver80Characters() {
        assertUpdateRejected(StringUtils.repeat('a', 81));
    }

    @Test
    public void updateBgpPeerAcceptsValidPassword() {
        routedIpv4Manager.updateBgpPeer(updateCmd("N3w-secret^~+=;:"));
        verify(bgpPeer).setPassword("N3w-secret^~+=;:");
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }

    @Test
    public void updateBgpPeerRemovesPasswordWhenEmpty() {
        routedIpv4Manager.updateBgpPeer(updateCmd(""));
        verify(bgpPeer).setPassword(null);
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }

    @Test
    public void updateBgpPeerKeepsPasswordWhenNotGiven() {
        UpdateBgpPeerCmd cmd = updateCmd(null);
        ReflectionTestUtils.setField(cmd, "asNumber", 65011L);
        routedIpv4Manager.updateBgpPeer(cmd);
        verify(bgpPeer).setAsNumber(65011L);
        verify(bgpPeer, never()).setPassword(any());
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }
}
