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

package com.cloud.hypervisor.kvm.resource;

import com.cloud.offering.DiskOffering;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import junit.framework.TestCase;

import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.ChannelDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.DiskDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.MemBalloonDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.SCSIDef;
import org.apache.cloudstack.utils.qemu.QemuObject;
import org.apache.commons.lang3.StringUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;


@RunWith(MockitoJUnitRunner.class)
public class LibvirtVMDefTest extends TestCase {

    final String memInfo = "MemTotal:        5830236 kB\n" +
            "MemFree:          156752 kB\n" +
            "Buffers:          326836 kB\n" +
            "Cached:          2606764 kB\n" +
            "SwapCached:            0 kB\n" +
            "Active:          4260808 kB\n" +
            "Inactive:         949392 kB\n";

    @Test
    public void testInterfaceTypeUserWithNetwork() {
        LibvirtVMDef.InterfaceDef interfaceDef = new LibvirtVMDef.InterfaceDef();
        interfaceDef.defUserNet(LibvirtVMDef.InterfaceDef.NicModel.VIRTIO, "00:11:22:aa:bb:dd", "192.168.100.0", 24);

        String expected = "<interface type='user'>\n" +
                "<mac address='00:11:22:aa:bb:dd'/>\n" +
                "<model type='virtio'/>\n" +
                "<ip family='ipv4' address='192.168.100.0' prefix='24'/>\n" +
                "</interface>\n";

        assertEquals(expected, interfaceDef.toString());
    }

    @Test
    public void testInterfaceTypeUserWithoutNetwork() {
        LibvirtVMDef.InterfaceDef interfaceDef = new LibvirtVMDef.InterfaceDef();
        interfaceDef.defUserNet(LibvirtVMDef.InterfaceDef.NicModel.VIRTIO, "00:11:22:aa:bb:dd");

        String expected = "<interface type='user'>\n" +
                "<mac address='00:11:22:aa:bb:dd'/>\n" +
                "<model type='virtio'/>\n" +
                "</interface>\n";

        assertEquals(expected, interfaceDef.toString());
    }

    @Test
    public void testInterfaceEthernet() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defEthernet("targetDeviceName", "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);

        String expected =
            "<interface type='ethernet'>\n"
                    + "<target dev='targetDeviceName'/>\n"
                    + "<mac address='00:11:22:aa:bb:dd'/>\n"
                    + "<model type='virtio'/>\n"
                    + "<link state='up'/>\n"
                    + "</interface>\n";

        assertEquals(expected, ifDef.toString());
    }

    @Test
    public void testInterfaceDirectNet() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defDirectNet("targetDeviceName", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO, "private");

        String expected =
            "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.DIRECT + "'>\n"
                    + "<source dev='targetDeviceName' mode='private'/>\n"
                    + "<mac address='00:11:22:aa:bb:dd'/>\n"
                    + "<model type='virtio'/>\n"
                    + "<link state='up'/>\n"
                    + "</interface>\n";

        assertEquals(expected, ifDef.toString());
    }

    @Test
    public void testInterfaceBridgeSlot() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("targetDeviceName", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setSlot(16);

        String expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<link state='up'/>\n"
                        + "<address type='pci' domain='0x0000' bus='0x00' slot='0x10' function='0x0'/>\n"
                        + "</interface>\n";

        assertEquals(expected, ifDef.toString());

        ifDef.setLinkStateUp(false);
        ifDef.setDevName("vnet11");

        expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<target dev='vnet11'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<link state='down'/>\n"
                        + "<address type='pci' domain='0x0000' bus='0x00' slot='0x10' function='0x0'/>\n"
                        + "</interface>\n";

        assertEquals(expected, ifDef.toString());
    }

    @Test
    public void testInterfaceLegacySingleVlanTag() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("targetDeviceName", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setVlanTag(123);

        String expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<vlan trunk='no'>\n<tag id='123'/>\n</vlan>"
                        + "<link state='up'/>\n"
                        + "</interface>\n";

        assertEquals(expected, ifDef.toString());
        assertFalse(ifDef.isVlanTrunk());
    }

    @Test
    public void testInterfaceTrunkVlanTags() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("cloudbr1", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setTrunkVlanTags(Arrays.asList(100, 200, 300), 100);

        String expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='cloudbr1'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<vlan trunk='yes'>\n<tag id='100' nativeMode='untagged'/>\n<tag id='200'/>\n<tag id='300'/>\n</vlan>"
                        + "<link state='up'/>\n"
                        + "</interface>\n";

        assertEquals(expected, ifDef.toString());
        assertTrue(ifDef.isVlanTrunk());
        assertEquals(Arrays.asList(100, 200, 300), ifDef.getTrunkVlanTags());
        assertEquals(Integer.valueOf(100), ifDef.getNativeVlanTag());
    }

    @Test
    public void testInterfaceTrunkVlanTagsWithoutNativeVlan() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("cloudbr1", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setTrunkVlanTags(Arrays.asList(100, 200, 300), null);

        String content = ifDef.toString();
        assertFalse(content.contains("nativeMode"));
    }

    @Test
    public void testInterfaceTrunkVlanTagsTakesPrecedenceOverLegacyVlanTag() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("cloudbr1", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setVlanTag(50);
        ifDef.setTrunkVlanTags(Arrays.asList(50, 60), 50);

        String content = ifDef.toString();
        assertTrue(content.contains("<vlan trunk='yes'>"));
        assertFalse(content.contains("trunk='no'"));
    }

    @Test
    public void testInterfaceWithMultiQueueAndPacked() {
        LibvirtVMDef.InterfaceDef ifDef = new LibvirtVMDef.InterfaceDef();
        ifDef.defBridgeNet("targetDeviceName", null, "00:11:22:aa:bb:dd", LibvirtVMDef.InterfaceDef.NicModel.VIRTIO);
        ifDef.setMultiQueueNumber(6);

        LibvirtVMDef.setGlobalQemuVersion(5000000L);
        LibvirtVMDef.setGlobalLibvirtVersion(6400000L);

        String expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<driver queues='6'/>\n"
                        + "<link state='up'/>\n"
                        + "</interface>\n";
        assertEquals(expected, ifDef.toString());

        ifDef.setPackedVirtQueues(true);
        expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<driver queues='6' packed='on'/>\n"
                        + "<link state='up'/>\n"
                        + "</interface>\n";
        assertEquals(expected, ifDef.toString());

        ifDef.setMultiQueueNumber(null);
        expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<driver packed='on'/>\n"
                        + "<link state='up'/>\n"
                        + "</interface>\n";
        assertEquals(expected, ifDef.toString());

        LibvirtVMDef.setGlobalLibvirtVersion(300000L);
        expected =
                "<interface type='" + LibvirtVMDef.InterfaceDef.GuestNetType.BRIDGE + "'>\n"
                        + "<source bridge='targetDeviceName'/>\n"
                        + "<mac address='00:11:22:aa:bb:dd'/>\n"
                        + "<model type='virtio'/>\n"
                        + "<link state='up'/>\n"
                        + "</interface>\n";
        assertEquals(expected, ifDef.toString());
        }

    @Test
    public void testCpuModeDef() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setMode("custom");
        cpuModeDef.setModel("Nehalem");

        String expected1 = "<cpu mode='custom' match='exact'><model fallback='allow'>Nehalem</model></cpu>";

        assertEquals(expected1, cpuModeDef.toString());

        cpuModeDef.setMode("host-model");
        String expected2 = "<cpu mode='host-model'><model fallback='allow'></model></cpu>";

        assertEquals(expected2, cpuModeDef.toString());

        cpuModeDef.setMode("host-passthrough");
        String expected3 = "<cpu mode='host-passthrough'></cpu>";
        assertEquals(expected3, cpuModeDef.toString());

    }

    @Test
    public void testCpuModeDefWritesNumaCellsAfterTheTopology() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setMode("host-passthrough");
        cpuModeDef.setTopology(8, 1, 2);
        cpuModeDef.addNumaCell(0, "0-7", 33554432L);
        cpuModeDef.addNumaCell(1, "8-15", 33554432L);

        String expected = "<cpu mode='host-passthrough'><topology sockets='2' cores='8' threads='1' />"
                + "<numa><cell id='0' cpus='0-7' memory='33554432' unit='KiB'/><cell id='1' cpus='8-15' memory='33554432' unit='KiB'/></numa></cpu>";

        assertEquals(expected, cpuModeDef.toString());
        assertEquals(2, cpuModeDef.getNumaCellCount());
    }

    @Test
    public void testCpuModeDefWithoutNumaCellsWritesNoNumaElement() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setMode("host-model");

        assertFalse(cpuModeDef.toString().contains("<numa>"));
    }

    @Test
    public void testCpuTuneDefWritesVcpuPinsInVcpuOrder() {
        LibvirtVMDef.CpuTuneDef cpuTuneDef = new LibvirtVMDef.CpuTuneDef();
        cpuTuneDef.setShares(2000);
        cpuTuneDef.addVcpuPin(1, "10-19,30-39");
        cpuTuneDef.addVcpuPin(0, "0-9,20-29");

        String expected = "<cputune>\n<vcpupin vcpu='0' cpuset='0-9,20-29'/>\n<vcpupin vcpu='1' cpuset='10-19,30-39'/>\n<shares>2000</shares>\n</cputune>\n";

        assertEquals(expected, cpuTuneDef.toString());
    }

    @Test
    public void testNumaTuneDefBindsEachCellToItsHostNode() {
        LibvirtVMDef.NumaTuneDef numaTuneDef = new LibvirtVMDef.NumaTuneDef("strict");
        numaTuneDef.addMemNode(1, 3);
        numaTuneDef.addMemNode(0, 2);

        String expected = "<numatune>\n<memory mode='strict' nodeset='2,3'/>\n<memnode cellid='0' mode='strict' nodeset='2'/>\n"
                + "<memnode cellid='1' mode='strict' nodeset='3'/>\n</numatune>\n";

        assertEquals(expected, numaTuneDef.toString());
        assertEquals("", new LibvirtVMDef.NumaTuneDef("strict").toString());
    }

    @Test
    public void testGuestResourceDefWritesItsNumaCellOnlyWhenAsked() {
        LibvirtVMDef.GuestResourceDef guestResourceDef = new LibvirtVMDef.GuestResourceDef();
        guestResourceDef.setCurrentMem(1048576L);
        guestResourceDef.setMaxMemory(2097152L);
        guestResourceDef.setVcpuNum(2);
        guestResourceDef.setMaxVcpuNum(4);

        assertTrue(guestResourceDef.isMemoryHotPluggable());
        String withCell = guestResourceDef.toString();
        assertTrue(withCell.contains("<maxMemory slots='16' unit='KiB'>2097152</maxMemory>"));
        assertTrue(withCell.contains("<cpu> <numa> <cell id='0' cpus='0-3' memory='1048576' unit='KiB'/> </numa> </cpu>"));

        guestResourceDef.setWriteNumaCell(false);
        String withoutCell = guestResourceDef.toString();
        assertTrue(withoutCell.contains("<maxMemory slots='16' unit='KiB'>2097152</maxMemory>"));
        assertFalse(withoutCell.contains("<cpu>"));

        guestResourceDef.setMaxMemory(1048576L);
        assertFalse(guestResourceDef.isMemoryHotPluggable());
        assertFalse(guestResourceDef.toString().contains("<maxMemory"));
    }

    @Test
    public void testCpuModeDefIgnoresInvalidModelName() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setMode("custom");
        cpuModeDef.setModel("Nehalem</model></cpu><devices><disk type='file'/></devices><cpu><model>x");

        assertEquals("<cpu></cpu>", cpuModeDef.toString());
        assertTrue(LibvirtVMDef.CpuModeDef.isValidModelName("EPYC-Rome-v2"));
        assertTrue(LibvirtVMDef.CpuModeDef.isValidModelName("x86-64-v2"));
        assertTrue(LibvirtVMDef.CpuModeDef.isValidModelName("Skylake-Client-noTSX-IBRS"));
        assertFalse(LibvirtVMDef.CpuModeDef.isValidModelName(""));
        assertFalse(LibvirtVMDef.CpuModeDef.isValidModelName("-Nehalem"));
        assertFalse(LibvirtVMDef.CpuModeDef.isValidModelName("Nehalem Broadwell"));
        assertFalse(LibvirtVMDef.CpuModeDef.isValidModelName("Nehalem<"));
    }

    @Test
    public void testVideoDefOnlyEmitsKnownModels() {
        assertEquals(LibvirtVMDef.VideoDef.VideoModel.VIRTIO, LibvirtVMDef.VideoDef.VideoModel.fromString("VirtIO"));
        assertEquals(LibvirtVMDef.VideoDef.VideoModel.QXL, LibvirtVMDef.VideoDef.VideoModel.fromString(" qxl "));
        assertNull(LibvirtVMDef.VideoDef.VideoModel.fromString(null));
        assertNull(LibvirtVMDef.VideoDef.VideoModel.fromString(""));
        assertNull(LibvirtVMDef.VideoDef.VideoModel.fromString("virtio'/></video><disk type='file'/><video><model type='virtio"));

        assertEquals("", new LibvirtVMDef.VideoDef(null, 65536).toString());
        assertEquals("<video>\n<model type='virtio' vram='65536'/>\n</video>\n",
                new LibvirtVMDef.VideoDef(LibvirtVMDef.VideoDef.VideoModel.VIRTIO, 65536).toString());
        assertEquals("<video>\n<model type='vga'/>\n</video>\n",
                new LibvirtVMDef.VideoDef(LibvirtVMDef.VideoDef.VideoModel.VGA, 0).toString());
    }

    @Test
    public void testCpuModeDefCpuFeatures() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setMode("custom");
        cpuModeDef.setModel("Nehalem");

        String expected_start = "<cpu mode='custom' match='exact'><model fallback='allow'>Nehalem</model>";
        String expected_end = "</cpu>";

        List<String> features1 = Arrays.asList("feature1", "feature2");
        cpuModeDef.setFeatures(features1);
        String expected1 = "<feature policy='require' name='feature1'/><feature policy='require' name='feature2'/>";
        assertEquals(expected_start + expected1 + expected_end, cpuModeDef.toString());

        List<String> features2 = Arrays.asList("-feature1", "-feature2");
        cpuModeDef.setFeatures(features2);
        String expected2 = "<feature policy='disable' name='feature1'/><feature policy='disable' name='feature2'/>";
        assertEquals(expected_start + expected2 + expected_end, cpuModeDef.toString());

        List<String> features3 = Arrays.asList("-feature1", "feature2");
        cpuModeDef.setFeatures(features3);
        String expected3 = "<feature policy='disable' name='feature1'/><feature policy='require' name='feature2'/>";
        assertEquals(expected_start + expected3 + expected_end, cpuModeDef.toString());
    }

    @Test
    public void testDiskDef() {
        String filePath = "/var/lib/libvirt/images/disk.qcow2";
        String diskLabel = "vda";

        DiskDef disk = new DiskDef();
        DiskDef.DiskBus bus = DiskDef.DiskBus.VIRTIO;
        DiskDef.DiskFmtType type = DiskDef.DiskFmtType.QCOW2;
        DiskDef.DiskCacheMode cacheMode = DiskDef.DiskCacheMode.WRITEBACK;

        disk.defFileBasedDisk(filePath, diskLabel, bus, type);
        disk.setCacheMode(cacheMode);

        assertEquals(filePath, disk.getDiskPath());
        assertEquals(diskLabel, disk.getDiskLabel());
        assertEquals(bus, disk.getBusType());
        assertEquals(DiskDef.DeviceType.DISK, disk.getDeviceType());

        String xmlDef = disk.toString();
        String expectedXml = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='" + cacheMode.toString() + "' />\n" +
                             "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n</disk>\n";

        assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void testDiskDefWithErrorPolicy() {
        String filePath = "/var/lib/libvirt/images/disk.qcow2";
        String diskLabel = "vda";

        DiskDef disk = new DiskDef();
        DiskDef.DiskBus bus = DiskDef.DiskBus.VIRTIO;
        DiskDef.DiskFmtType type = DiskDef.DiskFmtType.QCOW2;
        DiskDef.DiskCacheMode cacheMode = DiskDef.DiskCacheMode.WRITEBACK;
        DiskOffering.DiskErrorPolicy errorPolicy = DiskOffering.DiskErrorPolicy.STOP;

        disk.defFileBasedDisk(filePath, diskLabel, bus, type);
        disk.setCacheMode(cacheMode);
        disk.setErrorPolicy(errorPolicy);

        assertEquals(filePath, disk.getDiskPath());
        assertEquals(diskLabel, disk.getDiskLabel());
        assertEquals(bus, disk.getBusType());
        assertEquals(DiskDef.DeviceType.DISK, disk.getDeviceType());
        assertEquals(errorPolicy, disk.getErrorPolicy());

        String xmlDef = disk.toString();
        String expectedXml = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='" + cacheMode.toString() + "' error_policy='" + errorPolicy.toString() + "' />\n" +
                             "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n</disk>\n";

        assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void testDiskDefWithoutErrorPolicy() {
        String filePath = "/var/lib/libvirt/images/disk.qcow2";
        String diskLabel = "vda";

        DiskDef disk = new DiskDef();
        DiskDef.DiskBus bus = DiskDef.DiskBus.VIRTIO;
        DiskDef.DiskFmtType type = DiskDef.DiskFmtType.QCOW2;

        disk.defFileBasedDisk(filePath, diskLabel, bus, type);

        assertNull(disk.getErrorPolicy());

        String xmlDef = disk.toString();
        assertFalse(xmlDef.contains("error_policy"));
    }

    @Test
    public void testDiskDefWithEncryption() {
        String passphraseUuid = UUID.randomUUID().toString();
        DiskDef disk = new DiskDef();
        DiskDef.LibvirtDiskEncryptDetails encryptDetails = new DiskDef.LibvirtDiskEncryptDetails(passphraseUuid, QemuObject.EncryptFormat.LUKS);
        disk.defBlockBasedDisk("disk1", 1, DiskDef.DiskBus.VIRTIO);
        disk.setLibvirtDiskEncryptDetails(encryptDetails);
        String expectedXML = "<disk  device='disk' type='block'>\n" +
            "<driver name='qemu' type='raw' cache='none' />\n" +
            "<source dev='disk1'/>\n" +
            "<target dev='vdb' bus='virtio'/>\n" +
            "<encryption format='luks'>\n" +
            "<secret type='passphrase' uuid='" + passphraseUuid + "' />\n" +
            "</encryption>\n" +
            "</disk>\n";
        assertEquals(expectedXML, disk.toString());
    }

    @Test
    public void testDiskDefWithBlockIO() {
        String filePath = "/var/lib/libvirt/images/disk.qcow2";
        String diskLabel = "vda";

        DiskDef disk = new DiskDef();
        DiskDef.DiskBus bus = DiskDef.DiskBus.VIRTIO;
        DiskDef.DiskFmtType type = DiskDef.DiskFmtType.QCOW2;
        DiskDef.DiskCacheMode cacheMode = DiskDef.DiskCacheMode.WRITEBACK;

        disk.defFileBasedDisk(filePath, diskLabel, bus, type);
        disk.setCacheMode(cacheMode);
        disk.setLogicalBlockIOSize(DiskDef.BlockIOSize.SIZE_4K);

        assertEquals(filePath, disk.getDiskPath());
        assertEquals(diskLabel, disk.getDiskLabel());
        assertEquals(bus, disk.getBusType());
        assertEquals(DiskDef.DeviceType.DISK, disk.getDeviceType());

        String expectedXmlLogical = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='" + cacheMode.toString() + "' />\n" +
                "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n<blockio logical_block_size='4096' />\n</disk>\n";

        assertEquals(expectedXmlLogical, disk.toString());

        String expectedXmlPhysical = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='" + cacheMode.toString() + "' />\n" +
                "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n<blockio physical_block_size='4096' />\n</disk>\n";

        disk.setLogicalBlockIOSize(null);
        disk.setPhysicalBlockIOSize(DiskDef.BlockIOSize.SIZE_4K);
        assertEquals(expectedXmlPhysical, disk.toString());

        disk.setLogicalBlockIOSize(DiskDef.BlockIOSize.SIZE_512);
        String expectedXml = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='" + cacheMode.toString() + "' />\n" +
                "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n<blockio logical_block_size='512' physical_block_size='4096' />\n</disk>\n";
        assertEquals(expectedXml, disk.toString());
    }

    @Test
    public void testDiskDefWithGeometry() {
        DiskDef disk = new DiskDef();
        disk.defBlockBasedDisk("disk1", 1, DiskDef.DiskBus.VIRTIO);
        disk.setGeometry(new DiskDef.DiskGeometry(16383, 16, 63));
        String expectedXML = "<disk  device='disk' type='block'>\n" +
                "<driver name='qemu' type='raw' cache='none' />\n" +
                "<source dev='disk1'/>\n" +
                "<target dev='vdb' bus='virtio'/>\n" +
                "<geometry cyls='16383' heads='16' secs='63'/>\n" +
                "</disk>\n";
        assertEquals(expectedXML, disk.toString());
    }

    @Test
    public void testDiskDefWithMultipleHosts() {
        String path = "/mnt/primary1";
        String host = "10.11.12.13,10.11.12.14,10.11.12.15";
        int port = 3300;
        String authUsername = "admin";
        String uuid = "40b3f216-36b5-11ed-9357-9b4e21b0ed91";
        int devId = 2;

        DiskDef diskdef = new DiskDef();
        diskdef.defNetworkBasedDisk(path, host, port, authUsername,
                uuid, devId, DiskDef.DiskBus.VIRTIO, DiskDef.DiskProtocol.RBD, DiskDef.DiskFmtType.RAW);

        assertEquals(path, diskdef.getDiskPath());
        assertEquals(DiskDef.DiskType.NETWORK, diskdef.getDiskType());
        assertEquals(DiskDef.DiskFmtType.RAW, diskdef.getDiskFormatType());

        String expected = "<disk  device='disk' type='network'>\n" +
                "<driver name='qemu' type='raw' cache='none' />\n" +
                "<source  protocol='rbd' name='/mnt/primary1'>\n" +
                "<host name='10.11.12.13' port='3300'/>\n" +
                "<host name='10.11.12.14' port='3300'/>\n" +
                "<host name='10.11.12.15' port='3300'/>\n" +
                "</source>\n" +
                "<auth username='admin'>\n" +
                "<secret type='ceph' uuid='40b3f216-36b5-11ed-9357-9b4e21b0ed91'/>\n" +
                "</auth>\n" +
                "<target dev='vdc' bus='virtio'/>\n" +
                "</disk>\n";

        assertEquals(expected, diskdef.toString());
    }

    @Test
    public void testDiskDefWithMultipleHostsIpv6() {
        String path = "/mnt/primary1";
        String host = "[fc00:1234::1],[fc00:1234::2],[fc00:1234::3]";
        int port = 3300;
        String authUsername = "admin";
        String uuid = "40b3f216-36b5-11ed-9357-9b4e21b0ed91";
        int devId = 2;

        DiskDef diskdef = new DiskDef();
        diskdef.defNetworkBasedDisk(path, host, port, authUsername,
                uuid, devId, DiskDef.DiskBus.VIRTIO, DiskDef.DiskProtocol.RBD, DiskDef.DiskFmtType.RAW);

        assertEquals(path, diskdef.getDiskPath());
        assertEquals(DiskDef.DiskType.NETWORK, diskdef.getDiskType());
        assertEquals(DiskDef.DiskFmtType.RAW, diskdef.getDiskFormatType());

        String expected = "<disk  device='disk' type='network'>\n" +
                "<driver name='qemu' type='raw' cache='none' />\n" +
                "<source  protocol='rbd' name='/mnt/primary1'>\n" +
                "<host name='fc00:1234::1' port='3300'/>\n" +
                "<host name='fc00:1234::2' port='3300'/>\n" +
                "<host name='fc00:1234::3' port='3300'/>\n" +
                "</source>\n" +
                "<auth username='admin'>\n" +
                "<secret type='ceph' uuid='40b3f216-36b5-11ed-9357-9b4e21b0ed91'/>\n" +
                "</auth>\n" +
                "<target dev='vdc' bus='virtio'/>\n" +
                "</disk>\n";

        assertEquals(expected, diskdef.toString());
    }

    @Test
    public void testDiskDefWithBurst() {
        String filePath = "/var/lib/libvirt/images/disk.qcow2";
        String diskLabel = "vda";

        DiskDef disk = new DiskDef();
        DiskDef.DiskBus bus = DiskDef.DiskBus.VIRTIO;
        DiskDef.DiskFmtType type = DiskDef.DiskFmtType.QCOW2;
        disk.defFileBasedDisk(filePath, diskLabel, bus, type);


        Long iopsReadRate = 500L;
        Long iopsReadRateMax = 2000L;
        Long iopsReadRateMaxLength = 120L;
        Long iopsWriteRate = 501L;
        Long iopsWriteRateMax = 2001L;
        Long iopsWriteRateMaxLength = 121L;
        Long bytesReadRate = 1000L;
        Long bytesReadRateMax = 2500L;
        Long bytesReadRateMaxLength = 122L;
        Long bytesWriteRate = 1001L;
        Long bytesWriteRateMax = 2501L;
        Long bytesWriteRateMaxLength = 123L;


        disk.setIopsReadRate(iopsReadRate);
        disk.setIopsReadRateMax(iopsReadRateMax);
        disk.setIopsReadRateMaxLength(iopsReadRateMaxLength);
        disk.setIopsWriteRate(iopsWriteRate);
        disk.setIopsWriteRateMax(iopsWriteRateMax);
        disk.setIopsWriteRateMaxLength(iopsWriteRateMaxLength);
        disk.setBytesReadRate(bytesReadRate);
        disk.setBytesReadRateMax(bytesReadRateMax);
        disk.setBytesReadRateMaxLength(bytesReadRateMaxLength);
        disk.setBytesWriteRate(bytesWriteRate);
        disk.setBytesWriteRateMax(bytesWriteRateMax);
        disk.setBytesWriteRateMaxLength(bytesWriteRateMaxLength);

        LibvirtVMDef.setGlobalQemuVersion(2006000L);
        LibvirtVMDef.setGlobalLibvirtVersion(9008L);

        String xmlDef = disk.toString();
        String expectedXml = "<disk  device='disk' type='file'>\n<driver name='qemu' type='" + type.toString() + "' cache='none' />\n" +
                "<source file='" + filePath + "'/>\n<target dev='" + diskLabel + "' bus='" + bus.toString() + "'/>\n" +
                "<iotune>\n<read_bytes_sec>"+bytesReadRate+"</read_bytes_sec>\n<write_bytes_sec>"+bytesWriteRate+"</write_bytes_sec>\n" +
                "<read_iops_sec>"+iopsReadRate+"</read_iops_sec>\n<write_iops_sec>"+iopsWriteRate+"</write_iops_sec>\n" +
                "<read_bytes_sec_max>"+bytesReadRateMax+"</read_bytes_sec_max>\n<write_bytes_sec_max>"+bytesWriteRateMax+"</write_bytes_sec_max>\n" +
                "<read_iops_sec_max>"+iopsReadRateMax+"</read_iops_sec_max>\n<write_iops_sec_max>"+iopsWriteRateMax+"</write_iops_sec_max>\n" +
                "<read_bytes_sec_max_length>"+bytesReadRateMaxLength+"</read_bytes_sec_max_length>\n<write_bytes_sec_max_length>"+bytesWriteRateMaxLength+"</write_bytes_sec_max_length>\n" +
                "<read_iops_sec_max_length>"+iopsReadRateMaxLength+"</read_iops_sec_max_length>\n<write_iops_sec_max_length>"+iopsWriteRateMaxLength+"</write_iops_sec_max_length>\n</iotune>\n</disk>\n";

                assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void memBalloonDefTestNone() {
        String expectedXml = "<memballoon model='none'>\n</memballoon>";
        MemBalloonDef memBalloonDef = new MemBalloonDef();
        memBalloonDef.defNoneMemBalloon();

        String xmlDef = memBalloonDef.toString();

        assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void memBalloonDefTestVirtio() {
        LibvirtVMDef.setGlobalQemuVersion(5001000L);
        LibvirtVMDef.setGlobalLibvirtVersion(6009000L);
        String expectedXml = "<memballoon model='virtio' autodeflate='on' freePageReporting='on'>\n<stats period='60'/>\n</memballoon>";
        MemBalloonDef memBalloonDef = new MemBalloonDef();
        memBalloonDef.defVirtioMemBalloon("60");

        String xmlDef = memBalloonDef.toString();

        assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void memBalloonDefTestVirtioOld() {
        LibvirtVMDef.setGlobalQemuVersion(2006000L);
        LibvirtVMDef.setGlobalLibvirtVersion(9008L);
        String expectedXml = "<memballoon model='virtio'>\n<stats period='60'/>\n</memballoon>";
        MemBalloonDef memBalloonDef = new MemBalloonDef();
        memBalloonDef.defVirtioMemBalloon("60");

        String xmlDef = memBalloonDef.toString();

        assertEquals(expectedXml, xmlDef);
    }

    @Test
    public void testHypervEnlightDef() {
        LibvirtVMDef.FeaturesDef featuresDef = new LibvirtVMDef.FeaturesDef();
        LibvirtVMDef.HyperVEnlightenmentFeatureDef hyperVEnlightenmentFeatureDef = new LibvirtVMDef.HyperVEnlightenmentFeatureDef();
        hyperVEnlightenmentFeatureDef.setFeature("relaxed", true);
        hyperVEnlightenmentFeatureDef.setFeature("vapic", true);
        hyperVEnlightenmentFeatureDef.setFeature("spinlocks", true);
        hyperVEnlightenmentFeatureDef.setRetries(8096);
        featuresDef.addHyperVFeature(hyperVEnlightenmentFeatureDef);
        String defs = featuresDef.toString();
        assertTrue(defs.contains("relaxed"));
        assertTrue(defs.contains("vapic"));
        assertTrue(defs.contains("spinlocks"));

        featuresDef = new LibvirtVMDef.FeaturesDef();
        featuresDef.addFeatures("pae");
        defs = featuresDef.toString();
        assertFalse(defs.contains("relaxed"));
        assertFalse(defs.contains("vapic"));
        assertFalse(defs.contains("spinlocks"));
        assertTrue("Windows PV".contains("Windows PV"));

    }

    @Test
    public void testRngDef() {
        LibvirtVMDef.RngDef.RngBackendModel backendModel = LibvirtVMDef.RngDef.RngBackendModel.RANDOM;
        String path = "/dev/random";
        int period = 2000;
        int bytes = 2048;

        LibvirtVMDef.RngDef def = new LibvirtVMDef.RngDef(path, backendModel, bytes, period);
        assertEquals(path, def.getPath());
        assertEquals(backendModel, def.getRngBackendModel());
        assertEquals(LibvirtVMDef.RngDef.RngModel.VIRTIO, def.getRngModel());
        assertEquals(bytes, def.getRngRateBytes());
        assertEquals(period, def.getRngRatePeriod());
    }

    @Test
    public void testChannelDef() {
        ChannelDef.ChannelType type = ChannelDef.ChannelType.UNIX;
        ChannelDef.ChannelState state = ChannelDef.ChannelState.CONNECTED;
        String name = "v-136-VM.org.qemu.guest_agent.0";
        File path = new File("/var/lib/libvirt/qemu/" + name);

        ChannelDef channelDef = new ChannelDef(name, type, state, path);

        assertEquals(state, channelDef.getChannelState());
        assertEquals(type, channelDef.getChannelType());
        assertEquals(name, channelDef.getName());
        assertEquals(path, channelDef.getPath());
    }

    @Test
    public void testWatchDogDef() {
        LibvirtVMDef.WatchDogDef.WatchDogModel model = LibvirtVMDef.WatchDogDef.WatchDogModel.I6300ESB;
        LibvirtVMDef.WatchDogDef.WatchDogAction action = LibvirtVMDef.WatchDogDef.WatchDogAction.RESET;

        LibvirtVMDef.WatchDogDef def = new LibvirtVMDef.WatchDogDef(action, model);
        assertEquals(model, def.getModel());
        assertEquals(action, def.getAction());
    }

    @Test
    public void testWatchDofDefNone() {
        LibvirtVMDef.WatchDogDef.WatchDogModel model = LibvirtVMDef.WatchDogDef.WatchDogModel.NONE;
        LibvirtVMDef.WatchDogDef.WatchDogAction action = LibvirtVMDef.WatchDogDef.WatchDogAction.RESET;
        LibvirtVMDef.WatchDogDef def = new LibvirtVMDef.WatchDogDef(action, model);
        String result = def.toString();
        assertNotNull(result);
        assertTrue(StringUtils.isBlank(result));
    }

    @Test
    public void testSCSIDef() {
        SCSIDef def = new SCSIDef((short)0, 0, 0, 9, 0, 4);
        String str = def.toString();
        String expected = "<controller type='scsi' index='0' model='virtio-scsi'>\n" +
                "<address type='pci' domain='0x0000' bus='0x00' slot='0x09' function='0x0'/>\n" +
                "<driver queues='4'/>\n" +
                "</controller>\n";
        assertEquals(expected, str);
    }

    @Test
    public void testTopology() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setTopology(2, 1, 4);
        assertEquals("<cpu><topology sockets='4' cores='2' threads='1' /></cpu>", cpuModeDef.toString());
    }

    @Test
    public void testTopologyNoInfo() {
        LibvirtVMDef.CpuModeDef cpuModeDef = new LibvirtVMDef.CpuModeDef();
        cpuModeDef.setTopology(-1, -1, 4);
        assertEquals("<cpu></cpu>", cpuModeDef.toString());
    }

    @Test
    public void testTpmModel() {
        LibvirtVMDef.TpmDef tpmDef = new LibvirtVMDef.TpmDef("tpm-tis", "2.0");
        assertEquals(LibvirtVMDef.TpmDef.TpmModel.TIS, tpmDef.getModel());
        assertEquals(LibvirtVMDef.TpmDef.TpmVersion.V2_0, tpmDef.getVersion());
        assertEquals("<tpm model='tpm-tis'>\n" +
                "<backend type='emulator' version='2.0'/>\n" +
                "</tpm>\n", tpmDef.toString());
    }

    private static int countOccurrences(String text, String token) {
        return StringUtils.countMatches(text, token);
    }

    @Test
    public void testDevicesDefWithoutPcieRootPortsHasNoPciControllers() {
        LibvirtVMDef.DevicesDef devicesDef = new LibvirtVMDef.DevicesDef();
        devicesDef.setEmulatorPath("/usr/libexec/qemu-kvm");
        devicesDef.addDevice(new MemBalloonDef());

        String xml = devicesDef.toString();
        assertEquals(0, devicesDef.getPcieRootPorts());
        assertFalse(xml.contains("type='pci'"));
    }

    @Test
    public void testDevicesDefPcieRootPortsAreAppendedAfterTheDevices() {
        LibvirtVMDef.DevicesDef devicesDef = new LibvirtVMDef.DevicesDef();
        devicesDef.setEmulatorPath("/usr/libexec/qemu-kvm");
        DiskDef disk = new DiskDef();
        disk.defFileBasedDisk("/var/lib/libvirt/images/disk.qcow2", 0, DiskDef.DiskBus.VIRTIO, DiskDef.DiskFmtType.QCOW2);
        devicesDef.addDevice(disk);
        devicesDef.addDevice(new MemBalloonDef());
        devicesDef.setPcieRootPorts(4);

        String xml = devicesDef.toString();
        String expectedTail = "<controller type='pci' model='pcie-root'/>\n"
                + StringUtils.repeat("<controller type='pci' model='pcie-root-port'/>\n", 4)
                + "</devices>\n";
        assertTrue(xml.endsWith(expectedTail));
        assertEquals(1, countOccurrences(xml, "model='pcie-root'"));
        assertEquals(4, countOccurrences(xml, "model='pcie-root-port'"));
        assertFalse(xml.contains("pcie-to-pci-bridge"));
        assertTrue(xml.indexOf("<disk") < xml.indexOf("model='pcie-root'"));
        assertTrue(xml.indexOf("<memballoon") < xml.indexOf("model='pcie-root'"));
    }

    @Test
    public void testDevicesDefNegativePcieRootPortsMeansNone() {
        LibvirtVMDef.DevicesDef devicesDef = new LibvirtVMDef.DevicesDef();
        devicesDef.setEmulatorPath("/usr/libexec/qemu-kvm");
        devicesDef.setPcieRootPorts(-3);

        assertEquals(0, devicesDef.getPcieRootPorts());
        assertFalse(devicesDef.toString().contains("type='pci'"));
    }

    @Test
    public void testDevicesDefAarch64AndS390xLayoutIsUnchanged() {
        for (String emulator : new String[] {"/usr/bin/qemu-system-aarch64", "/usr/bin/qemu-system-s390x"}) {
            for (int requested : new int[] {0, 8, 64}) {
                LibvirtVMDef.DevicesDef devicesDef = new LibvirtVMDef.DevicesDef();
                devicesDef.setEmulatorPath(emulator);
                devicesDef.setPcieRootPorts(requested);

                String xml = devicesDef.toString();
                String expectedTail = "<controller type='pci' model='pcie-root'/>\n"
                        + StringUtils.repeat("<controller type='pci' model='pcie-root-port'/>\n", 32)
                        + "<controller type='pci' model='pcie-to-pci-bridge'/>\n"
                        + "</devices>\n";
                assertTrue(xml.endsWith(expectedTail));
                assertEquals(1, countOccurrences(xml, "model='pcie-root'"));
                assertEquals(32, countOccurrences(xml, "model='pcie-root-port'"));
            }
        }
    }

    @Test
    public void testIsoDiskDefOnIdeBusForTheIdeCdromSlots() {
        for (int[] slot : new int[][] {{3, 'c'}, {4, 'd'}}) {
            DiskDef cdrom = new DiskDef();
            cdrom.defISODisk(null, slot[0], false, DiskDef.DiskType.FILE);

            assertEquals(DiskDef.DiskBus.IDE, cdrom.getBusType());
            assertEquals("hd" + (char) slot[1], cdrom.getDiskLabel());
        }
    }

    @Test
    public void testIsoDiskDefBeyondTheIdeCdromSlotsIsOnSataBus() {
        // e.g. the config drive ISO following the ISOs: IDE only has the hdc and hdd slots for CD-ROMs
        DiskDef cdrom = new DiskDef();
        cdrom.defISODisk("/mnt/pool/configdrive/i-2-3-VM.iso", 5, false, DiskDef.DiskType.FILE);

        assertEquals(DiskDef.DiskBus.SATA, cdrom.getBusType());
        assertEquals("sdf", cdrom.getDiskLabel());
    }
}
