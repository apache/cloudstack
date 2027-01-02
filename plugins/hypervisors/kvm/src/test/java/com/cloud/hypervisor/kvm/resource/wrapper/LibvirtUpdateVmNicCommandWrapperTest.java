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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.UpdateVmNicCommand;
import com.cloud.agent.api.to.NicTO;
import com.cloud.exception.InternalErrorException;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.hypervisor.kvm.resource.LibvirtVMDef.InterfaceDef;
import com.cloud.hypervisor.kvm.resource.VifDriver;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtUpdateVmNicCommandWrapperTest {

    private static final String VM_NAME = "i-2-3-VM";
    private static final String MAC = "02:00:00:00:00:01";

    @Mock
    private LibvirtComputingResource libvirtComputingResource;
    @Mock
    private VifDriver vifDriver;
    @Mock
    private Domain domain;
    @Mock
    private InterfaceDef liveInterface;
    @Mock
    private NicTO nic;

    @Before
    public void setUp() throws Exception {
        LibvirtUtilitiesHelper helper = mock(LibvirtUtilitiesHelper.class);
        Connect conn = mock(Connect.class);
        when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(helper);
        when(helper.getConnectionByVmName(VM_NAME)).thenReturn(conn);
        when(libvirtComputingResource.getDomain(conn, VM_NAME)).thenReturn(domain);
        when(libvirtComputingResource.getInterface(conn, VM_NAME, MAC)).thenReturn(liveInterface);
    }

    private Answer execute(boolean enabled, NicTO nicTo) {
        UpdateVmNicCommand command = new UpdateVmNicCommand(MAC, VM_NAME, enabled);
        command.setNic(nicTo);
        return new LibvirtUpdateVmNicCommandWrapper().execute(command, libvirtComputingResource);
    }

    private void useVifDriver() {
        when(libvirtComputingResource.getVifDriver(any(), any())).thenReturn(vifDriver);
    }

    @Test
    public void appliesVlanMembershipBeforeRaisingTheLink() throws Exception {
        useVifDriver();

        assertTrue(execute(true, nic).getResult());

        InOrder order = inOrder(vifDriver, liveInterface);
        order.verify(vifDriver).ensureVlanTrunkMembership(liveInterface, nic);
        order.verify(liveInterface).setLinkStateUp(true);
    }

    @Test
    public void leavesTheLinkDownWhenVlanMembershipFails() throws Exception {
        useVifDriver();
        doThrow(new InternalErrorException("bridge failed")).when(vifDriver).ensureVlanTrunkMembership(liveInterface, nic);

        assertFalse(execute(true, nic).getResult());

        verify(liveInterface, never()).setLinkStateUp(true);
    }

    @Test
    public void disablingDoesNotTouchVlanMembership() {
        assertTrue(execute(false, nic).getResult());

        verifyNoInteractions(vifDriver);
        verify(liveInterface).setLinkStateUp(false);
    }

    @Test
    public void raisesTheLinkWhenNoNicDetailsAreSent() {
        assertTrue(execute(true, null).getResult());

        verify(liveInterface).setLinkStateUp(true);
    }
}
