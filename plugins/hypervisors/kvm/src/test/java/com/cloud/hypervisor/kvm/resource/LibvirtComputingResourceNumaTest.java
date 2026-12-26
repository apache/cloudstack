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
package com.cloud.hypervisor.kvm.resource;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.cloudstack.utils.numa.CpuList;
import org.apache.cloudstack.utils.numa.GuestNumaPlan;
import org.apache.cloudstack.utils.numa.HostNumaNode;
import org.apache.cloudstack.utils.numa.HostNumaTopology;
import org.apache.cloudstack.utils.numa.NumaPlacementException;
import org.apache.cloudstack.utils.numa.NumaSettings;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.hypervisor.kvm.dpdk.DpdkHelper;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.CpuModeDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.CpuTuneDef;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.GuestResourceDef;
import com.cloud.template.VirtualMachineTemplate.BootloaderType;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VmDetailConstants;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtComputingResourceNumaTest {

    private static final long GIB = 1024L * 1024L * 1024L;
    private static final long GIB_IN_KIB = 1024L * 1024L;

    @Mock
    private KVMHostNumaTopologyReader hostNumaTopologyReaderMock;

    private LibvirtComputingResource libvirtComputingResource;

    @Before
    public void setUp() {
        libvirtComputingResource = new LibvirtComputingResource();
        libvirtComputingResource.hostNumaTopologyReader = hostNumaTopologyReaderMock;
        Mockito.lenient().when(hostNumaTopologyReaderMock.read()).thenReturn(new HostNumaTopology(Arrays.asList(
                new HostNumaNode(0, CpuList.parse("0-9,20-29"), 96 * GIB_IN_KIB, 90 * GIB_IN_KIB),
                new HostNumaNode(1, CpuList.parse("10-19,30-39"), 96 * GIB_IN_KIB, 80 * GIB_IN_KIB))));
    }

    private VirtualMachineTO createVm(VirtualMachine.Type type, int cpus, long ramGib, String policy) {
        VirtualMachineTO to = new VirtualMachineTO(1L, "i-2-3-VM", type, cpus, 1000, 2000, ramGib * GIB / 2, ramGib * GIB, BootloaderType.HVM, "Other", false, false, "password");
        to.setRam(ramGib * GIB / 2, ramGib * GIB, ramGib * GIB);
        Map<String, String> details = new HashMap<>();
        if (policy != null) {
            details.put(NumaSettings.POLICY, policy);
        }
        to.setDetails(details);
        return to;
    }

    @Test
    public void createGuestNumaPlanReturnsNullForAVmThatIsNotNumaAware() {
        Assert.assertNull(libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 8, 32, null), new HashMap<>()));
        Assert.assertNull(libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 8, 32, "none"), new HashMap<>()));

        Mockito.verify(hostNumaTopologyReaderMock, Mockito.never()).read();
    }

    @Test
    public void createGuestNumaPlanReturnsNullForASystemVm() {
        Assert.assertNull(libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.DomainRouter, 8, 32, "strict"), new HashMap<>()));
    }

    @Test
    public void createGuestNumaPlanLeavesAVmWithDpdkNumaExtraConfigAlone() {
        Map<String, String> extraConfig = Collections.singletonMap(DpdkHelper.DPDK_NUMA, "<cpu></cpu>");

        Assert.assertNull(libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 8, 32, "strict"), extraConfig));
    }

    @Test
    public void createGuestNumaPlanUsesTheMemoryTheOfferingGives() {
        GuestNumaPlan plan = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 8, 32, "strict"), new HashMap<>());

        Assert.assertEquals(1, plan.getCells().size());
        Assert.assertEquals(32 * GIB_IN_KIB, plan.getCells().get(0).getMemoryKib());
        Assert.assertEquals(0, plan.getCells().get(0).getHostNode().getId());
    }

    @Test
    public void createGuestNumaPlanFallsBackToMaxRamWhenRequestedRamIsNotSent() {
        VirtualMachineTO to = createVm(VirtualMachine.Type.User, 8, 32, "strict");
        to.setRam(16 * GIB, 32 * GIB, 0);

        GuestNumaPlan plan = libvirtComputingResource.createGuestNumaPlan(to, new HashMap<>());

        Assert.assertEquals(32 * GIB_IN_KIB, plan.getCells().get(0).getMemoryKib());
    }

    @Test
    public void createGuestNumaPlanRefusesInvalidSettings() {
        VirtualMachineTO to = createVm(VirtualMachine.Type.User, 8, 32, "sometimes");

        NumaPlacementException e = Assert.assertThrows(NumaPlacementException.class, () -> libvirtComputingResource.createGuestNumaPlan(to, new HashMap<>()));

        Assert.assertTrue(e.getMessage(), e.getMessage().contains(NumaSettings.POLICY));
    }

    @Test
    public void createGuestNumaPlanRefusesAVmThatDoesNotFitTheHost() {
        VirtualMachineTO to = createVm(VirtualMachine.Type.User, 64, 32, "strict");

        Assert.assertThrows(NumaPlacementException.class, () -> libvirtComputingResource.createGuestNumaPlan(to, new HashMap<>()));
    }

    @Test
    public void giveNumaAwareVmItsResourcesUpFrontRemovesHotAdd() {
        VirtualMachineTO to = createVm(VirtualMachine.Type.User, 8, 32, "strict");
        to.setVcpuMaxLimit(16);
        GuestResourceDef guestResource = new GuestResourceDef();
        guestResource.setCurrentMem(16 * GIB_IN_KIB);
        guestResource.setMaxMemory(64 * GIB_IN_KIB);
        guestResource.setVcpuNum(8);
        guestResource.setMaxVcpuNum(16);

        libvirtComputingResource.giveNumaAwareVmItsResourcesUpFront(to, guestResource);

        Assert.assertEquals(32 * GIB_IN_KIB, guestResource.getCurrentMem());
        Assert.assertEquals(32 * GIB_IN_KIB, guestResource.getMaxMemory());
        Assert.assertFalse(guestResource.isMemoryHotPluggable());
        Assert.assertEquals(8, guestResource.getMaxVcpu());
    }

    @Test
    public void addNumaCellsGivesANumaAwareVmOneSocketPerCell() {
        GuestNumaPlan plan = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 32, 128, "strict"), new HashMap<>());
        CpuModeDef cpuMode = new CpuModeDef();
        cpuMode.setTopology(4, 1, 8);
        GuestResourceDef guestResource = new GuestResourceDef();

        libvirtComputingResource.addNumaCells(cpuMode, guestResource, plan, Collections.singletonMap(VmDetailConstants.CPU_CORE_PER_SOCKET, "4"));

        Assert.assertEquals(2, cpuMode.getSockets());
        Assert.assertEquals(16, cpuMode.getCoresPerSocket());
        Assert.assertEquals(1, cpuMode.getThreadsPerCore());
        String xml = cpuMode.toString();
        Assert.assertTrue(xml, xml.contains("<numa><cell id='0' cpus='0-15' memory='67108864' unit='KiB'/><cell id='1' cpus='16-31' memory='67108864' unit='KiB'/></numa>"));
    }

    @Test
    public void addNumaCellsKeepsTheThreadsPerCoreThatDivideACell() {
        GuestNumaPlan plan = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 32, 128, "strict"), new HashMap<>());
        CpuModeDef cpuMode = new CpuModeDef();

        libvirtComputingResource.addNumaCells(cpuMode, new GuestResourceDef(), plan, Collections.singletonMap(VmDetailConstants.CPU_THREAD_PER_CORE, "2"));

        Assert.assertEquals(2, cpuMode.getSockets());
        Assert.assertEquals(8, cpuMode.getCoresPerSocket());
        Assert.assertEquals(2, cpuMode.getThreadsPerCore());

        cpuMode = new CpuModeDef();
        libvirtComputingResource.addNumaCells(cpuMode, new GuestResourceDef(), plan, Collections.singletonMap(VmDetailConstants.CPU_THREAD_PER_CORE, "3"));

        Assert.assertEquals(16, cpuMode.getCoresPerSocket());
        Assert.assertEquals(1, cpuMode.getThreadsPerCore());
    }

    @Test
    public void addNumaCellsMovesTheHotAddCellIntoTheCpuDefinition() {
        CpuModeDef cpuMode = new CpuModeDef();
        cpuMode.setTopology(4, 1, 2);
        GuestResourceDef guestResource = new GuestResourceDef();
        guestResource.setCurrentMem(4 * GIB_IN_KIB);
        guestResource.setMaxMemory(8 * GIB_IN_KIB);
        guestResource.setVcpuNum(4);
        guestResource.setMaxVcpuNum(8);

        libvirtComputingResource.addNumaCells(cpuMode, guestResource, null, null);

        Assert.assertEquals(1, cpuMode.getNumaCellCount());
        Assert.assertTrue(cpuMode.toString(), cpuMode.toString().contains("<numa><cell id='0' cpus='0-7' memory='4194304' unit='KiB'/></numa>"));
        Assert.assertEquals(2, cpuMode.getSockets());
        Assert.assertFalse(guestResource.toString().contains("<cpu>"));
        Assert.assertTrue(guestResource.toString().contains("<maxMemory"));
    }

    @Test
    public void addNumaCellsAddsNoCellToAPlainVm() {
        CpuModeDef cpuMode = new CpuModeDef();
        GuestResourceDef guestResource = new GuestResourceDef();
        guestResource.setCurrentMem(4 * GIB_IN_KIB);
        guestResource.setMaxMemory(4 * GIB_IN_KIB);
        guestResource.setVcpuNum(4);
        guestResource.setMaxVcpuNum(4);

        libvirtComputingResource.addNumaCells(cpuMode, guestResource, null, null);

        Assert.assertEquals(0, cpuMode.getNumaCellCount());
    }

    @Test
    public void pinVcpusToHostNodesPinsEachCellToItsHostNode() {
        GuestNumaPlan plan = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 32, 128, "strict"), new HashMap<>());
        CpuTuneDef cpuTune = new CpuTuneDef();

        libvirtComputingResource.pinVcpusToHostNodes(cpuTune, plan);

        Assert.assertEquals(32, cpuTune.getVcpuPins().size());
        Assert.assertEquals("0-9,20-29", cpuTune.getVcpuPins().get(0));
        Assert.assertEquals("0-9,20-29", cpuTune.getVcpuPins().get(15));
        Assert.assertEquals("10-19,30-39", cpuTune.getVcpuPins().get(16));
        Assert.assertEquals("10-19,30-39", cpuTune.getVcpuPins().get(31));
    }

    @Test
    public void pinVcpusToHostNodesDoesNothingWithoutAPlanOrWithPinningOff() {
        CpuTuneDef cpuTune = new CpuTuneDef();
        libvirtComputingResource.pinVcpusToHostNodes(cpuTune, null);
        Assert.assertTrue(cpuTune.getVcpuPins().isEmpty());

        VirtualMachineTO to = createVm(VirtualMachine.Type.User, 8, 32, "strict");
        to.getDetails().put(NumaSettings.PIN, "none");
        libvirtComputingResource.pinVcpusToHostNodes(cpuTune, libvirtComputingResource.createGuestNumaPlan(to, new HashMap<>()));
        Assert.assertTrue(cpuTune.getVcpuPins().isEmpty());
    }

    @Test
    public void createNumaTuneDefUsesThePolicyAsTheMemoryMode() {
        GuestNumaPlan strict = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 32, 128, "strict"), new HashMap<>());
        GuestNumaPlan preferred = libvirtComputingResource.createGuestNumaPlan(createVm(VirtualMachine.Type.User, 8, 32, "preferred"), new HashMap<>());

        Assert.assertEquals("<numatune>\n<memory mode='strict' nodeset='0,1'/>\n<memnode cellid='0' mode='strict' nodeset='0'/>\n<memnode cellid='1' mode='strict' nodeset='1'/>\n</numatune>\n",
                libvirtComputingResource.createNumaTuneDef(strict).toString());
        Assert.assertEquals("<numatune>\n<memory mode='preferred' nodeset='0'/>\n<memnode cellid='0' mode='preferred' nodeset='0'/>\n</numatune>\n",
                libvirtComputingResource.createNumaTuneDef(preferred).toString());
    }
}
