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
package com.cloud.vm;

import static org.mockito.Mockito.when;

import java.util.HashMap;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.agent.api.MigrateCommand;
import com.cloud.agent.api.PrepareForMigrationAnswer;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.api.query.dao.UserVmJoinDao;
import com.cloud.deploy.DeployDestination;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.storage.GuestOSCategoryVO;
import com.cloud.storage.GuestOSVO;
import com.cloud.storage.dao.GuestOSCategoryDao;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.vm.dao.VMInstanceDao;

@RunWith(MockitoJUnitRunner.class)
public class VirtualMachineManagerImplMigrationIpTest {

    private static final long SRC = 7L;
    private static final long DST = 5L;

    @Mock
    private HostDetailsDao hostDetailsDao;

    @InjectMocks
    private VirtualMachineManagerImpl virtualMachineManagerImpl = new VirtualMachineManagerImpl();

    private VMInstanceVO kvmVm() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vm.getHostId()).thenReturn(SRC);
        return vm;
    }

    private Host hostWithId(long id) {
        Host host = Mockito.mock(Host.class);
        when(host.getId()).thenReturn(id);
        return host;
    }

    private void stubMigrationIp(long hostId, String value) {
        DetailVO detail = Mockito.mock(DetailVO.class);
        when(detail.getValue()).thenReturn(value);
        when(hostDetailsDao.findDetail(hostId, Host.HOST_MIGRATION_IP)).thenReturn(detail);
    }

    @Test
    public void usesDedicatedIpWhenBothHostsHaveMigrationNetwork() {
        stubMigrationIp(SRC, "10.0.7.7");
        stubMigrationIp(DST, "192.0.2.17");
        Assert.assertEquals("192.0.2.17", virtualMachineManagerImpl.resolveMigrationIp(kvmVm(), hostWithId(DST)));
    }

    @Test
    public void returnsNullWhenSourceHasNoMigrationNetwork() {
        when(hostDetailsDao.findDetail(SRC, Host.HOST_MIGRATION_IP)).thenReturn(null);
        Assert.assertNull(virtualMachineManagerImpl.resolveMigrationIp(kvmVm(), hostWithId(DST)));
    }

    @Test
    public void returnsNullWhenDestinationHasNoMigrationNetwork() {
        stubMigrationIp(SRC, "10.0.7.7");
        when(hostDetailsDao.findDetail(DST, Host.HOST_MIGRATION_IP)).thenReturn(null);
        Assert.assertNull(virtualMachineManagerImpl.resolveMigrationIp(kvmVm(), hostWithId(DST)));
    }

    @Test
    public void returnsNullWhenDestinationMigrationIpBlank() {
        stubMigrationIp(SRC, "10.0.7.7");
        stubMigrationIp(DST, "   ");
        Assert.assertNull(virtualMachineManagerImpl.resolveMigrationIp(kvmVm(), hostWithId(DST)));
    }

    @Test
    public void returnsNullForNonKvmWithoutQueryingHostDetails() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.VMware);

        Assert.assertNull(virtualMachineManagerImpl.resolveMigrationIp(vm, Mockito.mock(Host.class)));
        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void preflightChecksSourceWhenResolvedIpBlankAndSourceUsesMigrationNetwork() {
        stubMigrationIp(SRC, "10.0.7.7");

        // resolved IP is blank (destination lacks a migration network): preflight checks only the source,
        // reusing the caller's resolved IP rather than re-resolving (no destination lookup).
        virtualMachineManagerImpl.preflightMigrationNetwork(kvmVm(), hostWithId(DST), "");

        Mockito.verify(hostDetailsDao, Mockito.times(1)).findDetail(SRC, Host.HOST_MIGRATION_IP);
        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(DST, Host.HOST_MIGRATION_IP);
    }

    @Test
    public void preflightSkipsWhenResolvedIpPresent() {
        virtualMachineManagerImpl.preflightMigrationNetwork(kvmVm(), hostWithId(DST), "192.0.2.17");
        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void preflightSkipsNonKvmWithoutQueryingHostDetails() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.VMware);

        virtualMachineManagerImpl.preflightMigrationNetwork(vm, Mockito.mock(Host.class), "");

        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void returnsNullForKvmVmWithoutSourceHost() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vm.getHostId()).thenReturn(null);

        Assert.assertNull(virtualMachineManagerImpl.resolveMigrationIp(vm, Mockito.mock(Host.class)));
        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void preflightSkipsKvmVmWithoutSourceHost() {
        VMInstanceVO vm = Mockito.mock(VMInstanceVO.class);
        when(vm.getHypervisorType()).thenReturn(HypervisorType.KVM);
        when(vm.getHostId()).thenReturn(null);

        virtualMachineManagerImpl.preflightMigrationNetwork(vm, Mockito.mock(Host.class), null);

        Mockito.verify(hostDetailsDao, Mockito.never()).findDetail(Mockito.anyLong(), Mockito.anyString());
    }

    @Test
    public void preflightOnlyChecksSourceWhenSourceHasNoMigrationNetwork() {
        when(hostDetailsDao.findDetail(SRC, Host.HOST_MIGRATION_IP)).thenReturn(null);

        virtualMachineManagerImpl.preflightMigrationNetwork(kvmVm(), hostWithId(DST), null);

        Mockito.verify(hostDetailsDao).findDetail(SRC, Host.HOST_MIGRATION_IP);
        Mockito.verifyNoMoreInteractions(hostDetailsDao);
    }

    @Test
    public void preflightOnlyChecksSourceWhenSourceMigrationIpBlank() {
        stubMigrationIp(SRC, " ");

        virtualMachineManagerImpl.preflightMigrationNetwork(kvmVm(), hostWithId(DST), null);

        Mockito.verify(hostDetailsDao).findDetail(SRC, Host.HOST_MIGRATION_IP);
        Mockito.verifyNoMoreInteractions(hostDetailsDao);
    }

    private VMInstanceVO kvmVmForMigration() {
        VMInstanceVO vm = kvmVm();
        when(vm.getId()).thenReturn(3L);
        when(vm.getGuestOSId()).thenReturn(4L);
        when(vm.getInstanceName()).thenReturn("i-2-3-VM");
        when(vm.getDataCenterId()).thenReturn(1L);
        return vm;
    }

    private DeployDestination destinationOn(long hostId) {
        Host host = hostWithId(hostId);
        when(host.getPrivateIpAddress()).thenReturn("10.1.1.5");
        DeployDestination dest = Mockito.mock(DeployDestination.class);
        when(dest.getHost()).thenReturn(host);
        return dest;
    }

    private MigrateCommand buildMigrateCommand(VMInstanceVO vm, DeployDestination dest) {
        GuestOSVO guestOs = Mockito.mock(GuestOSVO.class);
        when(guestOs.getCategoryId()).thenReturn(6L);
        GuestOSDao guestOsDao = Mockito.mock(GuestOSDao.class);
        when(guestOsDao.findById(4L)).thenReturn(guestOs);
        GuestOSCategoryVO category = Mockito.mock(GuestOSCategoryVO.class);
        when(category.getName()).thenReturn("Ubuntu");
        GuestOSCategoryDao guestOsCategoryDao = Mockito.mock(GuestOSCategoryDao.class);
        when(guestOsCategoryDao.findById(6L)).thenReturn(category);
        ReflectionTestUtils.setField(virtualMachineManagerImpl, "_guestOsDao", guestOsDao);
        ReflectionTestUtils.setField(virtualMachineManagerImpl, "_guestOsCategoryDao", guestOsCategoryDao);
        ReflectionTestUtils.setField(virtualMachineManagerImpl, "userVmJoinDao", Mockito.mock(UserVmJoinDao.class));
        ReflectionTestUtils.setField(virtualMachineManagerImpl, "_vmDao", Mockito.mock(VMInstanceDao.class));

        return virtualMachineManagerImpl.buildMigrateCommand(vm, Mockito.mock(VirtualMachineTO.class), dest,
                Mockito.mock(PrepareForMigrationAnswer.class), new HashMap<>());
    }

    @Test
    public void buildMigrateCommandTargetsTheDestinationMigrationIpWhenBothHostsHaveOne() {
        stubMigrationIp(SRC, "10.0.7.7");
        stubMigrationIp(DST, "192.0.2.17");

        MigrateCommand command = buildMigrateCommand(kvmVmForMigration(), destinationOn(DST));

        Assert.assertEquals("192.0.2.17", command.getMigrateIp());
        Assert.assertEquals("10.1.1.5", command.getDestinationIp());
        Assert.assertEquals("Disabled", command.getMigrationEncryptionPolicy());
    }

    @Test
    public void buildMigrateCommandKeepsTheManagementIpWhenTheDestinationHasNoMigrationNetwork() {
        stubMigrationIp(SRC, "10.0.7.7");

        MigrateCommand command = buildMigrateCommand(kvmVmForMigration(), destinationOn(DST));

        Assert.assertNull(command.getMigrateIp());
        Assert.assertEquals("10.1.1.5", command.getDestinationIp());
        Mockito.verify(hostDetailsDao, Mockito.times(2)).findDetail(SRC, Host.HOST_MIGRATION_IP);
    }
}
