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

package org.apache.cloudstack.framework.jobs.impl;

import static com.cloud.utils.HumanReadableJson.getHumanReadableBytesJson;

import java.io.Serializable;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.apache.cloudstack.api.APICommand;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.command.user.job.CancelAsyncJobCmd;
import org.apache.cloudstack.command.ReconcileCommandService;
import org.apache.cloudstack.api.response.ExceptionResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.context.LogContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.SnapshotService;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeDataFactory;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeService;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.framework.jobs.AsyncJobDataHelper;
import org.apache.cloudstack.framework.jobs.AsyncJobDispatcher;
import org.apache.cloudstack.framework.jobs.AsyncJobExecutionContext;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobDao;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobJoinMapDao;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobJournalDao;
import org.apache.cloudstack.framework.jobs.dao.SyncQueueItemDao;
import org.apache.cloudstack.framework.jobs.dao.VmWorkJobDao;
import org.apache.cloudstack.framework.messagebus.MessageBus;
import org.apache.cloudstack.framework.messagebus.MessageDetector;
import org.apache.cloudstack.framework.messagebus.PublishScope;
import org.apache.cloudstack.jobs.AsyncJobService;
import org.apache.cloudstack.jobs.JobCancellationHandler;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.jobs.JobInfo.Status;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import org.apache.cloudstack.management.ManagementServerHost;
import org.apache.cloudstack.threadcontext.ThreadContextUtil;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.apache.logging.log4j.ThreadContext;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import com.cloud.cluster.ClusterManagerListener;
import com.cloud.exception.OperationCancelledException;
import com.cloud.network.Network;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.storage.Snapshot;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeDetailVO;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.SnapshotDetailsDao;
import com.cloud.storage.dao.SnapshotDetailsVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.storage.dao.VolumeDetailsDao;
import com.cloud.utils.DateUtil;
import com.cloud.utils.Pair;
import com.cloud.utils.Predicate;
import com.cloud.utils.StringUtils;
import com.cloud.utils.component.ComponentLifecycle;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.db.DB;
import com.cloud.utils.db.DbProperties;
import com.cloud.utils.db.GenericDao;
import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.GenericSearchBuilder;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.SearchCriteria.Op;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionCallbackNoReturn;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.exception.ExceptionUtil;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.mgmt.JmxUtil;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.cluster.ManagementServerHostVO;
import com.cloud.event.EventTypes;
import com.cloud.event.ActionEvent;
import com.cloud.vm.snapshot.VMSnapshot;
import com.cloud.vm.snapshot.VMSnapshotService;
import com.cloud.vm.snapshot.VMSnapshotVO;
import com.cloud.vm.snapshot.dao.VMSnapshotDao;

public class AsyncJobManagerImpl extends ManagerBase implements AsyncJobManager, ClusterManagerListener, Configurable, AsyncJobService {

    // Advanced
    public static final ConfigKey<Long> JobExpireMinutes = new ConfigKey<Long>("Advanced", Long.class, "job.expire.minutes", "1440",
        "Time (in minutes) for async-jobs to be kept in system", true, ConfigKey.Scope.Global);
    public static final ConfigKey<Long> JobCancelThresholdMinutes = new ConfigKey<Long>("Advanced", Long.class, "job.cancel.threshold.minutes", "60",
        "Time (in minutes) for async-jobs to be forcely cancelled if it has been in process for long", true, ConfigKey.Scope.Global);
    private static final ConfigKey<Integer> VmJobLockTimeout = new ConfigKey<Integer>("Advanced",
            Integer.class, "vm.job.lock.timeout", "1800",
            "Time in seconds to wait in acquiring lock to submit a vm worker job", false);
    private static final ConfigKey<Boolean> HidePassword = new ConfigKey<Boolean>("Advanced", Boolean.class, "log.hide.password", "true", "If set to true, the password is hidden", true, ConfigKey.Scope.Global);

    public static final ConfigKey<Integer> ApiJobPoolSize = new ConfigKey<>("Advanced", Integer.class, "api.job.pool.size", "50",
        "Minimum size of the API job executor thread pool. Actual size is the max of this value and db.cloud.maxActive / 2.", false, ConfigKey.Scope.Global);
    public static final ConfigKey<String> JobTraceMode = new ConfigKey<>("Advanced", String.class, "async.job.trace.mode", "parent",
        "How the span of an async job relates to the request or job that submitted it, with the OpenTelemetry Java agent attached: " +
        "'parent' makes it a child of the submitter, so that an operation and all its jobs are one trace; 'link' starts a new " +
        "trace for every job, with a span link to the submitter, for smaller traces.", true, ConfigKey.Kind.Select, "parent,link");
    public static final ConfigKey<Integer> WorkJobPoolSize = new ConfigKey<>("Advanced", Integer.class, "work.job.pool.size", "50",
        "Minimum size of the Worker job executor thread pool. Actual size is the max of this value and db.cloud.maxActive * 2 / 3.", false, ConfigKey.Scope.Global);

    private static final int ACQUIRE_GLOBAL_LOCK_TIMEOUT_FOR_COOPERATION = 3;     // 3 seconds

    private static final int MAX_ONETIME_SCHEDULE_SIZE = 50;
    private static final int HEARTBEAT_INTERVAL = 2000;
    private static final int GC_INTERVAL = 10000;                // 10 seconds

    @Inject
    private SyncQueueItemDao _queueItemDao;
    @Inject
    private SyncQueueManager _queueMgr;
    @Inject
    private AsyncJobDao _jobDao;
    @Inject
    private AsyncJobJournalDao _journalDao;
    @Inject
    private AsyncJobJoinMapDao _joinMapDao;
    @Inject
    private List<AsyncJobDispatcher> _jobDispatchers;
    @Inject
    private MessageBus _messageBus;
    @Inject
    private AsyncJobMonitor _jobMonitor;
    @Inject
    private ManagementServerHostDao managementServerHostDao;
    @Inject
    private VMInstanceDao _vmInstanceDao;
    @Inject
    private VmWorkJobDao _vmWorkJobDao;
    @Inject
    private VolumeDetailsDao _volumeDetailsDao;
    @Inject
    private VolumeDao _volsDao;
    @Inject
    private SnapshotDao _snapshotDao;
    @Inject
    private VMSnapshotDao _vmSnapshotDao;
    @Inject
    private SnapshotService snapshotSrv;
    @Inject
    private SnapshotDataFactory snapshotFactory;
    @Inject
    private SnapshotDetailsDao _snapshotDetailsDao;
    @Inject
    private VMSnapshotService _vmSnapshotService;

    @Inject
    private VolumeDataFactory volFactory;
    @Inject
    private VirtualMachineManager virtualMachineManager;
    @Inject
    private NetworkDao networkDao;
    @Inject
    private NetworkOrchestrationService networkOrchestrationService;
    @Inject
    private ReconcileCommandService reconcileCommandService;
    // a list: Spring leaves it empty when no agent layer is present
    @Inject
    private List<JobCancellationHandler> jobCancellationHandlers;

    private volatile long _executionRunNumber = 1;

    private final ScheduledExecutorService _heartbeatScheduler = Executors.newScheduledThreadPool(1, new NamedThreadFactory("AsyncJobMgr-Heartbeat"));
    private final ExecutorService _eventBusPublisher = Executors.newSingleThreadExecutor(new NamedThreadFactory("AsyncJobMgr-EventBus"));
    private ExecutorService _apiJobExecutor;
    private ExecutorService _workerJobExecutor;

    private boolean asyncJobsDisabled = false;
    private long asyncJobsDisabledTime = 0;

    @Override
    public String getConfigComponentName() {
        return AsyncJobManager.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {JobExpireMinutes, JobCancelThresholdMinutes, VmJobLockTimeout, HidePassword, ApiJobPoolSize, WorkJobPoolSize, JobTraceMode, CancelledJobInterval};
    }

    @Override
    public AsyncJobVO getAsyncJob(long jobId) {
        return _jobDao.findByIdIncludingRemoved(jobId);
    }

    @Override
    public List<AsyncJobVO> findInstancePendingAsyncJobs(String instanceType, Long accountId) {
        return _jobDao.findInstancePendingAsyncJobs(instanceType, accountId);
    }

    @Override
    @DB
    public AsyncJob getPseudoJob(long accountId, long userId) {
        AsyncJobVO job = _jobDao.findPseudoJob(Thread.currentThread().getId(), getMsid());
        if (job == null) {
            job = new AsyncJobVO();
            job.setAccountId(accountId);
            job.setUserId(userId);
            job.setInitMsid(getMsid());
            job.setDispatcher(AsyncJobVO.JOB_DISPATCHER_PSEUDO);
            job.setInstanceType(AsyncJobVO.PSEUDO_JOB_INSTANCE_TYPE);
            job.setInstanceId(Thread.currentThread().getId());
            _jobDao.persist(job);
        }
        return job;
    }

    @Override
    public long submitAsyncJob(AsyncJob job) {
        return submitAsyncJob(job, false);
    }

    private void checkAsyncJobAllowed(AsyncJob job) {
        if (isAsyncJobsEnabled()) {
            return;
        }

        if (job instanceof VmWorkJobVO) {
            String related = job.getRelated();
            if (StringUtils.isNotBlank(related)) {
                AsyncJob relatedJob = _jobDao.findByIdIncludingRemoved(Long.parseLong(related));
                if (relatedJob != null) {
                    long relatedJobCreatedTime = relatedJob.getCreated().getTime();
                    if ((asyncJobsDisabledTime - relatedJobCreatedTime) >= 0) {
                        return;
                    }
                }
            }
        }

        throw new CloudRuntimeException("Maintenance or Shutdown has been initiated on this management server. Can not accept new async jobs");
    }

    private boolean checkSyncQueueItemAllowed(SyncQueueItemVO item) {
        if (isAsyncJobsEnabled()) {
            return true;
        }

        Long contentId = item.getContentId();
        AsyncJob relatedJob = _jobDao.findByIdIncludingRemoved(contentId);
        if (relatedJob != null) {
            long relatedJobCreatedTime = relatedJob.getCreated().getTime();
            if ((asyncJobsDisabledTime - relatedJobCreatedTime) >= 0) {
                return true;
            }
        }

        return false;
    }

    @SuppressWarnings("unchecked")
    @DB
    public long submitAsyncJob(AsyncJob job, boolean scheduleJobExecutionInContext) {
        checkAsyncJobAllowed(job);

        @SuppressWarnings("rawtypes")
        GenericDao dao = GenericDaoBase.getDao(job.getClass());
        job.setInitMsid(getMsid());
        job.setExecutingMsid(getMsid());
        job.setSyncSource(null);        // no sync source originally
        JobTraceContext.capture(job);
        dao.persist(job);

        publishOnEventBus(job, "submit");
        scheduleExecution(job, scheduleJobExecutionInContext);
        if (logger.isDebugEnabled()) {
            logger.debug("submit async job-" + job.getId() + ", details: " + StringUtils.cleanString(job.toString()));
        }
        return job.getId();
    }

    @SuppressWarnings("unchecked")
    @Override
    @DB
    public long submitAsyncJob(final AsyncJob job, final String syncObjType, final long syncObjId) {
        checkAsyncJobAllowed(job);

        try {
            @SuppressWarnings("rawtypes")
            final GenericDao dao = GenericDaoBase.getDao(job.getClass());

            if (dao == null) {
                throw new CloudRuntimeException(String.format("Failed to get dao from job's class=%s, for job id=%d, cmd=%s", job.getClass(), job.getId(), job.getCmd()));
            }

            publishOnEventBus(job, "submit");

            if (!_vmInstanceDao.lockInLockTable(String.valueOf(syncObjId), VmJobLockTimeout.value())){
                throw new CloudRuntimeException("Failed to acquire lock in submitting async job: " + job.getCmd() + " with timeout value = " + VmJobLockTimeout.value());
            }

            try {
                // lock is acquired
                return Transaction.execute(new TransactionCallback<Long>() {
                    @Override
                    public Long doInTransaction(TransactionStatus status) {
                        job.setInitMsid(getMsid());
                        JobTraceContext.capture(job);
                        dao.persist(job);

                        syncAsyncJobExecution(job, syncObjType, syncObjId, 1);
                        return job.getId();
                    }
                });
            } finally {
                _vmInstanceDao.unlockFromLockTable(String.valueOf(syncObjId));
            }
        } catch (Exception e) {
            String errMsg = "Unable to schedule async job for command " + job.getCmd() + ", unexpected exception.";
            logger.warn(errMsg, e);
            throw new CloudRuntimeException(errMsg);
        }
    }

    @Override
    @DB
    public void completeAsyncJob(final long jobId, final Status requestedStatus, final int requestedResultCode, final String requestedResult) {
        String resultObj = null;
        if (logger.isDebugEnabled()) {
            resultObj = convertHumanReadableJson(obfuscatePassword(requestedResult, HidePassword.value()));
            logger.debug("Complete async job-" + jobId + ", jobStatus: " + requestedStatus + ", resultCode: " + requestedResultCode + ", result: " + resultObj);
        }


        final AsyncJobVO job = _jobDao.findById(jobId);
        if (job == null) {
            if (logger.isDebugEnabled()) {
                logger.debug("job-" + jobId + " no longer exists, we just log completion info here. " + requestedStatus + ", resultCode: " + requestedResultCode + ", result: " +
                    resultObj);
            }
            // still purge item from queue to avoid any blocking
            _queueMgr.purgeAsyncJobQueueItemId(jobId);
            return;
        }

        if (job.getStatus().done()) {
            if (logger.isDebugEnabled()) {
                logger.debug("job-" + jobId + " is already completed.");
            }
            // still purge item from queue to avoid any blocking
            _queueMgr.purgeAsyncJobQueueItemId(jobId);
            return;
        }

        // a job that fails after its cancellation was requested, or whose API job was cancelled, ended because of the cancellation
        final String cancelReason = requestedStatus == JobInfo.Status.FAILED ? getCancellationReasonForJob(job) : null;
        if (cancelReason != null) {
            logger.info("job-{} failed while being cancelled; recording it as cancelled", jobId);
        }
        final Status jobStatus = cancelReason != null ? JobInfo.Status.CANCELLED : requestedStatus;
        final int resultCode = cancelReason != null ? ApiErrorCode.INTERNAL_ERROR.getHttpCode() : requestedResultCode;
        final String resultObject = cancelReason == null ? requestedResult
                : isWorkJob(job) && requestedResult != null ? requestedResult : cancelledResultFor(job, cancelReason);

        if (resultObject != null) {
            job.updateResultWithEncryptionIfNeeded(resultObject);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Publish async job-" + jobId + " complete on message bus");
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Wake up jobs related to job-" + jobId);
        }
        final List<Long> wakeupList = Transaction.execute(new TransactionCallback<List<Long>>() {
            @Override
            public List<Long> doInTransaction(final TransactionStatus status) {
                if (logger.isDebugEnabled()) {
                    logger.debug("Update db status for job-" + jobId);
                }
                recordCompletion(job, jobStatus, resultCode, resultObject);

                if (logger.isDebugEnabled()) {
                    logger.debug("Wake up jobs joined with job-" + jobId + " and disjoin all subjobs created from job- " + jobId);
                }
                final List<Long> wakeupList = wakeupByJoinedJobCompletion(jobId);
                _joinMapDao.disjoinAllJobs(jobId);

                // purge the job sync item from queue
                _queueMgr.purgeAsyncJobQueueItemId(jobId);

                return wakeupList;
            }
        });

        publishOnEventBus(job, "complete"); // publish before the instance type and ID are wiped out

        //
        // disable wakeup scheduling now, since all API jobs are currently using block-waiting for sub-jobs
        //
        /*
                for (Long id : wakeupList) {
                    // TODO, we assume that all jobs in this category is API job only
                    AsyncJobVO jobToWakeup = _jobDao.findById(id);
                    if (jobToWakeup != null && (jobToWakeup.getPendingSignals() & AsyncJob.Constants.SIGNAL_MASK_WAKEUP) != 0)
                        scheduleExecution(jobToWakeup, false);
                }
        */
        _messageBus.publish(null, AsyncJob.Topics.JOB_STATE, PublishScope.GLOBAL, jobId);
    }

    void recordCompletion(final AsyncJobVO job, final Status jobStatus, final int resultCode, final String resultObject) {
        job.setStatus(jobStatus);
        job.setResultCode(resultCode);
        if (jobStatus != JobInfo.Status.CANCELLED) {
            // a cancel requested after this job's last read did not take: it ended on its own
            job.setCancelRequested(false);
            job.setCancelDelivered(false);
        }
        job.updateResultWithEncryptionIfNeeded(resultObject);

        final Date currentGMTTime = DateUtil.currentGMTTime();
        job.setLastUpdated(currentGMTTime);
        job.setCompleteMsid(getMsid());
        job.setRemoved(currentGMTTime);
        job.setExecutingMsid(null);
        _jobDao.update(job.getId(), job);
    }

    private String convertHumanReadableJson(String resultObj) {

        if (resultObj != null && resultObj.contains("/") && resultObj.contains("{")){
            resultObj = resultObj.substring(0, resultObj.indexOf("{")) + getHumanReadableBytesJson(resultObj.substring(resultObj.indexOf("{")));
        }

        return resultObj;
    }

    @Override
    @DB
    public void updateAsyncJobStatus(final long jobId, final int processStatus, final String resultObject) {
        if (logger.isDebugEnabled()) {
            logger.debug("Update async-job progress, job-" + jobId + ", processStatus: " + processStatus + ", result: " + resultObject);
        }

        final AsyncJobVO job = _jobDao.findById(jobId);
        if (job == null) {
            if (logger.isDebugEnabled()) {
                logger.debug("job-" + jobId + " no longer exists, we just log progress info here. progress status: " + processStatus);
            }

            return;
        }

        publishOnEventBus(job, "update");
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                job.setProcessStatus(processStatus);
                if (resultObject != null) {
                    job.updateResultWithEncryptionIfNeeded(resultObject);
                }
                job.setLastUpdated(DateUtil.currentGMTTime());
                _jobDao.update(jobId, job);
            }
        });
    }

    @Override
    @DB
    public void updateAsyncJobAttachment(final long jobId, final String instanceType, final Long instanceId) {
        if (logger.isDebugEnabled()) {
            logger.debug("Update async-job attachment, job-" + jobId + ", instanceType: " + instanceType + ", instanceId: " + instanceId);
        }

        final AsyncJobVO job = _jobDao.findById(jobId);
        publishOnEventBus(job, "update");

        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                AsyncJobVO job = _jobDao.createForUpdate();
                job.setInstanceType(instanceType);
                job.setInstanceId(instanceId);
                job.setLastUpdated(DateUtil.currentGMTTime());
                _jobDao.update(jobId, job);
            }
        });
    }

    @Override
    @DB
    public void logJobJournal(long jobId, AsyncJob.JournalType journalType, String journalText, String journalObjJson) {
        AsyncJobJournalVO journal = new AsyncJobJournalVO();
        journal.setJobId(jobId);
        journal.setJournalType(journalType);
        journal.setJournalText(journalText);
        journal.setJournalObjJsonString(journalObjJson);

        _journalDao.persist(journal);
    }

    @Override
    @DB
    public void joinJob(long jobId, long joinJobId) {
        _joinMapDao.joinJob(jobId, joinJobId, getMsid(), 0, 0, null, null, null);
    }

    @Override
    @DB
    public void joinJob(long jobId, long joinJobId, String wakeupHandler, String wakeupDispatcher, String[] wakeupTopcisOnMessageBus, long wakeupIntervalInMilliSeconds,
        long timeoutInMilliSeconds) {

        Long syncSourceId = null;
        AsyncJobExecutionContext context = AsyncJobExecutionContext.getCurrentExecutionContext();
        assert (context.getJob() != null);
        if (context.getJob().getSyncSource() != null) {
            syncSourceId = context.getJob().getSyncSource().getQueueId();
        }

        _joinMapDao.joinJob(jobId, joinJobId, getMsid(), wakeupIntervalInMilliSeconds, timeoutInMilliSeconds, syncSourceId, wakeupHandler, wakeupDispatcher);
    }

    @Override
    @DB
    public void disjoinJob(long jobId, long joinedJobId) {
        _joinMapDao.disjoinJob(jobId, joinedJobId);
    }

    @Override
    @DB
    public void completeJoin(long joinJobId, JobInfo.Status joinStatus, String joinResult) {
        _joinMapDao.completeJoin(joinJobId, joinStatus, joinResult, getMsid());
    }

    @Override
    public void syncAsyncJobExecution(AsyncJob job, String syncObjType, long syncObjId, long queueSizeLimit) {
        if (logger.isDebugEnabled()) {
            logger.debug("Sync job-" + job.getId() + " execution on object " + syncObjType + "." + syncObjId);
        }

        SyncQueueVO queue = null;
        queue = _queueMgr.queue(syncObjType, syncObjId, SyncQueueItem.AsyncJobContentType, job.getId(), queueSizeLimit);
        if (queue == null)
            throw new CloudRuntimeException("Unable to insert queue item into database, DB is full?");
    }

    @Override
    public AsyncJob queryJob(final long jobId, final boolean updatePollTime) {
        final AsyncJobVO job = _jobDao.findByIdIncludingRemoved(jobId);

        if (updatePollTime) {
            job.setLastPolled(DateUtil.currentGMTTime());
            _jobDao.update(jobId, job);
        }
        return job;
    }

    public String  obfuscatePassword(String result, boolean hidePassword) {
        if (!hidePassword) {
            return result;
        }
        return StringUtils.obfuscatePasswordInJsonLikeString(result);
    }

    private void scheduleExecution(final AsyncJobVO job) {
        scheduleExecution(job, false);
    }

    private void scheduleExecution(final AsyncJob job, boolean executeInContext) {
        Runnable runnable = getExecutorRunnable(job);
        if (executeInContext) {
            runnable.run();
        } else {
            runnable = JobTraceContext.detached(runnable);
            if (job.getDispatcher() == null || job.getDispatcher().equalsIgnoreCase("ApiAsyncJobDispatcher"))
                _apiJobExecutor.submit(runnable);
            else
                _workerJobExecutor.submit(runnable);
        }
    }

    private AsyncJobDispatcher getDispatcher(String dispatcherName) {
        assert (dispatcherName != null && !dispatcherName.isEmpty()) : "Who's not setting the dispatcher when submitting a job?  Who am I suppose to call if you do that!";

        for (AsyncJobDispatcher dispatcher : _jobDispatchers) {
            if (dispatcherName.equals(dispatcher.getName()))
                return dispatcher;
        }

        throw new CloudRuntimeException("Unable to find dispatcher name: " + dispatcherName);
    }

    private AsyncJobDispatcher findWakeupDispatcher(AsyncJob job) {
        if (_jobDispatchers != null) {
            List<AsyncJobJoinMapVO> joinRecords = _joinMapDao.listJoinRecords(job.getId());
            if (joinRecords.size() > 0) {
                AsyncJobJoinMapVO joinRecord = joinRecords.get(0);
                for (AsyncJobDispatcher dispatcher : _jobDispatchers) {
                    if (dispatcher.getName().equals(joinRecord.getWakeupDispatcher()))
                        return dispatcher;
                }
            } else {
                logger.warn("job-" + job.getId() + " is scheduled for wakeup run, but there is no joining info anymore");
            }
        }
        return null;
    }

    private long getJobRunNumber() {
        synchronized (this) {
            return _executionRunNumber++;
        }
    }

    private Runnable getExecutorRunnable(final AsyncJob job) {
        return new ManagedContextRunnable() {

            /** A job is traced as a job (see JobTraceContext), never sampled as a background task. */
            @Override
            protected boolean isBackgroundTask() {
                return false;
            }

            @Override
            public void run() {
                // register place-holder context to avoid installing system account call context
                if (CallContext.current() == null)
                    CallContext.registerPlaceHolderContext();

                String related = job.getRelated();
                String logContext = job.getShortUuid();
                if (related != null && !related.isEmpty()) {
                    ThreadContext.push("job-" + related + "/" + "job-" + job.getId());
                    AsyncJob relatedJob = _jobDao.findByIdIncludingRemoved(Long.parseLong(related));
                    if (relatedJob != null) {
                        logContext = relatedJob.getShortUuid();
                    }
                } else {
                    ThreadContext.push("job-" + job.getId());
                }
                ThreadContext.put("logcontextid", logContext);
                Span jobSpan = JobTraceContext.startJobSpanSafely(job, JobTraceMode::value);
                AsyncJobMetrics metrics = AsyncJobMetrics.global();
                try (Scope ignored = JobTraceContext.makeCurrentIfRecording(jobSpan)) {
                    // inside the job span's scope, so that the metrics carry the job's trace as exemplar
                    long startNanos = JobTraceContext.jobStarted(job, metrics);
                    try {
                        super.run();
                    } finally {
                        JobTraceContext.jobFinished(jobSpan, job, () -> _jobDao.findByIdIncludingRemoved(job.getId()), startNanos, metrics);
                    }
                } catch (RuntimeException | Error e) {
                    jobSpan.recordException(e);
                    jobSpan.setStatus(StatusCode.ERROR);
                    throw e;
                } finally {
                    try {
                        jobSpan.end();
                    } finally {
                        ThreadContext.pop();
                    }
                }
            }

            @Override
            protected void runInContext() {
                long runNumber = getJobRunNumber();

                try {
                    //
                    // setup execution environment
                    //
                    try {
                        JmxUtil.registerMBean("AsyncJobManager", "Active Job " + job.getId(), new AsyncJobMBeanImpl(job));
                    } catch (Exception e) {
                        // Due to co-existence of normal-dispatched-job/wakeup-dispatched-job, MBean register() call
                        // is expected to fail under situations
                        if (logger.isTraceEnabled())
                            logger.trace("Unable to register active job " + job.getId() + " to JMX monitoring due to exception " + ExceptionUtil.toString(e));
                    }

                    _jobMonitor.registerActiveTask(runNumber, job.getId());
                    AsyncJobExecutionContext.setCurrentExecutionContext(new AsyncJobExecutionContext(job));
                    String related = job.getRelated();
                    String logContext = job.getShortUuid();
                    String contextJson = job.getContextJson();
                    if (related != null && !related.isEmpty()) {
                        AsyncJob relatedJob = _jobDao.findByIdIncludingRemoved(Long.parseLong(related));
                        if (relatedJob != null) {
                            logContext = relatedJob.getShortUuid();
                        }
                    }
                    ThreadContext.put("logcontextid", logContext);

                    if (StringUtils.isNotBlank(contextJson)) {
                        try {
                            Type type = new TypeToken<Map<String, String>>() {
                            }.getType();
                            Map<String, String> ctx = new Gson().fromJson(contextJson, type);
                            JobTraceContext.removeTracingKeys(ctx);
                            LogContext.current().putContextParameters(ctx);
                            // don't fail the job due to logs
                        } catch (JsonParseException e) {
                            logger.warn(String.format("Failed to parse %s, log context won't be updated", contextJson), e);
                        }
                    }

                    if (StringUtils.isBlank((String) ThreadContext.get(ThreadContextUtil.MDC_UUID_KEY))) {
                        AsyncJob jobToCheck = job;
                        logger.debug("Updating UUID MDC value");

                        // If current job has no cmdInfo and has a related parent job, check parent instead
                        if (StringUtils.isNotBlank(related)) {
                            AsyncJob parentJob = _jobDao.findByIdIncludingRemoved(Long.parseLong(related));
                            if (parentJob != null && StringUtils.isNotBlank(parentJob.getCmdInfo())) {
                                jobToCheck = parentJob;
                            }
                        }

                        // Extract entity UUID from the selected job
                        ThreadContextUtil.extractAndSetUuidFromCmdInfo(jobToCheck.getCmdInfo());
                    }

                    // cancelled between being queued and being picked up: nothing to run
                    final AsyncJobVO current = _jobDao.findById(job.getId());
                    if (current != null && current.getStatus().done()) {
                        logger.info("job-{} was completed as {} before it started, not executing it", job.getId(), current.getStatus());
                        return;
                    }

                    // execute the job
                    if (logger.isDebugEnabled()) {
                        logger.debug("Executing " + StringUtils.cleanString(job.toString()));
                    }

                    if ((getAndResetPendingSignals(job) & AsyncJob.Constants.SIGNAL_MASK_WAKEUP) != 0) {
                        AsyncJobDispatcher jobDispatcher = findWakeupDispatcher(job);
                        if (jobDispatcher != null) {
                            jobDispatcher.runJob(job);
                        } else {
                            // TODO, job wakeup is not in use yet
                            if (logger.isTraceEnabled())
                                logger.trace("Unable to find a wakeup dispatcher from the joined job: {}", () -> StringUtils.cleanString(job.toString()));
                        }
                    } else {
                        AsyncJobDispatcher jobDispatcher = getDispatcher(job.getDispatcher());
                        if (jobDispatcher != null) {
                            jobDispatcher.runJob(job);
                        } else {
                            logger.error("Unable to find job dispatcher, job will be cancelled");
                            completeAsyncJob(job.getId(), JobInfo.Status.FAILED, ApiErrorCode.INTERNAL_ERROR.getHttpCode(), null);
                        }
                    }

                    if (logger.isDebugEnabled()) {
                        logger.debug("Done executing " + job.getCmd() + " for job-" + job.getId());
                    }

                } catch (Throwable e) {
                    logger.error("Unexpected exception", e);
                    completeAsyncJob(job.getId(), JobInfo.Status.FAILED, ApiErrorCode.INTERNAL_ERROR.getHttpCode(), null);
                } finally {
                    // guard final clause as well
                    try {
                        if (job.getSyncSource() != null) {
                            // here check queue item one more time to double make sure that queue item is removed in case of any uncaught exception
                            _queueMgr.purgeItem(job.getSyncSource().getId());
                        }

                        try {
                            JmxUtil.unregisterMBean("AsyncJobManager", "Active Job " + job.getId());
                        } catch (Exception e) {
                            // Due to co-existence of normal-dispatched-job/wakeup-dispatched-job, MBean unregister() call
                            // is expected to fail under situations
                            if (logger.isTraceEnabled())
                                logger.trace("Unable to unregister job " + job.getId() + " to JMX monitoring due to exception " + ExceptionUtil.toString(e));
                        }

                        //
                        // clean execution environment
                        //
                        AsyncJobExecutionContext.unregister();
                        _jobMonitor.unregisterActiveTask(runNumber);

                        LogContext.current().removeContextParameters();
                        // These MDC keys are set directly (not via LogContext), so clear them here
                        // as well; otherwise a value set for one job leaks into later jobs on this
                        // pooled worker thread.
                        ThreadContext.remove(ThreadContextUtil.MDC_UUID_KEY);
                        ThreadContext.remove("logcontextid");
                    } catch (Throwable e) {
                        logger.error("Double exception", e);
                    }
                }
            }
        };
    }

    private int getAndResetPendingSignals(AsyncJob job) {
        int signals = job.getPendingSignals();
        if (signals != 0) {
            AsyncJobVO jobRecord = _jobDao.findById(job.getId());
            jobRecord.setPendingSignals(0);
            _jobDao.update(job.getId(), jobRecord);
        }
        return signals;
    }

    private void executeQueueItem(SyncQueueItemVO item, boolean fromPreviousSession) {
        AsyncJobVO job = _jobDao.findById(item.getContentId());
        if (job != null) {
            if (logger.isDebugEnabled()) {
                logger.debug("Schedule queued job-" + job.getId());
            }

            job.setSyncSource(item);

            //
            // TODO: a temporary solution to work-around DB deadlock situation
            //
            // to live with DB deadlocks, we will give a chance for job to be rescheduled
            // in case of exceptions (most-likely DB deadlock exceptions)
            try {
                job.setExecutingMsid(getMsid());
                _jobDao.update(job.getId(), job);
            } catch (Exception e) {
                logger.warn("Unexpected exception while dispatching job-" + item.getContentId(), e);

                try {
                    _queueMgr.returnItem(item.getId());
                } catch (Throwable thr) {
                    logger.error("Unexpected exception while returning job-" + item.getContentId() + " to queue", thr);
                }
            }

            try {
                scheduleExecution(job);
            } catch (RejectedExecutionException e) {
                logger.warn("Execution for job-" + job.getId() + " is rejected, return it to the queue for next turn");

                try {
                    _queueMgr.returnItem(item.getId());
                } catch (Exception e2) {
                    logger.error("Unexpected exception while returning job-" + item.getContentId() + " to queue", e2);
                }

                try {
                    job.setExecutingMsid(null);
                    _jobDao.update(job.getId(), job);
                } catch (Exception e3) {
                    logger.warn("Unexpected exception while update job-" + item.getContentId() + " msid for bookkeeping");
                }
            }

        } else {
            if (logger.isDebugEnabled()) {
                logger.debug("Unable to find related job for queue item: " + item.toString());
            }

            _queueMgr.purgeItem(item.getId());
        }
    }

    @Override
    public void releaseSyncSource() {
        AsyncJobExecutionContext executionContext = AsyncJobExecutionContext.getCurrentExecutionContext();
        assert (executionContext != null);

        if (executionContext.getSyncSource() != null) {
            if (logger.isDebugEnabled()) {
                logger.debug("Release sync source for job-" + executionContext.getJob().getId() + " sync source: " + executionContext.getSyncSource().getContentType() +
                    "-" + executionContext.getSyncSource().getContentId());
            }

            _queueMgr.purgeItem(executionContext.getSyncSource().getId());
            checkQueue(executionContext.getSyncSource().getQueueId());
        }
    }

    @Override
    public boolean waitAndCheck(AsyncJob job, String[] wakeupTopicsOnMessageBus, long checkIntervalInMilliSeconds, long timeoutInMilliseconds, Predicate predicate) {

        MessageDetector msgDetector = new MessageDetector();
        String[] topics = Arrays.copyOf(wakeupTopicsOnMessageBus, wakeupTopicsOnMessageBus.length + 1);
        topics[topics.length - 1] = AsyncJob.Topics.JOB_STATE;

        msgDetector.open(_messageBus, topics);
        try {
            long startTick = System.currentTimeMillis();
            while (timeoutInMilliseconds < 0 || System.currentTimeMillis() - startTick < timeoutInMilliseconds) {
                msgDetector.waitAny(checkIntervalInMilliSeconds);
                job = _jobDao.findById(job.getId());
                if (job != null && job.getStatus().done()) {
                    return true;
                }

                if (predicate.checkCondition()) {
                    return true;
                }
            }
        } finally {
            msgDetector.close();
        }

        return false;
    }

    @Override
    public String marshallResultObject(Serializable obj) {
        if (obj != null)
            return JobSerializerHelper.toObjectSerializedString(obj);

        return null;
    }

    @Override
    public Object unmarshallResultObject(AsyncJob job) {
        if(job != null && job.getResult() != null)
            return JobSerializerHelper.fromObjectSerializedString(job.getResult());
        return null;
    }

    private void checkQueue(long queueId) {
        while (true) {
            try {
                SyncQueueItemVO item = _queueMgr.dequeueFromOne(queueId, getMsid());
                if (item != null) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Executing sync queue item: " + item.toString());
                    }

                    executeQueueItem(item, false);
                } else {
                    break;
                }
            } catch (Throwable e) {
                logger.error("Unexpected exception when kicking sync queue-" + queueId, e);
                break;
            }
        }
    }

    private Runnable getHeartbeatTask() {
        return new ManagedContextRunnable() {

            @Override
            protected void runInContext() {
                GlobalLock scanLock = GlobalLock.getInternLock("AsyncJobManagerHeartbeat");
                try {
                    if (scanLock.lock(ACQUIRE_GLOBAL_LOCK_TIMEOUT_FOR_COOPERATION)) {
                        try {
                            reallyRun();
                        } finally {
                            scanLock.unlock();
                        }
                    }
                } finally {
                    scanLock.releaseRef();
                }
            }

            protected void reallyRun() {
                try {
                    if (!isAsyncJobsEnabled()) {
                        logger.info("Maintenance or Shutdown has been initiated on this management server. Not executing any async jobs");
                        return;
                    }

                    List<SyncQueueItemVO> l = _queueMgr.dequeueFromAny(getMsid(), MAX_ONETIME_SCHEDULE_SIZE);
                    if (l != null && l.size() > 0) {
                        for (SyncQueueItemVO item : l) {
                            if (isChildOfFinishedJob(item)) {
                                continue;
                            }
                            if (logger.isDebugEnabled()) {
                                logger.debug("Execute sync-queue item: " + item.toString());
                            }
                            executeQueueItem(item, false);
                        }
                    }

                    List<Long> standaloneWakeupJobs = wakeupScan();
                    for (Long jobId : standaloneWakeupJobs) {
                        // TODO, we assume that all jobs in this category is API job only
                        AsyncJobVO job = _jobDao.findById(jobId);
                        if (job != null && (job.getPendingSignals() & AsyncJob.Constants.SIGNAL_MASK_WAKEUP) != 0) {
                            if (job.isCancelRequested() || job.getStatus() == Status.CANCELLED) {
                                finalizeCancelledJob(job.getId());
                            } else {
                                scheduleExecution(job, false);
                            }
                        }
                    }
                } catch (Throwable e) {
                    logger.error("Unexpected exception when trying to execute queue item, ", e);
                }
            }
        };
    }

    @DB
    private Runnable getGCTask() {
        return new ManagedContextRunnable() {
            @Override
            protected void runInContext() {
                GlobalLock scanLock = GlobalLock.getInternLock("AsyncJobManagerGC");
                try {
                    if (scanLock.lock(ACQUIRE_GLOBAL_LOCK_TIMEOUT_FOR_COOPERATION)) {
                        try {
                            reallyRun();
                        } finally {
                            scanLock.unlock();
                        }
                    }
                } finally {
                    scanLock.releaseRef();
                }
            }

            public void reallyRun() {
                try {
                    logger.trace("Begin cleanup expired async-jobs");

                    // forcefully cancel blocking queue items if they've been staying there for too long
                    List<SyncQueueItemVO> blockItems = _queueMgr.getBlockedQueueItems(JobCancelThresholdMinutes.value() * 60000, false);
                    if (blockItems != null && blockItems.size() > 0) {
                        for (SyncQueueItemVO item : blockItems) {
                            try {
                                if (item.getContentType().equalsIgnoreCase(SyncQueueItem.AsyncJobContentType)) {
                                    logger.info("Remove Job-" + item.getContentId() + " from Queue-" + item.getId() + " since it has been blocked for too long");
                                    completeAsyncJob(item.getContentId(), JobInfo.Status.CANCELLED, 0, "Job is cancelled as it has been blocking others for too long");

                                    _jobMonitor.unregisterByJobId(item.getContentId());
                                }

                                // purge the item and resume queue processing
                                _queueMgr.purgeItem(item.getId());
                            } catch (Throwable e) {
                                logger.error("Unexpected exception when trying to remove job from sync queue, ", e);
                            }
                        }
                    }

                    Date cutTime = new Date(DateUtil.currentGMTTime().getTime() - JobExpireMinutes.value() * 60000);
                    // limit to 100 jobs per turn, this gives cleanup throughput as 600 jobs per minute
                    // hopefully this will be fast enough to balance potential growth of job table
                    // 1) Expire unfinished jobs that weren't processed yet
                    List<AsyncJobVO> unfinishedJobs = _jobDao.getExpiredUnfinishedJobs(cutTime, 100);
                    for (AsyncJobVO job : unfinishedJobs) {
                        try {
                            logger.info("Expunging unfinished job-" + job.getId());

                            _jobMonitor.unregisterByJobId(job.getId());
                            expungeAsyncJob(job);
                        } catch (Throwable e) {
                            logger.error("Unexpected exception when trying to expunge job-" + job.getId(), e);
                        }
                    }

                    // 2) Expunge finished jobs
                    List<AsyncJobVO> completedJobs = _jobDao.getExpiredCompletedJobs(cutTime, 100);
                    for (AsyncJobVO job : completedJobs) {
                        try {
                            logger.info("Expunging completed job-" + job.getId());

                            expungeAsyncJob(job);
                        } catch (Throwable e) {
                            logger.error("Unexpected exception when trying to expunge job-" + job.getId(), e);
                        }
                    }

                    logger.trace("End cleanup expired async-jobs");

                    cleanupNetworksStuckInImplementing();

                } catch (Throwable e) {
                    logger.error("Unexpected exception when trying to execute queue item, ", e);
                }
            }
        };
    }

    private void cleanupNetworksStuckInImplementing() {
        // Cleanup orphaned networks stuck in Implementing state without async jobs
        try {
            cleanupOrphanedNetworks();
        } catch (Throwable e) {
            logger.error("Unexpected exception when trying to cleanup orphaned networks", e);
        }
    }

    @DB
    protected void expungeAsyncJob(final AsyncJobVO job) {
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                if ("VmWork".equals(job.getType())) {
                    _vmWorkJobDao.expunge(job.getId());
                }
                _jobDao.expunge(job.getId());
                // purge corresponding sync queue item
                _queueMgr.purgeAsyncJobQueueItemId(job.getId());
            }
        });
    }

    private long getMsid() {
        return ManagementServerNode.getManagementServerId();
    }

    @DB
    protected List<Long> wakeupByJoinedJobCompletion(long joinedJobId) {
        SearchCriteria<Long> joinJobSC = JoinJobSearch.create("joinJobId", joinedJobId);

        List<Long> result = _joinMapDao.customSearch(joinJobSC, null);
        if (result.size() > 0) {
            Collections.sort(result);
            Long[] ids = result.toArray(new Long[result.size()]);

            final SearchCriteria<AsyncJobVO> jobsSC = JobIdsSearch.create("ids", ids);
            final SearchCriteria<SyncQueueItemVO> queueItemsSC = QueueJobIdsSearch.create("contentIds", ids);

            AsyncJobVO job = _jobDao.createForUpdate();
            job.setPendingSignals(AsyncJob.Constants.SIGNAL_MASK_WAKEUP);
            _jobDao.update(job, jobsSC);

            SyncQueueItemVO item = _queueItemDao.createForUpdate();
            item.setLastProcessNumber(null);
            item.setLastProcessMsid(null);
            _queueItemDao.update(item, queueItemsSC);
        }

        return _joinMapDao.findJobsToWake(joinedJobId);
    }

    @DB
    protected List<Long> wakeupScan() {
        final Date cutDate = DateUtil.currentGMTTime();

        SearchCriteria<Long> sc = JoinJobTimeSearch.create();
        sc.setParameters("beginTime", cutDate);
        sc.setParameters("endTime", cutDate);

        final List<Long> result = _joinMapDao.customSearch(sc, null);

        return Transaction.execute(new TransactionCallback<List<Long>>() {
            @Override
            public List<Long> doInTransaction(TransactionStatus status) {
                if (result.size() > 0) {
                    Collections.sort(result);
                    Long[] ids = result.toArray(new Long[result.size()]);

                    AsyncJobVO job = _jobDao.createForUpdate();
                    job.setPendingSignals(AsyncJob.Constants.SIGNAL_MASK_WAKEUP);

                    SearchCriteria<AsyncJobVO> sc2 = JobIdsSearch.create("ids", ids);
                    SearchCriteria<SyncQueueItemVO> queueItemsSC = QueueJobIdsSearch.create("contentIds", ids);

                    _jobDao.update(job, sc2);

                    SyncQueueItemVO item = _queueItemDao.createForUpdate();
                    item.setLastProcessNumber(null);
                    item.setLastProcessMsid(null);
                    _queueItemDao.update(item, queueItemsSC);
                }

                return _joinMapDao.findJobsToWakeBetween(cutDate);
            }
        });
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        try {
            final Properties dbProps = DbProperties.getDbProperties();
            final int cloudMaxActive = Integer.parseInt(dbProps.getProperty("db.cloud.maxActive"));

            int defaultApiPoolSize = cloudMaxActive / 2;
            int defaultWorkPoolSize = (cloudMaxActive * 2) / 3;

            int apiPoolSize = Math.max(ApiJobPoolSize.value(), defaultApiPoolSize);
            int workPoolSize = Math.max(WorkJobPoolSize.value(), defaultWorkPoolSize);

            logger.info("Start AsyncJobManager API executor thread pool in size {} (configured={}, db.derived={}, db.cloud.maxActive={})", apiPoolSize, ApiJobPoolSize.value(), defaultApiPoolSize, cloudMaxActive);
            _apiJobExecutor = Executors.newFixedThreadPool(apiPoolSize, new NamedThreadFactory(AsyncJobManager.API_JOB_POOL_THREAD_PREFIX));

            logger.info("Start AsyncJobManager Work executor thread pool in size {} (configured={}, db.derived={}, db.cloud.maxActive={})", workPoolSize, WorkJobPoolSize.value(), defaultWorkPoolSize, cloudMaxActive);
            _workerJobExecutor = Executors.newFixedThreadPool(workPoolSize, new NamedThreadFactory(AsyncJobManager.WORK_JOB_POOL_THREAD_PREFIX));
        } catch (final Exception e) {
            throw new ConfigurationException("Unable to load db.properties to configure AsyncJobManagerImpl");
        }

        JoinJobSearch = _joinMapDao.createSearchBuilder(Long.class);
        JoinJobSearch.and(JoinJobSearch.entity().getJoinJobId(), Op.EQ, "joinJobId");
        JoinJobSearch.selectFields(JoinJobSearch.entity().getJobId());
        JoinJobSearch.done();

        JoinJobTimeSearch = _joinMapDao.createSearchBuilder(Long.class);
        JoinJobTimeSearch.and(JoinJobTimeSearch.entity().getNextWakeupTime(), Op.LT, "beginTime");
        JoinJobTimeSearch.and(JoinJobTimeSearch.entity().getExpiration(), Op.GT, "endTime");
        JoinJobTimeSearch.selectFields(JoinJobTimeSearch.entity().getJobId()).done();

        JobIdsSearch = _jobDao.createSearchBuilder();
        JobIdsSearch.and(JobIdsSearch.entity().getId(), Op.IN, "ids").done();

        QueueJobIdsSearch = _queueItemDao.createSearchBuilder();
        QueueJobIdsSearch.and(QueueJobIdsSearch.entity().getContentId(), Op.IN, "contentIds").done();

        JoinJobIdsSearch = _joinMapDao.createSearchBuilder(Long.class);
        JoinJobIdsSearch.selectFields(JoinJobIdsSearch.entity().getJobId());
        JoinJobIdsSearch.and(JoinJobIdsSearch.entity().getJoinJobId(), Op.EQ, "joinJobId");
        JoinJobIdsSearch.and(JoinJobIdsSearch.entity().getJobId(), Op.NIN, "jobIds");
        JoinJobIdsSearch.done();

        ContentIdsSearch = _queueItemDao.createSearchBuilder(Long.class);
        ContentIdsSearch.selectFields(ContentIdsSearch.entity().getContentId()).done();

        AsyncJobExecutionContext.init(this, _joinMapDao);
        OutcomeImpl.init(this);

        return true;
    }

    private void cleanupLeftOverJobs(final long msid) {
        try {
            Transaction.execute(new TransactionCallbackNoReturn() {
                @Override
                public void doInTransactionWithoutResult(TransactionStatus status) {
                    // purge sync queue item running on this ms node
                    _queueMgr.cleanupActiveQueueItems(msid, true);
                    // reset job status for all jobs running on this ms node
                    final List<AsyncJobVO> jobs = _jobDao.getResetJobs(msid);
                    for (final AsyncJobVO job : jobs) {
                        if (logger.isDebugEnabled()) {
                            logger.debug("Cancel left-over job-" + job.getId());
                        }
                        cleanupResources(job);
                        JobTraceContext.recordCancelled(job, "management server restart or shutdown (msid " + msid + ")");
                        // a job whose cancellation was requested ends cancelled, as it would have through completeAsyncJob
                        final String cancelReason = job.isCancelRequested() ? getJobCancelReasonFromResult(job) : null;
                        job.setStatus(cancelReason != null ? JobInfo.Status.CANCELLED : JobInfo.Status.FAILED);
                        job.setResultCode(ApiErrorCode.INTERNAL_ERROR.getHttpCode());
                        job.updateResultWithEncryptionIfNeeded(cancelReason != null ? cancelledResultFor(job, cancelReason + " (management server restart or shutdown)")
                                : "job cancelled because of management server restart or shutdown");
                        job.setCompleteMsid(msid);
                        final Date currentGMTTime = DateUtil.currentGMTTime();
                        job.setLastUpdated(currentGMTTime);
                        job.setRemoved(currentGMTTime);
                        _jobDao.update(job.getId(), job);
                        if (logger.isDebugEnabled()) {
                            logger.debug("Purge queue item for cancelled job-" + job.getId());
                        }
                        _queueMgr.purgeAsyncJobQueueItemId(job.getId());
                    }
                    cleanupFailedSnapshotsCreatedWithDefaultStrategy(msid);
                }
            });
        } catch (Throwable e) {
            logger.warn("Unexpected exception in cleaning up left over jobs for mamagement server node " + msid, e);
        }
    }

    /*
    Cleanup Resources in transition state and move them to appropriate state
    This will allow other operation on the resource, instead of being stuck in transition state
     */
    protected boolean cleanupResources(AsyncJobVO job) {
        try {
            ApiCommandResourceType resourceType = ApiCommandResourceType.fromString(job.getInstanceType());
            if (resourceType == null) {
                logger.warn("Unknown ResourceType. Skip Cleanup: " + job.getInstanceType());
                return true;
            }
            switch (resourceType) {
                case Volume:
                    return cleanupVolume(job.getInstanceId());
                case VirtualMachine:
                    return cleanupVirtualMachine(job.getInstanceId());
                case Network:
                    return cleanupNetwork(job.getInstanceId());
                case Snapshot:
                    return cleanupSnapshot(job.getInstanceId());
                case VmSnapshot:
                    return cleanupVmSnapshot(job.getInstanceId());
            }
        } catch (Exception e) {
            logger.warn("Error while cleaning up resource: [" + job.getInstanceType().toString()  + "] with Id: " + job.getInstanceId(), e);
            return false;
        }
        return true;
    }

    private boolean cleanupVolume(final long volumeId) {
        VolumeInfo vol = volFactory.getVolume(volumeId);
        if (vol == null) {
            logger.warn("Volume not found. Skip Cleanup. VolumeId: " + volumeId);
            return true;
        }
        if (vol.getState().isTransitional()) {
            if (Volume.State.Migrating.equals(vol.getState())) {
                if (ReconcileCommandService.ReconcileCommandsEnabled.value()) {
                    if (reconcileCommandService.isReconcileResourceNeeded(volumeId, ApiCommandResourceType.Volume)) {
                        logger.debug(String.format("Skipping cleaning up Migrating volume: %s, it will be reconciled", vol));
                        return true;
                    }
                    if (vol.getInstanceId() != null && reconcileCommandService.isReconcileResourceNeeded(vol.getInstanceId(), ApiCommandResourceType.VirtualMachine)) {
                        logger.debug(String.format("Skipping cleaning up Migrating volume: %s, the vm %s will be reconciled", vol, _vmInstanceDao.findById(vol.getInstanceId())));
                        return true;
                    }
                }
                VolumeVO destVolume = _volsDao.findByLastIdAndState(vol.getId(), Volume.State.Migrating, Volume.State.Creating);
                if (destVolume != null) {
                    logger.debug(String.format("Found destination volume of Migrating volume %s: %s", vol, destVolume));
                    cleanupVolume(destVolume.getId());
                }
            }
            logger.debug("Cleaning up volume with Id: " + volumeId);
            boolean status = vol.stateTransit(Volume.Event.OperationFailed);
            cleanupFailedVolumesCreatedFromSnapshots(volumeId);
            return status;
        }
        logger.debug("Volume not in transition state. Skip cleanup. VolumeId: " + volumeId);
        return true;
    }

    private boolean cleanupVirtualMachine(final long vmId) throws Exception {
        VMInstanceVO vmInstanceVO = _vmInstanceDao.findById(vmId);
        if (vmInstanceVO == null) {
            logger.warn("Instance not found. Skip Cleanup. InstanceId: " + vmId);
            return true;
        }
        if (vmInstanceVO.getState().isTransitional()) {
            if (VirtualMachine.State.Migrating.equals(vmInstanceVO.getState())) {
                if (ReconcileCommandService.ReconcileCommandsEnabled.value()
                        && reconcileCommandService.isReconcileResourceNeeded(vmId, ApiCommandResourceType.VirtualMachine)) {
                    logger.debug(String.format("Skipping cleaning up Instance %s, it will be reconciled", vmInstanceVO));
                    return true;
                }
                logger.debug("Cleaning up volumes with instance Id: " + vmId);
                List<VolumeVO> volumes = _volsDao.findByInstance(vmInstanceVO.getId());
                for (VolumeVO volume : volumes) {
                    cleanupVolume(volume.getId());
                }
            }
            logger.debug("Cleaning up Instance with Id: " + vmId);
            return virtualMachineManager.stateTransitTo(vmInstanceVO, VirtualMachine.Event.OperationFailed, vmInstanceVO.getHostId());
        }
        logger.debug("Instance not in transition state. Skip cleanup. InstanceId: " + vmId);
        return true;
    }

    private boolean cleanupNetwork(final long networkId) {
        NetworkVO networkVO = networkDao.findById(networkId);
        if (networkVO == null) {
            logger.warn("Network not found. Skip Cleanup. NetworkId: " + networkId);
            return true;
        }
        if (Network.State.Implementing.equals(networkVO.getState())) {
            try {
                logger.debug("Cleaning up Network with Id: " + networkId);
                return networkOrchestrationService.stateTransitTo(networkVO, Network.Event.OperationFailed);
            } catch (final NoTransitionException e) {
                networkVO.setState(Network.State.Shutdown);
                networkDao.update(networkVO.getId(), networkVO);
            }
        }
        logger.debug("Network not in transition state. Skip cleanup. NetworkId: " + networkId);
        return true;
    }

    private boolean cleanupSnapshot(final long snapshotId) {
        SnapshotVO snapshotVO = _snapshotDao.findById(snapshotId);
        if (snapshotVO == null) {
            logger.warn("Snapshot not found. Skip Cleanup. SnapshotId: " + snapshotId);
            return true;
        }
        if (Snapshot.State.Allocated.equals(snapshotVO.getState())) {
            _snapshotDao.remove(snapshotId);
        }
        if (Snapshot.State.Creating.equals(snapshotVO.getState())) {
            try {
                snapshotFactory.updateOperationFailed(snapshotId);
            } catch (NoTransitionException e) {
                snapshotVO.setState(Snapshot.State.Error);
                _snapshotDao.update(snapshotVO.getId(), snapshotVO);
            }
        }
        return true;
    }

    private boolean cleanupVmSnapshot(final long vmSnapshotId) {
        VMSnapshotVO vmSnapshotVO = _vmSnapshotDao.findById(vmSnapshotId);
        if (vmSnapshotVO == null) {
            logger.warn("VM Snapshot not found. Skip Cleanup. VMSnapshotId: " + vmSnapshotId);
            return true;
        }
        if (VMSnapshot.State.Allocated.equals(vmSnapshotVO.getState())) {
            _vmSnapshotDao.remove(vmSnapshotId);
        }
        if (VMSnapshot.State.Creating.equals(vmSnapshotVO.getState())) {
            try {
                _vmSnapshotService.updateOperationFailed(vmSnapshotVO);
            } catch (NoTransitionException e) {
                vmSnapshotVO.setState(VMSnapshot.State.Error);
                _vmSnapshotDao.update(vmSnapshotVO.getId(), vmSnapshotVO);
            }
        }
        return true;
    }

    private void cleanupFailedVolumesCreatedFromSnapshots(final long volumeId) {
        try {
            VolumeDetailVO volumeDetail = _volumeDetailsDao.findDetail(volumeId, VolumeService.SNAPSHOT_ID);
            if (volumeDetail != null) {
                _volumeDetailsDao.removeDetail(volumeId, VolumeService.SNAPSHOT_ID);
                _volsDao.remove(volumeId);
            }
        } catch (Exception e) {
            logger.error("Unexpected exception while removing concurrent request meta data :" + e.getLocalizedMessage());
        }
    }

    private void cleanupFailedSnapshotsCreatedWithDefaultStrategy(final long msid) {
        final List<SnapshotDetailsVO> snapshotList = _snapshotDetailsDao.findDetails(AsyncJob.Constants.MS_ID, Long.toString(msid), false);
        for (final SnapshotDetailsVO snapshotDetailsVO : snapshotList) {
            SnapshotInfo snapshot = snapshotFactory.getSnapshotOnPrimaryStore(snapshotDetailsVO.getResourceId());
            if (snapshot == null) {
                _snapshotDetailsDao.remove(snapshotDetailsVO.getId());
                continue;
            }
            snapshotSrv.processEventOnSnapshotObject(snapshot, Snapshot.Event.OperationFailed);
            _snapshotDetailsDao.removeDetail(snapshotDetailsVO.getResourceId(), AsyncJob.Constants.MS_ID);
        }
    }

    /**
     * Cleanup networks that are stuck in Implementing state without associated async jobs.
     * This only processes networks that have been stuck for longer than the job expiration threshold.
     */
    protected void cleanupOrphanedNetworks() {
        try {
            SearchCriteria<NetworkVO> sc = networkDao.createSearchCriteria();
            sc.addAnd("state", SearchCriteria.Op.EQ, Network.State.Implementing);
            sc.addAnd("removed", SearchCriteria.Op.NULL);
            List<NetworkVO> implementingNetworks = networkDao.search(sc, null);

            if (implementingNetworks == null || implementingNetworks.isEmpty()) {
                return;
            }

            logger.debug("Found {} networks in Implementing state, checking for orphaned networks", implementingNetworks.size());

            final long expireMinutes = JobExpireMinutes.value();
            final Date cutoffTime = new Date(System.currentTimeMillis() - (expireMinutes * 60 * 1000));

            for (NetworkVO network : implementingNetworks) {
                if (network.getCreated().after(cutoffTime)) {
                    logger.trace("Network {} in Implementing state is only {} minutes old (threshold: {} minutes), skipping cleanup",
                               network.getId(),
                               (System.currentTimeMillis() - network.getCreated().getTime()) / 60000,
                               expireMinutes);
                    continue;
                }

                cleanupNetworkIfOrphaned(network.getId(), expireMinutes);
            }
        } catch (Exception e) {
            logger.error("Error while cleaning up orphaned networks", e);
        }
    }

    /**
     * The thread implementing a network holds the network's lock for the whole implementation, and that work can run
     * inside a job of another type (a VM start, for example), so a network in Implementing is orphaned only if its lock
     * is free. The lock is tried once without waiting, so the GC task does not block behind a running implementation,
     * and the network is re-read under the lock before it is changed.
     */
    private void cleanupNetworkIfOrphaned(long networkId, long expireMinutes) {
        NetworkVO network = networkDao.acquireInLockTable(networkId, 0);
        if (network == null) {
            logger.debug("Network {} in Implementing state is locked (being implemented) or was removed, skipping cleanup", networkId);
            return;
        }

        try {
            if (!Network.State.Implementing.equals(network.getState())) {
                logger.debug("Network {} is no longer in Implementing state (now {}), skipping cleanup", networkId, network.getState());
                return;
            }

            List<AsyncJobVO> jobs = _jobDao.findInstancePendingAsyncJobs("Network", network.getAccountId());
            boolean hasActiveJob = false;
            for (AsyncJobVO job : jobs) {
                if (job.getInstanceId() != null && job.getInstanceId().equals(network.getId())) {
                    hasActiveJob = true;
                    break;
                }
            }

            if (hasActiveJob) {
                logger.debug("Network {} in Implementing state has active async job, skipping cleanup", network.getId());
                return;
            }

            logger.warn("Found orphaned network {} in Implementing state without async job. " +
                       "Network created: {}, age: {} minutes, expiration threshold: {} minutes. Transitioning to Shutdown state.",
                       network.getId(), network.getCreated(),
                       (System.currentTimeMillis() - network.getCreated().getTime()) / 60000,
                       expireMinutes);
            updateNetworkState(network);
        } finally {
            networkDao.releaseFromLockTable(networkId);
        }
    }

    private void updateNetworkState(NetworkVO network) {
        try {
            networkOrchestrationService.stateTransitTo(network, Network.Event.OperationFailed);
            logger.info("Successfully transitioned orphaned network {} to Shutdown state using state machine", network.getId());
        } catch (final NoTransitionException e) {
            logger.debug("State transition failed for orphaned network {}, forcing state update", network.getId());
            network.setState(Network.State.Shutdown);
            networkDao.update(network.getId(), network);
            logger.info("Successfully forced orphaned network {} to Shutdown state", network.getId());
        }
    }

    @Override
    public void onManagementNodeJoined(List<? extends ManagementServerHost> nodeList, long selfNodeId) {
    }

    @Override
    public void onManagementNodeLeft(List<? extends ManagementServerHost> nodeList, long selfNodeId) {
        for (final ManagementServerHost msHost : nodeList) {
            cleanupLeftOverJobs(msHost.getId());
        }
    }

    @Override
    public void onManagementNodeIsolated() {
    }

    @Override
    public boolean start() {
        cleanupLeftOverJobs(getMsid());
        AsyncJobMetrics.global().registerRunningGauge(_jobMonitor::getActivePoolThreads, _jobMonitor::getActiveInplaceThread);

        _heartbeatScheduler.scheduleAtFixedRate(getHeartbeatTask(), HEARTBEAT_INTERVAL, HEARTBEAT_INTERVAL, TimeUnit.MILLISECONDS);
        _heartbeatScheduler.scheduleAtFixedRate(getGCTask(), GC_INTERVAL, GC_INTERVAL, TimeUnit.MILLISECONDS);

        return true;
    }

    @Override
    public boolean stop() {
        _heartbeatScheduler.shutdown();
        _eventBusPublisher.shutdown();
        _apiJobExecutor.shutdown();
        _workerJobExecutor.shutdown();
        return true;
    }


    private String managementServerName(final long msid) {
        final ManagementServerHostVO managementServer = managementServerHostDao.findByMsid(msid);
        return managementServer != null ? managementServer.getName() : String.valueOf(msid);
    }

    static String cancelledResult(final String text) {
        final ExceptionResponse response = new ExceptionResponse();
        response.setErrorCode(ApiErrorCode.INTERNAL_ERROR.getHttpCode());
        response.setErrorText(text);
        return JobSerializerHelper.toSerializedString(response);
    }

    static String cancelledResultFor(final AsyncJob job, final String text) {
        return isWorkJob(job) ? JobSerializerHelper.toObjectSerializedString(new OperationCancelledException(text)) : cancelledResult(text);
    }

    static boolean isWorkJob(final AsyncJob job) {
        final String dispatcher = job != null ? job.getDispatcher() : null;
        return dispatcher != null && !dispatcher.equalsIgnoreCase("ApiAsyncJobDispatcher") && !AsyncJobVO.JOB_DISPATCHER_PSEUDO.equals(dispatcher);
    }

    @Override
    public String getCancellationReason(final long jobId) {
        final AsyncJobVO job = _jobDao.findByIdIncludingRemoved(jobId);
        return job != null ? getCancellationReasonForJob(job) : null;
    }

    private String getCancellationReasonForJob(final AsyncJobVO job) {
        if (isJobCancelling(job)) {
            final String reason = getJobCancelReasonFromResult(job);
            return reason != null ? reason : "job-" + job.getId() + " was cancelled";
        }
        if (job.getRelated() != null && !job.getRelated().isEmpty()) {
            try {
                final AsyncJobVO parent = _jobDao.findByIdIncludingRemoved(Long.parseLong(job.getRelated()));
                if (parent != null && isJobCancelling(parent)) {
                    final String reason = getJobCancelReasonFromResult(parent);
                    return reason != null ? reason : "job-" + parent.getId() + " was cancelled";
                }
            } catch (final NumberFormatException ignored) {
                return null;
            }
        }
        for (final AsyncJobVO child : _jobDao.listChildJobs(job.getId())) {
            if (isJobCancelling(child)) {
                final String reason = getJobCancelReasonFromResult(child);
                return reason != null ? reason : "job-" + child.getId() + " was cancelled";
            }
        }
        return null;
    }

    private static boolean isJobCancelling(final AsyncJobVO job) {
        return job.getStatus() == JobInfo.Status.CANCELLED || (job.isCancelRequested() && job.getStatus() == JobInfo.Status.IN_PROGRESS);
    }

    static String getJobCancelReasonFromResult(final AsyncJobVO job) {
        if (job.getResult() == null) {
            return null;
        }
        try {
            final Object result = JobSerializerHelper.fromSerializedString(job.getResult());
            if (result instanceof ExceptionResponse) {
                return ((ExceptionResponse)result).getErrorText();
            }
        } catch (final RuntimeException ignored) {
            // not an API result; a work job's is tried next
        }
        try {
            final Object result = JobSerializerHelper.fromObjectSerializedString(job.getResult());
            return result instanceof OperationCancelledException ? ((OperationCancelledException)result).getReason() : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    private boolean requestJobCancel(final AsyncJobVO job, final String cancelledBy) {
        final String result = AsyncJobDataHelper.encryptResultIfNeeded(job.getCmd(), cancelledResult(cancelledBy));
        return _jobDao.requestCancel(job.getId(), ApiErrorCode.INTERNAL_ERROR.getHttpCode(), result);
    }

    private void withdrawJobCancel(final long jobId) {
        if (!_jobDao.withdrawCancel(jobId)) {
            return;
        }
        for (final JobCancellationHandler handler : getJobCancellationHandlers()) {
            handler.jobCancelWithdrawn(jobId);
        }
    }

    private CloudRuntimeException refusedByState(final long jobId, final AsyncJobVO job) {
        if (job == null) {
            return refused("Cannot cancel, job-" + jobId + " no longer exists.");
        }
        if (job.isCancelRequested() && job.getStatus() == JobInfo.Status.IN_PROGRESS) {
            final String earlier = getJobCancelReasonFromResult(job);
            return refused("Cannot cancel job-" + jobId + ", it is already being cancelled" + (earlier != null ? " (" + earlier + ")" : "") + ".");
        }
        if (job.getStatus() != null && job.getStatus().done()) {
            _queueMgr.purgeAsyncJobQueueItemId(jobId);
            return refused("Cannot cancel, job-" + jobId + " is not running. Current job status is " + job.getStatus() + ".");
        }
        return null;
    }

    @Override
    public boolean hasOnlyQueuedWork(final long jobId) {
        final List<AsyncJobVO> children = _jobDao.listChildJobs(jobId);
        if (children.isEmpty()) {
            return false;
        }
        for (final AsyncJobVO child : children) {
            if (child.getStatus() == JobInfo.Status.CANCELLED) {
                // completed as cancelled at dequeue, after the request: it never ran
                continue;
            }
            if (child.getStatus() != JobInfo.Status.IN_PROGRESS) {
                return false;
            }
            final Long queueItemId = _queueItemDao.getQueueItemIdByContentIdAndType(child.getId(), SyncQueueItem.AsyncJobContentType);
            final SyncQueueItemVO item = queueItemId != null ? _queueItemDao.findById(queueItemId) : null;
            if (item == null || item.getLastProcessMsid() != null) {
                return false;
            }
        }
        return true;
    }

    void cancelQueuedChildJobs(final long parentJobId, final String reason) {
        for (final AsyncJobVO child : _jobDao.listChildJobs(parentJobId)) {
            if (child.getStatus() != null && child.getStatus().done()) {
                continue;
            }
            final Long queueItemId = _queueItemDao.getQueueItemIdByContentIdAndType(child.getId(), SyncQueueItem.AsyncJobContentType);
            if (queueItemId == null) {
                continue;
            }
            final SyncQueueItemVO item = _queueItemDao.findById(queueItemId);
            if (item == null || item.getLastProcessMsid() != null) {
                // dequeued already: it is executing, and the in-flight path owns it
                continue;
            }
            logger.info("Cancelling queued job-{}, its parent job-{} was cancelled before it was scheduled", child.getId(), parentJobId);
            completeAsyncJob(child.getId(), JobInfo.Status.CANCELLED, ApiErrorCode.INTERNAL_ERROR.getHttpCode(), cancelledResultFor(child, reason + " (parent job cancelled before this job was scheduled)"));
            _jobMonitor.unregisterByJobId(child.getId());
            _queueMgr.purgeItem(queueItemId);
            // the parent learns of the cancel from this outcome: what it sends next is its cleanup, not work to refuse
            _jobDao.claimCancelDelivery(parentJobId);
        }
    }

    /** A queued VM work job whose parent already finished is completed with the parent's status instead of run. */
    private boolean isChildOfFinishedJob(final SyncQueueItemVO item) {
        if (!SyncQueueItem.AsyncJobContentType.equalsIgnoreCase(item.getContentType())) {
            return false;
        }
        final AsyncJobVO job = _jobDao.findById(item.getContentId());
        if (job == null || StringUtils.isBlank(job.getRelated())) {
            return false;
        }
        final AsyncJobVO parentJob = _jobDao.findById(Long.parseLong(job.getRelated()));
        if (parentJob == null || isPseudoJob(parentJob) || !(parentJob.getStatus().done() || parentJob.isCancelRequested())) {
            return false;
        }

        logger.debug("Not executing sync-queue item {}: parent job-{} is already {}", item, parentJob.getId(), parentJob.getStatus());
        if (isJobCancelling(parentJob)) {
            final String reason = getJobCancelReasonFromResult(parentJob);
            completeAsyncJob(item.getContentId(), Status.CANCELLED, ApiErrorCode.INTERNAL_ERROR.getHttpCode(),
                    cancelledResultFor(job, (reason != null ? reason : "job-" + parentJob.getId() + " was cancelled") + " (parent job cancelled before this job was scheduled)"));
            _jobDao.claimCancelDelivery(parentJob.getId());
        } else {
            completeAsyncJob(item.getContentId(), parentJob.getStatus(), 0,
                    "Job is not scheduled for execution as the parent job is done. Parent job state: " + parentJob.getStatus());
        }
        _jobMonitor.unregisterByJobId(item.getContentId());
        _queueMgr.purgeItem(item.getId());
        if (parentJob.isCancelRequested() && parentJob.getStatus() == Status.IN_PROGRESS) {
            finalizeCancelledJob(parentJob.getId());
        }
        return true;
    }

    private boolean isPseudoJob(final AsyncJob job) {
        return AsyncJobVO.JOB_DISPATCHER_PSEUDO.equals(job.getDispatcher()) && AsyncJobVO.PSEUDO_JOB_INSTANCE_TYPE.equals(job.getInstanceType());
    }

    @Override
    @ActionEvent(eventType = EventTypes.EVENT_JOB_CANCEL, eventDescription = "cancelling async job")
    public void cancelAsyncJob(final long jobId, final String reason) {
        final AsyncJobVO job = _jobDao.findByIdIncludingRemoved(jobId);
        String errMessage;
        if (job == null) {
            errMessage = "Cannot cancel, job no longer exists.";
            logger.debug(errMessage);
            _queueMgr.purgeAsyncJobQueueItemId(jobId);
            throw new CloudRuntimeException(errMessage);
        }

        final String cancelledBy = reason + " via " + managementServerName(getMsid());
        if (CallContext.current() != null) {
            CallContext.current().setEventDetails("Job id: " + job.getUuid() + ". " + cancelledBy);
        }

        final CloudRuntimeException stateRefusal = refusedByState(jobId, job);
        if (stateRefusal != null) {
            throw stateRefusal;
        }

        boolean onlyQueuedWork = false;
        if (job.getExecutingMsid() != null || isActiveJob(jobId)) {
            try {
                final Class<?> cmdClass = Class.forName(job.getCmd());
                final APICommand apiCommand = cmdClass.getAnnotation(APICommand.class);
                if (apiCommand == null && job.getRelated() != null && !job.getRelated().isEmpty()) {
                    throw refused("Cannot cancel job-" + jobId + ", it runs on behalf of job-" + job.getRelated() + "; cancel that job instead.");
                }
                if (apiCommand == null || !apiCommand.cancellable()) {
                    // none of its work has started while its work jobs are all still queued; cancelling then only frees the queue
                    if (!hasOnlyQueuedWork(jobId)) {
                        throw refused("Cannot cancel, job-" + jobId + " is not cancellable.");
                    }
                    logger.info("job-{} is not cancellable, but its work jobs are all still queued and nothing has started; cancelling it", jobId);
                    onlyQueuedWork = true;
                }
            } catch (final ClassNotFoundException e) {
                errMessage = "Command " + job.getCmd() + " of jobid " + job.getUuid() + " not found.";
                logger.error(errMessage, e);
                throw new CloudRuntimeException(errMessage);
            }
        }

        // ask before changing state: a job whose work cannot be stopped is refused, not recorded as cancelled
        for (final JobCancellationHandler handler : getJobCancellationHandlers()) {
            final String refusal = handler.checkJobCannotBeCancelled(jobId);
            if (refusal != null) {
                throw refused("Cannot cancel job-" + jobId + ", its work cannot be stopped at this point: " + refusal);
            }
        }

        logger.info("Cancellation of job-{} requested: {}", jobId, cancelledBy);
        if (!requestJobCancel(job, cancelledBy)) {
            // the job completed, or another cancel got in, since it was read: its result is left as it is
            final CloudRuntimeException lateRefusal = refusedByState(jobId, _jobDao.findByIdIncludingRemoved(jobId));
            throw lateRefusal != null ? lateRefusal : refused("Cannot cancel job-" + jobId + ", its state changed meanwhile.");
        }
        // the flag stops a queued work job from starting; one taken by a server before the flag is work under way that cannot be stopped
        if (onlyQueuedWork && !hasOnlyQueuedWork(jobId)) {
            withdrawJobCancel(jobId);
            throw refused("Cannot cancel job-" + jobId + ", its work started meanwhile and cannot be stopped.");
        }
        try {
            for (final JobCancellationHandler handler : getJobCancellationHandlers()) {
                if (!handler.cancelJobExecution(jobId, reason)) {
                    withdrawJobCancel(jobId);
                    throw refused("Cannot cancel job-" + jobId + ", the operation it is running could not be stopped.");
                }
            }
        } catch (final CloudRuntimeException e) {
            throw e;
        } catch (final Throwable t) {
            withdrawJobCancel(jobId);
            errMessage = "Unexpected exception when cancelling async job with id: " + jobId;
            logger.error(errMessage, t);
            throw new CloudRuntimeException(errMessage, t);
        }

        final AsyncJobVO current = _jobDao.findByIdIncludingRemoved(jobId);
        if (current != null && current.getStatus() != null && current.getStatus().done() && current.getStatus() != JobInfo.Status.CANCELLED) {
            throw refused("Cannot cancel job-" + jobId + ", it completed meanwhile. Current job status is " + current.getStatus() + ".");
        }

        final Long executingMsid = job.getExecutingMsid();
        if (executingMsid == null || executingMsid.equals(getMsid())) {
            finalizeCancelledJob(jobId);
        }
        cancelQueuedChildJobs(jobId, cancelledBy);
    }

    /** A refusal is the answer to a cancel the work cannot honour; the action event records it as such, with the reason, not as an error. */
    private CloudRuntimeException refused(final String message) {
        logger.info(message);
        if (CallContext.current() != null) {
            CallContext.current().putContextParameter(CallContext.REFUSAL_REASON_PARAM, message);
        }
        return new CloudRuntimeException(message);
    }

    @Override
    public List<AsyncJobVO> listCancelRequestedJobsExecutingOn(final long msid) {
        final List<AsyncJobVO> jobs = new ArrayList<>(_jobDao.getCancelRequestedJobs(msid));
        // a VM work job taken by this server runs for an API job that may be cancelled on another one
        for (final AsyncJobVO work : _jobDao.getRunningWorkJobs(msid)) {
            final AsyncJobVO parent = parentOf(work);
            if (parent != null && isJobCancelling(parent)) {
                jobs.add(work);
            }
        }
        return jobs;
    }

    private AsyncJobVO parentOf(final AsyncJobVO job) {
        if (StringUtils.isBlank(job.getRelated())) {
            return null;
        }
        try {
            return _jobDao.findByIdIncludingRemoved(Long.parseLong(job.getRelated()));
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    @Override
    public boolean claimJobCancelDelivery(final long jobId) {
        return _jobDao.claimCancelDelivery(jobId);
    }

    @Override
    public Set<Long> listMgmtServersExecutingJob(final long jobId) {
        final Set<Long> servers = new HashSet<>();
        final AsyncJobVO job = _jobDao.findByIdIncludingRemoved(jobId);
        if (job != null && job.getExecutingMsid() != null) {
            servers.add(job.getExecutingMsid());
        }
        for (final AsyncJobVO child : _jobDao.listChildJobs(jobId)) {
            if (child.getStatus() == JobInfo.Status.IN_PROGRESS && child.getExecutingMsid() != null) {
                servers.add(child.getExecutingMsid());
            }
        }
        return servers;
    }

    @Override
    public boolean isJobCancelDelivered(final long jobId) {
        final AsyncJobVO job = _jobDao.findByIdIncludingRemoved(jobId);
        return job != null && job.isCancelDelivered();
    }

    @Override
    public void finalizeCancelledJob(final long jobId) {
        final AsyncJobVO job = _jobDao.findById(jobId);
        if (job == null || !job.isCancelRequested() || job.getStatus() != JobInfo.Status.IN_PROGRESS) {
            return;
        }
        if (_jobMonitor.isActiveJob(jobId)) {
            logger.debug("Job-{} is cancelled but a thread on this server is still running it, it ends when that does", jobId);
            return;
        }
        for (final AsyncJobVO child : _jobDao.listChildJobs(jobId)) {
            if (child.getStatus() == JobInfo.Status.IN_PROGRESS) {
                logger.debug("Job-{} is cancelled but its child job-{} is still running, it ends when that does", jobId, child.getId());
                return;
            }
        }
        final String reason = getJobCancelReasonFromResult(job);
        completeAsyncJob(jobId, JobInfo.Status.CANCELLED, ApiErrorCode.INTERNAL_ERROR.getHttpCode(), cancelledResult(reason != null ? reason : "job-" + jobId + " was cancelled"));
    }

    private List<JobCancellationHandler> getJobCancellationHandlers() {
        return jobCancellationHandlers != null ? jobCancellationHandlers : Collections.emptyList();
    }

    private boolean isActiveJob(final long jobId) {
        // a VM work child runs on behalf of its API parent
        final AsyncJobVO relatedJob = _jobDao.getRelatedJob(String.valueOf(jobId));
        if (relatedJob != null) {
            return _jobMonitor.isActiveJob(relatedJob.getId());
        }
        return _jobMonitor.isActiveJob(jobId);
    }

    @Override
    public List<Class<?>> getCommands() {
        final List<Class<?>> cmdList = new ArrayList<>();
        cmdList.add(CancelAsyncJobCmd.class);
        return cmdList;
    }

    private GenericSearchBuilder<SyncQueueItemVO, Long> ContentIdsSearch;
    private GenericSearchBuilder<AsyncJobJoinMapVO, Long> JoinJobSearch;
    private SearchBuilder<AsyncJobVO> JobIdsSearch;
    private SearchBuilder<SyncQueueItemVO> QueueJobIdsSearch;
    private GenericSearchBuilder<AsyncJobJoinMapVO, Long> JoinJobIdsSearch;
    private GenericSearchBuilder<AsyncJobJoinMapVO, Long> JoinJobTimeSearch;

    protected AsyncJobManagerImpl() {
        // override default run level for manager components to start this early, otherwise, VirtualMachineManagerImpl will
        // get stuck in non-initializing job queue
        setRunLevel(ComponentLifecycle.RUN_LEVEL_FRAMEWORK);
    }

    private void publishOnEventBus(AsyncJob job, String jobEvent) {
        try {
            _eventBusPublisher.submit(new ManagedContextRunnable() {
                @Override
                protected void runInContext() {
                    publishJobEvent(job, jobEvent);
                }
            });
        } catch (RejectedExecutionException e) {
            logger.warn("Failed to publish async job event, event bus publisher is shut down", e);
        }
    }

    private void publishJobEvent(AsyncJob job, String jobEvent) {
        try {
            _messageBus.publish(null, AsyncJob.Topics.JOB_EVENT_PUBLISH, PublishScope.LOCAL,
                    new Pair<>(job, jobEvent));
        } catch (Throwable t) {
            logger.warn("Failed to publish async job event on message bus. jobId={}, jobEvent={}",
                    job != null ? job.getId() : null, jobEvent, t);
        }
    }

    @Override
    public List<AsyncJobVO> findFailureAsyncJobs(String... cmds) {
        return _jobDao.getFailureJobsSinceLastMsStart(getMsid(), cmds);
    }

    @Override
    public long countPendingJobs(String havingInfo, String... cmds) {
        return _jobDao.countPendingJobs(havingInfo, cmds);
    }

    // Returns the number of pending jobs for the given Management server msids.
    // NOTE: This is the msid and NOT the id
    @Override
    public long countPendingNonPseudoJobs(Long... msIds) {
    return _jobDao.countPendingNonPseudoJobs(msIds);
    }

    @Override
    public void enableAsyncJobs() {
        this.asyncJobsDisabled = false;
        this.asyncJobsDisabledTime = 0;
    }

    @Override
    public void disableAsyncJobs() {
        this.asyncJobsDisabled = true;
        this.asyncJobsDisabledTime = System.currentTimeMillis();
    }

    @Override
    public boolean isAsyncJobsEnabled() {
        return !asyncJobsDisabled;
    }
}
