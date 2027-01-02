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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.libvirt.Connect;
import org.libvirt.Domain;
import org.libvirt.DomainInfo;
import org.libvirt.DomainInfo.DomainState;
import org.libvirt.Error.ErrorNumber;
import org.libvirt.LibvirtException;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import com.cloud.agent.api.CheckVirtualMachineAnswer;
import com.cloud.agent.api.CheckVirtualMachineCommand;
import com.cloud.hypervisor.kvm.resource.LibvirtComputingResource;
import com.cloud.vm.VirtualMachine.PowerState;

@RunWith(MockitoJUnitRunner.class)
public class LibvirtCheckVirtualMachineCommandWrapperTest {

    private static final String VM_NAME = "i-2-3-VM";

    @Mock
    private LibvirtComputingResource libvirtComputingResource;
    @Mock
    private LibvirtUtilitiesHelper libvirtUtilitiesHelper;
    @Mock
    private Connect conn;
    @Mock
    private Domain domain;

    private LibvirtCheckVirtualMachineCommandWrapper wrapper;
    private CheckVirtualMachineCommand command;

    @Before
    public void setUp() throws LibvirtException {
        wrapper = new LibvirtCheckVirtualMachineCommandWrapper();
        command = new CheckVirtualMachineCommand(VM_NAME);

        when(libvirtComputingResource.getLibvirtUtilitiesHelper()).thenReturn(libvirtUtilitiesHelper);
        when(libvirtUtilitiesHelper.getConnectionByVmName(VM_NAME)).thenReturn(conn);
    }

    @Test
    public void testExecuteVmPoweredOnReturnsStateAndVncPort() throws LibvirtException {
        DomainInfo domainInfo = new DomainInfo();
        domainInfo.state = DomainState.VIR_DOMAIN_RUNNING;

        when(libvirtComputingResource.getVncPort(conn, VM_NAME)).thenReturn(5900);
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenReturn(domainInfo);
        when(libvirtComputingResource.convertToPowerState(domainInfo.state)).thenReturn(PowerState.PowerOn);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        assertEquals(PowerState.PowerOn, answer.getState());
        assertEquals(Integer.valueOf(5900), answer.getVncPort());
    }

    @Test
    public void testExecuteVmPausedReturnsPowerUnknown() throws LibvirtException {
        DomainInfo domainInfo = new DomainInfo();
        domainInfo.state = DomainState.VIR_DOMAIN_PAUSED;

        when(libvirtComputingResource.getVncPort(conn, VM_NAME)).thenReturn(5901);
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenReturn(domainInfo);
        when(libvirtComputingResource.convertToPowerState(domainInfo.state)).thenReturn(PowerState.PowerOn);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        assertEquals(PowerState.PowerUnknown, answer.getState());
        assertEquals(Integer.valueOf(5901), answer.getVncPort());
        assertNull(answer.getConfirmedNotRunning());
    }

    @Test
    public void testExecuteVmPoweredOffReturnsStateWithNullVncPort() throws LibvirtException {
        domainIs(DomainState.VIR_DOMAIN_SHUTOFF);
        when(libvirtComputingResource.convertToPowerState(DomainState.VIR_DOMAIN_SHUTOFF)).thenReturn(PowerState.PowerOff);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        assertEquals(PowerState.PowerOff, answer.getState());
        assertNull(answer.getVncPort());
        assertEquals(Boolean.TRUE, answer.getConfirmedNotRunning());
    }

    @Test
    public void testExecuteVmStateUnknownReturnsStateWithNullVncPort() throws LibvirtException {
        domainIs(DomainState.VIR_DOMAIN_NOSTATE);
        when(libvirtComputingResource.convertToPowerState(DomainState.VIR_DOMAIN_NOSTATE)).thenReturn(PowerState.PowerUnknown);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        assertEquals(PowerState.PowerUnknown, answer.getState());
        assertNull(answer.getVncPort());
    }

    @Test
    public void testExecuteVmPoweredOnWithNullVncPort() throws LibvirtException {
        DomainInfo domainInfo = new DomainInfo();
        domainInfo.state = DomainState.VIR_DOMAIN_RUNNING;

        when(libvirtComputingResource.getVncPort(conn, VM_NAME)).thenReturn(null);
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenReturn(domainInfo);
        when(libvirtComputingResource.convertToPowerState(domainInfo.state)).thenReturn(PowerState.PowerOn);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertTrue(answer.getResult());
        assertEquals(PowerState.PowerOn, answer.getState());
        assertNull(answer.getVncPort());
    }

    @Test
    public void testExecuteLibvirtExceptionOnGetConnectionReturnsFailure() throws LibvirtException {
        LibvirtException libvirtException = mock(LibvirtException.class);
        when(libvirtException.getMessage()).thenReturn("Connection refused");
        when(libvirtUtilitiesHelper.getConnectionByVmName(VM_NAME)).thenThrow(libvirtException);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertFalse(answer.getResult());
        assertEquals("Connection refused", answer.getDetails());
    }

    @Test
    public void testExecuteLibvirtExceptionOnGetVncPortReturnsFailure() throws LibvirtException {
        LibvirtException libvirtException = mock(LibvirtException.class);
        when(libvirtException.getMessage()).thenReturn("VNC port error");
        domainIs(DomainState.VIR_DOMAIN_RUNNING);
        when(libvirtComputingResource.convertToPowerState(DomainState.VIR_DOMAIN_RUNNING)).thenReturn(PowerState.PowerOn);
        when(libvirtComputingResource.getVncPort(conn, VM_NAME)).thenThrow(libvirtException);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertFalse(answer.getResult());
        assertEquals("VNC port error", answer.getDetails());
    }

    @Test
    public void testExecuteLibvirtExceptionOnDomainLookupReturnsFailure() throws LibvirtException {
        LibvirtException libvirtException = mock(LibvirtException.class);
        when(libvirtException.getMessage()).thenReturn("Domain not found");
        when(conn.domainLookupByName(VM_NAME)).thenThrow(libvirtException);

        CheckVirtualMachineAnswer answer = (CheckVirtualMachineAnswer) wrapper.execute(command, libvirtComputingResource);

        assertFalse(answer.getResult());
        assertEquals("Domain not found", answer.getDetails());
    }

    @Test
    public void testExecuteCallsGetLibvirtUtilitiesHelper() throws LibvirtException {
        domainIs(DomainState.VIR_DOMAIN_SHUTOFF);
        when(libvirtComputingResource.convertToPowerState(DomainState.VIR_DOMAIN_SHUTOFF)).thenReturn(PowerState.PowerOff);

        wrapper.execute(command, libvirtComputingResource);

        verify(libvirtComputingResource).getLibvirtUtilitiesHelper();
        verify(libvirtUtilitiesHelper).getConnectionByVmName(VM_NAME);
    }

    private LibvirtComputingResource realResource() throws LibvirtException {
        LibvirtComputingResource resource = spy(new LibvirtComputingResource());
        doReturn(libvirtUtilitiesHelper).when(resource).getLibvirtUtilitiesHelper();
        return resource;
    }

    private void domainIs(DomainState state) throws LibvirtException {
        DomainInfo domainInfo = new DomainInfo();
        domainInfo.state = state;
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenReturn(domainInfo);
    }

    private CheckVirtualMachineAnswer check(LibvirtComputingResource resource) {
        return (CheckVirtualMachineAnswer) wrapper.execute(command, resource);
    }

    private LibvirtException libvirtFailure(ErrorNumber errorNumber) {
        org.libvirt.Error error = mock(org.libvirt.Error.class);
        Mockito.lenient().when(error.getCode()).thenReturn(errorNumber);
        LibvirtException failure = mock(LibvirtException.class);
        Mockito.lenient().when(failure.getError()).thenReturn(error);
        Mockito.lenient().when(failure.getMessage()).thenReturn(errorNumber.name());
        // the spy reads the stack trace of an exception that a real method logs
        Mockito.lenient().when(failure.getStackTrace()).thenReturn(new StackTraceElement[0]);
        return failure;
    }

    private void domainIsMissing() throws LibvirtException {
        LibvirtException gone = libvirtFailure(ErrorNumber.VIR_ERR_NO_DOMAIN);
        when(conn.domainLookupByName(VM_NAME)).thenThrow(gone);
    }

    private static void assertAnswer(CheckVirtualMachineAnswer answer, PowerState state, Boolean confirmedNotRunning) {
        assertTrue(answer.getResult());
        assertEquals(state, answer.getState());
        assertEquals(confirmedNotRunning, answer.getConfirmedNotRunning());
    }

    @Test
    public void missingDomainIsConfirmedNotRunning() throws LibvirtException {
        LibvirtComputingResource resource = realResource();
        domainIsMissing();

        assertAnswer(check(resource), PowerState.PowerOff, Boolean.TRUE);
    }

    @Test
    public void domainThatIsShuttingDownIsOffButNotConfirmed() throws LibvirtException {
        LibvirtComputingResource resource = realResource();
        domainIs(DomainState.VIR_DOMAIN_SHUTDOWN);

        assertAnswer(check(resource), PowerState.PowerOff, null);
    }

    @Test
    public void crashedDomainIsNotConfirmed() throws LibvirtException {
        LibvirtComputingResource resource = realResource();
        domainIs(DomainState.VIR_DOMAIN_CRASHED);

        assertAnswer(check(resource), PowerState.PowerUnknown, null);
    }

    @Test
    public void domainThatDisappearsDuringTheCheckIsAnsweredAsMissing() throws LibvirtException {
        LibvirtComputingResource resource = realResource();
        LibvirtException gone = libvirtFailure(ErrorNumber.VIR_ERR_NO_DOMAIN);
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenThrow(gone);

        CheckVirtualMachineAnswer answer = check(resource);

        assertAnswer(answer, PowerState.PowerOff, Boolean.TRUE);
        assertNull(answer.getVncPort());
        verify(domain).free();
    }

    @Test
    public void domainIsFreedWhenItsStateCannotBeRead() throws LibvirtException {
        LibvirtException failure = libvirtFailure(ErrorNumber.VIR_ERR_INTERNAL_ERROR);
        when(conn.domainLookupByName(VM_NAME)).thenReturn(domain);
        when(domain.getInfo()).thenThrow(failure);

        CheckVirtualMachineAnswer answer = check(libvirtComputingResource);

        assertFalse(answer.getResult());
        verify(domain).free();
    }
}
