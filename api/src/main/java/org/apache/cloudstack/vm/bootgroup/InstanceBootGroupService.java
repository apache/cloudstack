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

package org.apache.cloudstack.vm.bootgroup;

import java.util.List;

import org.apache.cloudstack.api.command.user.bootgroup.AddMemberToInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.CreateInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.CreateInstanceBootGroupReadinessRuleCmd;
import org.apache.cloudstack.api.command.user.bootgroup.DeleteInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.DeleteInstanceBootGroupReadinessRuleCmd;
import org.apache.cloudstack.api.command.user.bootgroup.ListInstanceBootGroupMembersCmd;
import org.apache.cloudstack.api.command.user.bootgroup.ListInstanceBootGroupReadinessRulesCmd;
import org.apache.cloudstack.api.command.user.bootgroup.ListInstanceBootGroupsCmd;
import org.apache.cloudstack.api.command.user.bootgroup.RebootInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.RemoveInstanceBootGroupMemberCmd;
import org.apache.cloudstack.api.command.user.bootgroup.StartInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.StopInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.UpdateInstanceBootGroupCmd;
import org.apache.cloudstack.api.command.user.bootgroup.UpdateInstanceBootGroupMemberCmd;
import org.apache.cloudstack.api.command.user.bootgroup.UpdateInstanceBootGroupReadinessRuleCmd;
import org.apache.cloudstack.api.response.InstanceBootGroupMemberResponse;
import org.apache.cloudstack.api.response.InstanceBootGroupReadinessRuleResponse;
import org.apache.cloudstack.api.response.InstanceBootGroupResponse;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceBootGroupReadinessRule;

import com.cloud.utils.Pair;

public interface InstanceBootGroupService {

    InstanceBootGroup createInstanceBootGroup(CreateInstanceBootGroupCmd cmd);

    boolean deleteInstanceBootGroup(DeleteInstanceBootGroupCmd cmd);

    InstanceBootGroup updateInstanceBootGroup(UpdateInstanceBootGroupCmd cmd);

    ListResponse<InstanceBootGroupResponse> listInstanceBootGroups(ListInstanceBootGroupsCmd cmd);

    InstanceBootGroupMember addMemberToInstanceBootGroup(AddMemberToInstanceBootGroupCmd cmd);

    boolean removeInstanceBootGroupMember(RemoveInstanceBootGroupMemberCmd cmd);

    InstanceBootGroupMember updateInstanceBootGroupMember(UpdateInstanceBootGroupMemberCmd cmd);

    ListResponse<InstanceBootGroupMemberResponse> listInstanceBootGroupMembers(ListInstanceBootGroupMembersCmd cmd);

    InstanceBootGroup startInstanceBootGroup(StartInstanceBootGroupCmd cmd);

    /**
     * @return the stopped group, paired with a failure message for every member that could not
     *         actually be stopped (e.g. host unreachable); the list is empty when every member
     *         stopped cleanly.
     */
    Pair<InstanceBootGroup, List<String>> stopInstanceBootGroup(StopInstanceBootGroupCmd cmd);

    InstanceBootGroup rebootInstanceBootGroup(RebootInstanceBootGroupCmd cmd);

    InstanceBootGroupResponse createInstanceBootGroupResponse(long id);

    /**
     * Same as {@link #createInstanceBootGroupResponse(long)}, additionally populating the
     * response's failed-members list (e.g. from a {@link #stopInstanceBootGroup} result); pass an
     * empty list when there's nothing to report.
     */
    InstanceBootGroupResponse createInstanceBootGroupResponse(long id, List<String> failedMembers);

    InstanceBootGroupMemberResponse createInstanceBootGroupMemberResponse(InstanceBootGroupMember member);

    InstanceBootGroupReadinessRule createInstanceBootGroupReadinessRule(CreateInstanceBootGroupReadinessRuleCmd cmd);

    InstanceBootGroupReadinessRule updateInstanceBootGroupReadinessRule(UpdateInstanceBootGroupReadinessRuleCmd cmd);

    boolean deleteInstanceBootGroupReadinessRule(DeleteInstanceBootGroupReadinessRuleCmd cmd);

    ListResponse<InstanceBootGroupReadinessRuleResponse> listInstanceBootGroupReadinessRules(ListInstanceBootGroupReadinessRulesCmd cmd);

    InstanceBootGroupReadinessRuleResponse createInstanceBootGroupReadinessRuleResponse(InstanceBootGroupReadinessRule rule);

    Long getInstanceBootGroupIdForMember(long memberId);

    InstanceBootGroup findInstanceBootGroup(long id);

    /**
     * Deletes every instance boot group owned directly by this account (with the same cascade as
     * {@link #deleteInstanceBootGroup}), called as part of account cleanup. Returns false if any
     * group could not be fully cleaned up.
     */
    boolean deleteInstanceBootGroupsByAccount(long accountId);

}
