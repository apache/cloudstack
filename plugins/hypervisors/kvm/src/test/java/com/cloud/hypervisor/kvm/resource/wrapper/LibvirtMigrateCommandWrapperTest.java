//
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
//
package com.cloud.hypervisor.kvm.resource.wrapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;


import org.apache.cloudstack.utils.security.ParserUtils;
import org.apache.commons.io.IOUtils;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.DomainInfo;
import org.libvirt.DomainJobInfo;
import org.libvirt.LibvirtException;
import org.libvirt.StorageVol;
import org.libvirt.TypedParameter;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import com.cloud.agent.api.MigrateAnswer;
import com.cloud.agent.api.MigrateCommand;
import com.cloud.agent.api.MigrateCommand.MigrateDiskInfo;
import com.cloud.storage.StoragePoolInformation;
import com.cloud.storage.Storage;
import com.cloud.agent.api.MigrateCommand.MigrateDiskInfo.DiskType;
import com.cloud.agent.api.MigrateCommand.MigrateDiskInfo.DriverType;
import com.cloud.agent.api.MigrateCommand.MigrateDiskInfo.Source;
import com.cloud.agent.api.VgpuTypesInfo;
import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.DpdkTO;
import com.cloud.agent.api.to.GPUDeviceTO;
import com.cloud.agent.api.to.NetworkTO;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.network.Networks;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtConnection;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.DiskDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.InterfaceDef;
import com.cloud.hypervisor.kvm.resource.VifDriver;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.script.Script;
import org.apache.cloudstack.gpu.GpuDevice;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtMigrateCommandWrapperTest {
    String fullfile =
"<domain type='kvm' id='4'>\n" +
"  <name>i-6-6-VM</name>\n" +
"  <uuid>f197b32b-8da2-4a57-bb8a-d01bacc5cd33</uuid>\n" +
"  <description>Other PV (64-bit)</description>\n" +
"  <memory unit='KiB'>262144</memory>\n" +
"  <currentMemory unit='KiB'>262144</currentMemory>\n" +
"  <vcpu placement='static'>1</vcpu>\n" +
"  <cputune>\n" +
"    <shares>100</shares>\n" +
"  </cputune>\n" +
"  <resource>\n" +
"    <partition>/machine</partition>\n" +
"  </resource>\n" +
"  <sysinfo type='smbios'>\n" +
"    <system>\n" +
"      <entry name='manufacturer'>Apache Software Foundation</entry>\n" +
"      <entry name='product'>CloudStack KVM Hypervisor</entry>\n" +
"      <entry name='uuid'>f197b32b-8da2-4a57-bb8a-d01bacc5cd33</entry>\n" +
"    </system>\n" +
"  </sysinfo>\n" +
"  <os>\n" +
"    <type arch='x86_64' machine='pc-i440fx-rhel7.0.0'>hvm</type>\n" +
"    <boot dev='cdrom'/>\n" +
"    <boot dev='hd'/>\n" +
"    <smbios mode='sysinfo'/>\n" +
"  </os>\n" +
"  <features>\n" +
"    <acpi/>\n" +
"    <apic/>\n" +
"    <pae/>\n" +
"  </features>\n" +
"  <clock offset='utc'>\n" +
"    <timer name='kvmclock'/>\n" +
"  </clock>\n" +
"  <on_poweroff>destroy</on_poweroff>\n" +
"  <on_reboot>restart</on_reboot>\n" +
"  <on_crash>destroy</on_crash>\n" +
"  <devices>\n" +
"    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
"    <disk type='file' device='disk'>\n" +
"      <driver name='qemu' type='qcow2' cache='none'/>\n" +
"      <source file='/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/4650a2f7-fce5-48e2-beaa-bcdf063194e6'/>\n" +
"      <backingStore type='file' index='1'>\n" +
"        <format type='raw'/>\n" +
"        <source file='/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/bb4d4df4-c004-11e5-94ed-5254001daa61'/>\n" +
"        <backingStore/>\n" +
"      </backingStore>\n" +
"      <target dev='vda' bus='virtio'/>\n" +
"      <iotune>\n" +
"        <write_iops_sec>500</write_iops_sec>\n" +
"        <write_iops_sec_max>5000</write_iops_sec_max>\n" +
"        <write_iops_sec_max_length>60</write_iops_sec_max_length>\n" +
"      </iotune>\n" +
"      <serial>4650a2f7fce548e2beaa</serial>\n" +
"      <alias name='virtio-disk0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
"    </disk>\n" +
"    <disk type='file' device='cdrom'>\n" +
"      <driver name='qemu' type='raw' cache='none'/>\n" +
"      <source file='/mnt/ec8dfdd8-f341-3b0a-988f-cfbc93e46fc4/251-2-2b2071a4-21c7-340e-a861-1bd30fb5cbed.iso'/>\n" +
"      <backingStore/>\n" +
"      <target dev='hdc' bus='ide'/>\n" +
"      <readonly/>\n" +
"      <alias name='ide0-1-0'/>\n" +
"      <address type='drive' controller='0' bus='1' target='0' unit='0'/>\n" +
"    </disk>\n" +
"    <controller type='usb' index='0'>\n" +
"      <alias name='usb'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x2'/>\n" +
"    </controller>\n" +
"    <controller type='pci' index='0' model='pci-root'>\n" +
"      <alias name='pci.0'/>\n" +
"    </controller>\n" +
"    <controller type='ide' index='0'>\n" +
"      <alias name='ide'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x1'/>\n" +
"    </controller>\n" +
"    <interface type='bridge'>\n" +
"      <mac address='06:fe:b4:00:00:06'/>\n" +
"      <source bridge='breth0-50'/>\n" +
"      <bandwidth>\n" +
"        <inbound average='25600' peak='25600'/>\n" +
"        <outbound average='25600' peak='25600'/>\n" +
"      </bandwidth>\n" +
"      <target dev='vnet4'/>\n" +
"      <model type='virtio'/>\n" +
"      <alias name='net0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x03' function='0x0'/>\n" +
"    </interface>\n" +
"    <serial type='pty'>\n" +
"      <source path='/dev/pts/2'/>\n" +
"      <target port='0'/>\n" +
"      <alias name='serial0'/>\n" +
"    </serial>\n" +
"    <console type='pty' tty='/dev/pts/2'>\n" +
"      <source path='/dev/pts/2'/>\n" +
"      <target type='serial' port='0'/>\n" +
"      <alias name='serial0'/>\n" +
"    </console>\n" +
"    <input type='tablet' bus='usb'>\n" +
"      <alias name='input0'/>\n" +
"    </input>\n" +
"    <input type='mouse' bus='ps2'/>\n" +
"    <input type='keyboard' bus='ps2'/>\n" +
"    <graphics type='vnc' port='5902' autoport='yes' listen='192.168.22.22'>\n" +
"      <listen type='address' address='192.168.22.22'/>\n" +
"    </graphics>\n" +
"    <video>\n" +
"      <model type='cirrus' vram='16384' heads='1'/>\n" +
"      <alias name='video0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0'/>\n" +
"    </video>\n" +
"    <memballoon model='none'>\n" +
"      <alias name='balloon0'/>\n" +
"    </memballoon>\n" +
"  </devices>\n" +
"</domain>";
    String targetfile =
"<domain type='kvm' id='4'>\n" +
"  <name>i-6-6-VM</name>\n" +
"  <uuid>f197b32b-8da2-4a57-bb8a-d01bacc5cd33</uuid>\n" +
"  <description>Other PV (64-bit)</description>\n" +
"  <memory unit='KiB'>262144</memory>\n" +
"  <currentMemory unit='KiB'>262144</currentMemory>\n" +
"  <vcpu placement='static'>1</vcpu>\n" +
"  <cputune>\n" +
"    <shares>100</shares>\n" +
"  </cputune>\n" +
"  <resource>\n" +
"    <partition>/machine</partition>\n" +
"  </resource>\n" +
"  <sysinfo type='smbios'>\n" +
"    <system>\n" +
"      <entry name='manufacturer'>Apache Software Foundation</entry>\n" +
"      <entry name='product'>CloudStack KVM Hypervisor</entry>\n" +
"      <entry name='uuid'>f197b32b-8da2-4a57-bb8a-d01bacc5cd33</entry>\n" +
"    </system>\n" +
"  </sysinfo>\n" +
"  <os>\n" +
"    <type arch='x86_64' machine='pc-i440fx-rhel7.0.0'>hvm</type>\n" +
"    <boot dev='cdrom'/>\n" +
"    <boot dev='hd'/>\n" +
"    <smbios mode='sysinfo'/>\n" +
"  </os>\n" +
"  <features>\n" +
"    <acpi/>\n" +
"    <apic/>\n" +
"    <pae/>\n" +
"  </features>\n" +
"  <clock offset='utc'>\n" +
"    <timer name='kvmclock'/>\n" +
"  </clock>\n" +
"  <on_poweroff>destroy</on_poweroff>\n" +
"  <on_reboot>restart</on_reboot>\n" +
"  <on_crash>destroy</on_crash>\n" +
"  <devices>\n" +
"    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
"    <disk type='file' device='disk'>\n" +
"      <driver name='qemu' type='qcow2' cache='none'/>\n" +
"      <source file='/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/4650a2f7-fce5-48e2-beaa-bcdf063194e6'/>\n" +
"      <backingStore type='file' index='1'>\n" +
"        <format type='raw'/>\n" +
"        <source file='/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/bb4d4df4-c004-11e5-94ed-5254001daa61'/>\n" +
"        <backingStore/>\n" +
"      </backingStore>\n" +
"      <target dev='vda' bus='virtio'/>\n" +
"      <iotune>\n" +
"        <write_iops_sec>500</write_iops_sec>\n" +
"        <write_iops_sec_max>5000</write_iops_sec_max>\n" +
"        <write_iops_sec_max_length>60</write_iops_sec_max_length>\n" +
"      </iotune>\n" +
"      <serial>4650a2f7fce548e2beaa</serial>\n" +
"      <alias name='virtio-disk0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
"    </disk>\n" +
"    <disk type='file' device='cdrom'>\n" +
"      <driver name='qemu' type='raw' cache='none'/>\n" +
"      <source file='/mnt/ec8dfdd8-f341-3b0a-988f-cfbc93e46fc4/251-2-2b2071a4-21c7-340e-a861-1bd30fb5cbed.iso'/>\n" +
"      <backingStore/>\n" +
"      <target dev='hdc' bus='ide'/>\n" +
"      <readonly/>\n" +
"      <alias name='ide0-1-0'/>\n" +
"      <address type='drive' controller='0' bus='1' target='0' unit='0'/>\n" +
"    </disk>\n" +
"    <controller type='usb' index='0'>\n" +
"      <alias name='usb'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x2'/>\n" +
"    </controller>\n" +
"    <controller type='pci' index='0' model='pci-root'>\n" +
"      <alias name='pci.0'/>\n" +
"    </controller>\n" +
"    <controller type='ide' index='0'>\n" +
"      <alias name='ide'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x1'/>\n" +
"    </controller>\n" +
"    <interface type='bridge'>\n" +
"      <mac address='06:fe:b4:00:00:06'/>\n" +
"      <source bridge='breth0-50'/>\n" +
"      <bandwidth>\n" +
"        <inbound average='25600' peak='25600'/>\n" +
"        <outbound average='25600' peak='25600'/>\n" +
"      </bandwidth>\n" +
"      <target dev='vnet4'/>\n" +
"      <model type='virtio'/>\n" +
"      <alias name='net0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x03' function='0x0'/>\n" +
"    </interface>\n" +
"    <serial type='pty'>\n" +
"      <source path='/dev/pts/2'/>\n" +
"      <target port='0'/>\n" +
"      <alias name='serial0'/>\n" +
"    </serial>\n" +
"    <console type='pty' tty='/dev/pts/2'>\n" +
"      <source path='/dev/pts/2'/>\n" +
"      <target type='serial' port='0'/>\n" +
"      <alias name='serial0'/>\n" +
"    </console>\n" +
"    <input type='tablet' bus='usb'>\n" +
"      <alias name='input0'/>\n" +
"    </input>\n" +
"    <input type='mouse' bus='ps2'/>\n" +
"    <input type='keyboard' bus='ps2'/>\n" +
"    <graphics type='vnc' port='5902' autoport='yes' listen='192.168.22.21'>\n" +
"      <listen type='address' address='192.168.22.21'/>\n" +
"    </graphics>\n" +
"    <video>\n" +
"      <model type='cirrus' vram='16384' heads='1'/>\n" +
"      <alias name='video0'/>\n" +
"      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0'/>\n" +
"    </video>\n" +
"    <memballoon model='none'>\n" +
"      <alias name='balloon0'/>\n" +
"    </memballoon>\n" +
"  </devices>\n" +
"</domain>";

    private String sourceDPDKVMToMigrate =
        "<domain type='kvm' id='17'>\n" +
        "  <name>i-2-33-VM</name>\n" +
        "  <uuid>14c5c052-46cb-4301-a00a-28f6cc1dc605</uuid>\n" +
        "  <description>Other PV (64-bit)</description>\n" +
        "  <memory unit='KiB'>9437184</memory>\n" +
        "  <currentMemory unit='KiB'>9437184</currentMemory>\n" +
        "  <memoryBacking>\n" +
        "    <hugepages/>\n" +
        "  </memoryBacking>\n" +
        "  <vcpu placement='static'>2</vcpu>\n" +
        "  <cputune>\n" +
        "    <shares>4000</shares>\n" +
        "  </cputune>\n" +
        "  <resource>\n" +
        "    <partition>/machine</partition>\n" +
        "  </resource>\n" +
        "  <sysinfo type='smbios'>\n" +
        "    <system>\n" +
        "      <entry name='manufacturer'>Apache Software Foundation</entry>\n" +
        "      <entry name='product'>CloudStack KVM Hypervisor</entry>\n" +
        "      <entry name='uuid'>14c5c052-46cb-4301-a00a-28f6cc1dc605</entry>\n" +
        "    </system>\n" +
        "  </sysinfo>\n" +
        "  <os>\n" +
        "    <type arch='x86_64' machine='pc-i440fx-rhel7.5.0'>hvm</type>\n" +
        "    <boot dev='cdrom'/>\n" +
        "    <boot dev='hd'/>\n" +
        "    <smbios mode='sysinfo'/>\n" +
        "  </os>\n" +
        "  <features>\n" +
        "    <acpi/>\n" +
        "    <apic/>\n" +
        "    <pae/>\n" +
        "  </features>\n" +
        "  <cpu mode='host-passthrough' check='none'>\n" +
        "    <numa>\n" +
        "      <cell id='0' cpus='0' memory='9437184' unit='KiB' memAccess='shared'/>\n" +
        "    </numa>\n" +
        "  </cpu>\n" +
        "  <clock offset='utc'>\n" +
        "    <timer name='kvmclock'/>\n" +
        "  </clock>\n" +
        "  <on_poweroff>destroy</on_poweroff>\n" +
        "  <on_reboot>restart</on_reboot>\n" +
        "  <on_crash>destroy</on_crash>\n" +
        "  <devices>\n" +
        "    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
        "    <disk type='network' device='disk'>\n" +
        "      <driver name='qemu' type='raw' cache='none'/>\n" +
        "      <auth username='cloudstack'>\n" +
        "        <secret type='ceph' uuid='66afbc07-6fdb-385a-ae25-a9acfbc3684d'/>\n" +
        "      </auth>\n" +
        "      <source protocol='rbd' name='cloudstack/afb1d2e4-01fe-4694-940b-fcf052afa279'>\n" +
        "        <host name='VLAB01-CEPH-MON.ceph.local' port='6789'/>\n" +
        "      </source>\n" +
        "      <target dev='vda' bus='virtio'/>\n" +
        "      <serial>afb1d2e401fe4694940b</serial>\n" +
        "      <alias name='virtio-disk0'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x05' function='0x0'/>\n" +
        "    </disk>\n" +
        "    <disk type='file' device='cdrom'>\n" +
        "      <target dev='hdc' bus='ide'/>\n" +
        "      <readonly/>\n" +
        "      <alias name='ide0-1-0'/>\n" +
        "      <address type='drive' controller='0' bus='1' target='0' unit='0'/>\n" +
        "    </disk>\n" +
        "    <controller type='usb' index='0' model='piix3-uhci'>\n" +
        "      <alias name='usb'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x2'/>\n" +
        "    </controller>\n" +
        "    <controller type='pci' index='0' model='pci-root'>\n" +
        "      <alias name='pci.0'/>\n" +
        "    </controller>\n" +
        "    <controller type='ide' index='0'>\n" +
        "      <alias name='ide'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x1'/>\n" +
        "    </controller>\n" +
        "    <controller type='virtio-serial' index='0'>\n" +
        "      <alias name='virtio-serial0'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
        "    </controller>\n" +
        "    <interface type='vhostuser'>\n" +
        "      <mac address='02:00:18:91:00:10'/>\n" +
        "      <source type='unix' path='/var/run/libvirt-vhost-user/csdpdk-1' mode='server'/>\n" +
        "      <target dev='csdpdk-1'/>\n" +
        "      <model type='virtio'/>\n" +
        "      <alias name='net0'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x03' function='0x0'/>\n" +
        "    </interface>\n" +
        "    <serial type='pty'>\n" +
        "      <source path='/dev/pts/0'/>\n" +
        "      <target type='isa-serial' port='0'>\n" +
        "        <model name='isa-serial'/>\n" +
        "      </target>\n" +
        "      <alias name='serial0'/>\n" +
        "    </serial>\n" +
        "    <console type='pty' tty='/dev/pts/0'>\n" +
        "      <source path='/dev/pts/0'/>\n" +
        "      <target type='serial' port='0'/>\n" +
        "      <alias name='serial0'/>\n" +
        "    </console>\n" +
        "    <channel type='unix'>\n" +
        "      <source mode='bind' path='/var/lib/libvirt/qemu/i-2-33-VM.org.qemu.guest_agent.0'/>\n" +
        "      <target type='virtio' name='org.qemu.guest_agent.0' state='disconnected'/>\n" +
        "      <alias name='channel0'/>\n" +
        "      <address type='virtio-serial' controller='0' bus='0' port='1'/>\n" +
        "    </channel>\n" +
        "    <input type='tablet' bus='usb'>\n" +
        "      <alias name='input0'/>\n" +
        "      <address type='usb' bus='0' port='1'/>\n" +
        "    </input>\n" +
        "    <input type='mouse' bus='ps2'>\n" +
        "      <alias name='input1'/>\n" +
        "    </input>\n" +
        "    <input type='keyboard' bus='ps2'>\n" +
        "      <alias name='input2'/>\n" +
        "    </input>\n" +
        "    <graphics type='vnc' port='5900' autoport='yes' listen='198.19.254.10'>\n" +
        "      <listen type='address' address='198.19.254.10'/>\n" +
        "    </graphics>\n" +
        "    <video>\n" +
        "      <model type='cirrus' vram='16384' heads='1' primary='yes'/>\n" +
        "      <alias name='video0'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0'/>\n" +
        "    </video>\n" +
        "    <watchdog model='i6300esb' action='none'>\n" +
        "      <alias name='watchdog0'/>\n" +
        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x06' function='0x0'/>\n" +
        "    </watchdog>\n" +
        "    <memballoon model='none'>\n" +
        "      <alias name='balloon0'/>\n" +
        "    </memballoon>\n" +
        "  </devices>\n" +
        "  <seclabel type='dynamic' model='dac' relabel='yes'>\n" +
        "    <label>+0:+0</label>\n" +
        "    <imagelabel>+0:+0</imagelabel>\n" +
        "  </seclabel>\n" +
        "</domain>";

    @Mock
    MigrateCommand migrateCommandMock;

    @Mock
    LibvirtComputingResource libvirtComputingResourceMock;

    @Mock
    VirtualMachineTO virtualMachineTOMock;

    @Spy
    LibvirtMigrateCommandWrapper libvirtMigrateCmdWrapper = new LibvirtMigrateCommandWrapper();

    final String memInfo = "MemTotal:        5830236 kB\n" +
            "MemFree:          156752 kB\n" +
            "Buffers:          326836 kB\n" +
            "Cached:          2606764 kB\n" +
            "SwapCached:            0 kB\n" +
            "Active:          4260808 kB\n" +
            "Inactive:         949392 kB\n";


    private static final String sourcePoolUuid = "07eb495b-5590-3877-9fb7-23c6e9a40d40";
    private static final String destPoolUuid = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String disk1SourceFilename = "981ab1dc-40f4-41b5-b387-6539aeddbf47";
    private static final String disk2SourceFilename = "bf8621b3-027c-497d-963b-06319650f048";
    private static final String sourceMultidiskDomainXml =
            "<domain type='kvm' id='6'>\n" +
            "  <name>i-2-3-VM</name>\n" +
            "  <uuid>91860126-7dda-4876-ac1e-48d06cd4b2eb</uuid>\n" +
            "  <description>Apple Mac OS X 10.6 (32-bit)</description>\n" +
            "  <memory unit='KiB'>524288</memory>\n" +
            "  <currentMemory unit='KiB'>524288</currentMemory>\n" +
            "  <vcpu placement='static'>1</vcpu>\n" +
            "  <cputune>\n" +
            "    <shares>250</shares>\n" +
            "  </cputune>\n" +
            "  <sysinfo type='smbios'>\n" +
            "    <system>\n" +
            "      <entry name='manufacturer'>Apache Software Foundation</entry>\n" +
            "      <entry name='product'>CloudStack KVM Hypervisor</entry>\n" +
            "      <entry name='uuid'>91860126-7dda-4876-ac1e-48d06cd4b2eb</entry>\n" +
            "    </system>\n" +
            "  </sysinfo>\n" +
            "  <os>\n" +
            "    <type arch='x86_64' machine='rhel6.6.0'>hvm</type>\n" +
            "    <boot dev='cdrom'/>\n" +
            "    <boot dev='hd'/>\n" +
            "    <smbios mode='sysinfo'/>\n" +
            "  </os>\n" +
            "  <features>\n" +
            "    <acpi/>\n" +
            "    <apic/>\n" +
            "    <pae/>\n" +
            "  </features>\n" +
            "  <cpu>\n" +
            "  </cpu>\n" +
            "  <clock offset='utc'/>\n" +
            "  <on_poweroff>destroy</on_poweroff>\n" +
            "  <on_reboot>restart</on_reboot>\n" +
            "  <on_crash>destroy</on_crash>\n" +
            "  <devices>\n" +
            "    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/981ab1dc-40f4-41b5-b387-6539aeddbf47'/>\n" +
            "      <target dev='hda' bus='ide'/>\n" +
            "      <serial>e8141f63b5364a7f8cbb</serial>\n" +
            "      <alias name='ide0-0-0'/>\n" +
            "      <address type='drive' controller='0' bus='0' target='0' unit='0'/>\n" +
            "    </disk>\n" +
            "    <disk type='file' device='cdrom'>\n" +
            "      <driver name='qemu' type='raw' cache='none'/>\n" +
            "      <target dev='hdc' bus='ide'/>\n" +
            "      <readonly/>\n" +
            "      <alias name='ide0-1-0'/>\n" +
            "      <address type='drive' controller='0' bus='1' target='0' unit='0'/>\n" +
            "    </disk>\n" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048'/>\n" +
            "      <target dev='vdb' bus='virtio'/>\n" +
            "      <serial>bf8621b3027c497d963b</serial>\n" +
            "      <alias name='virtio-disk1'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
            "    </disk>\n" +
            "    <controller type='usb' index='0'>\n" +
            "      <alias name='usb0'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x2'/>\n" +
            "    </controller>\n" +
            "    <controller type='ide' index='0'>\n" +
            "      <alias name='ide0'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x1'/>\n" +
            "    </controller>\n" +
            "    <interface type='bridge'>\n" +
            "      <mac address='02:00:4c:5f:00:01'/>\n" +
            "      <source bridge='breth1-511'/>\n" +
            "      <target dev='vnet6'/>\n" +
            "      <model type='e1000'/>\n" +
            "      <alias name='net0'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x03' function='0x0'/>\n" +
            "    </interface>\n" +
            "    <serial type='pty'>\n" +
            "      <source path='/dev/pts/2'/>\n" +
            "      <target port='0'/>\n" +
            "      <alias name='serial0'/>\n" +
            "    </serial>\n" +
            "    <console type='pty' tty='/dev/pts/2'>\n" +
            "      <source path='/dev/pts/2'/>\n" +
            "      <target type='serial' port='0'/>\n" +
            "      <alias name='serial0'/>\n" +
            "    </console>\n" +
            "    <input type='tablet' bus='usb'>\n" +
            "      <alias name='input0'/>\n" +
            "    </input>\n" +
            "    <input type='mouse' bus='ps2'/>\n" +
            "    <graphics type='vnc' port='5902' autoport='yes' listen='10.2.2.31' passwd='LEm_y8SIs-8hXimtxnyEnA'>\n" +
            "      <listen type='address' address='10.2.2.31'/>\n" +
            "    </graphics>\n" +
            "    <video>\n" +
            "      <model type='cirrus' vram='9216' heads='1'/>\n" +
            "      <alias name='video0'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0'/>\n" +
            "    </video>\n" +
            "    <memballoon model='none'>\n" +
            "      <alias name='balloon0'/>\n" +
            "    </memballoon>\n" +
            "  </devices>\n" +
            "</domain>\n";

    private String xmlWithGpuDevices =
            "<domain type='kvm' id='3'>\n" +
            "  <name>i-2-3-VM</name>\n" +
            "  <uuid>91860126-7dda-4876-ac1e-48d06cd4b2eb</uuid>\n" +
            "  <memory unit='KiB'>524288</memory>\n" +
            "  <currentMemory unit='KiB'>524288</currentMemory>\n" +
            "  <vcpu placement='static'>1</vcpu>\n" +
            "  <devices>\n" +
            "    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/storage/disk.qcow2'/>\n" +
            "      <target dev='vda' bus='virtio'/>\n" +
            "    </disk>\n" +
            "    <hostdev mode='subsystem' type='pci' managed='yes' display='off'>\n" +
            "      <driver name='vfio'/>\n" +
            "      <source>\n" +
            "        <address domain='0x0000' bus='0x01' slot='0x00' function='0x0'/>\n" +
            "      </source>\n" +
            "    </hostdev>\n" +
            "    <hostdev mode='subsystem' type='mdev' managed='no' display='on'>\n" +
            "      <source>\n" +
            "        <address uuid='4b20d080-1b54-4048-85b3-a6a62d165c01'/>\n" +
            "      </source>\n" +
            "    </hostdev>\n" +
            "    <interface type='bridge'>\n" +
            "      <mac address='02:00:4c:5f:00:01'/>\n" +
            "      <source bridge='breth1-511'/>\n" +
            "      <target dev='vnet6'/>\n" +
            "      <model type='e1000'/>\n" +
            "    </interface>\n" +
            "  </devices>\n" +
            "</domain>";

    private String xmlWithoutGpuDevices =
            "<domain type='kvm' id='3'>\n" +
            "  <name>i-2-3-VM</name>\n" +
            "  <uuid>91860126-7dda-4876-ac1e-48d06cd4b2eb</uuid>\n" +
            "  <memory unit='KiB'>524288</memory>\n" +
            "  <currentMemory unit='KiB'>524288</currentMemory>\n" +
            "  <vcpu placement='static'>1</vcpu>\n" +
            "  <devices>\n" +
            "    <emulator>/usr/libexec/qemu-kvm</emulator>\n" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/storage/disk.qcow2'/>\n" +
            "      <target dev='vda' bus='virtio'/>\n" +
            "    </disk>\n" +
            "    <interface type='bridge'>\n" +
            "      <mac address='02:00:4c:5f:00:01'/>\n" +
            "      <source bridge='breth1-511'/>\n" +
            "      <target dev='vnet6'/>\n" +
            "      <model type='e1000'/>\n" +
            "    </interface>\n" +
            "  </devices>\n" +
            "</domain>";

    private String xmlNoDevicesSection =
            "<domain type='kvm' id='3'>\n" +
            "  <name>i-2-3-VM</name>\n" +
            "  <uuid>91860126-7dda-4876-ac1e-48d06cd4b2eb</uuid>\n" +
            "  <memory unit='KiB'>524288</memory>\n" +
            "  <currentMemory unit='KiB'>524288</currentMemory>\n" +
            "  <vcpu placement='static'>1</vcpu>\n" +
            "</domain>";

    private Map<String, MigrateDiskInfo> createMapMigrateStorage(String sourceText, String path) {
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<String, MigrateDiskInfo>();

        MigrateDiskInfo diskInfo = new MigrateDiskInfo("123456", DiskType.BLOCK, DriverType.RAW, Source.FILE, sourceText);
        mapMigrateStorage.put(path, diskInfo);
        return mapMigrateStorage;
    }

    @Test
    public void testReplaceIpForVNCInDescFile() {
        final String targetIp = "192.168.22.21";
        final String result = libvirtMigrateCmdWrapper.replaceIpForVNCInDescFileAndNormalizePassword(fullfile, targetIp, "vncSecretPwd", "");
        assertEquals("transformation does not live up to expectation:\n" + result, targetfile, result);
    }

    @Test
    public void testReplaceIpAndPasswordForVNCInDesc() {
        final String xmlDesc =
                "<domain type='kvm' id='3'>" +
                "  <devices>" +
                "    <graphics type='vnc' port='5900' autoport='yes' listen='10.10.10.1' passwd='123456789012345'>" +
                "      <listen type='address' address='10.10.10.1'/>" +
                "    </graphics>" +
                "  </devices>" +
                "</domain>";
        final String expectedXmlDesc =
                "<domain type='kvm' id='3'>" +
                "  <devices>" +
                "    <graphics type='vnc' port='5900' autoport='yes' listen='10.10.10.10' passwd='12345678'>" +
                "      <listen type='address' address='10.10.10.10'/>" +
                "    </graphics>" +
                "  </devices>" +
                "</domain>";
        final String targetIp = "10.10.10.10";
        final String password = "12345678";
        final String result = libvirtMigrateCmdWrapper.replaceIpForVNCInDescFileAndNormalizePassword(xmlDesc, targetIp, password, "");
        assertEquals("transformation does not live up to expectation:\n" + result, expectedXmlDesc, result);
    }

    @Test
    public void testReplaceFqdnAndPasswordForVNCInDesc() {
        final String xmlDesc =
                "<domain type='kvm' id='3'>" +
                "  <devices>" +
                "    <graphics type='vnc' port='5900' autoport='yes' listen='localhost.local' passwd='123456789012345'>" +
                "      <listen type='address' address='localhost.local'/>" +
                "    </graphics>" +
                "  </devices>" +
                "</domain>";
        final String expectedXmlDesc =
                "<domain type='kvm' id='3'>" +
                "  <devices>" +
                "    <graphics type='vnc' port='5900' autoport='yes' listen='localhost.localdomain' passwd='12345678'>" +
                "      <listen type='address' address='localhost.localdomain'/>" +
                "    </graphics>" +
                "  </devices>" +
                "</domain>";
        final String targetIp = "localhost.localdomain";
        final String password = "12345678";
        final String result = libvirtMigrateCmdWrapper.replaceIpForVNCInDescFileAndNormalizePassword(xmlDesc, targetIp, password, "");
        assertEquals("transformation does not live up to expectation:\n" + result, expectedXmlDesc, result);
    }

    @Test
    public void testMigrationUri() {
        final String ip = "10.1.1.1";
        LibvirtComputingResource lcr = new LibvirtComputingResource();
        if (lcr.isHostSecured()) {
            assertEquals(libvirtMigrateCmdWrapper.createMigrationURI(ip, lcr), String.format("qemu+tls://%s/system", ip));
        } else {
            assertEquals(libvirtMigrateCmdWrapper.createMigrationURI(ip, lcr), String.format("qemu+tcp://%s/system", ip));
        }
    }

    @Test(expected = CloudRuntimeException.class)
    public void testMigrationUriException() {
        libvirtMigrateCmdWrapper.createMigrationURI(null, new LibvirtComputingResource());
    }

    @Test
    public void deleteLocalVolumeTest() throws Exception {
        StorageVol storageVolLookupByPath = Mockito.mock(StorageVol.class);
        try (MockedStatic<LibvirtConnection> libvirtConnectionMockedStatic = Mockito.mockStatic(LibvirtConnection.class)) {
            Connect conn = Mockito.mock(Connect.class);

            Mockito.when(LibvirtConnection.getConnection()).thenReturn(conn);

            Mockito.when(conn.storageVolLookupByPath("localPath")).thenReturn(storageVolLookupByPath);

            libvirtMigrateCmdWrapper.deleteLocalVolume("localPath");

            libvirtConnectionMockedStatic.verify(LibvirtConnection::getConnection, Mockito.times(1));
            InOrder inOrder = Mockito.inOrder(conn, storageVolLookupByPath);
            inOrder.verify(conn, Mockito.times(1)).storageVolLookupByPath("localPath");
            inOrder.verify(storageVolLookupByPath, Mockito.times(1)).delete(0);
        }
    }

    @Test
    public void searchDiskDefOnMigrateDiskInfoListTest() {
        configureAndVerifyTestSearchDiskDefOnMigrateDiskInfoList("f3d49ecc-870c-475a-89fa-fd0124420a9b", "/var/lib/libvirt/images/f3d49ecc-870c-475a-89fa-fd0124420a9b", false);
    }

    @Test
    public void searchDiskDefOnMigrateDiskInfoListTestExpectNull() {
        configureAndVerifyTestSearchDiskDefOnMigrateDiskInfoList("f3d49ecc-870c-475a-89fa-fd0124420a9b", "/var/lib/libvirt/images/f3d49ecc-870c-89fa-fd0124420a9b", true);
    }

    private void configureAndVerifyTestSearchDiskDefOnMigrateDiskInfoList(String serialNumber, String diskPath, boolean isExpectedDiskInfoNull) {
        MigrateDiskInfo migrateDiskInfo = new MigrateDiskInfo(serialNumber, DiskType.FILE, DriverType.QCOW2, Source.FILE, "sourceText");
        List<MigrateDiskInfo> migrateDiskInfoList = new ArrayList<>();
        migrateDiskInfoList.add(migrateDiskInfo);

        DiskDef disk = new DiskDef();
        disk.setDiskPath(diskPath);

        MigrateDiskInfo returnedMigrateDiskInfo = libvirtMigrateCmdWrapper.searchDiskDefOnMigrateDiskInfoList(migrateDiskInfoList, disk);

        if (isExpectedDiskInfoNull)
            Assert.assertNull(returnedMigrateDiskInfo);
        else
            Assert.assertEquals(migrateDiskInfo, returnedMigrateDiskInfo);
    }

    @Test
    public void deleteOrDisconnectDisksOnSourcePoolTest() {
        LibvirtMigrateCommandWrapper spyLibvirtMigrateCmdWrapper = libvirtMigrateCmdWrapper;
        Mockito.doNothing().when(spyLibvirtMigrateCmdWrapper).deleteLocalVolume("volPath");

        List<MigrateDiskInfo> migrateDiskInfoList = new ArrayList<>();
        MigrateDiskInfo migrateDiskInfo0 = createMigrateDiskInfo(true);
        MigrateDiskInfo migrateDiskInfo2 = createMigrateDiskInfo(false);

        List<DiskDef> disks = new ArrayList<>();
        DiskDef diskDef0 = new DiskDef();
        DiskDef diskDef1 = new DiskDef();
        DiskDef diskDef2 = new DiskDef();

        diskDef0.setDiskPath("volPath");
        disks.add(diskDef0);
        disks.add(diskDef1);
        disks.add(diskDef2);

        LibvirtComputingResource libvirtComputingResource = Mockito.spy(new LibvirtComputingResource());
        Mockito.doReturn(true).when(libvirtComputingResource).cleanupDisk(diskDef1);

        Mockito.doReturn(migrateDiskInfo0).when(spyLibvirtMigrateCmdWrapper).searchDiskDefOnMigrateDiskInfoList(migrateDiskInfoList, diskDef0);
        Mockito.doReturn(null).when(spyLibvirtMigrateCmdWrapper).searchDiskDefOnMigrateDiskInfoList(migrateDiskInfoList, diskDef1);
        Mockito.doReturn(migrateDiskInfo2).when(spyLibvirtMigrateCmdWrapper).searchDiskDefOnMigrateDiskInfoList(migrateDiskInfoList, diskDef2);

        spyLibvirtMigrateCmdWrapper.deleteOrDisconnectDisksOnSourcePool(libvirtComputingResource, migrateDiskInfoList, disks);

        InOrder inOrder = Mockito.inOrder(spyLibvirtMigrateCmdWrapper, libvirtComputingResource);
        inOrderVerifyDeleteOrDisconnect(inOrder, spyLibvirtMigrateCmdWrapper, libvirtComputingResource, migrateDiskInfoList, diskDef0, 1, 0);
        inOrderVerifyDeleteOrDisconnect(inOrder, spyLibvirtMigrateCmdWrapper, libvirtComputingResource, migrateDiskInfoList, diskDef1, 0, 1);
        inOrderVerifyDeleteOrDisconnect(inOrder, spyLibvirtMigrateCmdWrapper, libvirtComputingResource, migrateDiskInfoList, diskDef2, 0, 1);
    }

    private MigrateDiskInfo createMigrateDiskInfo(boolean isSourceDiskOnStorageFileSystem) {
        MigrateDiskInfo migrateDiskInfo = new MigrateDiskInfo("serialNumber", DiskType.FILE, DriverType.QCOW2, Source.FILE, "sourceText");
        migrateDiskInfo.setSourceDiskOnStorageFileSystem(isSourceDiskOnStorageFileSystem);
        return migrateDiskInfo;
    }

    private void inOrderVerifyDeleteOrDisconnect(InOrder inOrder, LibvirtMigrateCommandWrapper lw, LibvirtComputingResource virtResource, List<MigrateDiskInfo> diskInfoList,
            DiskDef disk, int timesDelete, int timesCleanup) {
        inOrder.verify(lw).searchDiskDefOnMigrateDiskInfoList(diskInfoList, disk);
        inOrder.verify(lw, Mockito.times(timesDelete)).deleteLocalVolume("volPath");
        inOrder.verify(virtResource, Mockito.times(timesCleanup)).cleanupDisk(disk);
    }

    static void assertXpath(final Document doc, final String xPathExpr,
                            final String expected) {
        try {
            Assert.assertEquals(expected, XPathFactory.newInstance().newXPath()
                    .evaluate(xPathExpr, doc));
        } catch (final XPathExpressionException e) {
            Assert.fail("Could not evaluate xpath" + xPathExpr + ":"
                    + e.getMessage());
        }
    }

    @Test
    public void testReplaceStorage() throws Exception {
        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage("sourceTest", "/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/4650a2f7-fce5-48e2-beaa-bcdf063194e6");

        final String result = libvirtMigrateCmdWrapper.replaceStorage(fullfile, mapMigrateStorage, true);

        InputStream in = IOUtils.toInputStream(result, "UTF-8");
        DocumentBuilderFactory docFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder docBuilder = docFactory.newDocumentBuilder();
        Document doc = docBuilder.parse(in);
        assertXpath(doc, "/domain/devices/disk/iotune/write_iops_sec", "500");
        assertXpath(doc, "/domain/devices/disk/@type", "block");
        assertXpath(doc, "/domain/devices/disk/driver/@type", "raw");
    }

    @Test
    public void testReplaceStorageWithSecrets() throws Exception {

        final String xmlDesc =
            "<domain type='kvm' id='3'>" +
            "  <devices>" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048'/>\n" +
            "      <target dev='vdb' bus='virtio'/>\n" +
            "      <serial>bf8621b3027c497d963b</serial>\n" +
            "      <alias name='virtio-disk1'/>\n" +
            "      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
            "      <encryption format='luks'>\n" +
            "        <secret type='passphrase' uuid='5644d664-a238-3a9b-811c-961f609d29f4'/>\n" +
            "      </encryption>\n" +
            "    </disk>\n" +
            "  </devices>" +
            "</domain>";

        final String volumeFile = "3530f749-82fd-458e-9485-a357e6e541db";
        String newDiskPath = "/mnt/2d0435e1-99e0-4f1d-94c0-bee1f6f8b99e/" + volumeFile;
        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage(newDiskPath, "/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048");
        final String result = libvirtMigrateCmdWrapper.replaceStorage(xmlDesc, mapMigrateStorage, false);
        final String expectedSecretUuid = LibvirtComputingResource.generateSecretUUIDFromString(volumeFile);

        InputStream in = IOUtils.toInputStream(result, "UTF-8");
        DocumentBuilderFactory docFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder docBuilder = docFactory.newDocumentBuilder();
        Document doc = docBuilder.parse(in);
        assertXpath(doc, "/domain/devices/disk/encryption/secret/@uuid", expectedSecretUuid);
    }

    private static final String ENCRYPTED_FILE_DISK_XML =
        "<domain type='kvm' id='3'>" +
        "  <devices>" +
        "    <disk type='file' device='disk'>\n" +
        "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
        "      <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048'/>\n" +
        "      <target dev='vdb' bus='virtio'/>\n" +
        "      <serial>bf8621b3027c497d963b</serial>\n" +
        "      <encryption format='luks'>\n" +
        "        <secret type='passphrase' uuid='5644d664-a238-3a9b-811c-961f609d29f4'/>\n" +
        "      </encryption>\n" +
        "    </disk>\n" +
        "  </devices>" +
        "</domain>";

    @Test
    public void testReplaceStorageSetsTheLibrbdEncryptionEngineWhenMigratingOntoRbd() throws Exception {
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<>();
        mapMigrateStorage.put("bf8621b3-027c-497d-963b-06319650f048", rbdDestination("destpool/destimage", "bf8621b3-027c-497d-963b-06319650f048"));

        Document doc = parseXml(libvirtMigrateCmdWrapper.replaceStorage(ENCRYPTED_FILE_DISK_XML, mapMigrateStorage, false));

        assertXpath(doc, "/domain/devices/disk/encryption/@format", "luks2");
        assertXpath(doc, "/domain/devices/disk/encryption/@engine", "librbd");
    }

    @Test
    public void testReplaceStorageKeepsTheGenericLuksEncryptionWhenNotMigratingOntoRbd() throws Exception {
        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage("3530f749-82fd-458e-9485-a357e6e541db",
                "/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048");

        Document doc = parseXml(libvirtMigrateCmdWrapper.replaceStorage(ENCRYPTED_FILE_DISK_XML, mapMigrateStorage, false));

        assertXpath(doc, "/domain/devices/disk/encryption/@format", "luks");
        assertXpath(doc, "/domain/devices/disk/encryption/@engine", "");
    }

    private Document parseXml(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(IOUtils.toInputStream(xml, "UTF-8"));
    }

    private MigrateDiskInfo rbdDestination(String path, String srcPath) {
        MigrateDiskInfo info = new MigrateDiskInfo("serial", DiskType.NETWORK, DriverType.RAW, Source.NETWORK, path);
        info.setDestPoolInformation(new StoragePoolInformation("pool-uuid", "10.0.0.1,10.0.0.2", 6789, "destpool", "cephuser", Storage.StoragePoolType.RBD, null, true));
        info.setSourcePoolType(Storage.StoragePoolType.RBD);
        info.setDestPoolType(Storage.StoragePoolType.RBD);
        return info;
    }

    @Test
    public void testReplaceStorageRbdToRbd() throws Exception {
        final String xmlDesc =
            "<domain type='kvm' id='3'><devices>" +
            "    <disk type='network' device='disk'>\n" +
            "      <driver name='qemu' type='raw' cache='none'/>\n" +
            "      <auth username='olduser'><secret type='ceph' uuid='old-uuid'/></auth>\n" +
            "      <source protocol='rbd' name='srcpool/srcimage'><host name='192.168.0.1' port='6789'/></source>\n" +
            "      <target dev='vda' bus='virtio'/>\n" +
            "    </disk>\n" +
            "</devices></domain>";
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<>();
        mapMigrateStorage.put("srcimage", rbdDestination("destpool/destimage", "srcimage"));

        Document doc = parseXml(libvirtMigrateCmdWrapper.replaceStorage(xmlDesc, mapMigrateStorage, false));

        assertXpath(doc, "/domain/devices/disk/@type", "network");
        assertXpath(doc, "/domain/devices/disk/driver/@type", "raw");
        assertXpath(doc, "/domain/devices/disk/source/@protocol", "rbd");
        assertXpath(doc, "/domain/devices/disk/source/@name", "destpool/destimage");
        assertXpath(doc, "count(/domain/devices/disk/source/host)", "2");
        assertXpath(doc, "/domain/devices/disk/source/host[1]/@name", "10.0.0.1");
        assertXpath(doc, "/domain/devices/disk/source/host[2]/@port", "6789");
        assertXpath(doc, "count(/domain/devices/disk/auth)", "1");
        assertXpath(doc, "/domain/devices/disk/auth/@username", "cephuser");
        assertXpath(doc, "/domain/devices/disk/auth/secret/@uuid", "pool-uuid");
    }

    @Test
    public void testReplaceStorageFileWithBackingStoreToRbd() throws Exception {
        final String xmlDesc =
            "<domain type='kvm' id='3'><devices>" +
            "    <disk type='file' device='disk'>\n" +
            "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
            "      <source file='/mnt/pool/srcfile'/>\n" +
            "      <backingStore type='file' index='1'><format type='raw'/><source file='/mnt/pool/template'/><backingStore/></backingStore>\n" +
            "      <target dev='vda' bus='virtio'/>\n" +
            "    </disk>\n" +
            "</devices></domain>";
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<>();
        MigrateDiskInfo info = rbdDestination("destpool/destimage", "srcfile");
        info.setSourcePoolType(Storage.StoragePoolType.NetworkFilesystem);
        mapMigrateStorage.put("srcfile", info);

        Document doc = parseXml(libvirtMigrateCmdWrapper.replaceStorage(xmlDesc, mapMigrateStorage, false));

        assertXpath(doc, "/domain/devices/disk/@type", "network");
        assertXpath(doc, "/domain/devices/disk/driver/@type", "raw");
        assertXpath(doc, "/domain/devices/disk/source/@name", "destpool/destimage");
        assertXpath(doc, "count(/domain/devices/disk/source/@file)", "0");
        assertXpath(doc, "count(/domain/devices/disk/backingStore)", "0");
    }

    @Test
    public void testReplaceStorageRbdToFile() throws Exception {
        final String xmlDesc =
            "<domain type='kvm' id='3'><devices>" +
            "    <disk type='network' device='disk'>\n" +
            "      <driver name='qemu' type='raw' cache='none'/>\n" +
            "      <auth username='olduser'><secret type='ceph' uuid='old-uuid'/></auth>\n" +
            "      <source protocol='rbd' name='srcpool/srcimage'><host name='192.168.0.1' port='6789'/></source>\n" +
            "      <target dev='vda' bus='virtio'/>\n" +
            "    </disk>\n" +
            "</devices></domain>";
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<>();
        MigrateDiskInfo info = new MigrateDiskInfo("srcimage", DiskType.FILE, DriverType.QCOW2, Source.FILE, "/mnt/dest/destfile");
        info.setSourcePoolType(Storage.StoragePoolType.RBD);
        info.setDestPoolType(Storage.StoragePoolType.NetworkFilesystem);
        mapMigrateStorage.put("srcimage", info);

        Document doc = parseXml(libvirtMigrateCmdWrapper.replaceStorage(xmlDesc, mapMigrateStorage, false));

        assertXpath(doc, "/domain/devices/disk/@type", "file");
        assertXpath(doc, "/domain/devices/disk/driver/@type", "qcow2");
        assertXpath(doc, "/domain/devices/disk/source/@file", "/mnt/dest/destfile");
        assertXpath(doc, "count(/domain/devices/disk/source/host)", "0");
        assertXpath(doc, "count(/domain/devices/disk/auth)", "0");
    }

    @Test
    public void testReplaceBackingStore() throws Exception {
        Map<String, MigrateDiskInfo> mapMigrateStorage = new HashMap<String, MigrateDiskInfo>();
        final String xmlDesc =
                "<domain type='kvm' id='3'>" +
                        "  <devices>" +
                        "    <disk type='file' device='disk'>\n" +
                        "      <driver name='qemu' type='qcow2' cache='none'/>\n" +
                        "      <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048'/>\n" +
                        "      <target dev='vdb' bus='virtio'/>\n" +
                        "      <serial>bf8621b3027c497d963b</serial>\n" +
                        "      <alias name='virtio-disk1'/>\n" +
                        "      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n" +
                        "      <backingStore type='file' index='1'>\n" +
                        "        <format type='raw'/>\n" +
                        "        <source file='/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bb4d4df4-c004-11e5-94ed-5254001daa61'/>\n" +
                        "        <backingStore/>\n" +
                        "      </backingStore>\n" +
                        "      <encryption format='luks'>\n" +
                        "        <secret type='passphrase' uuid='5644d664-a238-3a9b-811c-961f609d29f4'/>\n" +
                        "      </encryption>\n" +
                        "    </disk>\n" +
                        "  </devices>" +
                        "</domain>";

        final String volumeFile = "3530f749-82fd-458e-9485-a357e6e541db";
        final String backingFile = "0bc745b6-f3d7-44a9-ad8e-68904b77e2ab";
        String newDiskPath = "/mnt/2d0435e1-99e0-4f1d-94c0-bee1f6f8b99e/" + volumeFile;
        String newBackingStorePath = "/mnt/2d0435e1-99e0-4f1d-94c0-bee1f6f8b99e/" + backingFile;
        MigrateDiskInfo diskInfo = new MigrateDiskInfo("123456", DiskType.BLOCK, DriverType.RAW, Source.FILE, newDiskPath, newBackingStorePath);
        mapMigrateStorage.put("/mnt/07eb495b-5590-3877-9fb7-23c6e9a40d40/bf8621b3-027c-497d-963b-06319650f048", diskInfo);

        final String result = libvirtMigrateCmdWrapper.replaceStorage(xmlDesc, mapMigrateStorage, false);
        InputStream in = IOUtils.toInputStream(result, "UTF-8");
        DocumentBuilderFactory docFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder docBuilder = docFactory.newDocumentBuilder();
        Document doc = docBuilder.parse(in);
        assertXpath(doc, "/domain/devices/disk/backingStore/source/@file", newBackingStorePath);
        assertXpath(doc, "/domain/devices/disk/source/@file", newDiskPath);
        assertXpath(doc, "/domain/devices/disk/serial", "bf8621b3027c497d963b");

        final String expectedSecretUuid = LibvirtComputingResource.generateSecretUUIDFromString(volumeFile);
        assertXpath(doc, "/domain/devices/disk/encryption/secret/@uuid", expectedSecretUuid);
    }

    @Test
    public void testReplaceStorageXmlDiskNotManagedStorage() throws ParserConfigurationException, TransformerException, SAXException, IOException {
        final LibvirtMigrateCommandWrapper lw = new LibvirtMigrateCommandWrapper();
        String destDisk1FileName = "XXXXXXXXXXXXXX";
        String destDisk2FileName = "YYYYYYYYYYYYYY";
        String destDisk1Path = String.format("/mnt/%s/%s", destPoolUuid, destDisk1FileName);
        MigrateCommand.MigrateDiskInfo migrateDisk1Info = new MigrateCommand.MigrateDiskInfo(disk1SourceFilename,
                MigrateCommand.MigrateDiskInfo.DiskType.FILE, MigrateCommand.MigrateDiskInfo.DriverType.QCOW2,
                MigrateCommand.MigrateDiskInfo.Source.FILE, destDisk1Path);
        String destDisk2Path = String.format("/mnt/%s/%s", destPoolUuid, destDisk2FileName);
        MigrateCommand.MigrateDiskInfo migrateDisk2Info = new MigrateCommand.MigrateDiskInfo(disk2SourceFilename,
                MigrateCommand.MigrateDiskInfo.DiskType.FILE, MigrateCommand.MigrateDiskInfo.DriverType.QCOW2,
                MigrateCommand.MigrateDiskInfo.Source.FILE, destDisk2Path);
        Map<String, MigrateCommand.MigrateDiskInfo> migrateStorage = new HashMap<>();
        migrateStorage.put(disk1SourceFilename, migrateDisk1Info);
        migrateStorage.put(disk2SourceFilename, migrateDisk2Info);
        String newXml = lw.replaceStorage(sourceMultidiskDomainXml, migrateStorage, false);
        assertTrue(newXml.contains(destDisk1Path));
        assertTrue(newXml.contains(destDisk2Path));
        assertFalse(newXml.contains("/mnt/" + sourcePoolUuid + "/" + disk1SourceFilename));
        assertFalse(newXml.contains("/mnt/" + sourcePoolUuid + "/" + disk2SourceFilename));
    }

    @Test
    public void testReplaceDPDKPorts() throws ParserConfigurationException, IOException, SAXException, TransformerException {
        final LibvirtMigrateCommandWrapper lw = new LibvirtMigrateCommandWrapper();
        Map<String, DpdkTO> dpdkPortMapping = new HashMap<>();
        DpdkTO to = new DpdkTO("/var/run/libvirt-vhost-user", "csdpdk-7", "client");
        dpdkPortMapping.put("02:00:18:91:00:10", to);
        String replaced = lw.replaceDpdkInterfaces(sourceDPDKVMToMigrate, dpdkPortMapping);
        Assert.assertTrue(replaced.contains("csdpdk-7"));
        Assert.assertFalse(replaced.contains("csdpdk-1"));
    }

    private static final String vlanNicMac = "02:00:00:00:00:01";
    private static final String vlanNicDomainXml =
            "<domain type='kvm' id='7'>\n" +
            "  <name>i-2-4-VM</name>\n" +
            "  <devices>\n" +
            "    <interface type='bridge'>\n" +
            "      <mac address='" + vlanNicMac + "'/>\n" +
            "      <source bridge='cloudbr0'/>\n" +
            "      <target dev='vnet0'/>\n" +
            "    </interface>\n" +
            "  </devices>\n" +
            "</domain>";

    private NicTO buildVlanNicTO(boolean trunk, int primaryVlan, List<Integer> associatedVlans) {
        NicTO nic = new NicTO();
        nic.setBroadcastType(Networks.BroadcastDomainType.Vlan);
        nic.setBroadcastUri(Networks.BroadcastDomainType.Vlan.toUri(primaryVlan));
        nic.setMac(vlanNicMac);
        nic.setTrunkVlan(trunk);
        if (associatedVlans != null) {
            List<NetworkTO> associated = new ArrayList<>();
            for (Integer vlan : associatedVlans) {
                NetworkTO associatedTo = new NetworkTO();
                associatedTo.setBroadcastType(Networks.BroadcastDomainType.Vlan);
                associatedTo.setBroadcastUri(Networks.BroadcastDomainType.Vlan.toUri(vlan));
                associated.add(associatedTo);
            }
            nic.setAssociatedNetworks(associated);
        }
        return nic;
    }

    @Test
    public void replaceVlanTrunkInterfacesLeavesOrdinaryVlanNicUntouchedOnNonFilteringSource()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(false, 100, null);
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(false).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();

        String result = libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);

        assertEquals(vlanNicDomainXml, result);
    }

    @Test
    public void replaceVlanTrunkInterfacesRewritesOrdinaryNicBridgeWhenOnlyDestIsFilteringEnabled()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        // legacy (non-filtering) source -> shared-bridge destination: the source's own per-VLAN bridge name
        // doesn't exist on the destination, so the rewrite must fire even though the source isn't shared-bridge
        NicTO nic = buildVlanNicTO(false, 100, null);
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(false).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanFilteringEnabled();
        Mockito.doReturn(false).when(migrateCommandMock).getDestVlanTrunkXmlSupported();
        Mockito.doReturn(Map.of(vlanNicMac, "destcloudbr0")).when(migrateCommandMock).getNicBridgeMapping();

        String result = libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);

        assertTrue(result.contains("bridge=\"destcloudbr0\""));
    }

    @Test
    public void replaceVlanTrunkInterfacesInsertsTrunkVlanBlockWhenDestSupportsTrunkXml()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(true, 100, Collections.singletonList(200));
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanFilteringEnabled();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanTrunkXmlSupported();
        Mockito.doReturn(Map.of(vlanNicMac, "destcloudbr0")).when(migrateCommandMock).getNicBridgeMapping();

        String result = libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);

        assertTrue(result.contains("bridge=\"destcloudbr0\""));
        assertTrue(result.contains("trunk=\"yes\""));
        assertTrue(result.contains("id=\"100\""));
        assertTrue(result.contains("nativeMode=\"untagged\""));
        assertTrue(result.contains("id=\"200\""));
    }

    @Test
    public void replaceVlanTrunkInterfacesSkipsTrunkVlanBlockForUntaggedOrdinaryNicWhenDestSupportsTrunkXml()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(false, 100, null);
        nic.setBroadcastUri(java.net.URI.create("vlan://untagged"));
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanFilteringEnabled();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanTrunkXmlSupported();
        Mockito.doReturn(Map.of(vlanNicMac, "destcloudbr0")).when(migrateCommandMock).getNicBridgeMapping();

        String result = libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);

        assertTrue(result.contains("bridge=\"destcloudbr0\""));
        assertFalse(result.contains("trunk=\"yes\""));
    }

    @Test(expected = CloudRuntimeException.class)
    public void replaceVlanTrunkInterfacesRefusesVlanNicWithoutBroadcastUriOnFilteringHost()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(false, 100, null);
        nic.setBroadcastUri(null);
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();

        libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);
    }

    @Test(expected = CloudRuntimeException.class)
    public void replaceVlanTrunkInterfacesRefusesNicWithAssociatedNetworkWithoutBroadcastUri()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(true, 100, Collections.singletonList(200));
        nic.getAssociatedNetworks().get(0).setBroadcastUri(null);
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();

        libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);
    }

    @Test
    public void replaceVlanTrunkInterfacesStripsVlanBlockWhenDestDoesNotSupportTrunkXml()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(true, 100, Collections.singletonList(200));
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();
        Mockito.doReturn(true).when(migrateCommandMock).getDestVlanFilteringEnabled();
        Mockito.doReturn(false).when(migrateCommandMock).getDestVlanTrunkXmlSupported();
        Mockito.doReturn(Map.of(vlanNicMac, "destcloudbr0")).when(migrateCommandMock).getNicBridgeMapping();

        String result = libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);

        assertTrue(result.contains("bridge=\"destcloudbr0\""));
        assertFalse(result.contains("<vlan"));
    }

    @Test(expected = CloudRuntimeException.class)
    public void replaceVlanTrunkInterfacesFailsClosedWhenDestCapabilityUnknown()
            throws ParserConfigurationException, IOException, SAXException, TransformerException {
        NicTO nic = buildVlanNicTO(true, 100, null);
        Mockito.doReturn(new NicTO[]{nic}).when(virtualMachineTOMock).getNics();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(true).when(libvirtComputingResourceMock).hostSupportsVlanFiltering();
        Mockito.doReturn(Map.of()).when(migrateCommandMock).getNicBridgeMapping();

        libvirtMigrateCmdWrapper.replaceVlanTrunkInterfaces(vlanNicDomainXml, migrateCommandMock, libvirtComputingResourceMock);
    }

    @Test
    public void updateVmSharesIfNeededTestNewCpuSharesEqualCurrentSharesShouldNotUpdateVmShares() throws ParserConfigurationException, IOException, TransformerException,
            SAXException {
        int newVmCpuShares = 1000;
        int currentVmCpuShares = 1000;

        Mockito.doReturn(newVmCpuShares).when(migrateCommandMock).getNewVmCpuShares();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(currentVmCpuShares).when(libvirtComputingResourceMock).calculateCpuShares(virtualMachineTOMock);

        String finalXml = libvirtMigrateCmdWrapper.updateVmSharesIfNeeded(migrateCommandMock, fullfile, libvirtComputingResourceMock);

        Assert.assertEquals(finalXml, fullfile);
    }

    @Test
    public void updateVmSharesIfNeededTestNewCpuSharesHigherThanCurrentSharesShouldUpdateVmShares() throws ParserConfigurationException, IOException, TransformerException,
            SAXException {
        int newVmCpuShares = 2000;
        int currentVmCpuShares = 1000;

        Mockito.doReturn(newVmCpuShares).when(migrateCommandMock).getNewVmCpuShares();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(currentVmCpuShares).when(libvirtComputingResourceMock).calculateCpuShares(virtualMachineTOMock);

        String finalXml = libvirtMigrateCmdWrapper.updateVmSharesIfNeeded(migrateCommandMock, fullfile, libvirtComputingResourceMock);

        InputStream inputStream = IOUtils.toInputStream(finalXml, StandardCharsets.UTF_8);
        DocumentBuilderFactory docFactory = ParserUtils.getSaferDocumentBuilderFactory();
        DocumentBuilder docBuilder = docFactory.newDocumentBuilder();
        Document document = docBuilder.parse(inputStream);

        Element root = document.getDocumentElement();
        Node sharesNode = root.getElementsByTagName("shares").item(0);
        int updateShares = Integer.parseInt(sharesNode.getTextContent());

        Assert.assertEquals(updateShares, newVmCpuShares);
    }

    @Test
    public void updateVmSharesIfNeededTestNewCpuSharesLowerThanCurrentSharesShouldUpdateVmShares() throws ParserConfigurationException, IOException, TransformerException,
            SAXException {
        int newVmCpuShares = 500;
        int currentVmCpuShares = 1000;

        Mockito.doReturn(newVmCpuShares).when(migrateCommandMock).getNewVmCpuShares();
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(currentVmCpuShares).when(libvirtComputingResourceMock).calculateCpuShares(virtualMachineTOMock);

        String finalXml = libvirtMigrateCmdWrapper.updateVmSharesIfNeeded(migrateCommandMock, fullfile, libvirtComputingResourceMock);

        InputStream inputStream = IOUtils.toInputStream(finalXml, StandardCharsets.UTF_8);
        DocumentBuilderFactory docFactory = ParserUtils.getSaferDocumentBuilderFactory();
        DocumentBuilder docBuilder = docFactory.newDocumentBuilder();
        Document document = docBuilder.parse(inputStream);

        Element root = document.getDocumentElement();
        Node sharesNode = root.getElementsByTagName("shares").item(0);
        int updateShares = Integer.parseInt(sharesNode.getTextContent());

        Assert.assertEquals(updateShares, newVmCpuShares);
    }

    @Test
    public void getMigrateStorageDeviceLabelsTestNoDiskDefinitions() {
        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage("sourceTest", "/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/4650a2f7-fce5-48e2-beaa-bcdf063194e6");

        Set<String> result = libvirtMigrateCmdWrapper.getMigrateStorageDeviceLabels(new ArrayList<>(), mapMigrateStorage);

        assertTrue(result.isEmpty());
    }

    @Test
    public void getMigrateStorageDeviceLabelsTestNoMapMigrateStorage() {
        List<DiskDef> disks = new ArrayList<>();
        DiskDef diskDef0 = new DiskDef();

        diskDef0.setDiskPath("volPath");
        disks.add(diskDef0);

        Set<String> result = libvirtMigrateCmdWrapper.getMigrateStorageDeviceLabels(disks, new HashMap<>());

        assertTrue(result.isEmpty());
    }

    @Test
    public void getMigrateStorageDeviceLabelsTestPathIsNotFound() {
        List<DiskDef> disks = new ArrayList<>();
        DiskDef diskDef0 = new DiskDef();

        diskDef0.setDiskPath("volPath");
        disks.add(diskDef0);

        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage("sourceTest", "/mnt/812ea6a3-7ad0-30f4-9cab-01e3f2985b98/4650a2f7-fce5-48e2-beaa-bcdf063194e6");

        Set<String> result = libvirtMigrateCmdWrapper.getMigrateStorageDeviceLabels(disks, mapMigrateStorage);

        assertTrue(result.isEmpty());
    }

    @Test
    public void getMigrateStorageDeviceLabelsTestFindPathAndLabels() {
        List<DiskDef> disks = new ArrayList<>();
        DiskDef diskDef0 = new DiskDef();
        DiskDef diskDef1 = new DiskDef();

        diskDef0.setDiskPath("volPath1");
        diskDef0.setDiskLabel("vda");
        disks.add(diskDef0);

        diskDef1.setDiskPath("volPath2");
        diskDef1.setDiskLabel("vdb");
        disks.add(diskDef1);

        Map<String, MigrateDiskInfo> mapMigrateStorage = createMapMigrateStorage("sourceTest", "volPath1");
        mapMigrateStorage.put("volPath2", new MigrateDiskInfo("123457", DiskType.BLOCK, DriverType.RAW, Source.FILE, "sourceText"));

        Set<String> result = libvirtMigrateCmdWrapper.getMigrateStorageDeviceLabels(disks, mapMigrateStorage);

        assertTrue(result.containsAll(Arrays.asList("vda", "vdb")));
    }

    @Test
    public void replaceCdromIsoPathTest() throws ParserConfigurationException, IOException, TransformerException,
            SAXException {
        String oldIsoVolumePath = "/mnt/ec8dfdd8-f341-3b0a-988f-cfbc93e46fc4/251-2-2b2071a4-21c7-340e-a861-1bd30fb5cbed.iso";
        String newIsoVolumePath = "/mnt/50bf9d15-1b0f-3cc1-9e8a-55df3e17e0c4/251-2-2b2071a4-21c7-340e-a861-1bd30fb5cbed.iso";

        String finalXml = libvirtMigrateCmdWrapper.replaceCdromIsoPath(fullfile, null, oldIsoVolumePath, newIsoVolumePath);

        Assert.assertTrue(finalXml.contains(newIsoVolumePath));
    }

    @Test
    public void testMaskVncPwdDomain() {
        // Test case 1: Single quotes
        String xml1 = "<graphics type='vnc' port='5900' passwd='secret123'/>";
        String expected1 = "<graphics type='vnc' port='5900' passwd='*****'/>";
        assertEquals(expected1, LibvirtMigrateCommandWrapper.maskSensitiveInfoInXML(xml1));

        // Test case 2: Double quotes
        String xml2 = "<graphics type=\"vnc\" port=\"5901\" passwd=\"mypassword\"/>";
        String expected2 = "<graphics type=\"vnc\" port=\"5901\" passwd=\"*****\"/>";
        assertEquals(expected2, LibvirtMigrateCommandWrapper.maskSensitiveInfoInXML(xml2));

        // Test case 3: Non-VNC graphics (should remain unchanged)
        String xml3 = "<graphics type='spice' port='5902' passwd='notvnc'/>";
        assertEquals(xml3, LibvirtMigrateCommandWrapper.maskSensitiveInfoInXML(xml3));

        // Test case 4: Multiple VNC entries in one string
        String xml4 = "<graphics type='vnc' port='5900' passwd='a'/>\n" +
                "<graphics type='vnc' port='5901' passwd='b'/>";
        String expected4 = "<graphics type='vnc' port='5900' passwd='*****'/>\n" +
                "<graphics type='vnc' port='5901' passwd='*****'/>";
        assertEquals(expected4, LibvirtMigrateCommandWrapper.maskSensitiveInfoInXML(xml4));
    }

    @Test
    public void updateGpuDevicesIfNeededTestNoGpuDevice() throws Exception {
        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(null).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlWithoutGpuDevices, libvirtComputingResourceMock);

        Assert.assertEquals("XML should remain unchanged when no GPU device is present", xmlWithoutGpuDevices, result);
    }

    @Test
    public void updateGpuDevicesIfNeededTestNoDevicesSection() throws Exception {
        List<VgpuTypesInfo> gpuDevices = createTestMixedGpuDevices();
        GPUDeviceTO gpuDeviceTO = Mockito.mock(GPUDeviceTO.class);
        Mockito.doReturn(gpuDevices).when(gpuDeviceTO).getGpuDevices();

        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(gpuDeviceTO).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlNoDevicesSection, libvirtComputingResourceMock);

        Assert.assertEquals("XML should remain unchanged when no devices section is found", xmlNoDevicesSection, result);
    }

    @Test
    public void updateGpuDevicesIfNeededTestWithPciDevice() throws Exception {
        List<VgpuTypesInfo> gpuDevices = createTestPciGpuDevice();
        GPUDeviceTO gpuDeviceTO = Mockito.mock(GPUDeviceTO.class);
        Mockito.doReturn(gpuDevices).when(gpuDeviceTO).getGpuDevices();

        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(gpuDeviceTO).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlWithGpuDevices, libvirtComputingResourceMock);

        // Verify that old GPU devices are removed and new ones are added
        Assert.assertFalse("Old PCI device should be removed", result.contains("bus='0x01' slot='0x00'"));
        Assert.assertFalse("Old MDEV device should be removed", result.contains("4b20d080-1b54-4048-85b3-a6a62d165c01"));
        Assert.assertTrue("New PCI device should be added", result.contains("bus=\"0x02\""));
        Assert.assertTrue("New PCI device should be added", result.contains("slot=\"0x00\""));
        Assert.assertTrue("PCI device should have vfio driver", result.contains("name=\"vfio\""));
    }

    @Test
    public void updateGpuDevicesIfNeededTestWithMdevDevice() throws Exception {
        List<VgpuTypesInfo> gpuDevices = createTestMdevGpuDevice();
        GPUDeviceTO gpuDeviceTO = Mockito.mock(GPUDeviceTO.class);
        Mockito.doReturn(gpuDevices).when(gpuDeviceTO).getGpuDevices();

        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(gpuDeviceTO).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlWithGpuDevices, libvirtComputingResourceMock);

        // Verify that old GPU devices are removed and new ones are added
        Assert.assertFalse("Old PCI device should be removed", result.contains("bus='0x01' slot='0x00'"));
        Assert.assertFalse("Old MDEV device should be removed", result.contains("4b20d080-1b54-4048-85b3-a6a62d165c01"));
        Assert.assertTrue("New MDEV device should be added", result.contains("6f20d080-1b54-4048-85b3-a6a62d165c01"));
        Assert.assertTrue("MDEV device should have display=off", result.contains("display=\"off\""));
    }

    @Test
    public void updateGpuDevicesIfNeededTestWithMixedDevices() throws Exception {
        List<VgpuTypesInfo> gpuDevices = createTestMixedGpuDevices();
        GPUDeviceTO gpuDeviceTO = Mockito.mock(GPUDeviceTO.class);
        Mockito.doReturn(gpuDevices).when(gpuDeviceTO).getGpuDevices();

        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(gpuDeviceTO).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlWithGpuDevices, libvirtComputingResourceMock);

        // Verify both PCI and MDEV devices are added
        Assert.assertTrue("PCI device should be added", result.contains("bus=\"0x02\""));
        Assert.assertTrue("PCI device should be added", result.contains("slot=\"0x00\""));
        Assert.assertTrue("MDEV device should be added", result.contains("6f20d080-1b54-4048-85b3-a6a62d165c01"));

        // Count hostdev elements to ensure we have both
        long hostdevCount = result.lines().filter(line -> line.contains("<hostdev")).count();
        Assert.assertEquals("Should have 2 hostdev elements", 2, hostdevCount);
    }

    @Test
    public void updateGpuDevicesIfNeededTestRemoveAllGpuDevices() throws Exception {
        List<VgpuTypesInfo> gpuDevices = new ArrayList<>(); // Empty list
        GPUDeviceTO gpuDeviceTO = Mockito.mock(GPUDeviceTO.class);
        Mockito.doReturn(gpuDevices).when(gpuDeviceTO).getGpuDevices();

        Mockito.doReturn(virtualMachineTOMock).when(migrateCommandMock).getVirtualMachine();
        Mockito.doReturn(gpuDeviceTO).when(virtualMachineTOMock).getGpuDevice();

        String result = libvirtMigrateCmdWrapper.updateGpuDevicesIfNeeded(migrateCommandMock, xmlWithoutGpuDevices, libvirtComputingResourceMock);

        // Verify all GPU devices are removed
        Assert.assertFalse("Old PCI device should be removed", result.contains("bus=\"0x01\""));
        Assert.assertFalse("Old PCI device should be removed", result.contains("slot=\"0x00\""));
        Assert.assertFalse("Old MDEV device should be removed", result.contains("4b20d080-1b54-4048-85b3-a6a62d165c01"));

        // Verify no hostdev elements remain
        long hostdevCount = result.lines().filter(line -> line.contains("<hostdev")).count();
        Assert.assertEquals("Should have no hostdev elements", 0, hostdevCount);
    }

    // Helper methods for creating test GPU devices
    private List<VgpuTypesInfo> createTestPciGpuDevice() {
        List<VgpuTypesInfo> devices = new ArrayList<>();
        VgpuTypesInfo pciDevice = new VgpuTypesInfo(
                GpuDevice.DeviceType.PCI,
                "NVIDIA Corporation Tesla T4",
                "passthrough",
                "02:00.0", // New bus address for destination host
                "10de",
                "NVIDIA Corporation",
                "1eb8",
                "Tesla T4"
        );
        pciDevice.setDisplay(false);
        devices.add(pciDevice);
        return devices;
    }

    private List<VgpuTypesInfo> createTestMdevGpuDevice() {
        List<VgpuTypesInfo> devices = new ArrayList<>();
        VgpuTypesInfo mdevDevice = new VgpuTypesInfo(
                GpuDevice.DeviceType.MDEV,
                "nvidia-63",
                "GRID T4-2Q",
                "6f20d080-1b54-4048-85b3-a6a62d165c01", // New UUID for destination host
                "10de",
                "NVIDIA Corporation",
                "1eb8",
                "Tesla T4"
        );
        mdevDevice.setDisplay(false);
        devices.add(mdevDevice);
        return devices;
    }

    private List<VgpuTypesInfo> createTestMixedGpuDevices() {
        List<VgpuTypesInfo> devices = new ArrayList<>();

        // Add PCI device
        devices.addAll(createTestPciGpuDevice());

        // Add MDEV device
        devices.addAll(createTestMdevGpuDevice());

        return devices;
    }

    @Test
    public void extractCpuElementReturnsPairedCpuAndExcludesCputune() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        final String xml = "<domain><cputune><shares>1024</shares></cputune><cpu mode='custom'><model>Haswell</model></cpu></domain>";
        final String cpu = wrapper.extractCpuElement(xml);
        Assert.assertNotNull(cpu);
        Assert.assertTrue("must extract the <cpu> element, got: " + cpu,
                cpu.startsWith("<cpu") && cpu.contains("Haswell") && cpu.endsWith("</cpu>"));
        Assert.assertFalse("must not capture <cputune>", cpu.contains("cputune"));
    }

    @Test
    public void extractCpuElementHandlesSelfClosingAndAbsent() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        Assert.assertEquals("<cpu mode='host-passthrough'/>",
                wrapper.extractCpuElement("<domain><cpu mode='host-passthrough'/></domain>"));
        Assert.assertNull("no <cpu> -> null (any host can run it)",
                wrapper.extractCpuElement("<domain><os>hvm</os></domain>"));
    }

    @Test
    public void cpuCompareOutputVerdictAndFailOpen() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        Assert.assertFalse(wrapper.isCpuCompareOutputCompatible("Host CPU is not a superset of CPU described in cpu.xml"));
        Assert.assertFalse(wrapper.isCpuCompareOutputCompatible("CPU described in cpu.xml is incompatible with host CPU"));
        Assert.assertTrue(wrapper.isCpuCompareOutputCompatible("Host CPU is a superset of CPU described in cpu.xml"));
        Assert.assertTrue(wrapper.isCpuCompareOutputCompatible("CPUs are identical"));
        Assert.assertTrue("fail-open on blank output", wrapper.isCpuCompareOutputCompatible(""));
        Assert.assertTrue("fail-open on null output", wrapper.isCpuCompareOutputCompatible(null));
    }

    @Test
    public void encryptionPolicyPrecedence() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        Assert.assertTrue("MS Required wins", wrapper.resolveEncryptMigration("Required", "Disabled"));
        Assert.assertTrue("MS Disabled must defer to host Required", wrapper.resolveEncryptMigration("Disabled", "Required"));
        Assert.assertTrue("blank MS defers to host Required", wrapper.resolveEncryptMigration(null, "Required"));
        Assert.assertFalse("both Disabled -> no encryption", wrapper.resolveEncryptMigration("Disabled", "Disabled"));
        Assert.assertFalse("MS Disabled + host null -> no encryption", wrapper.resolveEncryptMigration("Disabled", null));
        Assert.assertFalse("unrecognised value stays plaintext", wrapper.resolveEncryptMigration("Enabled", "Disabled"));
        Assert.assertFalse("typo stays plaintext", wrapper.resolveEncryptMigration("Requied", "Disabled"));
    }

    @Test
    public void migrationProgressPercentComputation() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        Assert.assertEquals(-1, wrapper.computeMigrationProgressPercent(0, 0));
        Assert.assertEquals(0, wrapper.computeMigrationProgressPercent(0, 100));
        Assert.assertEquals(50, wrapper.computeMigrationProgressPercent(50, 50));
        Assert.assertEquals(90, wrapper.computeMigrationProgressPercent(900, 100));
        Assert.assertEquals(100, wrapper.computeMigrationProgressPercent(100, 0));
    }

    @Test
    public void resumeDomainIfPausedReturnsReasonWhenGuestStaysPaused() throws Exception {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        final Domain destDomain = Mockito.mock(Domain.class);
        final DomainInfo paused = new DomainInfo();
        paused.state = DomainInfo.DomainState.VIR_DOMAIN_PAUSED;
        Mockito.when(destDomain.getInfo()).thenReturn(paused);
        Mockito.doThrow(new RuntimeException("resume failed")).when(destDomain).resume();

        final String result = wrapper.resumeDomainIfPaused(destDomain, "vm-paused");

        Assert.assertNotNull("a domain left paused on the destination must return a non-null reason", result);
        Assert.assertTrue("reason must state the guest is not running, got: " + result, result.contains("not running"));
    }

    @Test
    public void resumeDomainIfPausedReturnsNullWhenGuestBecomesRunning() throws Exception {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        final Domain destDomain = Mockito.mock(Domain.class);
        final DomainInfo paused = new DomainInfo();
        paused.state = DomainInfo.DomainState.VIR_DOMAIN_PAUSED;
        final DomainInfo running = new DomainInfo();
        running.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
        Mockito.when(destDomain.getInfo()).thenReturn(paused, running);

        final String result = wrapper.resumeDomainIfPaused(destDomain, "vm-ok");

        Assert.assertNull("a successfully-resumed domain must not be reported as a failure", result);
        Mockito.verify(destDomain).resume();
    }

    @Test(expected = IOException.class)
    public void runDestinationCpuCompareRejectsUnsafeUri() throws IOException {
        new LibvirtMigrateCommandWrapper().runDestinationCpuCompare("<cpu mode='custom'/>", "qemu+tcp://1.2.3.4/system; rm -rf /");
    }

    @Test(expected = IOException.class)
    public void runDestinationCpuCompareRejectsNonMigrationUri() throws IOException {
        new LibvirtMigrateCommandWrapper().runDestinationCpuCompare("<cpu mode='custom'/>", "http://evil/");
    }

    @Test
    public void cleanupSourceNetworkingSwallowsExceptionsToKeepMigrationSuccessful() {
        final LibvirtMigrateCommandWrapper wrapper = new LibvirtMigrateCommandWrapper();
        final LibvirtComputingResource res = Mockito.mock(LibvirtComputingResource.class);
        Mockito.doThrow(new RuntimeException("source teardown failed"))
                .when(res).destroyNetworkRulesForVM(Mockito.any(), Mockito.anyString());

        wrapper.cleanupSourceNetworkingAfterMigration(Mockito.mock(Connect.class), "vm-x",
                Collections.emptyList(), new HashMap<>(), res);

        Mockito.verify(res).destroyNetworkRulesForVM(Mockito.any(), Mockito.anyString());
    }

    @Test
    public void cleanupSourceNetworkingUnplugsEveryInterfaceFromAllVifDrivers() {
        final LibvirtComputingResource res = Mockito.mock(LibvirtComputingResource.class);
        final InterfaceDef iface = Mockito.mock(InterfaceDef.class);
        Mockito.when(iface.getBrName()).thenReturn("breth1-100");
        Mockito.when(res.getVlanIdFromBridgeName("breth1-100")).thenReturn("100");
        final Map<String, Boolean> vlanToPersistenceMap = new HashMap<>();
        Mockito.when(res.shouldDeleteBridge(vlanToPersistenceMap, "100")).thenReturn(true);
        final VifDriver vifDriver = Mockito.mock(VifDriver.class);
        Mockito.when(res.getAllVifDrivers()).thenReturn(Collections.singletonList(vifDriver));

        new LibvirtMigrateCommandWrapper().cleanupSourceNetworkingAfterMigration(Mockito.mock(Connect.class), "vm-x",
                Collections.singletonList(iface), vlanToPersistenceMap, res);

        Mockito.verify(vifDriver).unplug(iface, true);
    }

    @Test
    public void resumeDomainIfPausedLeavesARunningGuestAlone() throws Exception {
        final Domain destDomain = Mockito.mock(Domain.class);
        final DomainInfo running = new DomainInfo();
        running.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
        Mockito.when(destDomain.getInfo()).thenReturn(running);

        Assert.assertNull(new LibvirtMigrateCommandWrapper().resumeDomainIfPaused(destDomain, "vm-running"));
        Mockito.verify(destDomain, Mockito.never()).resume();
    }

    private static final String PRECHECK_VM = "i-2-3-VM";
    private static final String PRECHECK_URI = "qemu+tcp://10.1.1.5/system";

    private void mockDomainXml(final long libvirtVersion, final int xmlFlag, final String domainXml) throws LibvirtException {
        final LibvirtUtilitiesHelper helper = Mockito.mock(LibvirtUtilitiesHelper.class);
        final Connect conn = Mockito.mock(Connect.class);
        final Domain dm = Mockito.mock(Domain.class);
        Mockito.when(libvirtComputingResourceMock.getLibvirtUtilitiesHelper()).thenReturn(helper);
        Mockito.when(helper.getConnectionByVmName(PRECHECK_VM)).thenReturn(conn);
        Mockito.when(conn.domainLookupByName(PRECHECK_VM)).thenReturn(dm);
        Mockito.when(conn.getLibVirVersion()).thenReturn(libvirtVersion);
        Mockito.when(dm.getXMLDesc(xmlFlag)).thenReturn(domainXml);
    }

    @Test
    public void precheckDestinationCpuRejectsAnIncompatibleDestination() throws Exception {
        mockDomainXml(6000000L, 8, "<domain><cputune><shares>100</shares></cputune><cpu mode='custom'><model>Haswell</model></cpu></domain>");
        try (MockedStatic<Script> script = Mockito.mockStatic(Script.class)) {
            final ArgumentCaptor<String> virsh = ArgumentCaptor.forClass(String.class);
            script.when(() -> Script.runSimpleBashScriptWithFullResult(virsh.capture(), Mockito.anyInt()))
                    .thenReturn("CPU described in cpu.xml is incompatible with host CPU\n");

            final String error = libvirtMigrateCmdWrapper.precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock);

            Assert.assertNotNull(error);
            Assert.assertTrue(error.contains("(virsh cpu-compare: CPU described in cpu.xml is incompatible with host CPU)"));
            Assert.assertTrue(virsh.getValue().contains("virsh -c " + PRECHECK_URI + " cpu-compare "));
        }
    }

    @Test
    public void precheckDestinationCpuAllowsACompatibleDestinationOnOldLibvirt() throws Exception {
        mockDomainXml(900000L, 1, "<domain><cpu mode='custom'><model>Haswell</model></cpu></domain>");
        try (MockedStatic<Script> script = Mockito.mockStatic(Script.class)) {
            script.when(() -> Script.runSimpleBashScriptWithFullResult(Mockito.anyString(), Mockito.anyInt()))
                    .thenReturn("Host CPU is a superset of CPU described in cpu.xml");

            Assert.assertNull(libvirtMigrateCmdWrapper.precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock));
        }
    }

    @Test
    public void precheckDestinationCpuSkipsAVmWithoutACpuDefinition() throws Exception {
        mockDomainXml(6000000L, 8, "<domain><os><type>hvm</type></os></domain>");
        try (MockedStatic<Script> script = Mockito.mockStatic(Script.class)) {
            Assert.assertNull(libvirtMigrateCmdWrapper.precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock));
            script.verify(() -> Script.runSimpleBashScriptWithFullResult(Mockito.anyString(), Mockito.anyInt()), Mockito.never());
        }
    }

    @Test
    public void precheckDestinationCpuFailsOpenWhenTheCheckCannotRun() throws Exception {
        final LibvirtUtilitiesHelper helper = Mockito.mock(LibvirtUtilitiesHelper.class);
        Mockito.when(libvirtComputingResourceMock.getLibvirtUtilitiesHelper()).thenReturn(helper);
        Mockito.when(helper.getConnectionByVmName(PRECHECK_VM)).thenThrow(LibvirtException.class);

        Assert.assertNull(libvirtMigrateCmdWrapper.precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock));
    }

    @Test
    public void executeFailsFastWithoutTouchingTheVmWhenTheCpuPrecheckRejectsTheDestination() {
        Mockito.when(migrateCommandMock.getVmName()).thenReturn(PRECHECK_VM);
        Mockito.when(migrateCommandMock.getDestinationIp()).thenReturn("10.1.1.5");
        Mockito.doReturn("destination CPU is not compatible").when(libvirtMigrateCmdWrapper)
                .precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock);
        try (MockedStatic<AgentPropertiesFileHandler> properties = Mockito.mockStatic(AgentPropertiesFileHandler.class, Mockito.CALLS_REAL_METHODS)) {
            properties.when(() -> AgentPropertiesFileHandler.getPropertyValue(AgentProperties.MIGRATE_CPU_PRECHECK_ENABLED)).thenReturn(true);

            final MigrateAnswer answer = (MigrateAnswer) libvirtMigrateCmdWrapper.execute(migrateCommandMock, libvirtComputingResourceMock);

            Assert.assertFalse(answer.getResult());
            Assert.assertEquals("destination CPU is not compatible", answer.getDetails());
            Mockito.verify(libvirtComputingResourceMock, Mockito.never()).getLibvirtUtilitiesHelper();
        }
    }

    private MigrateCommand migrateCommandOnMockedLibvirt(final Domain dm, final Connect dconn, final String migrateIp) throws LibvirtException {
        final LibvirtUtilitiesHelper helper = Mockito.mock(LibvirtUtilitiesHelper.class);
        final Connect conn = Mockito.mock(Connect.class);
        final VirtualMachineTO vmTO = Mockito.mock(VirtualMachineTO.class);
        Mockito.when(vmTO.getDisks()).thenReturn(new DiskTO[] {});
        Mockito.when(vmTO.getNics()).thenReturn(new NicTO[] {});
        Mockito.when(libvirtComputingResourceMock.getLibvirtUtilitiesHelper()).thenReturn(helper);
        Mockito.when(helper.getConnectionByVmName(PRECHECK_VM)).thenReturn(conn);
        Mockito.when(helper.retrieveQemuConnection(PRECHECK_URI)).thenReturn(dconn);
        Mockito.when(conn.domainLookupByName(PRECHECK_VM)).thenReturn(dm);
        Mockito.when(dm.getXMLDesc(1)).thenReturn("<domain type='kvm' id='3'><devices><graphics type='vnc' port='5900' autoport='yes' listen='10.10.10.1'>"
                + "<listen type='address' address='10.10.10.1'/></graphics></devices></domain>");
        final MigrateCommand command = new MigrateCommand(PRECHECK_VM, "10.1.1.5", false, vmTO, false);
        command.setMigrateIp(migrateIp);
        return command;
    }

    @Test
    public void executeLeavesARunningDestinationGuestAloneAfterMigration() throws Exception {
        final Domain dm = Mockito.mock(Domain.class);
        final Connect dconn = Mockito.mock(Connect.class);
        final Domain destDomain = Mockito.mock(Domain.class);
        final MigrateCommand command = migrateCommandOnMockedLibvirt(dm, dconn, null);
        Mockito.when(dm.migrate(Mockito.eq(dconn), Mockito.any(TypedParameter[].class), Mockito.anyLong())).thenReturn(destDomain);
        final DomainInfo running = new DomainInfo();
        running.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
        Mockito.when(destDomain.getInfo()).thenReturn(running);

        final MigrateAnswer answer = (MigrateAnswer) libvirtMigrateCmdWrapper.execute(command, libvirtComputingResourceMock);

        Assert.assertTrue(answer.getResult());
        Mockito.verify(destDomain, Mockito.never()).resume();
        Mockito.verify(destDomain).free();
    }

    @Test
    public void executeStreamsOverTheMigrationIpAndStaysSuccessfulWhenAbortFailsAndTheGuestStaysPaused() throws Exception {
        final Connect dconn = Mockito.mock(Connect.class);
        final Domain dm = Mockito.mock(Domain.class);
        final Domain destDomain = Mockito.mock(Domain.class);
        final MigrateCommand command = migrateCommandOnMockedLibvirt(dm, dconn, "192.0.2.17");
        Mockito.when(libvirtComputingResourceMock.getMigrateWait()).thenReturn(1);
        Mockito.doReturn(null).when(libvirtMigrateCmdWrapper).precheckDestinationCpu(PRECHECK_VM, PRECHECK_URI, libvirtComputingResourceMock);

        final DomainInfo running = new DomainInfo();
        running.state = DomainInfo.DomainState.VIR_DOMAIN_RUNNING;
        Mockito.when(dm.getInfo()).thenReturn(running);
        final DomainJobInfo job = Mockito.mock(DomainJobInfo.class);
        Mockito.when(job.getDataProcessed()).thenReturn(768L);
        Mockito.when(job.getDataRemaining()).thenReturn(256L);
        final CountDownLatch jobInfoReadsUntilSecondProgressLog = new CountDownLatch(10);
        Mockito.when(dm.getJobInfo()).thenThrow(LibvirtException.class).thenAnswer(invocation -> {
            jobInfoReadsUntilSecondProgressLog.countDown();
            return job;
        });
        Mockito.doThrow(LibvirtException.class).when(dm).abortJob();
        final List<TypedParameter[]> migrateParams = new ArrayList<>();
        Mockito.when(dm.migrate(Mockito.eq(dconn), Mockito.any(TypedParameter[].class), Mockito.anyLong())).thenAnswer(invocation -> {
            migrateParams.add(invocation.getArgument(1));
            jobInfoReadsUntilSecondProgressLog.await(30, TimeUnit.SECONDS);
            return destDomain;
        });
        final DomainInfo paused = new DomainInfo();
        paused.state = DomainInfo.DomainState.VIR_DOMAIN_PAUSED;
        Mockito.when(destDomain.getInfo()).thenReturn(paused);

        final MigrateAnswer answer;
        try (MockedStatic<AgentPropertiesFileHandler> properties = Mockito.mockStatic(AgentPropertiesFileHandler.class, Mockito.CALLS_REAL_METHODS)) {
            properties.when(() -> AgentPropertiesFileHandler.getPropertyValue(AgentProperties.MIGRATE_CPU_PRECHECK_ENABLED)).thenReturn(true);
            answer = (MigrateAnswer) libvirtMigrateCmdWrapper.execute(command, libvirtComputingResourceMock);
        }

        Assert.assertTrue(answer.getResult());
        Assert.assertEquals(0, jobInfoReadsUntilSecondProgressLog.getCount());
        Mockito.verify(dm, Mockito.atLeastOnce()).abortJob();
        Mockito.verify(destDomain).resume();
        Assert.assertEquals("tcp:192.0.2.17", migrateParams.get(0)[2].getValueAsString());
        Assert.assertEquals("192.0.2.17", migrateParams.get(0)[4].getValueAsString());
    }

    @Test
    public void extractCpuElementReturnsNullWithoutDomainXml() {
        Assert.assertNull(new LibvirtMigrateCommandWrapper().extractCpuElement(null));
    }

    @Test(expected = IOException.class)
    public void runDestinationCpuCompareRejectsAMissingUri() throws IOException {
        new LibvirtMigrateCommandWrapper().runDestinationCpuCompare("<cpu mode='custom'/>", null);
    }
}
