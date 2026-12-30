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

package com.cloud.hypervisor.kvm.resource.wrapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.when;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.PlugNicCommand;
import com.cloud.agent.api.to.NicTO;
import com.cloud.exception.InternalErrorException;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.InterfaceDef;
import com.cloud.hypervisor.kvm.resource.VifDriver;
import com.cloud.network.Networks;
import com.cloud.vm.VirtualMachine;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.LibvirtException;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtPlugNicCommandWrapperTest {

    /**
     * Typical q35-less layout: NICs at 0x03 and 0x06, other PCI devices at 0x01, 0x02, 0x04, 0x05 and 0x07,
     * plus non-PCI addresses (drive, usb) that must be ignored.
     */
    private static final String DOMAIN_XML =
            "<domain type='kvm'>\n"
            + "  <name>i-2-42-VM</name>\n"
            + "  <devices>\n"
            + "    <disk type='file' device='disk'>\n"
            + "      <target dev='vda' bus='virtio'/>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x05' function='0x0'/>\n"
            + "    </disk>\n"
            + "    <disk type='file' device='cdrom'>\n"
            + "      <target dev='hdc' bus='ide'/>\n"
            + "      <address type='drive' controller='0' bus='1' target='0' unit='0'/>\n"
            + "    </disk>\n"
            + "    <controller type='usb' index='0'>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x2'/>\n"
            + "    </controller>\n"
            + "    <controller type='virtio-serial' index='0'>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x04' function='0x0'/>\n"
            + "    </controller>\n"
            + "    <interface type='bridge'>\n"
            + "      <mac address='02:00:7c:98:00:01'/>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x03' function='0x0'/>\n"
            + "    </interface>\n"
            + "    <interface type='bridge'>\n"
            + "      <mac address='02:00:7c:98:00:02'/>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x06' function='0x0'/>\n"
            + "    </interface>\n"
            + "    <channel type='unix'>\n"
            + "      <address type='virtio-serial' controller='0' bus='0' port='1'/>\n"
            + "    </channel>\n"
            + "    <video>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0'/>\n"
            + "    </video>\n"
            + "    <memballoon model='virtio'>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x07' function='0x0'/>\n"
            + "    </memballoon>\n"
            + "  </devices>\n"
            + "</domain>\n";

    /**
     * q35 layout as libvirt reports it: NICs sit in slot 0 behind pcie-root-port controllers on bus 0.
     */
    private static final String Q35_DOMAIN_XML =
            "<domain type='kvm'>\n"
            + "  <name>i-2-43-VM</name>\n"
            + "  <devices>\n"
            + "    <controller type='pci' index='0' model='pcie-root'/>\n"
            + "    <controller type='pci' index='1' model='pcie-root-port'>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x0' multifunction='on'/>\n"
            + "    </controller>\n"
            + "    <controller type='pci' index='2' model='pcie-root-port'>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x02' function='0x1'/>\n"
            + "    </controller>\n"
            + "    <interface type='bridge'>\n"
            + "      <mac address='02:00:7c:98:00:03'/>\n"
            + "      <address type='pci' domain='0x0000' bus='0x01' slot='0x00' function='0x0'/>\n"
            + "    </interface>\n"
            + "    <video>\n"
            + "      <address type='pci' domain='0x0000' bus='0x00' slot='0x01' function='0x0'/>\n"
            + "    </video>\n"
            + "  </devices>\n"
            + "</domain>\n";

    @Mock
    private Domain domain;

    private final LibvirtPlugNicCommandWrapper wrapper = new LibvirtPlugNicCommandWrapper();

    private static InterfaceDef nicAtSlot(final Integer slot) {
        final InterfaceDef nic = new InterfaceDef();
        nic.setSlot(slot);
        return nic;
    }

    private static List<InterfaceDef> nicsFromXml() {
        return Arrays.asList(nicAtSlot(0x03), nicAtSlot(0x06));
    }

    @Test
    public void getUsedPciSlotsOnlyCountsPciAddresses() {
        final Set<Integer> used = wrapper.getUsedPciSlots(DOMAIN_XML);
        assertEquals(Set.of(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07), used);
    }

    @Test
    public void getUsedPciSlotsReturnsNullOnMalformedXml() {
        assertNull(wrapper.getUsedPciSlots("<domain><devices><interface>"));
    }

    @Test
    public void getHighestNicSlotIgnoresNicsWithoutAddress() {
        assertEquals(0x06, LibvirtPlugNicCommandWrapper.getHighestNicSlot(Arrays.asList(nicAtSlot(0x03), nicAtSlot(null), nicAtSlot(0x06))));
        assertEquals(0, LibvirtPlugNicCommandWrapper.getHighestNicSlot(Collections.emptyList()));
    }

    @Test
    public void getFirstFreeSlotAboveSkipsOccupiedSlotsAndStopsAtBusEnd() {
        assertEquals(Integer.valueOf(0x08), LibvirtPlugNicCommandWrapper.getFirstFreeSlotAbove(0x06, Set.of(0x07)));
        assertEquals(Integer.valueOf(0x07), LibvirtPlugNicCommandWrapper.getFirstFreeSlotAbove(0x06, Collections.emptySet()));
        assertNull(LibvirtPlugNicCommandWrapper.getFirstFreeSlotAbove(0x1f, Collections.emptySet()));
    }

    @Test
    public void findNextAvailablePciSlotPicksLowestFreeSlotAboveLastNic() throws LibvirtException {
        when(domain.getXMLDesc(0)).thenReturn(DOMAIN_XML);
        // 0x07 is taken by the balloon, so the NIC goes to 0x08: monotonic after the last NIC, not contiguous.
        assertEquals(Integer.valueOf(0x08), wrapper.findNextAvailablePciSlot(domain, nicsFromXml()));
    }

    @Test
    public void findNextAvailablePciSlotFallsBackWhenXmlUnavailable() throws LibvirtException {
        when(domain.getXMLDesc(0)).thenReturn(null);
        assertNull(wrapper.findNextAvailablePciSlot(domain, nicsFromXml()));
    }

    @Test
    public void findNextAvailablePciSlotFallsBackWhenLibvirtFails() throws LibvirtException {
        when(domain.getXMLDesc(0)).thenThrow(Mockito.mock(LibvirtException.class));
        assertNull(wrapper.findNextAvailablePciSlot(domain, nicsFromXml()));
    }

    @Test
    public void hasPcieRootComplexDetectsQ35Domains() {
        assertTrue(wrapper.hasPcieRootComplex(Q35_DOMAIN_XML));
        assertFalse(wrapper.hasPcieRootComplex(DOMAIN_XML));
        assertFalse(wrapper.hasPcieRootComplex("<domain><devices><interface>"));
    }

    @Test
    public void findNextAvailablePciSlotLetsLibvirtChooseOnQ35() throws LibvirtException {
        when(domain.getXMLDesc(0)).thenReturn(Q35_DOMAIN_XML);
        // pinning bus 0 would put the NIC on the root complex, which libvirt refuses for hot-plug
        assertNull(wrapper.findNextAvailablePciSlot(domain, Collections.singletonList(nicAtSlot(0x00))));
    }

    @Test
    public void findNextAvailablePciSlotFallsBackWhenBusIsFull() throws LibvirtException {
        when(domain.getXMLDesc(0)).thenReturn(DOMAIN_XML);
        assertNull(wrapper.findNextAvailablePciSlot(domain, Collections.singletonList(nicAtSlot(0x1f))));
    }

    private Answer plugTrunkNic(boolean membershipFails) throws Exception {
        LibvirtComputingResource resource = Mockito.mock(LibvirtComputingResource.class);
        LibvirtUtilitiesHelper helper = Mockito.mock(LibvirtUtilitiesHelper.class);
        Connect conn = Mockito.mock(Connect.class);
        VifDriver vifDriver = Mockito.mock(VifDriver.class);
        NicTO nic = Mockito.mock(NicTO.class);
        InterfaceDef interfaceDef = new InterfaceDef();
        interfaceDef.defBridgeNet("cloudbr1", "vnet0", "02:00:7c:98:00:03", InterfaceDef.NicModel.VIRTIO);

        when(resource.getLibvirtUtilitiesHelper()).thenReturn(helper);
        when(helper.getConnectionByVmName("i-2-42-VM")).thenReturn(conn);
        when(resource.getDomain(conn, "i-2-42-VM")).thenReturn(domain);
        when(nic.getMac()).thenReturn("02:00:7c:98:00:03");
        when(nic.getBroadcastType()).thenReturn(Networks.BroadcastDomainType.Vlan);
        Mockito.lenient().when(nic.isEnabled()).thenReturn(true);
        when(resource.getVifDriver(nic.getType(), nic.getName())).thenReturn(vifDriver);
        when(vifDriver.plug(nic, "Other PV", "", null)).thenReturn(interfaceDef);
        when(vifDriver.needsManualVlanMembership(nic)).thenReturn(true);
        if (membershipFails) {
            Mockito.doThrow(new InternalErrorException("bridge vlan add failed")).when(vifDriver).ensureVlanTrunkMembership(Mockito.any(), Mockito.eq(nic));
        }

        PlugNicCommand command = new PlugNicCommand(nic, "i-2-42-VM", VirtualMachine.Type.DomainRouter);
        return wrapper.execute(command, resource);
    }

    @Test
    public void plugNicDetachesCutOffNicWhenVlanMembershipFails() throws Exception {
        assertFalse(plugTrunkNic(true).getResult());

        Mockito.verify(domain).detachDevice(Mockito.anyString());
        Mockito.verify(domain, Mockito.never()).updateDeviceFlags(Mockito.anyString(), Mockito.anyInt());
    }

    @Test
    public void plugNicKeepsNicWhenVlanMembershipSucceeds() throws Exception {
        assertTrue(plugTrunkNic(false).getResult());

        Mockito.verify(domain, Mockito.never()).detachDevice(Mockito.anyString());
    }
}

