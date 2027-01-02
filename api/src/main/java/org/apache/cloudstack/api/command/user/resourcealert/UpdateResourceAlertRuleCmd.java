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

package org.apache.cloudstack.api.command.user.resourcealert;

import java.util.List;

import jakarta.inject.Inject;

import org.apache.cloudstack.acl.RoleType;
import org.apache.cloudstack.api.APICommand;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.Parameter;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.context.CallContext;
import com.cloud.alert.ResourceAlertRule;
import org.apache.cloudstack.alert.ResourceAlertService;
import org.apache.cloudstack.api.response.ResourceAlertRuleResponse;


@APICommand(name = "updateResourceAlertRule",
        description = "Updates a resource alert rule",
        responseObject = ResourceAlertRuleResponse.class,
        entityType = {ResourceAlertRule.class},
        authorized = {RoleType.Admin, RoleType.ResourceAdmin, RoleType.DomainAdmin, RoleType.User},
        since = "24.0.0")
public class UpdateResourceAlertRuleCmd extends BaseCmd {

    @Inject
    ResourceAlertService resourceAlertService;

    @Parameter(name = ApiConstants.ID, type = CommandType.UUID,
            entityType = ResourceAlertRuleResponse.class,
            required = true,
            description = "the ID of the alert rule to update")
    private Long id;

    @Parameter(name = ApiConstants.NAME, type = CommandType.STRING,
            description = "new name for the rule")
    private String name;

    @Parameter(name = ApiConstants.CONDITION, type = CommandType.STRING,
            description = "new comparison operator: GT, GTE, LT, LTE, EQ")
    private String condition;

    @Parameter(name = ApiConstants.THRESHOLD, type = CommandType.DOUBLE,
            description = "new threshold value")
    private Double threshold;

    @Parameter(name = ApiConstants.SEVERITY, type = CommandType.STRING,
            description = "new severity: CRITICAL, HIGH, MEDIUM, LOW")
    private String severity;

    @Parameter(name = ApiConstants.MESSAGE, type = CommandType.STRING,
            description = "new alert message. An empty string clears the custom message", length = 4096)
    private String message;

    @Parameter(name = ApiConstants.EMAIL, type = CommandType.BOOLEAN,
            description = "enable or disable email notification")
    private Boolean email;

    @Parameter(name = ApiConstants.RESET_INTERVAL, type = CommandType.INTEGER,
            description = "new minimum seconds between repeat firings")
    private Integer resetInterval;

    @Parameter(name = ApiConstants.STATE, type = CommandType.STRING,
            description = "Enabled or Disabled; a disabled rule is not checked and fires no alerts")
    private String state;

    @Parameter(name = ApiConstants.WEBHOOK_IDS, type = CommandType.LIST, collectionType = CommandType.STRING,
            description = "UUIDs of webhooks to deliver alerts of this rule to; replaces the current list")
    private List<String> webhookIds;

    @Parameter(name = ApiConstants.CLEANUP_WEBHOOKS, type = CommandType.BOOLEAN,
            description = "true to stop delivering alerts of this rule to any webhook")
    private Boolean cleanupWebhooks;

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getCondition() { return condition; }
    public Double getThreshold() { return threshold; }
    public String getSeverity() { return severity; }
    public String getMessage() { return message; }
    public Boolean getEmail() { return email; }
    public Integer getResetInterval() { return resetInterval; }
    public String getState() { return state; }
    public List<String> getWebhookIds() { return webhookIds; }
    public boolean isCleanupWebhooks() { return Boolean.TRUE.equals(cleanupWebhooks); }

    @Override
    public long getEntityOwnerId() {
        return CallContext.current().getCallingAccountId();
    }

    @Override
    public void execute() throws ServerApiException {
        ResourceAlertRuleResponse response = resourceAlertService.updateResourceAlertRule(this);
        if (response == null) {
            throw new ServerApiException(ApiErrorCode.INTERNAL_ERROR, "Failed to update resource alert rule");
        }
        response.setResponseName(getCommandName());
        setResponseObject(response);
    }
}
