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
package org.apache.cloudstack.api.command.admin.vm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.impl.ConfigDepotImpl;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.cloud.configuration.ConfigurationService;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.user.Account;
import com.cloud.utils.db.UUIDManager;
import com.cloud.vm.UserVmService;
import com.cloud.vm.VirtualMachine;

public class AssignVMCmdTest {

    private static final String VM_UUID = "8f6c1c9e-3a2b-4d5e-9f01-23456789abcd";
    private static final String GENERIC_MESSAGE = "Failed to move Instance [" + VM_UUID + "].";
    private static final String DETAILED_MESSAGE = "Failed to move Instance [" + VM_UUID + "]: account over resource limit";

    private AssignVMCmd assignVMCmd;
    private UserVmService userVmService;
    private ConfigDepotImpl configDepot;
    private Account caller;
    private MockedStatic<CallContext> callContextMocked;

    @Before
    public void setUp() {
        assignVMCmd = new AssignVMCmd() {
            @Override
            public Long getVmId() {
                return 1L;
            }
        };

        userVmService = mock(UserVmService.class);
        assignVMCmd._userVmService = userVmService;

        UUIDManager uuidMgr = mock(UUIDManager.class);
        when(uuidMgr.getUuid(VirtualMachine.class, 1L)).thenReturn(VM_UUID);
        assignVMCmd._uuidMgr = uuidMgr;

        configDepot = mock(ConfigDepotImpl.class);
        ConfigKey.init(configDepot);

        caller = mock(Account.class);
        when(caller.getType()).thenReturn(Account.Type.DOMAIN_ADMIN);
        CallContext callContext = mock(CallContext.class);
        when(callContext.getCallingAccount()).thenReturn(caller);
        callContextMocked = Mockito.mockStatic(CallContext.class);
        callContextMocked.when(CallContext::current).thenReturn(callContext);
    }

    @After
    public void tearDown() {
        callContextMocked.close();
        ConfigKey.init(null);
    }

    private void setExposeErrorsToUser(boolean enabled) {
        when(configDepot.getConfigStringValue(ConfigurationService.EXPOSE_ERRORS_TO_USER.key(),
                ConfigKey.Scope.Global, null)).thenReturn(Boolean.toString(enabled));
    }

    private void assertExecuteFails(ApiErrorCode expectedCode, String expectedMessage) {
        try {
            assignVMCmd.execute();
            fail("Expected a ServerApiException to be thrown");
        } catch (ServerApiException e) {
            assertEquals(expectedCode, e.getErrorCode());
            assertEquals(expectedMessage, e.getDescription());
        }
    }

    @Test
    public void testExecuteReturnsGenericMessageToNonRootAdminWhenExposeDisabled() throws Exception {
        setExposeErrorsToUser(false);
        when(userVmService.moveVmToUser(assignVMCmd)).thenThrow(new InvalidParameterValueException("account over resource limit"));

        assertExecuteFails(ApiErrorCode.PARAM_ERROR, GENERIC_MESSAGE);
    }

    @Test
    public void testExecuteReturnsDetailedMessageToNonRootAdminWhenExposeEnabled() throws Exception {
        setExposeErrorsToUser(true);
        when(userVmService.moveVmToUser(assignVMCmd)).thenThrow(new InvalidParameterValueException("account over resource limit"));

        assertExecuteFails(ApiErrorCode.PARAM_ERROR, DETAILED_MESSAGE);
    }

    @Test
    public void testExecuteReturnsDetailedMessageToRootAdminWhenExposeDisabled() throws Exception {
        setExposeErrorsToUser(false);
        when(caller.getType()).thenReturn(Account.Type.ADMIN);
        when(userVmService.moveVmToUser(assignVMCmd)).thenThrow(new InvalidParameterValueException("account over resource limit"));

        assertExecuteFails(ApiErrorCode.PARAM_ERROR, DETAILED_MESSAGE);
    }

    @Test
    public void testExecuteReturnsGenericMessageForNonParamExceptionEvenWhenExposeEnabled() throws Exception {
        setExposeErrorsToUser(true);
        when(caller.getType()).thenReturn(Account.Type.ADMIN);
        when(userVmService.moveVmToUser(assignVMCmd)).thenThrow(new ResourceUnavailableException("host unreachable", AssignVMCmd.class, 1L));

        assertExecuteFails(ApiErrorCode.INTERNAL_ERROR, GENERIC_MESSAGE);
    }
}
