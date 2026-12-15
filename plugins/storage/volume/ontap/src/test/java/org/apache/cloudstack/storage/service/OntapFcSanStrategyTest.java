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

package org.apache.cloudstack.storage.service;

import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.storage.datastore.db.StoragePoolDetailsDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.feign.client.NetworkFeignClient;
import org.apache.cloudstack.storage.feign.client.SANFeignClient;
import org.apache.cloudstack.storage.feign.client.SvmFeignClient;
import org.apache.cloudstack.storage.feign.model.Aggregate;
import org.apache.cloudstack.storage.feign.model.FcInterface;
import org.apache.cloudstack.storage.feign.model.Igroup;
import org.apache.cloudstack.storage.feign.model.Initiator;
import org.apache.cloudstack.storage.feign.model.OntapStorage;
import org.apache.cloudstack.storage.feign.model.Svm;
import org.apache.cloudstack.storage.feign.model.response.OntapResponse;
import org.apache.cloudstack.storage.service.model.AccessGroup;
import org.apache.cloudstack.storage.service.model.ProtocolType;
import org.apache.cloudstack.storage.utils.OntapStorageConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class OntapFcSanStrategyTest {

    private UnifiedSANStrategy strategy;
    private SvmFeignClient svmFeignClient;
    private NetworkFeignClient networkFeignClient;
    private SANFeignClient sanFeignClient;
    private StoragePoolDetailsDao storagePoolDetailsDao;
    private HostDetailsDao hostDetailsDao;

    @BeforeEach
    void setUp() throws Exception {
        OntapStorage storage = new OntapStorage("admin", "secret", "10.0.0.10", "svm_fc", 1073741824L, ProtocolType.FC);
        strategy = new UnifiedSANStrategy(storage);
        svmFeignClient = mock(SvmFeignClient.class);
        networkFeignClient = mock(NetworkFeignClient.class);
        sanFeignClient = mock(SANFeignClient.class);
        storagePoolDetailsDao = mock(StoragePoolDetailsDao.class);
        hostDetailsDao = mock(HostDetailsDao.class);

        setField(StorageStrategy.class, strategy, "svmFeignClient", svmFeignClient);
        setField(StorageStrategy.class, strategy, "networkFeignClient", networkFeignClient);
        setField(StorageStrategy.class, strategy, "sanFeignClient", sanFeignClient);
        setField(UnifiedSANStrategy.class, strategy, "storagePoolDetailsDao", storagePoolDetailsDao);
        setField(UnifiedSANStrategy.class, strategy, "hostDetailsDao", hostDetailsDao);
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field f = clazz.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static FcInterface fcLif(String wwpn, String state, boolean enabled, String homeNode, String currentNode) {
        FcInterface iface = new FcInterface();
        iface.setWwpn(wwpn);
        iface.setState(state);
        iface.setEnabled(enabled);
        FcInterface.Location loc = new FcInterface.Location();
        FcInterface.Node home = new FcInterface.Node();
        home.setName(homeNode);
        FcInterface.Node curr = new FcInterface.Node();
        curr.setName(currentNode);
        loc.setHomeNode(home);
        loc.setNode(curr);
        iface.setLocation(loc);
        return iface;
    }

    private static Aggregate aggregateOnNode(String nodeName) {
        Aggregate aggr = new Aggregate();
        Aggregate.Node node = new Aggregate.Node();
        node.setName(nodeName);
        aggr.setNode(node);
        return aggr;
    }

    @Test
    void connectSucceedsWhenFcpEnabledOnSvm() {
        Svm svm = new Svm();
        svm.setUuid("svm-uuid-1");
        svm.setName("svm_fc");
        svm.setState(OntapStorageConstants.RUNNING);
        svm.setFcpEnabled(true);
        when(svmFeignClient.getSvmResponse(anyMap(), anyString()))
                .thenReturn(new OntapResponse<>(List.of(svm)));

        assertTrue(strategy.connect(false));
        assertEquals("svm-uuid-1", strategy.getResolvedSvmUuid());
    }

    @Test
    void connectFailsWhenFcpDisabledOnSvm() {
        Svm svm = new Svm();
        svm.setUuid("svm-uuid-1");
        svm.setName("svm_fc");
        svm.setState(OntapStorageConstants.RUNNING);
        svm.setFcpEnabled(false);
        when(svmFeignClient.getSvmResponse(anyMap(), anyString()))
                .thenReturn(new OntapResponse<>(List.of(svm)));

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class, () -> strategy.connect(false));
        assertTrue(ex.getMessage().contains("FCP protocol is not enabled on SVM svm_fc"));
    }

    @Test
    void getNetworkInterfacePrefersHomeNodeFcLifWithoutWarning() {
        FcInterface other = fcLif("20:01:00:a0:98:00:00:02", "up", true, "node2", "node2");
        FcInterface home = fcLif("20:01:00:a0:98:00:00:01", "up", true, "node1", "node1");
        when(networkFeignClient.getNetworkFcInterfaces(anyString(), anyMap()))
                .thenReturn(new OntapResponse<>(List.of(other, home)));

        Map<String, String> result = strategy.getNetworkInterface(aggregateOnNode("node1"));

        assertEquals("20:01:00:a0:98:00:00:01", result.get(OntapStorageConstants.DATA_LIF));
        assertNull(result.get(OntapStorageConstants.LIF_WARNING));
    }

    @Test
    void getNetworkInterfaceUsesFailoverNodeFcLifWithWarning() {
        FcInterface failover = fcLif("20:01:00:a0:98:00:00:03", "up", true, "node2", "node1");
        when(networkFeignClient.getNetworkFcInterfaces(anyString(), anyMap()))
                .thenReturn(new OntapResponse<>(List.of(failover)));

        Map<String, String> result = strategy.getNetworkInterface(aggregateOnNode("node1"));

        assertEquals("20:01:00:a0:98:00:00:03", result.get(OntapStorageConstants.DATA_LIF));
        assertNotNull(result.get(OntapStorageConstants.LIF_WARNING));
    }

    @Test
    void getNetworkInterfaceUsesFallbackFcLifWithWarning() {
        FcInterface fallback = fcLif("20:01:00:a0:98:00:00:04", "up", true, "node2", "node2");
        when(networkFeignClient.getNetworkFcInterfaces(anyString(), anyMap()))
                .thenReturn(new OntapResponse<>(List.of(fallback)));

        Map<String, String> result = strategy.getNetworkInterface(aggregateOnNode("node1"));

        assertEquals("20:01:00:a0:98:00:00:04", result.get(OntapStorageConstants.DATA_LIF));
        assertNotNull(result.get(OntapStorageConstants.LIF_WARNING));
    }

    @Test
    void getNetworkInterfaceFailsWhenAllFcLifsAreDownOrDisabled() {
        FcInterface down = fcLif("20:01:00:a0:98:00:00:05", "down", true, "node1", "node1");
        FcInterface disabled = fcLif("20:01:00:a0:98:00:00:06", "up", false, "node1", "node1");
        when(networkFeignClient.getNetworkFcInterfaces(anyString(), anyMap()))
                .thenReturn(new OntapResponse<>(List.of(down, disabled)));

        CloudRuntimeException ex = assertThrows(CloudRuntimeException.class,
                () -> strategy.getNetworkInterface(aggregateOnNode("node1")));
        assertTrue(ex.getMessage().contains("No operationally UP and enabled FC LIF"));
    }

    @Test
    void getStoragePathReturnsOperationalFcTargetWwpn() {
        FcInterface up = fcLif("20:01:00:a0:98:aa:bb:cc", "up", true, "node1", "node1");
        when(networkFeignClient.getNetworkFcInterfaces(anyString(), anyMap()))
                .thenReturn(new OntapResponse<>(List.of(up)));

        assertEquals("20:01:00:a0:98:aa:bb:cc", strategy.getStoragePath());
    }

    @Test
    void createAccessGroupCreatesFcpIgroupWithMultiWwpnInitiators() {
        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getId()).thenReturn(10L);
        Map<String, String> poolDetails = new HashMap<>();
        poolDetails.put(OntapStorageConstants.SVM_NAME, "svm_fc");
        poolDetails.put(OntapStorageConstants.PROTOCOL, ProtocolType.FC.name());
        when(storagePoolDetailsDao.listDetailsKeyPairs(10L)).thenReturn(poolDetails);

        HostVO host = mock(HostVO.class);
        when(host.getId()).thenReturn(20L);
        when(host.getUuid()).thenReturn("host-uuid-1");
        when(hostDetailsDao.findDetail(20L, Host.HOST_FC_WWPNS))
                .thenReturn(new DetailVO(20L, Host.HOST_FC_WWPNS,
                        "21:00:00:24:FF:11:22:33, 21:00:00:24:ff:11:22:44"));

        Igroup created = new Igroup();
        created.setName("svm_fc_host-uuid-1");
        created.setProtocol(Igroup.ProtocolEnum.fcp);
        when(sanFeignClient.createIgroup(anyString(), anyBoolean(), any(Igroup.class)))
                .thenReturn(new OntapResponse<>(List.of(created)));

        AccessGroup req = new AccessGroup();
        req.setStoragePoolId(10L);
        req.setHostsToConnect(List.of(host));

        AccessGroup result = strategy.createAccessGroup(req);

        assertNotNull(result);
        assertEquals("svm_fc_host-uuid-1", result.getIgroup().getName());

        ArgumentCaptor<Igroup> captor = ArgumentCaptor.forClass(Igroup.class);
        verify(sanFeignClient).createIgroup(anyString(), anyBoolean(), captor.capture());
        Igroup sent = captor.getValue();
        assertEquals(Igroup.ProtocolEnum.fcp, sent.getProtocol());
        assertEquals(2, sent.getInitiators().size());
        assertEquals("21:00:00:24:ff:11:22:33", sent.getInitiators().get(0).getName());
        assertEquals("21:00:00:24:ff:11:22:44", sent.getInitiators().get(1).getName());
    }

    @Test
    void createAccessGroupRejectsHostWithMissingOrMalformedWwpns() {
        StoragePoolVO pool = mock(StoragePoolVO.class);
        when(pool.getId()).thenReturn(10L);
        Map<String, String> poolDetails = new HashMap<>();
        poolDetails.put(OntapStorageConstants.SVM_NAME, "svm_fc");
        poolDetails.put(OntapStorageConstants.PROTOCOL, ProtocolType.FC.name());
        when(storagePoolDetailsDao.listDetailsKeyPairs(10L)).thenReturn(poolDetails);

        HostVO host = mock(HostVO.class);
        when(host.getId()).thenReturn(20L);
        when(host.getUuid()).thenReturn("host-uuid-bad");
        when(hostDetailsDao.findDetail(20L, Host.HOST_FC_WWPNS))
                .thenReturn(new DetailVO(20L, Host.HOST_FC_WWPNS, "not-a-wwpn"));

        AccessGroup req = new AccessGroup();
        req.setStoragePoolId(10L);
        req.setHostsToConnect(List.of(host));

        assertThrows(CloudRuntimeException.class, () -> strategy.createAccessGroup(req));
    }

    @Test
    void validateAnyInitiatorInAccessGroupMatchesMultiWwpnHost() {
        Igroup igroup = new Igroup();
        Initiator i1 = new Initiator();
        i1.setName("21:00:00:24:ff:11:22:44");
        igroup.setInitiators(List.of(i1));

        assertTrue(strategy.validateAnyInitiatorInAccessGroup(
                List.of("21:00:00:24:ff:11:22:33", "21:00:00:24:ff:11:22:44"), "svm_fc", igroup));
        assertFalse(strategy.validateAnyInitiatorInAccessGroup(
                List.of("21:00:00:24:ff:99:99:99"), "svm_fc", igroup));
        assertFalse(strategy.validateAnyInitiatorInAccessGroup(Collections.emptyList(), "svm_fc", igroup));
    }
}
