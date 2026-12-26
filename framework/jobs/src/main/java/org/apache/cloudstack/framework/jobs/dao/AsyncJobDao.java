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
package org.apache.cloudstack.framework.jobs.dao;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;

import com.cloud.utils.db.GenericDao;

import javax.annotation.Nullable;

public interface AsyncJobDao extends GenericDao<AsyncJobVO, Long> {

    /**
     * @return the stored context JSON ({@code async_job.context}) of each of the given jobs, removed ones
     * included, by job id; ids of jobs that do not exist are absent
     */
    Map<Long, String> getContextJsonsByIds(Collection<Long> ids);

    AsyncJobVO findInstancePendingAsyncJob(String instanceType, long instanceId);

    List<AsyncJobVO> findInstancePendingAsyncJobs(String instanceType, Long accountId);

    /**
     * Finds async job matching the given parameters.
     * Non-null parameters are added to search criteria.
     * Returns the most recent job by creation date.
     * <p>
     * When searching by resourceId and resourceType, only one active job
     * is expected per resource, so returning a single result is sufficient.
     *
     * @param id           job ID
     * @param resourceId   resource ID (instanceId)
     * @param resourceType resource type (instanceType)
     * @return matching job or null
     */
    @Nullable
    AsyncJobVO findJob(Long id, Long resourceId, String resourceType);

    AsyncJobVO findPseudoJob(long threadId, long msid);

    void cleanupPseduoJobs(long msid);

    List<AsyncJobVO> getExpiredJobs(Date cutTime, int limit);

    List<AsyncJobVO> getExpiredUnfinishedJobs(Date cutTime, int limit);

    void resetJobProcess(long msid, int jobResultCode, String jobResultMessage);

    List<AsyncJobVO> getExpiredCompletedJobs(Date cutTime, int limit);

    List<AsyncJobVO> getResetJobs(long msid);

    List<AsyncJobVO> getFailureJobsSinceLastMsStart(long msId, String... cmds);

    long countPendingJobs(String havingInfo, String... cmds);

    // Returns the number of pending jobs for the given Management server msids.
    // NOTE: This is the msid and NOT the id
    long countPendingNonPseudoJobs(Long... msIds);

    List<Long> listPendingJobIdsForAccount(long accountId);

    AsyncJobVO getRelatedJob(String jobId);

    List<AsyncJobVO> listChildJobs(long parentJobId);

    List<AsyncJobVO> getCancelRequestedJobs(long executingMsid);

    /** In-progress work jobs this server executes on behalf of another job. */
    List<AsyncJobVO> getRunningWorkJobs(long executingMsid);

    /** Flags the job's cancel as delivered to its worker; true only for the caller that flipped the flag. */
    boolean claimCancelDelivery(long jobId);

    /** Records a cancel request with its result on a job that is still in progress and not yet being cancelled; false once the job completed or is already being cancelled. */
    boolean requestCancel(long jobId, int resultCode, String result);

    /** Takes a cancel request back from a job that is still in progress, reopening its result; false if there was none to take back. */
    boolean withdrawCancel(long jobId);
}
