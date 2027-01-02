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
package org.apache.cloudstack.cluster;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.cloudstack.affinity.AffinityGroupVMMapVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.hypervisor.Hypervisor;
import com.cloud.network.Networks;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.vm.NicVO;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.vm.VMInstanceVO;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * Working out where a VM could go is the expensive part of DRS planning, so VMs that would get the
 * same answer share the work. These check what counts as the same answer.
 */
@RunWith(MockitoJUnitRunner.class)
public class ClusterDrsEquivalenceTest {

    @Mock
    private VolumeDao volumeDao;

    @Mock
    private AffinityGroupVMMapDao affinityGroupVMMapDao;

    @Mock
    private ServiceOfferingDao serviceOfferingDao;

    @Mock
    private VMInstanceDetailsDao vmInstanceDetailsDao;

    @Mock
    private NicDao nicDao;

    @Mock
    private NetworkDao networkDao;

    @InjectMocks
    private ClusterDrsServiceImpl service = new ClusterDrsServiceImpl();

    private VMInstanceVO vm(long id, long offeringId, long templateId, Long hostId, Long... poolIds) {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        Mockito.lenient().when(vm.getId()).thenReturn(id);
        Mockito.lenient().when(vm.getServiceOfferingId()).thenReturn(offeringId);
        Mockito.lenient().when(vm.getTemplateId()).thenReturn(templateId);
        Mockito.lenient().when(vm.getHostId()).thenReturn(hostId);
        Mockito.lenient().when(vm.getHypervisorType()).thenReturn(Hypervisor.HypervisorType.KVM);

        List<VolumeVO> volumes = Arrays.stream(poolIds).map(poolId -> {
            VolumeVO volume = Mockito.mock(VolumeVO.class);
            Mockito.lenient().when(volume.getPoolId()).thenReturn(poolId);
            return volume;
        }).collect(java.util.stream.Collectors.toList());
        Mockito.lenient().when(volumeDao.findCreatedByInstance(id)).thenReturn(volumes);
        Mockito.lenient().when(affinityGroupVMMapDao.listByInstanceId(id)).thenReturn(Collections.emptyList());

        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.lenient().when(offering.isDynamic()).thenReturn(false);
        Mockito.lenient().when(serviceOfferingDao.findByIdIncludingRemoved(id, offeringId)).thenReturn(offering);
        Mockito.lenient().when(vmInstanceDetailsDao.listDetailsKeyPairs(id)).thenReturn(Collections.emptyMap());
        return vm;
    }

    private void offeringIsDynamic(long vmId, long offeringId) {
        ServiceOfferingVO offering = Mockito.mock(ServiceOfferingVO.class);
        Mockito.when(offering.isDynamic()).thenReturn(true);
        Mockito.when(serviceOfferingDao.findByIdIncludingRemoved(vmId, offeringId)).thenReturn(offering);
    }

    private void vmHasDetail(long vmId, String key, String value) {
        Mockito.when(vmInstanceDetailsDao.listDetailsKeyPairs(vmId))
                .thenReturn(java.util.Map.of(key, value));
    }

    @Test
    public void testIdenticalVmsShareOnePass() {
        assertEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 30L, 40L)));
    }

    @Test
    public void testVolumeOrderDoesNotMatter() {
        assertEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L, 41L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 30L, 41L, 40L)));
    }

    @Test
    public void testDifferentOfferingIsADifferentAnswer() {
        assertNotEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 11L, 20L, 30L, 40L)));
    }

    @Test
    public void testDifferentCurrentHostIsADifferentAnswer() {
        assertNotEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 31L, 40L)));
    }

    @Test
    public void testDifferentStorageIsADifferentAnswer() {
        assertNotEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 30L, 42L)));
    }

    @Test
    public void testDifferentTemplateIsADifferentAnswer() {
        assertNotEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 21L, 30L, 40L)));
    }

    @Test
    public void testDifferentAffinityGroupsIsADifferentAnswer() {
        VMInstanceVO grouped = vm(1L, 10L, 20L, 30L, 40L);
        AffinityGroupVMMapVO mapping = Mockito.mock(AffinityGroupVMMapVO.class);
        Mockito.when(mapping.getAffinityGroupId()).thenReturn(99L);
        Mockito.when(affinityGroupVMMapDao.listByInstanceId(1L)).thenReturn(Collections.singletonList(mapping));

        assertNotEquals("a VM in an affinity group cannot reuse an ungrouped VM's candidate hosts",
                service.migrationEquivalenceKey(grouped),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 30L, 40L)));
    }

    @Test
    public void testDifferentAccountIsADifferentAnswer() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        Mockito.when(a.getAccountId()).thenReturn(5L);
        Mockito.when(b.getAccountId()).thenReturn(6L);

        assertNotEquals("hosts dedicated to one account are not open to another account's VMs",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testDifferentDomainIsADifferentAnswer() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        Mockito.when(a.getDomainId()).thenReturn(7L);
        Mockito.when(b.getDomainId()).thenReturn(8L);

        assertNotEquals("hosts dedicated to one domain are not open to another domain's VMs",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testVolumesOnTheSamePoolButDifferentDiskOfferingsAreNotGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        VolumeVO differentOffering = Mockito.mock(VolumeVO.class);
        Mockito.when(differentOffering.getPoolId()).thenReturn(40L);
        Mockito.when(differentOffering.getDiskOfferingId()).thenReturn(99L);
        Mockito.when(volumeDao.findCreatedByInstance(2L)).thenReturn(List.of(differentOffering));

        assertNotEquals("storage tags come from the disk offering, so it changes the answer",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testVolumesOfDifferentSizesAreNotGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        VolumeVO resized = Mockito.mock(VolumeVO.class);
        Mockito.when(resized.getPoolId()).thenReturn(40L);
        Mockito.when(resized.getSize()).thenReturn(100L << 30);
        Mockito.when(volumeDao.findCreatedByInstance(2L)).thenReturn(List.of(resized));

        assertNotEquals("a pool must fit the volume, so its size changes the answer under storage motion",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    /**
     * A dynamic offering takes its size from the VM, so two VMs on the same offering can be wildly different and must
     * not share a candidate host list.
     */
    @Test
    public void testACustomOfferingIsNeverGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        offeringIsDynamic(1L, 10L);
        offeringIsDynamic(2L, 10L);

        assertNotEquals(service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testAVmWithABootModeIsNeverGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        vmHasDetail(1L, "UEFI", "SECURE");

        assertNotEquals("a UEFI VM cannot run everywhere a BIOS VM can",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testAVmWithATrunkNicIsNeverGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        NicVO trunk = Mockito.mock(NicVO.class);
        Mockito.when(trunk.getMultiNetwork()).thenReturn(true);
        Mockito.when(nicDao.listByVmId(1L)).thenReturn(List.of(trunk));

        assertNotEquals("a trunk nic needs a host with VLAN filtering",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testAVmWithAVlan1GuestNicIsNeverGrouped() {
        VMInstanceVO a = vm(1L, 10L, 20L, 30L, 40L);
        VMInstanceVO b = vm(2L, 10L, 20L, 30L, 40L);
        NicVO vlan1 = Mockito.mock(NicVO.class);
        Mockito.when(vlan1.getBroadcastUri()).thenReturn(URI.create("vlan://1"));
        Mockito.when(vlan1.getNetworkId()).thenReturn(50L);
        NetworkVO guest = Mockito.mock(NetworkVO.class);
        Mockito.when(guest.getTrafficType()).thenReturn(Networks.TrafficType.Guest);
        Mockito.when(networkDao.findById(50L)).thenReturn(guest);
        Mockito.when(nicDao.listByVmId(1L)).thenReturn(List.of(vlan1));

        assertNotEquals("a VLAN 1 guest nic needs a host without VLAN filtering",
                service.migrationEquivalenceKey(a), service.migrationEquivalenceKey(b));
    }

    @Test
    public void testAVmWithNoDetailsIsStillGrouped() {
        assertEquals(service.migrationEquivalenceKey(vm(1L, 10L, 20L, 30L, 40L)),
                service.migrationEquivalenceKey(vm(2L, 10L, 20L, 30L, 40L)));
    }
}
