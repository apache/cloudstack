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
package org.apache.cloudstack.api.command.user.bootgroup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;

import org.apache.cloudstack.api.ACL;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.response.InstanceBootGroupResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.vm.bootgroup.InstanceBootGroup;
import org.junit.Test;

import com.cloud.event.EventTypes;
import com.cloud.user.Account;
import com.cloud.utils.exception.CloudRuntimeException;

public class RebootInstanceBootGroupCmdTest extends BaseBootGroupCmdTest {

    private RebootInstanceBootGroupCmd createCmd() throws Exception {
        RebootInstanceBootGroupCmd cmd = new RebootInstanceBootGroupCmd();
        setField(cmd, "instanceBootGroupService", instanceBootGroupService);
        setField(cmd, "id", ENTITY_ID);
        return cmd;
    }

    @Test
    public void testAccessors() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        assertEquals(Long.valueOf(ENTITY_ID), cmd.getId());
    }

    @Test
    public void testGetEntityOwnerId() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        InstanceBootGroup group = mock(InstanceBootGroup.class);
        when(group.getAccountId()).thenReturn(ACCOUNT_ID + 1);
        when(instanceBootGroupService.findInstanceBootGroup(ENTITY_ID)).thenReturn(group);

        assertEquals(ACCOUNT_ID + 1, cmd.getEntityOwnerId());
    }

    @Test
    public void testGetEntityOwnerIdFallsBackToSystemWhenGroupNotFound() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        when(instanceBootGroupService.findInstanceBootGroup(ENTITY_ID)).thenReturn(null);

        assertEquals(Account.ACCOUNT_ID_SYSTEM, cmd.getEntityOwnerId());
    }

    @Test
    public void testGetApiResourceType() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        assertEquals(ApiCommandResourceType.InstanceBootGroup, cmd.getApiResourceType());
        assertEquals(Long.valueOf(ENTITY_ID), cmd.getApiResourceId());
    }

    /**
     * Without a sync object, a reboot and a start/stop (or two reboots) queued for the same boot
     * group are never serialized against each other by the framework's job sync-queue.
     */
    @Test
    public void testGetSyncObjIsKeyedOnTheBootGroupId() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        assertNotNull(cmd.getSyncObjType());
        assertEquals(Long.valueOf(ENTITY_ID), cmd.getSyncObjId());
    }

    @Test
    public void testEventType() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        assertEquals(EventTypes.EVENT_INSTANCE_BOOT_GROUP_REBOOT, cmd.getEventType());
    }

    @Test
    public void testEventDescription() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        when(CallContext.current().getApiResourceUuid(ApiConstants.ID)).thenReturn("group-uuid");

        assertEquals("Rebooting Instance Boot Group with ID: group-uuid", cmd.getEventDescription());
    }

    @Test
    public void testExecuteSuccess() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();

        InstanceBootGroup group = mock(InstanceBootGroup.class);
        when(group.getId()).thenReturn(ENTITY_ID);
        InstanceBootGroupResponse mockResponse = new InstanceBootGroupResponse();

        when(instanceBootGroupService.rebootInstanceBootGroup(cmd)).thenReturn(group);
        when(instanceBootGroupService.createInstanceBootGroupResponse(ENTITY_ID)).thenReturn(mockResponse);

        cmd.execute();

        InstanceBootGroupResponse response = (InstanceBootGroupResponse) cmd.getResponseObject();
        assertNotNull(response);
        assertEquals("rebootinstancebootgroupresponse", response.getResponseName());
        verify(instanceBootGroupService).rebootInstanceBootGroup(cmd);
        verify(instanceBootGroupService).createInstanceBootGroupResponse(ENTITY_ID);
    }

    @Test(expected = ServerApiException.class)
    public void testExecuteReturnsNull() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        when(instanceBootGroupService.rebootInstanceBootGroup(cmd)).thenReturn(null);
        cmd.execute();
    }

    @Test(expected = RuntimeException.class)
    public void testExecutePropagatesServiceException() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        when(instanceBootGroupService.rebootInstanceBootGroup(cmd)).thenThrow(new RuntimeException("db error"));
        cmd.execute();
    }

    @Test(expected = ServerApiException.class)
    public void testExecuteWrapsCloudRuntimeException() throws Exception {
        RebootInstanceBootGroupCmd cmd = createCmd();
        when(instanceBootGroupService.rebootInstanceBootGroup(cmd)).thenThrow(new CloudRuntimeException("cannot reboot"));
        cmd.execute();
    }

    /**
     * Without an {@code @ACL} annotation on the {@code id} parameter, the framework's synchronous
     * pre-queue ownership check never runs for this command — a caller can queue a reboot against
     * ANY account's boot group id, and the real check only happens later, inside the async job.
     * Fails now; should pass once {@code @ACL(accessType = AccessType.OperateEntry)} is added to
     * the field.
     */
    @Test
    public void testIdParameterHasAclAnnotation() throws Exception {
        Field idField = RebootInstanceBootGroupCmd.class.getDeclaredField("id");
        assertNotNull("the 'id' parameter must be annotated with @ACL so the framework checks " +
                "ownership of the target boot group before the reboot is queued, not just the caller's own account",
                idField.getAnnotation(ACL.class));
    }
}
