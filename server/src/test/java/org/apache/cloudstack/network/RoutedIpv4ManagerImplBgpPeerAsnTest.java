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
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.user.AccountManager;

@RunWith(MockitoJUnitRunner.class)
public class RoutedIpv4ManagerImplBgpPeerAsnTest {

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

    private CreateBgpPeerCmd createCmd(long asn) {
        CreateBgpPeerCmd cmd = new CreateBgpPeerCmd();
        ReflectionTestUtils.setField(cmd, "zoneId", ZONE_ID);
        ReflectionTestUtils.setField(cmd, "ip4Address", IP4);
        ReflectionTestUtils.setField(cmd, "asNumber", asn);
        return cmd;
    }

    private UpdateBgpPeerCmd updateCmd(long asn) {
        UpdateBgpPeerCmd cmd = new UpdateBgpPeerCmd();
        ReflectionTestUtils.setField(cmd, "id", BGP_PEER_ID);
        ReflectionTestUtils.setField(cmd, "asNumber", asn);
        // Lenient: a rejected AS number stops the update before the peer's addresses are read.
        Mockito.lenient().when(bgpPeerDao.findById(BGP_PEER_ID)).thenReturn(bgpPeer);
        Mockito.lenient().when(bgpPeer.getDataCenterId()).thenReturn(ZONE_ID);
        Mockito.lenient().when(bgpPeer.getAsNumber()).thenReturn(65010L);
        Mockito.lenient().when(bgpPeer.getIp4Address()).thenReturn(IP4);
        return cmd;
    }

    private void assertCreateRejected(long asn) {
        try {
            routedIpv4Manager.createBgpPeer(createCmd(asn));
            Assert.fail("createBgpPeer accepted reserved ASN " + asn);
        } catch (InvalidParameterValueException e) {
            verify(bgpPeerDao, never()).persist(any(BgpPeerVO.class), any(Map.class));
        }
    }

    private void assertUpdateRejected(long asn) {
        try {
            routedIpv4Manager.updateBgpPeer(updateCmd(asn));
            Assert.fail("updateBgpPeer accepted reserved ASN " + asn);
        } catch (InvalidParameterValueException e) {
            verify(bgpPeerDao, never()).update(Mockito.anyLong(), any(BgpPeerVO.class));
        }
    }

    @Test
    public void createBgpPeerRejectsAsnZero() {
        assertCreateRejected(0L);
    }

    @Test
    public void createBgpPeerRejectsAsTrans23456() {
        assertCreateRejected(23456L);
    }

    @Test
    public void createBgpPeerAcceptsDocumentationAsn64496() {
        routedIpv4Manager.createBgpPeer(createCmd(64496L));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerAcceptsDocumentationAsn64511() {
        routedIpv4Manager.createBgpPeer(createCmd(64511L));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerRejectsAsn65535() {
        assertCreateRejected(65535L);
    }

    @Test
    public void createBgpPeerAcceptsFourByteDocumentationAsn65536() {
        routedIpv4Manager.createBgpPeer(createCmd(65536L));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerAcceptsFourByteDocumentationAsn65551() {
        routedIpv4Manager.createBgpPeer(createCmd(65551L));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void createBgpPeerRejectsAsn4294967295() {
        assertCreateRejected(4294967295L);
    }

    @Test
    public void createBgpPeerRejectsAsnAboveFourByteRange() {
        assertCreateRejected(4294967296L);
    }

    @Test
    public void createBgpPeerAcceptsValidAsn() {
        routedIpv4Manager.createBgpPeer(createCmd(4200000100L));
        verify(bgpPeerDao).persist(any(BgpPeerVO.class), any(Map.class));
    }

    @Test
    public void updateBgpPeerRejectsAsTrans23456() {
        assertUpdateRejected(23456L);
    }

    @Test
    public void updateBgpPeerAcceptsDocumentationAsn64500() {
        routedIpv4Manager.updateBgpPeer(updateCmd(64500L));
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }

    @Test
    public void updateBgpPeerRejectsAsn4294967295() {
        assertUpdateRejected(4294967295L);
    }

    @Test
    public void updateBgpPeerAcceptsValidAsn() {
        routedIpv4Manager.updateBgpPeer(updateCmd(64601L));
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }

    @Test
    public void updateBgpPeerSkipsCheckWhenAsnUnchanged() {
        UpdateBgpPeerCmd cmd = updateCmd(23456L);
        Mockito.when(bgpPeer.getAsNumber()).thenReturn(23456L);
        routedIpv4Manager.updateBgpPeer(cmd);
        verify(bgpPeerDao).update(BGP_PEER_ID, bgpPeer);
    }
}
