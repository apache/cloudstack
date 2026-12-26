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
package com.cloud.api;

import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.context.ResponseMessageResolver;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.framework.jobs.impl.JobTraceContext;
import org.apache.cloudstack.jobs.JobInfo;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import com.cloud.exception.AccountLimitException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.NetworkRuleConflictException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceInUseException;
import com.cloud.utils.exception.CloudRuntimeException;

public class ApiAsyncJobDispatcherCallerErrorTest {

    @Test
    public void wrappedCallerErrorsAreDetected() {
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(
                new CloudRuntimeException("Failed to delete network", new ResourceInUseException("network has VMs"))));
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(new ServerApiException(ApiErrorCode.INTERNAL_ERROR,
                "failed", new CloudRuntimeException("x", new PermissionDeniedException("not yours")))));
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(new InvalidParameterValueException("bad id")));
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("x", new AccountLimitException("limit"))));
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("x", new NetworkRuleConflictException("rule"))));
        Assert.assertTrue(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("x",
                new ServerApiException(ApiErrorCode.PARAM_ERROR, "bad"))));
    }

    @Test
    public void serverErrorsStayServerErrors() {
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("Failed to delete network")));
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(new ServerApiException(ApiErrorCode.INTERNAL_ERROR, "boom")));
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("x",
                new ServerApiException(ApiErrorCode.INTERNAL_ERROR, "boom"))));
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(new CloudRuntimeException("x",
                new ServerApiException(ApiErrorCode.INSUFFICIENT_CAPACITY_ERROR, "no capacity"))));
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(new NullPointerException()));
    }

    @Test
    public void aCauseCycleEnds() {
        CloudRuntimeException a = new CloudRuntimeException("a");
        CloudRuntimeException b = new CloudRuntimeException("b", a);
        a.initCause(b);
        Assert.assertFalse(ApiAsyncJobDispatcher.isCausedByCaller(a));
    }

    @Test
    public void onlyGenericInternalErrorsGetTheHint() {
        try (MockedStatic<JobTraceContext> trace = Mockito.mockStatic(JobTraceContext.class)) {
            ApiAsyncJobDispatcher.hintCallerError(530, new CloudRuntimeException("x", new PermissionDeniedException("no")));
            trace.verify(() -> JobTraceContext.hintErrorClass(JobTraceContext.CLIENT));

            trace.clearInvocations();
            ApiAsyncJobDispatcher.hintCallerError(530, new CloudRuntimeException("x"));
            ApiAsyncJobDispatcher.hintCallerError(533, new CloudRuntimeException("x", new PermissionDeniedException("no")));
            trace.verifyNoInteractions();
        }
    }

    /** A command class whose construction fails like a command execution failing with a wrapped caller error. */
    public static class FailingCmd {
        public FailingCmd() {
            throw new CloudRuntimeException("Failed to delete network", new ResourceInUseException("network has VMs"));
        }
    }

    @Test
    public void runJobHintsAWrappedCallerErrorAndStillReportsA530() {
        ApiAsyncJobDispatcher dispatcher = new ApiAsyncJobDispatcher();
        AsyncJobManager jobManager = Mockito.mock(AsyncJobManager.class);
        ReflectionTestUtils.setField(dispatcher, "_asyncJobMgr", jobManager);
        AsyncJobVO job = new AsyncJobVO();
        job.setCmd(FailingCmd.class.getName());

        // ResponseMessageResolver (error message keys) needs a CallContext with an EntityManager; its enrichment
        // is covered by ApiAsyncJobDispatcherTest, so it is stubbed out here.
        try (MockedStatic<JobTraceContext> trace = Mockito.mockStatic(JobTraceContext.class);
             MockedStatic<ResponseMessageResolver> resolver = Mockito.mockStatic(ResponseMessageResolver.class)) {
            dispatcher.runJob(job);
            trace.verify(() -> JobTraceContext.hintErrorClass(JobTraceContext.CLIENT));
        }
        Mockito.verify(jobManager).completeAsyncJob(ArgumentMatchers.anyLong(), ArgumentMatchers.eq(JobInfo.Status.FAILED),
                ArgumentMatchers.eq(530), ArgumentMatchers.anyString());
    }
}
