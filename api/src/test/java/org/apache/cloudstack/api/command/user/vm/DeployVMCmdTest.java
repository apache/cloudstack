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
package org.apache.cloudstack.api.command.user.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiConstants.BootMode;
import org.apache.cloudstack.api.ApiConstants.BootType;
import org.apache.cloudstack.api.ApiConstants.IoDriverPolicy;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.vm.lease.VMLeaseManager;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.configuration.Resource;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.network.Network;
import com.cloud.network.Network.IpAddresses;
import com.cloud.network.NetworkService;
import com.cloud.offering.DiskOffering;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.db.EntityManager;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.VmDiskInfo;

@RunWith(MockitoJUnitRunner.class)
public class DeployVMCmdTest {

    @Spy
    private DeployVMCmd cmd = new DeployVMCmd();

    @Test
    public void testGetBootType_ValidUEFI() {
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");

        BootType result = cmd.getBootType();

        assertEquals(BootType.UEFI, result);
    }

    @Test
    public void testGetBootTypeValidBIOS() {
        ReflectionTestUtils.setField(cmd, "bootType", "BIOS");

        BootType result = cmd.getBootType();

        assertEquals(BootType.BIOS, result);
    }

    @Test
    public void testGetBootTypeInvalidValue() {
        ReflectionTestUtils.setField(cmd, "bootType", "INVALID");

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getBootType();
        });
        assertEquals("vm.deploy.boot.type.invalid", thrownException.getMessageKey());
    }

    @Test
    public void testGetBootTypeNullValue() {
        ReflectionTestUtils.setField(cmd, "bootType", null);

        BootType result = cmd.getBootType();

        assertNull(result);
    }

    @Test
    public void testGetBootModeValidSecure() {
        ReflectionTestUtils.setField(cmd, "bootMode", "SECURE");
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");

        BootMode result = cmd.getBootMode();

        assertEquals(BootMode.SECURE, result);
    }

    @Test
    public void testGetBootModeValidLegacy() {
        ReflectionTestUtils.setField(cmd, "bootMode", "LEGACY");
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");

        BootMode result = cmd.getBootMode();

        assertEquals(BootMode.LEGACY, result);
    }

    @Test
    public void testGetBootModeInvalidValue() {
        ReflectionTestUtils.setField(cmd, "bootMode", "INVALID");
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getBootMode();
        });
        assertEquals("vm.deploy.boot.mode.invalid", thrownException.getMessageKey());
    }

    @Test
    public void testGetBootModeUEFIWithoutBootMode() {
        ReflectionTestUtils.setField(cmd, "bootMode", null);
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getBootMode();
        });
        assertEquals("vm.deploy.boot.mode.required.for.uefi", thrownException.getMessageKey());
    }

    @Test
    public void testGetDetails() {
        ReflectionTestUtils.setField(cmd, "bootType", "UEFI");
        ReflectionTestUtils.setField(cmd, "bootMode", "SECURE");
        ReflectionTestUtils.setField(cmd, "rootdisksize", 100L);
        ReflectionTestUtils.setField(cmd, "ioDriverPolicy", "native");
        ReflectionTestUtils.setField(cmd, "iothreadsEnabled", true);
        ReflectionTestUtils.setField(cmd, "nicMultiqueueNumber", null);
        ReflectionTestUtils.setField(cmd, "nicPackedVirtQueues", null);
        ReflectionTestUtils.setField(cmd, "details", new HashMap<>());

        Map<String, String> result = cmd.getDetails();

        assertEquals("SECURE", result.get("UEFI"));
        assertEquals("100", result.get(VmDetailConstants.ROOT_DISK_SIZE));
        assertEquals("native", result.get(VmDetailConstants.IO_POLICY));
        assertEquals("true", result.get(VmDetailConstants.IOTHREADS));
    }

    @Test
    public void testGetLeaseExpiryActionValidStop() {
        ReflectionTestUtils.setField(cmd, "leaseExpiryAction", "STOP");

        VMLeaseManager.ExpiryAction result = cmd.getLeaseExpiryAction();

        assertEquals(VMLeaseManager.ExpiryAction.STOP, result);
    }

    @Test
    public void testGetLeaseExpiryActionValidDestroy() {
        ReflectionTestUtils.setField(cmd, "leaseExpiryAction", "DESTROY");

        VMLeaseManager.ExpiryAction result = cmd.getLeaseExpiryAction();

        assertEquals(VMLeaseManager.ExpiryAction.DESTROY, result);
    }

    @Test
    public void testGetLeaseExpiryActionInvalidValue() {
        ReflectionTestUtils.setField(cmd, "leaseExpiryAction", "INVALID");

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getLeaseExpiryAction();
        });
        assertEquals("vm.deploy.lease.expiry.action.invalid", thrownException.getMessageKey());
    }

    @Test
    public void testGetLeaseExpiryActionNullValue() {
        ReflectionTestUtils.setField(cmd, "leaseExpiryAction", null);

        VMLeaseManager.ExpiryAction result = cmd.getLeaseExpiryAction();

        assertNull(result);
    }

    @Test
    public void testGetIoDriverPolicyValidThrottle() {
        ReflectionTestUtils.setField(cmd, "ioDriverPolicy", "native");

        IoDriverPolicy result = cmd.getIoDriverPolicy();

        assertEquals(IoDriverPolicy.valueOf("NATIVE"), result);
    }

    @Test
    public void testGetIoDriverPolicyInvalidValue() {
        ReflectionTestUtils.setField(cmd, "ioDriverPolicy", "INVALID");

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getIoDriverPolicy();
        });
        assertEquals("vm.deploy.io.driver.policy.invalid", thrownException.getMessageKey());
    }

    @Test
    public void testGetNetworkIds() {
        List<Long> networkIds = Arrays.asList(1L, 2L, 3L);
        ReflectionTestUtils.setField(cmd, "networkIds", networkIds);
        ReflectionTestUtils.setField(cmd, "vAppNetworks", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);

        List<Long> result = cmd.getNetworkIds();

        assertEquals(networkIds, result);
    }

    @Test
    public void testGetNetworkIdsVAppNetworks() {
        Map<String, Object> vAppNetworks = new HashMap<>();
        vAppNetworks.put("network1", new HashMap<String, String>());
        ReflectionTestUtils.setField(cmd, "vAppNetworks", vAppNetworks);
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);
        ReflectionTestUtils.setField(cmd, "ip6Address", null);

        List<Long> result = cmd.getNetworkIds();

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetNetworkIdsVAppNetworksAndNetworkIds() {
        Map<String, Object> vAppNetworks = new HashMap<>();
        vAppNetworks.put("network1", new HashMap<String, String>());
        ReflectionTestUtils.setField(cmd, "vAppNetworks", vAppNetworks);
        ReflectionTestUtils.setField(cmd, "networkIds", Arrays.asList(1L, 2L));

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getNetworkIds();
        });
        assertEquals("vm.deploy.nic.network.list.mutually.exclusive", thrownException.getMessageKey());
    }

    @Test
    public void testGetNetworkIdsIpToNetworkListAndNetworkIds() {
        Map<String, Object> ipToNetworkList = new HashMap<>();
        ipToNetworkList.put("0", new HashMap<String, String>());
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", ipToNetworkList);
        ReflectionTestUtils.setField(cmd, "networkIds", Arrays.asList(1L, 2L));

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getNetworkIds();
        });
        assertEquals("vm.deploy.ip.to.network.map.mutually.exclusive", thrownException.getMessageKey());
    }

    @Test
    public void testGetNetworkIdsNicNetworksList() {
        // the request-binding framework hands back these keys as Integer, not String
        Map<Object, Object> nicNetworksList = new HashMap<>();
        Map<String, String> entry0 = new HashMap<>();
        entry0.put("networkids", "1,2,3");
        Map<String, String> entry1 = new HashMap<>();
        entry1.put("networkids", "4");
        nicNetworksList.put(1, entry1);
        nicNetworksList.put(0, entry0);
        ReflectionTestUtils.setField(cmd, "nicNetworksList", nicNetworksList);
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);
        ReflectionTestUtils.setField(cmd, "vAppNetworks", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);
        ReflectionTestUtils.setField(cmd, "ip6Address", null);
        ReflectionTestUtils.setField(cmd, "_networkService", mock(NetworkService.class));

        List<Long> result = cmd.getNetworkIds();

        // primaries only, in ascending index order (0 then 1) despite being inserted out of order
        assertEquals(Arrays.asList(1L, 4L), result);
    }

    @Test
    public void testGetNicNetworksListResolvesPrimaryAndAssociatedNetworkIds() {
        Map<Object, Object> nicNetworksList = new HashMap<>();
        Map<String, String> entry0 = new HashMap<>();
        entry0.put("networkids", "1,2,3");
        nicNetworksList.put(0, entry0);
        ReflectionTestUtils.setField(cmd, "nicNetworksList", nicNetworksList);
        ReflectionTestUtils.setField(cmd, "_networkService", mock(NetworkService.class));

        List<BaseDeployVMCmd.NicNetworkGrouping> result = cmd.getNicNetworksList();

        assertEquals(1, result.size());
        assertEquals(Long.valueOf(1L), result.get(0).getPrimaryNetworkId());
        assertEquals(Arrays.asList(2L, 3L), result.get(0).getAssociatedNetworkIds());
    }

    @Test
    public void testGetNicNetworksListParsesAssociatedNetworkIps() {
        // ip4addresses/ip6addresses are positionally aligned to networkids after its first (primary) entry -
        // here network 2 gets an explicit ip4/ip6, network 3 is left blank (auto-allocates)
        Map<Object, Object> nicNetworksList = new HashMap<>();
        Map<String, String> entry0 = new HashMap<>();
        entry0.put("networkids", "1,2,3");
        entry0.put("ip4addresses", "10.1.1.5,");
        entry0.put("ip6addresses", "fd00::5,");
        nicNetworksList.put(0, entry0);
        ReflectionTestUtils.setField(cmd, "nicNetworksList", nicNetworksList);
        ReflectionTestUtils.setField(cmd, "_networkService", mock(NetworkService.class));

        List<BaseDeployVMCmd.NicNetworkGrouping> result = cmd.getNicNetworksList();

        Map<Long, IpAddresses> associatedNetworkIps = result.get(0).getAssociatedNetworkIps();
        assertEquals(1, associatedNetworkIps.size());
        assertEquals("10.1.1.5", associatedNetworkIps.get(2L).getIp4Address());
        assertEquals("fd00::5", associatedNetworkIps.get(2L).getIp6Address());
        assertFalse(associatedNetworkIps.containsKey(3L));
    }

    @Test
    public void testGetNicNetworksListRejectsTooManyAssociatedNetworkIps() {
        Map<Object, Object> nicNetworksList = new HashMap<>();
        Map<String, String> entry0 = new HashMap<>();
        entry0.put("networkids", "1,2");
        entry0.put("ip4addresses", "10.1.1.5,10.1.1.6,10.1.1.7");
        nicNetworksList.put(0, entry0);
        ReflectionTestUtils.setField(cmd, "nicNetworksList", nicNetworksList);
        ReflectionTestUtils.setField(cmd, "_networkService", mock(NetworkService.class));

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getNicNetworksList();
        });
        assertEquals("vm.deploy.nic.networks.list.ip.addresses.exceed", thrownException.getMessageKey());
        assertEquals(1, thrownException.getMetadata().get("count"));
    }

    @Test
    public void testGetNetworkIdsNicNetworksListAndNetworkIds() {
        Map<Object, Object> nicNetworksList = new HashMap<>();
        Map<String, String> entry0 = new HashMap<>();
        entry0.put("networkids", "1,2");
        nicNetworksList.put(0, entry0);
        ReflectionTestUtils.setField(cmd, "nicNetworksList", nicNetworksList);
        ReflectionTestUtils.setField(cmd, "networkIds", Arrays.asList(1L, 2L));

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getNetworkIds();
        });
        assertEquals("vm.deploy.nic.networks.list.mutually.exclusive", thrownException.getMessageKey());
        assertEquals(ApiConstants.NIC_NETWORKS_LIST, thrownException.getMetadata().get("nicNetworksListKey"));
    }

    @Test
    public void testGetNetworkIdsRejectsNicNetworksListForNonAdminCaller() {
        ReflectionTestUtils.setField(cmd, "nicNetworksList", null);
        Map<String, String> rawParams = new HashMap<>();
        rawParams.put("nicnetworkslist[0].networkids", "1,2");
        cmd.setFullUrlParams(rawParams);

        Account caller = mock(Account.class);
        when(caller.getType()).thenReturn(Account.Type.DOMAIN_ADMIN);
        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(caller);

        try (MockedStatic<CallContext> callContextMock = Mockito.mockStatic(CallContext.class)) {
            callContextMock.when(CallContext::current).thenReturn(callContext);

            PermissionDeniedException thrown = assertThrows(PermissionDeniedException.class, cmd::getNetworkIds);
            assertEquals("vm.deploy.nic.networks.list.root.admin.only", thrown.getMessageKey());
            assertEquals(ApiConstants.NIC_NETWORKS_LIST, thrown.getMetadata().get("nicNetworksListKey"));
        }
    }

    @Test
    public void testGetNetworkIdsAllowsNicNetworksListForRootAdminCaller() {
        ReflectionTestUtils.setField(cmd, "nicNetworksList", null);
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "vAppNetworks", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);
        Map<String, String> rawParams = new HashMap<>();
        rawParams.put("nicnetworkslist[0].networkids", "1,2");
        cmd.setFullUrlParams(rawParams);

        Account caller = mock(Account.class);
        when(caller.getType()).thenReturn(Account.Type.ADMIN);
        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(caller);

        try (MockedStatic<CallContext> callContextMock = Mockito.mockStatic(CallContext.class)) {
            callContextMock.when(CallContext::current).thenReturn(callContext);

            assertNull(cmd.getNetworkIds());
        }
    }

    @Test
    public void testGetNetworkIdsDoesNotRejectWhenNicNetworksListKeyAbsentFromRawParams() {
        ReflectionTestUtils.setField(cmd, "nicNetworksList", null);
        ReflectionTestUtils.setField(cmd, "networkIds", Arrays.asList(1L, 2L));
        ReflectionTestUtils.setField(cmd, "vAppNetworks", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);
        Map<String, String> rawParams = new HashMap<>();
        rawParams.put("networkids", "1,2");
        cmd.setFullUrlParams(rawParams);

        List<Long> result = cmd.getNetworkIds();

        assertEquals(Arrays.asList(1L, 2L), result);
    }

    @Test
    public void testGetIpToNetworkMap_WithNetworkIds() {
        ReflectionTestUtils.setField(cmd, "networkIds", Arrays.asList(1L, 2L));
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", new HashMap<>());

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getIpToNetworkMap();
        });
        assertEquals("vm.deploy.network.ids.ip.address.with.ip.to.network.map", thrownException.getMessageKey());
    }

    @Test
    public void testGetIpToNetworkMap_WithIpAddress() {
        ReflectionTestUtils.setField(cmd, "ipAddress", "192.168.1.1");
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", new HashMap<>());

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getIpToNetworkMap();
        });
        assertEquals("vm.deploy.network.ids.ip.address.with.ip.to.network.map", thrownException.getMessageKey());
    }

    @Test
    public void testGetIpToNetworkMap_WithEmptyIpToNetworkList() {
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", new HashMap<>());

        Map<Long, IpAddresses> result = cmd.getIpToNetworkMap();

        assertNull(result);
    }

    @Test
    public void testGetIpToNetworkMap_WithNullIpToNetworkList() {
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);
        ReflectionTestUtils.setField(cmd, "ipToNetworkList", null);

        Map<Long, IpAddresses> result = cmd.getIpToNetworkMap();

        assertNull(result);
    }

    @Test
    public void testGetDataDiskInfoList() {
        Map<String, Object> dataDisksDetails = new HashMap<>();
        Map<String, String> dataDisk = new HashMap<>();
        dataDisk.put(ApiConstants.DISK_OFFERING_ID, "offering-uuid");
        dataDisk.put(ApiConstants.DEVICE_ID, "0");
        dataDisk.put(ApiConstants.MIN_IOPS, "1000");
        dataDisk.put(ApiConstants.MAX_IOPS, "2000");
        dataDisksDetails.put("0", dataDisk);

        ReflectionTestUtils.setField(cmd, "dataDisksDetails", dataDisksDetails);

        EntityManager entityMgr = mock(EntityManager.class);
        ReflectionTestUtils.setField(cmd, "_entityMgr", entityMgr);
        DiskOffering diskOffering = mock(DiskOffering.class);
        when(diskOffering.getDiskSize()).thenReturn(1024 * 1024 * 1024L);
        when(diskOffering.isCustomizedIops()).thenReturn(true);
        when(entityMgr.findByUuid(DiskOffering.class, "offering-uuid")).thenReturn(diskOffering);

        List<VmDiskInfo> result = cmd.getDataDiskInfoList();

        assertNotNull(result);
        assertEquals(1, result.size());
        assertEquals(diskOffering, result.get(0).getDiskOffering());
        assertEquals(1L, result.get(0).getSize().longValue());
        assertEquals(1000L, result.get(0).getMinIops().longValue());
        assertEquals(2000L, result.get(0).getMaxIops().longValue());
    }

    @Test
    public void testGetIpAddressesFromIpMap() {
        Map<String, Object> ipToNetworkList = new HashMap<>();
        Map<String, String> ipMap = new HashMap<>();
        ipMap.put("ip", "192.168.1.100");
        ipMap.put("mac", "00:11:22:33:44:55");
        ipMap.put("networkid", "1");
        ipToNetworkList.put("0", ipMap);

        ReflectionTestUtils.setField(cmd, "ipToNetworkList", ipToNetworkList);
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);

        Network mockNetwork = mock(Network.class);
        NetworkService networkServiceMock = mock(NetworkService.class);
        ReflectionTestUtils.setField(cmd, "_networkService", networkServiceMock);

        Map<Long, IpAddresses> result = cmd.getIpToNetworkMap();

        assertNotNull(result);
        assertTrue(result.containsKey(1L));
        assertEquals(result.get(1L).getIp4Address(), "192.168.1.100");
        assertEquals(result.get(1L).getMacAddress(), "00:11:22:33:44:55");
    }

    @Test
    public void testGetIpAddressesFromIpMapInvalidMac() {
        Map<String, Object> ipToNetworkList = new HashMap<>();
        Map<String, String> ipMap = new HashMap<>();
        ipMap.put("ip", "192.168.1.100");
        ipMap.put("mac", "invalid-mac");
        ipMap.put("networkid", "1");
        ipToNetworkList.put("0", ipMap);

        ReflectionTestUtils.setField(cmd, "ipToNetworkList", ipToNetworkList);
        ReflectionTestUtils.setField(cmd, "networkIds", null);
        ReflectionTestUtils.setField(cmd, "ipAddress", null);

        Network mockNetwork = mock(Network.class);
        NetworkService networkServiceMock = mock(NetworkService.class);
        ReflectionTestUtils.setField(cmd, "_networkService", networkServiceMock);

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getIpToNetworkMap();
        });
        assertEquals("vm.deploy.mac.address.invalid", thrownException.getMessageKey());
    }

    @Test
    public void testGetDhcpOptionsMap() {
        Map<String, Object> dhcpOptionsNetworkList = new HashMap<>();
        Map<String, String> dhcpOptions = new HashMap<>();
        dhcpOptions.put("networkid", "network-1");
        dhcpOptions.put("dhcp:114", "url-value");
        dhcpOptions.put("dhcp:66", "www.test.com");
        dhcpOptionsNetworkList.put("0", dhcpOptions);

        ReflectionTestUtils.setField(cmd, "dhcpOptionsNetworkList", dhcpOptionsNetworkList);

        Map<String, Map<Integer, String>> result = cmd.getDhcpOptionsMap();

        assertNotNull(result);
        assertTrue(result.containsKey("network-1"));
        Map<Integer, String> networkOptions = result.get("network-1");
        assertEquals("url-value", networkOptions.get(114));
        assertEquals("www.test.com", networkOptions.get(66));
    }

    @Test
    public void testGetDhcpOptionsMap_WithMissingNetworkId() {
        Map<String, Object> dhcpOptionsNetworkList = new HashMap<>();
        Map<String, String> dhcpOptions = new HashMap<>();
        dhcpOptions.put("dhcp:114", "url-value");
        dhcpOptionsNetworkList.put("0", dhcpOptions);

        ReflectionTestUtils.setField(cmd, "dhcpOptionsNetworkList", dhcpOptionsNetworkList);

        IllegalArgumentException thrownException = assertThrows(IllegalArgumentException.class, () -> {
            cmd.getDhcpOptionsMap();
        });
        assertTrue(thrownException.getMessage().contains("No networkid specified when providing extra dhcp options"));
    }

    @Test
    public void testGetDataDiskTemplateToDiskOfferingMap() {
        ReflectionTestUtils.setField(cmd, "diskOfferingId", null);

        Map<String, Object> dataDiskTemplateToDiskOfferingList = new HashMap<>();
        Map<String, String> dataDiskTemplate = new HashMap<>();
        dataDiskTemplate.put("datadisktemplateid", "template-uuid");
        dataDiskTemplate.put("diskofferingid", "offering-uuid");
        dataDiskTemplateToDiskOfferingList.put("0", dataDiskTemplate);

        ReflectionTestUtils.setField(cmd, "dataDiskTemplateToDiskOfferingList", dataDiskTemplateToDiskOfferingList);

        VirtualMachineTemplate mockTemplate = mock(VirtualMachineTemplate.class);
        when(mockTemplate.getId()).thenReturn(1L);

        DiskOffering mockOffering = mock(DiskOffering.class);

        EntityManager entityMgr = mock(EntityManager.class);
        ReflectionTestUtils.setField(cmd, "_entityMgr", entityMgr);
        when(entityMgr.findByUuid(VirtualMachineTemplate.class, "template-uuid")).thenReturn(mockTemplate);
        when(entityMgr.findByUuid(DiskOffering.class, "offering-uuid")).thenReturn(mockOffering);

        Map<Long, DiskOffering> result = cmd.getDataDiskTemplateToDiskOfferingMap();

        assertNotNull(result);
        assertEquals(mockOffering, result.get(1L));
    }

    @Test
    public void testGetDataDiskTemplateToDiskOfferingMapWithDiskOfferingId() {
        ReflectionTestUtils.setField(cmd, "diskOfferingId", 1L);
        ReflectionTestUtils.setField(cmd, "dataDiskTemplateToDiskOfferingList", new HashMap<>());

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getDataDiskTemplateToDiskOfferingMap();
        });
        assertEquals("vm.deploy.diskofferingid.with.datadisktemplatetodiskofferinglist", thrownException.getMessageKey());
    }

    @Test
    public void testGetDataDiskTemplateToDiskOfferingMapInvalidTemplateId() {
        ReflectionTestUtils.setField(cmd, "diskOfferingId", null);

        Map<String, Object> dataDiskTemplateToDiskOfferingList = new HashMap<>();
        Map<String, String> dataDiskTemplate = new HashMap<>();
        dataDiskTemplate.put("datadisktemplateid", "invalid-template");
        dataDiskTemplate.put("diskofferingid", "offering-uuid");
        dataDiskTemplateToDiskOfferingList.put("0", dataDiskTemplate);

        ReflectionTestUtils.setField(cmd, "dataDiskTemplateToDiskOfferingList", dataDiskTemplateToDiskOfferingList);

        EntityManager entityMgr = mock(EntityManager.class);
        ReflectionTestUtils.setField(cmd, "_entityMgr", entityMgr);
        when(entityMgr.findByUuid(VirtualMachineTemplate.class, "invalid-template")).thenReturn(null);
        when(entityMgr.findById(VirtualMachineTemplate.class, "invalid-template")).thenReturn(null);

        InvalidParameterValueException thrownException = assertThrows(InvalidParameterValueException.class, () -> {
            cmd.getDataDiskTemplateToDiskOfferingMap();
        });
        assertEquals("vm.deploy.datadisktemplateid.not.found", thrownException.getMessageKey());
    }

    @After
    public void tearDownCallContext() {
        CallContext.unregisterAll();
    }

    @Test
    public void testHandleCreateResourceAllocationExceptionAccountCause() {
        CallContext.register(mock(User.class), mock(Account.class));
        CallContext.current().putErrorContextParameter("resourceLimitCause", Resource.ResourceOwnerType.Account);
        ResourceAllocationException ex = new ResourceAllocationException("limit exceeded", Resource.ResourceType.cpu);

        ServerApiException thrown = assertThrows(ServerApiException.class, () -> cmd.handleCreateResourceAllocationException(ex));

        assertEquals(ApiErrorCode.RESOURCE_ALLOCATION_ERROR, thrown.getErrorCode());
        assertEquals("vm.deploy.resourcelimit.exceeded.account", thrown.getMessageKey());
    }

    @Test
    public void testHandleCreateResourceAllocationExceptionDomainCause() {
        CallContext.register(mock(User.class), mock(Account.class));
        CallContext.current().putErrorContextParameter("resourceLimitCause", Resource.ResourceOwnerType.Domain);
        ResourceAllocationException ex = new ResourceAllocationException("limit exceeded", Resource.ResourceType.cpu);

        ServerApiException thrown = assertThrows(ServerApiException.class, () -> cmd.handleCreateResourceAllocationException(ex));

        assertEquals(ApiErrorCode.RESOURCE_ALLOCATION_ERROR, thrown.getErrorCode());
        assertEquals("vm.deploy.resourcelimit.exceeded.domain", thrown.getMessageKey());
    }

    @Test
    public void testHandleCreateResourceAllocationExceptionNoCauseFallsBackToPlainMessage() {
        CallContext.register(mock(User.class), mock(Account.class));
        // no "resourceLimitCause" error context parameter set
        ResourceAllocationException ex = new ResourceAllocationException("some other allocation failure", Resource.ResourceType.cpu);

        ServerApiException thrown = assertThrows(ServerApiException.class, () -> cmd.handleCreateResourceAllocationException(ex));

        assertEquals(ApiErrorCode.RESOURCE_ALLOCATION_ERROR, thrown.getErrorCode());
        assertNull(thrown.getMessageKey());
        assertEquals(ex.getMessage(), thrown.getDescription());
    }

    @Test
    public void testSetServiceOfferingId() {
        cmd.setServiceOfferingId(101L);
        assertEquals(Long.valueOf(101L), cmd.getServiceOfferingId());
    }

    @Test
    public void testSetTemplateId() {
        cmd.setTemplateId(102L);
        assertEquals(Long.valueOf(102L), cmd.getTemplateId());
    }

    @Test
    public void testSetVolumeId() {
        cmd.setVolumeId(103L);
        assertEquals(Long.valueOf(103L), cmd.getVolumeId());
    }

    @Test
    public void testSetSnapshotId() {
        cmd.setSnapshotId(104L);
        assertEquals(Long.valueOf(104L), cmd.getSnapshotId());
    }

    @Test
    public void testSetZoneId() {
        cmd.setZoneId(105L);
        assertEquals(Long.valueOf(105L), cmd.getZoneId());
    }

    @Test
    public void testSetName() {
        cmd.setName("vm-name");
        assertEquals("vm-name", cmd.getName());
    }

    @Test
    public void testSetDisplayName() {
        cmd.setDisplayName("vm-display-name");
        assertEquals("vm-display-name", cmd.getDisplayName());
    }

    @Test
    public void testSetAccountName() {
        cmd.setAccountName("account-name");
        assertEquals("account-name", cmd.getAccountName());
    }

    @Test
    public void testSetDomainId() {
        cmd.setDomainId(106L);
        assertEquals(Long.valueOf(106L), cmd.getDomainId());
    }

    @Test
    public void testSetNetworkIds() {
        List<Long> networkIds = Arrays.asList(11L, 12L);
        cmd.setNetworkIds(networkIds);
        assertEquals(networkIds, cmd.getNetworkIds());
    }

    @Test
    public void testSetBootType() {
        cmd.setBootType("UEFI");
        assertEquals(BootType.UEFI, cmd.getBootType());
    }

    @Test
    public void testSetBootMode() {
        cmd.setBootType("UEFI");
        cmd.setBootMode("SECURE");
        assertEquals(BootMode.SECURE, cmd.getBootMode());
    }

    @Test
    public void testSetHypervisor() {
        cmd.setHypervisor("KVM");
        assertEquals(Hypervisor.HypervisorType.KVM, cmd.getHypervisor());
    }

    @Test
    public void testSetUserData() {
        cmd.setUserData("dXNlci1kYXRh");
        assertEquals("dXNlci1kYXRh", cmd.getUserData());
    }

    @Test
    public void testSetKeyboard() {
        cmd.setKeyboard("us");
        assertEquals("us", cmd.getKeyboard());
    }

    @Test
    public void testSetProjectId() {
        cmd.setProjectId(107L);
        assertEquals(Long.valueOf(107L), ReflectionTestUtils.getField(cmd, "projectId"));
    }

    @Test
    public void testSetDisplayVm() {
        cmd.setDisplayVm(Boolean.FALSE);
        assertEquals(Boolean.FALSE, cmd.isDisplayVm());
    }

    @Test
    public void testSetUserDataId() {
        cmd.setUserDataId(108L);
        assertEquals(Long.valueOf(108L), cmd.getUserdataId());
    }

    @Test
    public void testSetAffinityGroupIds() {
        List<Long> affinityGroupIds = Arrays.asList(21L, 22L);
        cmd.setAffinityGroupIds(affinityGroupIds);
        assertEquals(affinityGroupIds, cmd.getAffinityGroupIdList());
    }

    @Test
    public void testSetDetails() {
        Map<Integer, Map<String, String>> details = new HashMap<>();
        details.put(0, Map.of("key", "value"));
        cmd.setDetails(details);
        assertEquals(details, ReflectionTestUtils.getField(cmd, "details"));
    }

    @Test
    public void testSetExtraConfig() {
        cmd.setExtraConfig("cpu-mode=host-passthrough");
        assertEquals("cpu-mode=host-passthrough", cmd.getExtraConfig());
    }

    @Test
    public void testSetDynamicScalingEnabled() {
        cmd.setDynamicScalingEnabled(Boolean.FALSE);
        assertFalse(cmd.isDynamicScalingEnabled());
    }

    @Test
    public void testIsBlankInstance() {
        assertFalse(cmd.isBlankInstance());
    }
}
