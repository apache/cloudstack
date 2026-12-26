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

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.context.LogContext;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.jobs.JobInfo;

import com.cloud.utils.DateUtil;
import com.cloud.utils.db.DB;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.GenericSearchBuilder;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.SearchCriteria.Op;
import com.cloud.utils.db.TransactionLegacy;
import com.cloud.utils.db.UpdateBuilder;

public class AsyncJobDaoImpl extends GenericDaoBase<AsyncJobVO, Long> implements AsyncJobDao {

    /** Most ids in one IN list of {@link #getContextJsonsByIds(Collection)}. */
    static final int CONTEXT_IDS_BATCH_SIZE = 500;

    private final SearchBuilder<AsyncJobVO> pendingAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> pendingAsyncJobsSearch;
    private final SearchBuilder<AsyncJobVO> expiringAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> pseudoJobSearch;
    private final SearchBuilder<AsyncJobVO> pseudoJobCleanupSearch;
    private final SearchBuilder<AsyncJobVO> expiringUnfinishedAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> expiringCompletedAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> failureMsidAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> byIdResourceIdResourceTypeSearch;
    private final SearchBuilder<AsyncJobVO> idContextByIdsSearch;
    private final GenericSearchBuilder<AsyncJobVO, Long> asyncJobTypeSearch;
    private final GenericSearchBuilder<AsyncJobVO, Long> pendingNonPseudoAsyncJobsSearch;
    private final SearchBuilder<AsyncJobVO> relatedAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> cancelledAsyncJobSearch;
    private final SearchBuilder<AsyncJobVO> runningWorkJobSearch;
    private final SearchBuilder<AsyncJobVO> undeliveredCancelSearch;
    private final SearchBuilder<AsyncJobVO> cancelRequestSearch;

    public AsyncJobDaoImpl() {
        pendingAsyncJobSearch = createSearchBuilder();
        pendingAsyncJobSearch.and("instanceType", pendingAsyncJobSearch.entity().getInstanceType(), SearchCriteria.Op.EQ);
        pendingAsyncJobSearch.and("instanceId", pendingAsyncJobSearch.entity().getInstanceId(), SearchCriteria.Op.EQ);
        pendingAsyncJobSearch.and("status", pendingAsyncJobSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        pendingAsyncJobSearch.done();

        expiringAsyncJobSearch = createSearchBuilder();
        expiringAsyncJobSearch.and("created", expiringAsyncJobSearch.entity().getCreated(), SearchCriteria.Op.LTEQ);
        expiringAsyncJobSearch.done();

        pendingAsyncJobsSearch = createSearchBuilder();
        pendingAsyncJobsSearch.and("instanceType", pendingAsyncJobsSearch.entity().getInstanceType(), SearchCriteria.Op.EQ);
        pendingAsyncJobsSearch.and("accountId", pendingAsyncJobsSearch.entity().getAccountId(), SearchCriteria.Op.EQ);
        pendingAsyncJobsSearch.and("status", pendingAsyncJobsSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        pendingAsyncJobsSearch.done();

        expiringUnfinishedAsyncJobSearch = createSearchBuilder();
        expiringUnfinishedAsyncJobSearch.and("jobDispatcher", expiringUnfinishedAsyncJobSearch.entity().getDispatcher(), SearchCriteria.Op.NEQ);
        expiringUnfinishedAsyncJobSearch.and("created", expiringUnfinishedAsyncJobSearch.entity().getCreated(), SearchCriteria.Op.LTEQ);
        expiringUnfinishedAsyncJobSearch.and("completeMsId", expiringUnfinishedAsyncJobSearch.entity().getCompleteMsid(), SearchCriteria.Op.NULL);
        expiringUnfinishedAsyncJobSearch.and("jobStatus", expiringUnfinishedAsyncJobSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        expiringUnfinishedAsyncJobSearch.done();

        expiringCompletedAsyncJobSearch = createSearchBuilder();
        expiringCompletedAsyncJobSearch.and(ApiConstants.REMOVED, expiringCompletedAsyncJobSearch.entity().getRemoved(), SearchCriteria.Op.LTEQ);
        expiringCompletedAsyncJobSearch.and("completeMsId", expiringCompletedAsyncJobSearch.entity().getCompleteMsid(), SearchCriteria.Op.NNULL);
        expiringCompletedAsyncJobSearch.and("jobStatus", expiringCompletedAsyncJobSearch.entity().getStatus(), SearchCriteria.Op.NEQ);
        expiringCompletedAsyncJobSearch.done();

        pseudoJobSearch = createSearchBuilder();
        pseudoJobSearch.and("jobDispatcher", pseudoJobSearch.entity().getDispatcher(), Op.EQ);
        pseudoJobSearch.and("instanceType", pseudoJobSearch.entity().getInstanceType(), Op.EQ);
        pseudoJobSearch.and("instanceId", pseudoJobSearch.entity().getInstanceId(), Op.EQ);
        pseudoJobSearch.done();

        pseudoJobCleanupSearch = createSearchBuilder();
        pseudoJobCleanupSearch.and("initMsid", pseudoJobCleanupSearch.entity().getInitMsid(), Op.EQ);
        pseudoJobCleanupSearch.done();

        failureMsidAsyncJobSearch = createSearchBuilder();
        failureMsidAsyncJobSearch.and("initMsid", failureMsidAsyncJobSearch.entity().getInitMsid(), Op.EQ);
        failureMsidAsyncJobSearch.and("instanceType", failureMsidAsyncJobSearch.entity().getInstanceType(), SearchCriteria.Op.EQ);
        failureMsidAsyncJobSearch.and("status", failureMsidAsyncJobSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        failureMsidAsyncJobSearch.and("job_cmd", failureMsidAsyncJobSearch.entity().getCmd(), Op.IN);
        failureMsidAsyncJobSearch.done();

        byIdResourceIdResourceTypeSearch = createSearchBuilder();
        byIdResourceIdResourceTypeSearch.and("id", byIdResourceIdResourceTypeSearch.entity().getId(), SearchCriteria.Op.EQ);
        byIdResourceIdResourceTypeSearch.and("instanceId", byIdResourceIdResourceTypeSearch.entity().getInstanceId(), SearchCriteria.Op.EQ);
        byIdResourceIdResourceTypeSearch.and("instanceType", byIdResourceIdResourceTypeSearch.entity().getInstanceType(), SearchCriteria.Op.EQ);
        byIdResourceIdResourceTypeSearch.done();

        idContextByIdsSearch = createSearchBuilder();
        idContextByIdsSearch.and("ids", idContextByIdsSearch.entity().getId(), Op.IN);
        idContextByIdsSearch.selectFields(idContextByIdsSearch.entity().getId(), idContextByIdsSearch.entity().getContextJson());
        idContextByIdsSearch.done();

        asyncJobTypeSearch = createSearchBuilder(Long.class);
        asyncJobTypeSearch.select(null, SearchCriteria.Func.COUNT, asyncJobTypeSearch.entity().getId());
        asyncJobTypeSearch.and("job_info", asyncJobTypeSearch.entity().getCmdInfo(),Op.LIKE);
        asyncJobTypeSearch.and("job_cmd", asyncJobTypeSearch.entity().getCmd(), Op.IN);
        asyncJobTypeSearch.and("status", asyncJobTypeSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        asyncJobTypeSearch.done();

        pendingNonPseudoAsyncJobsSearch = createSearchBuilder(Long.class);
        pendingNonPseudoAsyncJobsSearch.select(null, SearchCriteria.Func.COUNT, pendingNonPseudoAsyncJobsSearch.entity().getId());
        pendingNonPseudoAsyncJobsSearch.and("instanceTypeNEQ", pendingNonPseudoAsyncJobsSearch.entity().getInstanceType(), SearchCriteria.Op.NEQ);
        pendingNonPseudoAsyncJobsSearch.and("jobStatusEQ", pendingNonPseudoAsyncJobsSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        pendingNonPseudoAsyncJobsSearch.and("executingMsidIN", pendingNonPseudoAsyncJobsSearch.entity().getExecutingMsid(), SearchCriteria.Op.IN);

        relatedAsyncJobSearch = createSearchBuilder();
        relatedAsyncJobSearch.and("related", relatedAsyncJobSearch.entity().getRelated(), SearchCriteria.Op.EQ);
        relatedAsyncJobSearch.done();

        cancelledAsyncJobSearch = createSearchBuilder();
        cancelledAsyncJobSearch.and("status", cancelledAsyncJobSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        cancelledAsyncJobSearch.and("cancelRequested", cancelledAsyncJobSearch.entity().isCancelRequested(), SearchCriteria.Op.EQ);
        cancelledAsyncJobSearch.and("completeMsId", cancelledAsyncJobSearch.entity().getCompleteMsid(), SearchCriteria.Op.NULL);
        cancelledAsyncJobSearch.and("executingMsid", cancelledAsyncJobSearch.entity().getExecutingMsid(), SearchCriteria.Op.EQ);
        cancelledAsyncJobSearch.done();

        runningWorkJobSearch = createSearchBuilder();
        runningWorkJobSearch.and("status", runningWorkJobSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        runningWorkJobSearch.and("executingMsid", runningWorkJobSearch.entity().getExecutingMsid(), SearchCriteria.Op.EQ);
        runningWorkJobSearch.and("related", runningWorkJobSearch.entity().getRelated(), SearchCriteria.Op.NNULL);
        runningWorkJobSearch.done();

        undeliveredCancelSearch = createSearchBuilder();
        undeliveredCancelSearch.and("id", undeliveredCancelSearch.entity().getId(), SearchCriteria.Op.EQ);
        undeliveredCancelSearch.and("cancelDelivered", undeliveredCancelSearch.entity().isCancelDelivered(), SearchCriteria.Op.EQ);
        undeliveredCancelSearch.and().op("cancelRequested", undeliveredCancelSearch.entity().isCancelRequested(), SearchCriteria.Op.EQ);
        undeliveredCancelSearch.or("status", undeliveredCancelSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        undeliveredCancelSearch.cp();
        undeliveredCancelSearch.done();

        cancelRequestSearch = createSearchBuilder();
        cancelRequestSearch.and("id", cancelRequestSearch.entity().getId(), SearchCriteria.Op.EQ);
        cancelRequestSearch.and("status", cancelRequestSearch.entity().getStatus(), SearchCriteria.Op.EQ);
        cancelRequestSearch.and("cancelRequested", cancelRequestSearch.entity().isCancelRequested(), SearchCriteria.Op.EQ);
        cancelRequestSearch.done();
    }

    /**
     * Reads only the id and context columns (not job_cmd_info and job_result, which can be large), removed
     * jobs included, with at most {@link #CONTEXT_IDS_BATCH_SIZE} ids per query.
     */
    @Override
    public Map<Long, String> getContextJsonsByIds(Collection<Long> ids) {
        Map<Long, String> contexts = new HashMap<>();
        if (CollectionUtils.isEmpty(ids)) {
            return contexts;
        }
        List<Long> idList = new ArrayList<>(ids);
        for (int from = 0; from < idList.size(); from += CONTEXT_IDS_BATCH_SIZE) {
            List<Long> batch = idList.subList(from, Math.min(from + CONTEXT_IDS_BATCH_SIZE, idList.size()));
            SearchCriteria<AsyncJobVO> sc = idContextByIdsSearch.create();
            sc.setParameters("ids", batch.toArray());
            for (AsyncJobVO job : customSearchIncludingRemoved(sc, null)) {
                contexts.put(job.getId(), job.getContextJson());
            }
        }
        return contexts;
    }

    @Override
    public AsyncJobVO findInstancePendingAsyncJob(String instanceType, long instanceId) {
        SearchCriteria<AsyncJobVO> sc = pendingAsyncJobSearch.create();
        sc.setParameters("instanceType", instanceType);
        sc.setParameters("instanceId", instanceId);
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);

        List<AsyncJobVO> l = listIncludingRemovedBy(sc);
        if (l != null && l.size() > 0) {
            if (l.size() > 1) {
                logger.warn("Instance " + instanceType + "-" + instanceId + " has multiple pending async-job");
            }

            return l.get(0);
        }
        return null;
    }

    @Override
    public List<AsyncJobVO> findInstancePendingAsyncJobs(String instanceType, Long accountId) {
        SearchCriteria<AsyncJobVO> sc = pendingAsyncJobsSearch.create();
        sc.setParameters("instanceType", instanceType);

        if (accountId != null) {
            sc.setParameters("accountId", accountId);
        }
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);

        return listBy(sc);
    }

    @Override
    public AsyncJobVO findJob(Long id, Long resourceId, String resourceType) {
        SearchCriteria<AsyncJobVO> sc = byIdResourceIdResourceTypeSearch.create();

        if (id == null && resourceId == null && StringUtils.isBlank(resourceType)) {
            logger.debug("findJob called with all null parameters");
            return null;
        }

        if (id != null) {
            sc.setParameters("id", id);
        }
        if (resourceId != null && StringUtils.isNotBlank(resourceType)) {
            sc.setParameters("instanceType", resourceType);
            sc.setParameters("instanceId", resourceId);
        }
        Filter filter = new Filter(AsyncJobVO.class, "created", false, 0L, 1L);
        List<AsyncJobVO> result = searchIncludingRemoved(sc, filter, Boolean.FALSE, false);
        if (CollectionUtils.isNotEmpty(result)) {
            return result.get(0);
        }
        return null;
    }

    @Override
    public AsyncJobVO findPseudoJob(long threadId, long msid) {
        SearchCriteria<AsyncJobVO> sc = pseudoJobSearch.create();
        sc.setParameters("jobDispatcher", AsyncJobVO.JOB_DISPATCHER_PSEUDO);
        sc.setParameters("instanceType", AsyncJobVO.PSEUDO_JOB_INSTANCE_TYPE);
        sc.setParameters("instanceId", threadId);

        List<AsyncJobVO> result = listBy(sc);
        if (result != null && result.size() > 0) {
            assert (result.size() == 1);
            return result.get(0);
        }

        return null;
    }

    @Override
    public void cleanupPseduoJobs(long msid) {
        SearchCriteria<AsyncJobVO> sc = pseudoJobCleanupSearch.create();
        sc.setParameters("initMsid", msid);
        this.expunge(sc);
    }

    @Override
    public List<AsyncJobVO> getExpiredJobs(Date cutTime, int limit) {
        SearchCriteria<AsyncJobVO> sc = expiringAsyncJobSearch.create();
        sc.setParameters("created", cutTime);
        Filter filter = new Filter(AsyncJobVO.class, "created", true, 0L, (long)limit);
        return listIncludingRemovedBy(sc, filter);
    }

    @Override
    public List<AsyncJobVO> getExpiredUnfinishedJobs(Date cutTime, int limit) {
        SearchCriteria<AsyncJobVO> sc = expiringUnfinishedAsyncJobSearch.create();
        sc.setParameters("jobDispatcher", AsyncJobVO.JOB_DISPATCHER_PSEUDO);
        sc.setParameters("created", cutTime);
        sc.setParameters("jobStatus", JobInfo.Status.IN_PROGRESS);
        Filter filter = new Filter(AsyncJobVO.class, "created", true, 0L, (long)limit);
        return listIncludingRemovedBy(sc, filter);
    }

    @Override
    public List<AsyncJobVO> getExpiredCompletedJobs(final Date cutTime, final int limit) {
        final SearchCriteria<AsyncJobVO> sc = expiringCompletedAsyncJobSearch.create();
        sc.setParameters(ApiConstants.REMOVED, cutTime);
        sc.setParameters("jobStatus", JobInfo.Status.IN_PROGRESS);
        final Filter filter = new Filter(AsyncJobVO.class, ApiConstants.REMOVED, true, 0L, (long)limit);
        return listIncludingRemovedBy(sc, filter);
    }

    @Override
    @DB
    public void resetJobProcess(long msid, int jobResultCode, String jobResultMessage) {
        String sql = "UPDATE async_job SET job_status=?, job_result_code=?, job_result=? where job_status=? AND (job_executing_msid=? OR (job_executing_msid IS NULL AND job_init_msid=?))";
        TransactionLegacy txn = TransactionLegacy.currentTxn();
        PreparedStatement pstmt = null;
        try {
            pstmt = txn.prepareAutoCloseStatement(sql);
            pstmt.setInt(1, JobInfo.Status.FAILED.ordinal());
            pstmt.setInt(2, jobResultCode);
            pstmt.setString(3, jobResultMessage);
            pstmt.setInt(4, JobInfo.Status.IN_PROGRESS.ordinal());
            pstmt.setLong(5, msid);
            pstmt.setLong(6, msid);
            pstmt.execute();
        } catch (SQLException e) {
            logger.warn("Unable to reset job status for management server " + msid, e);
        } catch (Throwable e) {
            logger.warn("Unable to reset job status for management server " + msid, e);
        }
    }

    @Override
    public List<AsyncJobVO> getResetJobs(long msid) {
        SearchCriteria<AsyncJobVO> sc = pendingAsyncJobSearch.create();
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);

        // construct query: (job_executing_msid=msid OR (job_executing_msid IS NULL AND job_init_msid=msid))
        SearchCriteria<AsyncJobVO> msQuery = createSearchCriteria();
        msQuery.addOr("executingMsid", SearchCriteria.Op.EQ, msid);
        SearchCriteria<AsyncJobVO> initMsQuery = createSearchCriteria();
        initMsQuery.addAnd("executingMsid", SearchCriteria.Op.NULL);
        initMsQuery.addAnd("initMsid", SearchCriteria.Op.EQ, msid);
        msQuery.addOr("initMsid", SearchCriteria.Op.SC, initMsQuery);

        sc.addAnd("executingMsid", SearchCriteria.Op.SC, msQuery);

        Filter filter = new Filter(AsyncJobVO.class, "created", true, null, null);
        return listIncludingRemovedBy(sc, filter);

    }

    @Override
    public List<AsyncJobVO> getFailureJobsSinceLastMsStart(long msId, String... cmds) {
        SearchCriteria<AsyncJobVO> sc = failureMsidAsyncJobSearch.create();
        sc.setParameters("initMsid", msId);
        sc.setParameters("status", AsyncJobVO.Status.FAILED);
        sc.setParameters("job_cmd", (Object[])cmds);
        return listBy(sc);
    }

    // Returns the number of pending jobs for the given Management server msids.
    // NOTE: This is the msid and NOT the id
    @Override
    public long countPendingNonPseudoJobs(Long... msIds) {
        SearchCriteria<Long> sc = pendingNonPseudoAsyncJobsSearch.create();
        sc.setParameters("instanceTypeNEQ", AsyncJobVO.PSEUDO_JOB_INSTANCE_TYPE);
        sc.setParameters("jobStatusEQ", JobInfo.Status.IN_PROGRESS);
        if (msIds != null) {
            sc.setParameters("executingMsidIN", (Object[])msIds);
        }
        List<Long> results = customSearch(sc, null);
        return results.get(0);
    }

    @Override
    public long countPendingJobs(String havingInfo, String... cmds) {
        SearchCriteria<Long> sc = asyncJobTypeSearch.create();
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);
        sc.setParameters("job_cmd", (Object[])cmds);
        if (havingInfo != null) {
            sc.setParameters("job_info", "%" + havingInfo + "%");
        }
        List<Long> results = customSearch(sc, null);
        return results.get(0);
    }

    @Override
    public List<Long> listPendingJobIdsForAccount(long accountId) {
        GenericSearchBuilder<AsyncJobVO, Long> sb = createSearchBuilder(Long.class);
        sb.and("accountId", sb.entity().getAccountId(), SearchCriteria.Op.EQ);
        sb.selectFields(sb.entity().getId());
        SearchCriteria<Long> sc = sb.create();
        sc.setParameters("accountId", accountId);
        return customSearch(sc, null);
    }

    @Override
    public AsyncJobVO persist(AsyncJobVO job) {
        if (job.getContextJson() == null) {
            job.setContextJson(new Gson().toJson(LogContext.current().getContextParameters()));
        }
        return super.persist(job);
    }

    @Override
    public AsyncJobVO getRelatedJob(String jobId) {
        SearchCriteria<AsyncJobVO> sc = relatedAsyncJobSearch.create();
        sc.setParameters("related", jobId);
        return findOneIncludingRemovedBy(sc);
    }

    @Override
    public List<AsyncJobVO> listChildJobs(long parentJobId) {
        SearchCriteria<AsyncJobVO> sc = relatedAsyncJobSearch.create();
        sc.setParameters("related", String.valueOf(parentJobId));
        return listBy(sc);
    }

    @Override
    public List<AsyncJobVO> getCancelRequestedJobs(long executingMsid) {
        SearchCriteria<AsyncJobVO> sc = cancelledAsyncJobSearch.create();
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);
        sc.setParameters("cancelRequested", true);
        sc.setParameters("executingMsid", executingMsid);
        return listBy(sc);
    }

    @Override
    public List<AsyncJobVO> getRunningWorkJobs(long executingMsid) {
        SearchCriteria<AsyncJobVO> sc = runningWorkJobSearch.create();
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);
        sc.setParameters("executingMsid", executingMsid);
        return listBy(sc);
    }

    @Override
    public boolean claimCancelDelivery(long jobId) {
        AsyncJobVO delivered = createForUpdate();
        delivered.setCancelDelivered(true);
        UpdateBuilder ub = getUpdateBuilder(delivered);
        SearchCriteria<AsyncJobVO> sc = undeliveredCancelSearch.create();
        sc.setParameters("id", jobId);
        sc.setParameters("cancelDelivered", false);
        sc.setParameters("cancelRequested", true);
        sc.setParameters("status", JobInfo.Status.CANCELLED);
        return update(ub, sc, null) == 1;
    }

    @Override
    public boolean requestCancel(long jobId, int resultCode, String result) {
        AsyncJobVO requested = createForUpdate();
        requested.setCancelRequested(true);
        requested.setCancelDelivered(false);
        requested.setResultCode(resultCode);
        requested.setResult(result);
        requested.setLastUpdated(DateUtil.currentGMTTime());
        return update(getUpdateBuilder(requested), inProgressWithCancelRequested(jobId, false), null) == 1;
    }

    @Override
    public boolean withdrawCancel(long jobId) {
        AsyncJobVO withdrawn = createForUpdate();
        withdrawn.setCancelRequested(false);
        withdrawn.setCancelDelivered(false);
        withdrawn.setResultCode(0);
        withdrawn.setResult(null);
        withdrawn.setLastUpdated(DateUtil.currentGMTTime());
        return update(getUpdateBuilder(withdrawn), inProgressWithCancelRequested(jobId, true), null) == 1;
    }

    private SearchCriteria<AsyncJobVO> inProgressWithCancelRequested(long jobId, boolean cancelRequested) {
        SearchCriteria<AsyncJobVO> sc = cancelRequestSearch.create();
        sc.setParameters("id", jobId);
        sc.setParameters("status", JobInfo.Status.IN_PROGRESS);
        sc.setParameters("cancelRequested", cancelRequested);
        return sc;
    }
}
