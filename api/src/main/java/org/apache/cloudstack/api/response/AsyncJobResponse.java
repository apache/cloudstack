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
package org.apache.cloudstack.api.response;

import java.util.Date;

import com.google.gson.annotations.SerializedName;

import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.BaseResponse;
import org.apache.cloudstack.api.EntityReference;
import org.apache.cloudstack.api.ResponseObject;
import org.apache.cloudstack.jobs.JobInfo;

import com.cloud.serializer.Param;

@EntityReference(value = JobInfo.class)
public class AsyncJobResponse extends BaseResponse {

    @SerializedName(ApiConstants.ID)
    @Param(description = "The ID of the async job", since = "24.0")
    private String id;

    @SerializedName("accountid")
    @Param(description = "The Account ID that executed the async command")
    private String accountId;

    @SerializedName("account")
    @Param(description = "The Account that executed the async command")
    private String account;

    @SerializedName("domainid")
    @Param(description = "The domain ID that executed the async command")
    private String domainid;

    @SerializedName(ApiConstants.DOMAIN)
    @Param(description = "The domain name that executed the async command", since = "24.0")
    private String domain;

    @SerializedName("domainpath")
    @Param(description = "The domain that executed the async command")
    private String domainPath;

    @SerializedName(ApiConstants.USER_ID)
    @Param(description = "The User that executed the async command")
    private String userId;

    @SerializedName("traceid")
    @Param(description = "The trace id of the request that submitted the job: the OpenTelemetry (W3C) trace id when tracing is enabled, otherwise the traceid of its log lines", since = "24.0.0")
    private String traceId;

    @SerializedName("cmd")
    @Param(description = "The async command executed")
    private String cmd;

    @SerializedName("jobprocstatus")
    @Param(description = "The progress information of the PENDING job")
    private Integer jobProcStatus;

    @SerializedName("jobresultcode")
    @Param(description = "The result code for the job")
    private Integer jobResultCode;

    @SerializedName("jobresulttype")
    @Param(description = "The result type")
    private String jobResultType;

    @SerializedName("jobresult")
    @Param(description = "The result reason")
    private ResponseObject jobResult;

    @SerializedName("jobinstancetype")
    @Param(description = "The Instance/entity object related to the job")
    private String jobInstanceType;

    @SerializedName("jobinstanceid")
    @Param(description = "The unique ID of the Instance/entity object related to the job")
    private String jobInstanceId;

    @SerializedName("cancelrequested")
    @Param(description = "True once the job's cancellation has been requested", since = "24.0")
    private Boolean cancelRequested;

    @SerializedName("cancelreason")
    @Param(description = "Who requested the job cancellation and through which management server", since = "24.0")
    private String cancelReason;

    @SerializedName("cancellable")
    @Param(description = "True if the job can be cancelled with cancelAsyncJob; a cancel may still be refused while the running job cannot be cancelled", since = "24.0")
    private Boolean cancellable;

    @SerializedName("jobinstancename")
    @Param(description = "The name of the Instance/entity object related to the job", since = "24.0")
    private String jobInstanceName;

    @SerializedName(ApiConstants.MANAGEMENT_SERVER_ID)
    @Param(description = "The MSID of the management server on which the job is running", since = "4.19")
    private String managementServerId;

    @SerializedName(ApiConstants.MANAGEMENT_SERVER_NAME)
    @Param(description = "the management server name of the host", since = "4.21.0")
    private String managementServerName;

    @SerializedName("initmanagementservername")
    @Param(description = "The name of the management server that initiated the job", since = "24.0")
    private String initManagementServerName;

    @SerializedName("executingmanagementservername")
    @Param(description = "The name of the management server executing the job", since = "24.0")
    private String executingManagementServerName;

    @SerializedName("completemanagementservername")
    @Param(description = "The name of the management server that completed the job", since = "24.0")
    private String completeManagementServerName;

    @SerializedName(ApiConstants.CREATED)
    @Param(description = "The created date of the job")
    private Date created;

    @SerializedName(ApiConstants.COMPLETED)
    @Param(description = "The completed date of the job")
    private Date removed;

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public void setAccount(String account) {
        this.account = account;
    }

    public void setDomainId(String domainid) {
        this.domainid = domainid;
    }

    public void setDomainPath(String domainPath) {
        this.domainPath = domainPath;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public void setCmd(String cmd) {
        this.cmd = cmd;
    }

    public void setJobProcStatus(Integer jobProcStatus) {
        this.jobProcStatus = jobProcStatus;
    }

    public void setJobResultCode(Integer jobResultCode) {
        this.jobResultCode = jobResultCode;
    }

    public void setJobResultType(String jobResultType) {
        this.jobResultType = jobResultType;
    }

    public void setJobResult(ResponseObject jobResult) {
        this.jobResult = jobResult;
    }

    public void setJobInstanceType(String jobInstanceType) {
        this.jobInstanceType = jobInstanceType;
    }

    public void setJobInstanceId(String jobInstanceId) {
        this.jobInstanceId = jobInstanceId;
    }

    public void setId(String id) {
        this.id = id;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public void setInitManagementServerName(String initManagementServerName) {
        this.initManagementServerName = initManagementServerName;
    }

    public void setExecutingManagementServerName(String executingManagementServerName) {
        this.executingManagementServerName = executingManagementServerName;
    }

    public void setCompleteManagementServerName(String completeManagementServerName) {
        this.completeManagementServerName = completeManagementServerName;
    }

    public void setCancelRequested(Boolean cancelRequested) {
        this.cancelRequested = cancelRequested;
    }

    public void setCancelReason(String cancelReason) {
        this.cancelReason = cancelReason;
    }

    public void setCancellable(Boolean cancellable) {
        this.cancellable = cancellable;
    }

    public boolean getCancellable() {
        return Boolean.TRUE.equals(cancellable);
    }

    public void setJobInstanceName(String jobInstanceName) {
        this.jobInstanceName = jobInstanceName;
    }

    public void setCreated(Date created) {
        this.created = created;
    }

    public void setRemoved(final Date removed) {
        this.removed = removed;
    }

    public void setManagementServerId(String managementServerId) {
        this.managementServerId = managementServerId;
    }

    public void setManagementServerName(String managementServerName) {
        this.managementServerName = managementServerName;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }
}
