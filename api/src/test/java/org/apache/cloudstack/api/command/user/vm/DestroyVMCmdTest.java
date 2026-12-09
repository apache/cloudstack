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
package org.apache.cloudstack.api.command.user.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.apache.cloudstack.api.ResponseGenerator;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.apache.cloudstack.context.CallContext;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.ConcurrentOperationException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.utils.db.EntityManager;
import com.cloud.uservm.UserVm;
import com.cloud.vm.UserVmService;
import com.cloud.vm.VirtualMachine;

@RunWith(MockitoJUnitRunner.class)
public class DestroyVMCmdTest {

    private static final long VM_ID = 42L;
    private static final String VM_UUID = "a5d1c7b6-0d4e-4b8e-9f43-5a2b1c3d4e5f";

    private final DestroyVMCmd cmd = new DestroyVMCmd();
    private final EntityManager entityManager = mock(EntityManager.class);
    private final UserVmService userVmService = mock(UserVmService.class);
    private final ResponseGenerator responseGenerator = mock(ResponseGenerator.class);

    @Before
    public void setUp() {
        ReflectionTestUtils.setField(cmd, "id", VM_ID);
        cmd._entityMgr = entityManager;
        cmd._userVmService = userVmService;
        cmd._responseGenerator = responseGenerator;
    }

    @Test
    public void testGetEventDescriptionUsesUuidOfRemovedVm() {
        VirtualMachine vm = mock(VirtualMachine.class);
        when(vm.getUuid()).thenReturn(VM_UUID);
        when(entityManager.findByIdIncludingRemoved(VirtualMachine.class, VM_ID)).thenReturn(vm);

        assertEquals("destroying Instance: " + VM_UUID, cmd.getEventDescription());
    }

    @Test
    public void testGetEventDescriptionFallsBackToIdWhenVmIsNotFound() {
        when(entityManager.findByIdIncludingRemoved(VirtualMachine.class, VM_ID)).thenReturn(null);

        assertEquals("destroying Instance: " + VM_ID, cmd.getEventDescription());
    }

    @Test
    public void testExecuteSetsEventDetailsAndResponse() throws ResourceUnavailableException, ConcurrentOperationException {
        VirtualMachine vm = mock(VirtualMachine.class);
        when(vm.getUuid()).thenReturn(VM_UUID);
        when(entityManager.findByIdIncludingRemoved(VirtualMachine.class, VM_ID)).thenReturn(vm);
        UserVm destroyedVm = mock(UserVm.class);
        when(userVmService.destroyVm(cmd)).thenReturn(destroyedVm);
        UserVmResponse vmResponse = new UserVmResponse();
        when(responseGenerator.createUserVmResponse(any(), eq("virtualmachine"), any(UserVm.class))).thenReturn(List.of(vmResponse));
        CallContext callContext = mock(CallContext.class);
        try (MockedStatic<CallContext> mockedCallContext = mockStatic(CallContext.class)) {
            mockedCallContext.when(CallContext::current).thenReturn(callContext);

            cmd.execute();

            verify(callContext).setEventDetails("Vm Id: " + VM_UUID);
            assertEquals(vmResponse, cmd.getResponseObject());
        }
    }

    @Test
    public void testExecuteFailsWhenNoVmIsReturned() throws ResourceUnavailableException, ConcurrentOperationException {
        when(entityManager.findByIdIncludingRemoved(VirtualMachine.class, VM_ID)).thenReturn(null);
        when(userVmService.destroyVm(cmd)).thenReturn(null);
        CallContext callContext = mock(CallContext.class);
        try (MockedStatic<CallContext> mockedCallContext = mockStatic(CallContext.class)) {
            mockedCallContext.when(CallContext::current).thenReturn(callContext);

            assertThrows(ServerApiException.class, cmd::execute);
            verify(callContext).setEventDetails("Vm Id: " + VM_ID);
        }
    }
}
