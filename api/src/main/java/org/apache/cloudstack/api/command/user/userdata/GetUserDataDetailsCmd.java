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
package org.apache.cloudstack.api.command.user.userdata;

import org.apache.cloudstack.acl.RoleType;
import org.apache.cloudstack.api.APICommand;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.Parameter;
import org.apache.cloudstack.api.response.AutoScaleVmProfileResponse;
import org.apache.cloudstack.api.response.UserDataDetailsResponse;
import org.apache.cloudstack.api.response.UserVmResponse;

import com.cloud.exception.InvalidParameterValueException;
import com.cloud.network.as.AutoScaleVmProfile;
import com.cloud.user.Account;
import com.cloud.uservm.UserVm;

@APICommand(name = "getUserDataDetails",
        description = "Returns the unmasked userdata details (variable values) of an Instance or an AutoScale Instance profile",
        responseObject = UserDataDetailsResponse.class, since = "24.0.0",
        requestHasSensitiveInfo = false, responseHasSensitiveInfo = true,
        authorized = {RoleType.Admin, RoleType.ResourceAdmin, RoleType.DomainAdmin, RoleType.User})
public class GetUserDataDetailsCmd extends BaseCmd {

    @Parameter(name = ApiConstants.VIRTUAL_MACHINE_ID, type = CommandType.UUID, entityType = UserVmResponse.class,
            description = "The ID of the Instance")
    private Long vmId;

    @Parameter(name = ApiConstants.VMPROFILE_ID, type = CommandType.UUID, entityType = AutoScaleVmProfileResponse.class,
            description = "The ID of the AutoScale Instance profile")
    private Long autoScaleVmProfileId;

    public Long getVmId() {
        return vmId;
    }

    public Long getAutoScaleVmProfileId() {
        return autoScaleVmProfileId;
    }

    @Override
    public void execute() {
        if ((vmId == null) == (autoScaleVmProfileId == null)) {
            throw new InvalidParameterValueException(String.format("Exactly one of %s or %s must be specified",
                    ApiConstants.VIRTUAL_MACHINE_ID, ApiConstants.VMPROFILE_ID));
        }
        UserDataDetailsResponse response = new UserDataDetailsResponse(_userVmService.getUserDataDetails(vmId, autoScaleVmProfileId));
        response.setObjectName(ApiConstants.USER_DATA_DETAILS);
        response.setResponseName(getCommandName());
        setResponseObject(response);
    }

    @Override
    public long getEntityOwnerId() {
        if (vmId != null) {
            UserVm vm = _entityMgr.findById(UserVm.class, vmId);
            if (vm != null) {
                return vm.getAccountId();
            }
        } else if (autoScaleVmProfileId != null) {
            AutoScaleVmProfile profile = _entityMgr.findById(AutoScaleVmProfile.class, autoScaleVmProfileId);
            if (profile != null) {
                return profile.getAccountId();
            }
        }
        return Account.ACCOUNT_ID_SYSTEM;
    }
}
