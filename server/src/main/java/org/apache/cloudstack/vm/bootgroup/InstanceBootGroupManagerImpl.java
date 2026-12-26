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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.framework.jobs.AsyncJobExecutionContext;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceBootGroupReadinessRule;
import org.apache.cloudstack.vm.bootgroup.readiness.InstanceBootGroupReadinessRuleService;
import org.springframework.stereotype.Component;

import com.cloud.exception.ResourceUnavailableException;
import com.cloud.uservm.UserVm;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.InstanceGroup;
import com.cloud.vm.UserVmService;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.dao.InstanceBootGroupDao;
import com.cloud.vm.dao.InstanceBootGroupDetailsDao;
import com.cloud.vm.dao.InstanceBootGroupMemberDao;
import com.cloud.vm.dao.InstanceGroupDao;
import com.cloud.vm.dao.InstanceGroupVMMapDao;
import com.cloud.vm.dao.UserVmDao;

/**
 * Backend/orchestration half of the Instance Boot Group feature — tier concurrency, hypervisor
 * start/stop/reboot calls, and readiness-gated tier progression. API-cmd handling (ACL, validation,
 * response building, command registration) lives in {@code InstanceBootGroupApiServiceImpl}, which
 * delegates here with resolved domain objects.
 *
 * <p>Per-VM timeout/reboot-attempt bookkeeping during a start is kept purely in-memory, scoped to the
 * async job thread executing the start — it is not persisted. Surviving a management-server restart
 * mid-run is explicitly not a goal here; if the process restarts, the job (and this bookkeeping) is
 * simply lost, same as any other in-flight async job. Current readiness is queryable at any time via
 * {@code listInstanceBootGroupMembers?details=readiness}, not via a separate run-history API.</p>
 */
@Component
public class InstanceBootGroupManagerImpl extends ManagerBase implements InstanceBootGroupManager, Configurable {

    public static final ConfigKey<Long> ReadinessAttemptTimeoutSeconds = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.readiness.timeout.seconds", "300",
            "How long to wait (in seconds) for an instance to become ready during boot group orchestration before starting a new readiness retry attempt. Overridable per boot group.", true);

    public static final ConfigKey<Long> ReadinessMaxRetryAttempts = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.readiness.max.retry.attempts", "5",
            "Maximum number of readiness retry attempts for an instance that fails to become ready during boot group orchestration before the boot group start is halted. Overridable per boot group.", true);

    public static final ConfigKey<Long> ReadinessPollIntervalSeconds = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.readiness.poll.interval.seconds", "10",
            "How often (in seconds) to re-check instance/instance-group readiness during boot group orchestration, including the minimum pause after a readiness retry attempt that did not reboot the instance before repeating the check that just failed. A very low value can cause rapid repeated (\"hammering\") readiness retries against an instance/VR/host. Global only, not overridable per boot group.", true);

    public static final ConfigKey<Long> ReadinessInitialDelaySeconds = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.readiness.initial.delay.seconds", "30",
            "How long to wait (in seconds) after starting or rebooting an instance before its first readiness check of that attempt, giving the guest OS/agent/network time to come up. Overridable per boot group.", true);

    public static final ConfigKey<Boolean> ReadinessRebootOnRetry = new ConfigKey<>("Advanced", Boolean.class,
            "instance.boot.group.readiness.reboot.on.retry", "false",
            "Whether to reboot an instance between readiness retry attempts during boot group orchestration, instead of just waiting longer. Overridable per boot group.", true);

    public static final ConfigKey<Long> ReadinessCheckConcurrency = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.readiness.check.concurrency", "10",
            "Maximum number of instances within a single boot-order tier whose readiness is checked concurrently during boot group orchestration, so one slow check cannot delay every other instance's check in the same poll. Global only, not overridable per boot group.", true);

    public static final ConfigKey<Long> ActionDispatchConcurrency = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.action.dispatch.concurrency", "10",
            "Maximum number of instances within a single boot-order tier whose start/stop/reboot action is dispatched concurrently during boot group orchestration, so one slow hypervisor call cannot delay every other instance's action in the same tier. Global only, not overridable per boot group.", true);

    public static final ConfigKey<Long> MaxMembersPerBootGroup = new ConfigKey<>("Advanced", Long.class,
            "instance.boot.group.max.members", "10",
            "Maximum number of members that can be added to a single instance boot group.", true, ConfigKey.Scope.Domain);

    /** How long a start/stop/reboot/delete waits to acquire a boot group's exclusive lock before
     *  giving up and reporting it busy — short on purpose, since a second concurrent operation on
     *  the same boot group is refused outright rather than queued. */
    public static final int BOOT_GROUP_LOCK_WAIT_SECONDS = 2;

    /** How long {@link #drainExecutor} waits for a tier's pooled VM actions/readiness checks to
     *  actually finish once their futures have all been collected, before forcing them down with
     *  {@code shutdownNow()} — so the boot group's lock is never released while that pool still has
     *  live threads acting on its VMs. */
    private static final long EXECUTOR_DRAIN_TIMEOUT_SECONDS = 60L;

    /** Hard ceiling on how many {@link #EXECUTOR_DRAIN_TIMEOUT_SECONDS}-long waits {@link
     *  #drainExecutor} will spend on a pool that never reports itself terminated, even after being
     *  forced down -- so a single task stuck on something that ignores interruption (non-interruptible
     *  I/O, a VM job polling forever) can't hold the boot group's lock, and lock out every later
     *  operation on it, permanently. */
    private static final int EXECUTOR_DRAIN_MAX_ATTEMPTS = 5;

    @Inject
    private InstanceBootGroupDao instanceBootGroupDao;

    @Inject
    private InstanceBootGroupMemberDao instanceBootGroupMemberDao;

    @Inject
    private UserVmService userVmService;

    @Inject
    private UserVmDao userVmDao;

    @Inject
    private InstanceGroupDao instanceGroupDao;

    @Inject
    private InstanceGroupVMMapDao instanceGroupVMMapDao;

    @Inject
    private VirtualMachineManager virtualMachineManager;

    @Inject
    private InstanceBootGroupReadinessRuleService instanceBootGroupReadinessRuleService;

    @Inject
    private InstanceBootGroupDetailsDao instanceBootGroupDetailsDao;

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        VirtualMachine.State.getStateMachine().registerListener(new InstanceBootGroupVmStateListener(instanceBootGroupReadinessRuleService));
        return true;
    }

    @Override
    public String getConfigComponentName() {
        return InstanceBootGroupManagerImpl.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{ReadinessAttemptTimeoutSeconds, ReadinessMaxRetryAttempts, ReadinessPollIntervalSeconds, ReadinessInitialDelaySeconds, ReadinessRebootOnRetry, ReadinessCheckConcurrency,
                ActionDispatchConcurrency, MaxMembersPerBootGroup};
    }

    /** In-memory-only per-VM progress for a single start attempt — never persisted. Package-visible
     *  (rather than private) purely so tests can construct one and inspect retry/give-up state
     *  directly instead of via reflection. */
    protected static final class VmProgress {
        private final long vmId;
        private final Long bootGroupMemberId;
        private boolean ready;
        /** Set when this VM has exhausted its retry attempts but belongs to an InstanceGroup
         *  member, so the group's own readiness rule (e.g. a quorum rule) gets the final say
         *  instead of this one VM halting the whole boot group. */
        protected boolean gaveUp;
        protected int retryAttempts;
        /** Anchor for the per-attempt timeout window; reset on every retry, rebooted or not. */
        private long enteredWaitAtMs;
        /** Whether {@code enteredWaitAtMs} has been anchored for the attempt currently in progress —
         *  false right after a (re)boot, so the first poll past the initial-delay gate anchors it
         *  fresh instead of inheriting a stale value left over from before that gate was cleared. */
        private boolean attemptWindowAnchored;
        /** Anchor for the initial-delay grace period; only reset on the initial start and on an
         *  actual reboot — a no-op retry (reboot-on-retry disabled) leaves this alone, since there's
         *  no fresh boot to wait out. */
        private long lastBootedAtMs;

        protected VmProgress(long vmId, Long bootGroupMemberId) {
            this.vmId = vmId;
            this.bootGroupMemberId = bootGroupMemberId;
        }

        private String getAttemptsLog(long maxAttempts) {
            return String.format("%d/%d", retryAttempts + 1, maxAttempts);
        }
    }

    @Override
    public void startInstanceBootGroup(InstanceBootGroupVO group) {
        withBootGroupLock(group, "start", () -> {
            doStartInstanceBootGroup(group);
            return null;
        });
    }

    /**
     * Acquires {@code group}'s exclusive lock for the duration of {@code operation}, refusing
     * immediately (rather than queueing) if another start/stop/reboot/delete already holds it — the
     * user-facing contract for Row 6/16's "a second operation is refused" requirement.
     */
    private <T> T withBootGroupLock(InstanceBootGroupVO group, String operationName, Supplier<T> operation) {
        InstanceBootGroupVO locked = instanceBootGroupDao.acquireInLockTable(group.getId(), BOOT_GROUP_LOCK_WAIT_SECONDS);
        if (locked == null) {
            throw new CloudRuntimeException(group + " is busy with another start/stop/reboot/delete operation; refusing this " + operationName + " — try again once it completes");
        }
        try {
            return operation.get();
        } finally {
            instanceBootGroupDao.releaseFromLockTable(group.getId());
        }
    }

    /**
     * {@code shutdown()} alone only stops the pool from accepting new work -- it does not wait for
     * whatever is already running, so a caller that returns (or throws) right after it can release
     * the boot group's lock while this pool's threads are still acting on its VMs. Blocks until
     * {@code executor} actually terminates -- or {@link #EXECUTOR_DRAIN_MAX_ATTEMPTS} waits of {@link
     * #EXECUTOR_DRAIN_TIMEOUT_SECONDS} each have passed without that -- so by the time this returns
     * the pool is, almost always, genuinely idle. This includes while this thread is, or becomes,
     * interrupted while waiting: a caller that restores its interrupt flag before calling this (e.g.
     * after its own future.get() was interrupted) would otherwise make awaitTermination() return
     * immediately without having waited at all. Any interruption seen here -- the caller's or our own
     * -- is swallowed until this method is done waiting, then restored on this thread exactly once, so
     * the caller still observes it afterward.
     *
     * <p>{@code shutdownNow()} is called once the first wait elapses, to request that any
     * still-running task stop promptly, but it only requests interruption -- it does not confirm the
     * task (or an already-dispatched VM job it kicked off) actually stopped, so this keeps waiting
     * (and logging) past that point too, rather than returning immediately with work whose completion
     * was never confirmed. But a task stuck on something that ignores interruption (non-interruptible
     * I/O, a VM job polling forever) would otherwise hold this boot group's lock forever, locking out
     * every later operation on it until the management server is restarted -- worse than the narrow
     * race this exists to close -- so after {@code EXECUTOR_DRAIN_MAX_ATTEMPTS} total waits, this
     * gives up, logs an error, and returns anyway.</p>
     */
    private void drainExecutor(ExecutorService executor, String label, InstanceBootGroupVO group) {
        executor.shutdown();
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 1; attempt <= EXECUTOR_DRAIN_MAX_ATTEMPTS; attempt++) {
                // nanoTime(), not currentTimeMillis(): this is an elapsed-time budget, and a
                // wall-clock adjustment (NTP, manual, DST) during the wait would otherwise cut it
                // short or stretch it.
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(EXECUTOR_DRAIN_TIMEOUT_SECONDS);
                boolean terminated = false;
                while (!terminated) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        break;
                    }
                    try {
                        terminated = executor.awaitTermination(remainingNanos, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (terminated) {
                    return;
                }
                if (attempt == 1) {
                    logger.warn("{} pool for {} did not drain within {}s; forcing it down and continuing to wait, up to {} total attempt(s), before releasing {}'s lock",
                            label, group, EXECUTOR_DRAIN_TIMEOUT_SECONDS, EXECUTOR_DRAIN_MAX_ATTEMPTS, group);
                    executor.shutdownNow();
                } else if (attempt < EXECUTOR_DRAIN_MAX_ATTEMPTS) {
                    logger.warn("{} pool for {} is still not drained after being forced down (attempt {} of {}); continuing to wait rather than release {}'s lock with work still unconfirmed",
                            label, group, attempt, EXECUTOR_DRAIN_MAX_ATTEMPTS, group);
                }
            }
            logger.error("{} pool for {} did not drain after {} attempt(s) ({}s total) even after being forced down; releasing {}'s lock anyway -- a task is stuck on something that ignores interruption. Investigate; the management server may need a restart to actually stop it",
                    label, group, EXECUTOR_DRAIN_MAX_ATTEMPTS, EXECUTOR_DRAIN_MAX_ATTEMPTS * EXECUTOR_DRAIN_TIMEOUT_SECONDS, group);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void doStartInstanceBootGroup(InstanceBootGroupVO group) {
        List<InstanceBootGroupMemberVO> members = instanceBootGroupMemberDao.listByBootGroupId(group.getId());
        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = groupByOrder(members);
        logger.info("Starting {}: {} tier(s), {} member(s) total", group, tiers.size(), members.size());
        long groupStartedAtMs = System.currentTimeMillis();

        for (Map.Entry<Integer, List<InstanceBootGroupMemberVO>> tierEntry : tiers.entrySet()) {
            int tierOrder = tierEntry.getKey();
            List<InstanceBootGroupMemberVO> tierMembers = tierEntry.getValue();

            Map<Long, VmProgress> progressByVmId = new LinkedHashMap<>();
            Map<Long, InstanceBootGroupMemberVO> memberById = new HashMap<>();
            for (InstanceBootGroupMemberVO member : tierMembers) {
                memberById.put(member.getId(), member);
                for (Long vmId : resolveVmIds(List.of(member))) {
                    progressByVmId.put(vmId, new VmProgress(vmId, member.getId()));
                }
            }
            List<Long> tierVmIds = new ArrayList<>(progressByVmId.keySet());
            logger.info("Starting tier {} of {}: {} member(s), {} VM(s)", tierOrder, group, tierMembers.size(), tierVmIds.size());
            long tierStartedAtMs = System.currentTimeMillis();

            try {
                runTierConcurrently(tierVmIds, group, "start", vmId -> {
                    VmProgress progress = progressByVmId.get(vmId);
                    UserVmVO vm = userVmDao.findById(vmId);
                    boolean alreadyRunning = vm != null && VirtualMachine.State.Running.equals(vm.getState());
                    if (vm != null && !alreadyRunning) {
                        try {
                            startVirtualMachineWithTransientRetry(vm);
                        } catch (Exception e) {
                            recordStartFailure(group, memberById.get(progress.bootGroupMemberId), progress, vm, e);
                            return;
                        }
                    }
                    anchorInitialDelay(group, progress, vm, alreadyRunning);
                }, true);
            } catch (CloudRuntimeException e) {
                halt(group, "Failed to start a VM in tier " + tierOrder + ": " + e.getMessage());
                throw e;
            }

            waitForTierReady(group, tierOrder, tierMembers, progressByVmId);
            logger.info("Tier {} of {} is ready ({}ms)", tierOrder, group, System.currentTimeMillis() - tierStartedAtMs);
        }

        logger.info("{} start completed ({}ms)", group, System.currentTimeMillis() - groupStartedAtMs);
    }

    // Bounded to comfortably outlast a host agent restart (~2 minutes): backoff doubles from 2s up
    // to a 30s cap, so 8 gaps across 9 attempts sum to 150s.
    private static final int START_TRANSIENT_RETRY_ATTEMPTS = 9;
    private static final long START_TRANSIENT_RETRY_BASE_BACKOFF_MS = 2000L;
    private static final long START_TRANSIENT_RETRY_MAX_BACKOFF_MS = 30000L;

    /**
     * A VM start can fail with {@link ResourceUnavailableException} for reasons that are typically
     * brief (e.g. the destination host's agent restarting) rather than permanent — retry a bounded
     * number of times with exponential backoff before letting the failure escalate to a tier/group
     * abort. Any other exception (e.g. insufficient capacity) is not retried here.
     */
    private void startVirtualMachineWithTransientRetry(UserVmVO vm) throws ResourceUnavailableException {
        ResourceUnavailableException lastFailure;
        int attempt = 1;
        while (true) {
            try {
                userVmService.startVirtualMachine(vm, null);
                return;
            } catch (ResourceUnavailableException e) {
                lastFailure = e;
            } catch (Exception e) {
                ResourceUnavailableException unwrapped = findResourceUnavailableCause(e);
                if (unwrapped == null) {
                    throw new CloudRuntimeException("Failed to start " + vm, e);
                }
                lastFailure = unwrapped;
            }
            if (attempt >= START_TRANSIENT_RETRY_ATTEMPTS) {
                throw lastFailure;
            }
            long backoffMs = Math.min(START_TRANSIENT_RETRY_BASE_BACKOFF_MS << (attempt - 1), START_TRANSIENT_RETRY_MAX_BACKOFF_MS);
            logger.warn("Transient failure starting {} (attempt {}/{}): {} — retrying after {}ms",
                    vm, attempt, START_TRANSIENT_RETRY_ATTEMPTS, lastFailure.getMessage(), backoffMs);
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw lastFailure;
            }
            attempt++;
        }
    }

    /**
     * {@code VirtualMachineManagerImpl.retrieveVmFromJobOutcome} wraps a work-job's
     * {@link ResourceUnavailableException} in a generic unchecked {@code RuntimeException}, losing
     * its type — unwrap it here so a host whose agent is merely restarting still gets retried
     * instead of aborting the tier/group on the very first attempt.
     */
    private static ResourceUnavailableException findResourceUnavailableCause(Throwable t) {
        for (Throwable cause = t; cause != null; cause = cause.getCause()) {
            if (cause instanceof ResourceUnavailableException) {
                return (ResourceUnavailableException) cause;
            }
        }
        return null;
    }

    /**
     * If the VM was already running, anchors the initial-delay grace period to when CloudStack last
     * confirmed its power state rather than to "now" — so it waits out only what's left of the
     * delay (or none) instead of a full fresh wait it doesn't need.
     */
    private void anchorInitialDelay(InstanceBootGroupVO group, VmProgress progress, UserVmVO vm, boolean alreadyRunning) {
        long now = System.currentTimeMillis();
        // Provisional only — checkVmReadiness re-anchors this once the initial-delay gate actually
        // clears for this attempt, so a long delay doesn't eat into the attempt's own timeout budget.
        progress.enteredWaitAtMs = now;
        progress.attemptWindowAnchored = false;
        if (alreadyRunning && vm.getPowerStateUpdateTime() != null) {
            progress.lastBootedAtMs = vm.getPowerStateUpdateTime().getTime();
            logger.debug("{} was already running (power state last confirmed {}); readiness checks begin after any remaining portion of the {}s initial delay",
                    vm, vm.getPowerStateUpdateTime(), effectiveInitialDelaySeconds(group));
        } else {
            progress.lastBootedAtMs = now;
            logger.debug("{} start action completed; readiness checks begin after the {}s initial delay", vm, effectiveInitialDelaySeconds(group));
        }
    }

    /**
     * A VM that could never be started (e.g. insufficient capacity) is handled exactly like a VM
     * that exhausted its readiness retries: a direct VirtualMachine member still halts the whole
     * group, but an InstanceGroup member's own quorum/retry logic in {@code waitForTierReady} gets
     * the final say instead of this one VM's start failure aborting the tier immediately.
     */
    private void recordStartFailure(InstanceBootGroupVO group, InstanceBootGroupMemberVO member, VmProgress progress, UserVmVO vm, Exception cause) {
        progress.gaveUp = true;
        if (member != null && InstanceBootGroupMember.MemberType.InstanceGroup.equals(member.getMemberType())) {
            logger.warn("{} failed to start; giving up on it and deferring to {}'s own readiness rule: {}", vm, member, cause.getMessage());
            return;
        }
        String reason = String.format("Instance '%s' failed to start: %s", vm != null ? vm.getName() : progress.vmId, cause.getMessage());
        logger.warn("{} failed to start; halting {}: {}", vm, group, cause.getMessage());
        halt(group, reason);
        throw new CloudRuntimeException(reason, cause);
    }

    /**
     * Polls every not-yet-settled VM in the tier concurrently (bounded by
     * {@code ReadinessCheckConcurrency}) until the whole tier — VMs and any InstanceGroup
     * members — reports ready, or a halt is triggered.
     */
    private void waitForTierReady(InstanceBootGroupVO group, int tierOrder, List<InstanceBootGroupMemberVO> tierMembers, Map<Long, VmProgress> progressByVmId) {
        Map<Long, InstanceBootGroupMemberVO> memberById = new HashMap<>();
        Map<Long, Boolean> membersReadyStatus = new ConcurrentHashMap<>();
        for (InstanceBootGroupMemberVO member : tierMembers) {
            memberById.put(member.getId(), member);
            membersReadyStatus.put(member.getId(), false);
        }
        final long effectiveMaxRetryAttempts = effectiveMaxRetryAttempts(group);
        final long effectiveTimeoutSeconds = effectiveTimeoutSeconds(group);
        final long effectivePollIntervalSeconds = effectivePollIntervalSeconds();
        final long pollIntervalMs = effectivePollIntervalSeconds * 1000L;
        final boolean effectiveRebootOnRetry = effectiveRebootOnRetry(group);
        int concurrency = (int) Math.max(1, Math.min(progressByVmId.size(), effectiveReadinessCheckConcurrency()));
        // Bound the polling loop: initial delay + maxAttempts full timeout windows + inter-poll sleeps between them.
        // At least one timeout window is always budgeted so a single check is never starved out, even if
        // maxAttempts is configured to 0. When reboot-on-retry is on, every retry attempt after the first
        // re-incurs its own initial delay too (checkVmReadiness re-anchors it on reboot) -- without this
        // extra term, a long initial delay can make the tier give up before a later attempt's window
        // even has a chance to finish.
        //
        // One poll-interval of slack is budgeted per attempt (not per gap between attempts): each
        // attempt's window is only anchored by whichever poll first notices its gate has cleared
        // (initial delay for attempt 1, the previous attempt's own timeout for every attempt after),
        // and that poll can land up to a full interval after the gate actually cleared. Without this,
        // the deadline can fall before an attempt's anchored window -- and a VM that becomes ready
        // right near that edge is never checked again.
        long extraInitialDelaysForRebootMs = effectiveRebootOnRetry
                ? effectiveInitialDelaySeconds(group) * Math.max(0, effectiveMaxRetryAttempts - 1) * 1000L : 0L;
        // A VM's attempt window is anchored lazily, the first time its check actually runs on the
        // bounded pool -- not when this method starts. With more VMs than concurrency, later VMs in
        // the same poll queue behind earlier ones, so their first check (and the window it anchors)
        // can land well after this method began. Each wave beyond the first is budgeted at a full
        // timeout window, since a check is only bounded by the attempt's own remaining budget.
        long queuedWavesBeyondFirst = Math.max(0, (long) Math.ceil((double) progressByVmId.size() / concurrency) - 1);
        long queueingDelayMs = queuedWavesBeyondFirst * effectiveTimeoutSeconds * 1000L;
        long maxWaitMs = (effectiveInitialDelaySeconds(group) + Math.max(1, effectiveMaxRetryAttempts) * effectiveTimeoutSeconds
                + Math.max(1, effectiveMaxRetryAttempts) * effectivePollIntervalSeconds) * 1000L + extraInitialDelaysForRebootMs + queueingDelayMs;
        long deadline = System.currentTimeMillis() + maxWaitMs;
        logger.debug("Waiting for tier {} of {} to become ready: {} VM(s) tracked, timeout={}s, pollInterval={}s, checkConcurrency={}, maxWait={}ms",
                tierOrder, group, progressByVmId.size(), effectiveTimeoutSeconds, effectivePollIntervalSeconds, concurrency, maxWaitMs);

        CallContext callerContext = CallContext.current();
        ExecutorService readinessExecutor = Executors.newFixedThreadPool(concurrency, new NamedThreadFactory("InstanceBootGroup-readiness-" + tierOrder));
        try {
            while (System.currentTimeMillis() < deadline) {
                List<Future<Void>> futures = new ArrayList<>();
                for (VmProgress progress : progressByVmId.values()) {
                    if (progress.ready || progress.gaveUp) {
                        continue;
                    }
                    futures.add(readinessExecutor.submit(() -> {
                        CallContext.register(callerContext, ApiCommandResourceType.VirtualMachine);
                        // See runTierConcurrently's own comment for why this pool deliberately never
                        // runs a task inside the caller's own job context.
                        try {
                            checkVmReadiness(group, progress, memberById, membersReadyStatus,
                                    effectiveMaxRetryAttempts, effectiveTimeoutSeconds, effectiveRebootOnRetry);
                        } finally {
                            AsyncJobExecutionContext.unregister();
                            CallContext.unregister();
                        }
                        return null;
                    }));
                }
                // Every future submitted this iteration is awaited here regardless of an earlier one's
                // outcome -- so a failure never abandons a sibling readiness check still running on
                // this pool, which would otherwise keep acting on its VM after the tier (and the boot
                // group lock around it) has already moved on.
                CloudRuntimeException firstFailure = null;
                for (Future<Void> future : futures) {
                    try {
                        future.get();
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause() != null ? e.getCause() : e;
                        if (firstFailure == null) {
                            firstFailure = cause instanceof CloudRuntimeException ? (CloudRuntimeException) cause
                                    : new CloudRuntimeException("Failed to evaluate readiness for a VM in tier " + tierOrder + " of " + group.getName() + ": " + cause.getMessage(), cause);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        if (firstFailure == null) {
                            firstFailure = new CloudRuntimeException("Interrupted while evaluating readiness for tier " + tierOrder + " of " + group.getName(), e);
                        }
                    }
                }
                if (firstFailure != null) {
                    throw firstFailure;
                }

                checkInstanceGroupMembersReady(group, tierMembers, progressByVmId, membersReadyStatus);

                if (membersReadyStatus.values().stream().allMatch(Boolean::booleanValue)) {
                    return;
                }

                sleep(pollIntervalMs);
            }
            String reason = String.format("Tier %d of boot group '%s' did not become ready within the maximum wait of %dms", tierOrder, group.getName(), maxWaitMs);
            logger.error(reason);
            halt(group, reason);
            throw new CloudRuntimeException(reason);
        } finally {
            drainExecutor(readinessExecutor, "Readiness check", group);
        }
    }

    /**
     * Runs on one of {@code waitForTierReady}'s pooled threads for a single VM: gates on the
     * initial-delay window, dispatches this poll's check with the remaining time budget, and treats
     * Error the same as NotReady — both get a retry before anything halts.
     *
     * <p>Package-visible (rather than private) so tests can call it directly instead of via
     * reflection.</p>
     */
    protected void checkVmReadiness(InstanceBootGroupVO group, VmProgress progress, Map<Long, InstanceBootGroupMemberVO> memberById,
            Map<Long, Boolean> membersReadyStatus, long effectiveMaxRetryAttempts, long effectiveTimeoutSeconds,
            boolean effectiveRebootOnRetry) {
        UserVmVO vm = userVmDao.findById(progress.vmId);
        long now = System.currentTimeMillis();
        long elapsedSinceBootMs = now - progress.lastBootedAtMs;
        long initialDelayMs = effectiveInitialDelaySeconds(group) * 1000L;
        if (elapsedSinceBootMs < initialDelayMs) {
            logger.debug("{} still within the initial delay window ({}ms elapsed of {}ms since last boot) — skipping readiness check this poll. Attempt: {}",
                    vm, elapsedSinceBootMs, initialDelayMs, progress.getAttemptsLog(effectiveMaxRetryAttempts));
            return;
        }
        // The attempt's timeout window starts counting from the first real check past the initial
        // delay, not from whenever it was provisionally anchored (e.g. VM-start time) — otherwise a
        // long initial delay eats into, or even exceeds, the attempt's own budget.
        if (!progress.attemptWindowAnchored) {
            progress.enteredWaitAtMs = now;
            progress.attemptWindowAnchored = true;
        }

        long elapsedMs = now - progress.enteredWaitAtMs;
        long remainingMs = Math.max(0, effectiveTimeoutSeconds * 1000L - elapsedMs);
        String attemptLabel = progress.getAttemptsLog(effectiveMaxRetryAttempts);
        logger.debug("Evaluating readiness of {} for {} ({}ms since this attempt started, {}ms remaining budget). Attempt: {}",
                vm, group, elapsedMs, remainingMs, attemptLabel);
        InstanceBootGroupMemberVO member = memberById.get(progress.bootGroupMemberId);
        // Pin this VM's inherited rules to the InstanceGroup member it's actually being orchestrated
        // under, frozen for this tier, rather than letting a live re-lookup silently drop them if the
        // VM is moved out of that group mid-wait.
        Long pinnedInstanceGroupId = member != null && InstanceBootGroupMember.MemberType.InstanceGroup.equals(member.getMemberType())
                ? member.getMemberId() : null;
        InstanceBootGroupReadinessRule.Status readiness = instanceBootGroupReadinessRuleService.evaluateVmReadiness(group.getId(), progress.vmId, remainingMs, attemptLabel, pinnedInstanceGroupId);
        if (readiness == InstanceBootGroupReadinessRule.Status.Ready) {
            progress.ready = true;
            logger.debug("{} is ready for {}", vm, group);
            if (member != null && InstanceBootGroupMember.MemberType.VirtualMachine.equals(member.getMemberType())) {
                membersReadyStatus.put(progress.bootGroupMemberId, true);
            }
            return;
        }

        // Not ready yet, but this attempt's timeout window hasn't actually elapsed — keep polling
        // within it instead of consuming a retry on every poll.
        if (elapsedMs < effectiveTimeoutSeconds * 1000L) {
            logger.debug("{} not yet ready ({}ms elapsed of {}ms attempt window) — polling again before counting this as a failed attempt. Attempt: {}",
                    vm, elapsedMs, effectiveTimeoutSeconds * 1000L, attemptLabel);
            return;
        }

        if (progress.retryAttempts < effectiveMaxRetryAttempts - 1) {
            if (effectiveRebootOnRetry) {
                try {
                    rebootVm(progress.vmId);
                    progress.lastBootedAtMs = now;
                    progress.attemptWindowAnchored = false;
                } catch (CloudRuntimeException e) {
                    // The reboot itself failing (e.g. the VM's domain is already gone) doesn't make
                    // this VM unrecoverable — treat it the same as a failed attempt and let HA or a
                    // later retry deal with it, instead of aborting the whole boot group over it.
                    logger.warn("{} reboot failed during a boot group readiness retry attempt; treating as a failed attempt instead of a fatal abort: {}",
                            vm, e.getMessage());
                    progress.enteredWaitAtMs = now;
                }
            } else {
                progress.enteredWaitAtMs = now;
            }
            logger.debug("{} readiness retry attempt {} of {} with a reboot={}",
                    vm, progress.getAttemptsLog(effectiveMaxRetryAttempts), group, effectiveRebootOnRetry);
            progress.retryAttempts++;
        } else {
            progress.gaveUp = true;
            if (member != null && InstanceBootGroupMember.MemberType.InstanceGroup.equals(member.getMemberType())) {
                logger.warn("{} failed readiness after {} retry attempts; giving up on it and deferring to {}'s own readiness rule",
                        vm, progress.getAttemptsLog(effectiveMaxRetryAttempts), member);
            } else {
                String reason = String.format("Instance '%s' failed readiness after %s retry attempts",
                        vm.getName(), progress.getAttemptsLog(effectiveMaxRetryAttempts));
                logger.warn("{} failed readiness after {} retry attempts; halting {}",
                        vm, progress.getAttemptsLog(effectiveMaxRetryAttempts), group);
                halt(group, reason);
                throw new CloudRuntimeException(reason);
            }
        }
    }

    /**
     * Sequential pass over the tier's InstanceGroup members, run once all of this poll's per-VM
     * tasks finish. An empty member list is treated as settled — {@code allMatch()} on an empty
     * stream is vacuously true either way, so there's nothing left to wait for.
     */
    private void checkInstanceGroupMembersReady(InstanceBootGroupVO group, List<InstanceBootGroupMemberVO> tierMembers,
            Map<Long, VmProgress> progressByVmId, Map<Long, Boolean> membersReadyStatus) {
        for (InstanceBootGroupMemberVO member : tierMembers) {
            if (!InstanceBootGroupMember.MemberType.InstanceGroup.equals(member.getMemberType()) || membersReadyStatus.getOrDefault(member.getId(), false)) {
                continue;
            }
            InstanceGroup instanceGroup = instanceGroupDao.findById(member.getMemberId());
            Collection<VmProgress> memberProgresses = progressByVmId.values().stream()
                    .filter(p -> member.getId() == (p.bootGroupMemberId == null ? -1 : p.bootGroupMemberId))
                    .collect(Collectors.toList());
            if (!memberProgresses.isEmpty() && memberProgresses.stream().allMatch(p -> !p.ready && !p.gaveUp)) {
                logger.debug("{} part of {} has no VMs that are ready or have exhausted their retries yet", instanceGroup, group);
                continue;
            }

            Set<Long> permanentlyFailedVmIds = memberProgresses.stream()
                    .filter(p -> p.gaveUp)
                    .map(p -> p.vmId)
                    .collect(Collectors.toSet());
            // Frozen at this tier's start (progressByVmId is built once before the wait loop begins),
            // so a member evaluation never drifts mid-wait if the live InstanceGroup's membership changes.
            Set<Long> memberVmIdSnapshot = memberProgresses.stream().map(p -> p.vmId).collect(Collectors.toSet());
            InstanceBootGroupReadinessRule.Status groupStatus =
                    instanceBootGroupReadinessRuleService.evaluateInstanceGroupReadiness(group.getId(), member.getMemberId(), permanentlyFailedVmIds, memberVmIdSnapshot);
            if (groupStatus == InstanceBootGroupReadinessRule.Status.Ready) {
                membersReadyStatus.put(member.getId(), true);
                logger.info("{} part of {} reached readiness state Ready", instanceGroup, group);
                continue;
            }
            if ((InstanceBootGroupReadinessRule.Status.Error.equals(groupStatus) || InstanceBootGroupReadinessRule.Status.NotReady.equals(groupStatus)) &&
                    memberProgresses.stream().allMatch(p -> p.ready || p.gaveUp)) {
                String reason = String.format("Instance group '%s' failed its own readiness rules", instanceGroup.getName());
                logger.error("{} failed its own readiness rules; halting {}", instanceGroup, group);
                halt(group, reason);
                throw new CloudRuntimeException(reason);
            }
        }
    }

    /**
     * Only stops the orchestration loop — never stops a VM, since every VM touched by this point may
     * already be running and tearing it down would be destructive, not recoverable.
     */
    private void halt(InstanceBootGroupVO group, String reason) {
        logger.warn("Halting {} start: {}", group, reason);
    }

    private void rebootVm(long vmId) {
        UserVmVO vm = userVmDao.findById(vmId);
        if (vm == null) {
            logger.warn("Cannot reboot instance id {} for a boot group readiness retry: VM not found", vmId);
            return;
        }
        logger.debug("Rebooting {} for a boot group readiness retry attempt", vm);
        try {
            virtualMachineManager.reboot(vm.getUuid(), null);
        } catch (Exception e) {
            throw new CloudRuntimeException("Failed to reboot VM " + vm + " during boot group readiness retry: " + e.getMessage(), e);
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CloudRuntimeException("Interrupted while waiting for boot group tier readiness", e);
        }
    }

    private long effectiveTimeoutSeconds(InstanceBootGroupVO group) {
        String override = instanceBootGroupDetailsDao.getDetail(group.getId(), ReadinessAttemptTimeoutSeconds.key());
        return override != null ? Long.parseLong(override) : ReadinessAttemptTimeoutSeconds.value();
    }

    private long effectiveMaxRetryAttempts(InstanceBootGroupVO group) {
        String override = instanceBootGroupDetailsDao.getDetail(group.getId(), ReadinessMaxRetryAttempts.key());
        return override != null ? Long.parseLong(override) : ReadinessMaxRetryAttempts.value();
    }

    private long effectivePollIntervalSeconds() {
        return ReadinessPollIntervalSeconds.value();
    }

    private long effectiveReadinessCheckConcurrency() {
        return ReadinessCheckConcurrency.value();
    }

    private long effectiveInitialDelaySeconds(InstanceBootGroupVO group) {
        String override = instanceBootGroupDetailsDao.getDetail(group.getId(), ReadinessInitialDelaySeconds.key());
        return override != null ? Long.parseLong(override) : ReadinessInitialDelaySeconds.value();
    }

    private boolean effectiveRebootOnRetry(InstanceBootGroupVO group) {
        String override = instanceBootGroupDetailsDao.getDetail(group.getId(), ReadinessRebootOnRetry.key());
        return override != null ? Boolean.parseBoolean(override) : ReadinessRebootOnRetry.value();
    }

    @Override
    public List<String> stopInstanceBootGroup(InstanceBootGroupVO group, boolean forced) {
        return withBootGroupLock(group, "stop", () -> doStopInstanceBootGroup(group, forced));
    }

    private List<String> doStopInstanceBootGroup(InstanceBootGroupVO group, boolean forced) {
        List<InstanceBootGroupMemberVO> members = instanceBootGroupMemberDao.listByBootGroupId(group.getId());
        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = groupByOrderDescending(members);
        logger.info("Stopping {}: {} tier(s), {} member(s) total, forced={}", group, tiers.size(), members.size(), forced);
        long groupStoppedAtMs = System.currentTimeMillis();
        List<String> failures = new ArrayList<>();

        for (Map.Entry<Integer, List<InstanceBootGroupMemberVO>> tier : tiers.entrySet()) {
            List<Long> vmIds = resolveVmIds(tier.getValue());
            failures.addAll(runTierConcurrently(vmIds, group, "stop", vmId -> {
                UserVmVO vm = userVmDao.findById(vmId);
                if (vm != null && vm.getState() != com.cloud.vm.VirtualMachine.State.Stopped) {
                    // stopVirtualMachine can return null/false without throwing (e.g. host
                    // unreachable) -- treat that the same as a thrown failure instead of silently
                    // reporting success.
                    UserVm result = userVmService.stopVirtualMachine(vmId, forced);
                    if (result == null) {
                        throw new CloudRuntimeException("stopVirtualMachine returned no result for VM " + vmId);
                    }
                }
            }, false));
        }

        logger.info("{} stop completed ({}ms), {} failure(s)", group, System.currentTimeMillis() - groupStoppedAtMs, failures.size());
        return failures;
    }

    @Override
    public void rebootInstanceBootGroup(InstanceBootGroupVO group, boolean forced) {
        logger.info("Rebooting {}: stopping, then starting", group);
        // One lock held across both halves -- taking it twice (once per call) would leave an
        // unlocked gap between the stop and the start where a second operation could slip in.
        withBootGroupLock(group, "reboot", () -> {
            doStopInstanceBootGroup(group, forced);
            doStartInstanceBootGroup(group);
            return null;
        });
    }

    /**
     * Runs {@code action} for every VM in a tier concurrently. Each thread gets a copied
     * {@link CallContext} — without one, a VM lifecycle action routed through the job-queue path
     * fails to submit its sub-job ("no lock found").
     *
     * @param haltOnFailure when true (start), the first per-VM failure aborts immediately so the
     *                      caller can halt the whole boot group; when false (stop, which continues
     *                      through every tier regardless per its own documented contract), every
     *                      VM's action is still attempted and failures are logged, not thrown.
     * @return a failure message for every VM {@code action} failed on; empty if every VM succeeded.
     *         Always empty when {@code haltOnFailure} is true, since the first failure throws instead.
     */
    private List<String> runTierConcurrently(List<Long> vmIds, InstanceBootGroupVO group,
                                     String actionName, VmAction action, boolean haltOnFailure) {
        if (vmIds.isEmpty()) {
            return Collections.emptyList();
        }

        logger.debug("Running '{}' action for a tier of {}: {} VM id(s) {}",
                actionName, group, vmIds.size(), vmIds);
        long actionStartedAtMs = System.currentTimeMillis();
        CallContext callerContext = CallContext.current();
        int threadCount = Math.max(1, Math.min(vmIds.size(), ActionDispatchConcurrency.value().intValue()));
        ExecutorService executor = Executors.newFixedThreadPool(
                threadCount, new NamedThreadFactory("InstanceBootGroup-" + actionName));

        try {
            List<Future<?>> futures = new ArrayList<>(vmIds.size());

            for (Long vmId : vmIds) {
                futures.add(executor.submit(new ManagedContextRunnable() {
                    @Override
                    protected void runInContext() {
                        CallContext.register(callerContext, ApiCommandResourceType.VirtualMachine);
                        CallContext.current().setEventResourceId(vmId);
                        // Deliberately not running inside this orchestration's own job context: a work
                        // job the action dispatches would otherwise "join" the boot-group job itself,
                        // and that work job's own completion can trip AsyncJobManagerImpl's
                        // wakeup/purge of the *parent* job's sync-queue item
                        // (wakeupByJoinedJobCompletion) while this tier's other VMs are still
                        // mid-action -- letting a queued operation on this boot group get dispatched
                        // before orchestration actually releases its lock. Leaving no execution context
                        // set here means anything downstream that needs one falls back to the
                        // framework's own isolated, per-thread pseudo job instead -- still correctly
                        // attributed via the CallContext just registered above.
                        try {
                            action.run(vmId);
                        } catch (Exception e) {
                            // The caller only unwraps one level (getCause().getMessage()) when
                            // building the failure message it surfaces -- include e's own message
                            // here too, or a reason like "host unreachable" never reaches the caller.
                            throw new CloudRuntimeException(String.format("Failed to %s VM %d: %s", actionName, vmId, e.getMessage()), e);
                        } finally {
                            AsyncJobExecutionContext.unregister();
                            CallContext.unregister();
                        }
                    }
                }));
            }

            List<String> failures = new ArrayList<>();
            // As in waitForTierReady, every future is awaited here even once a failure is known, so a
            // halting failure never abandons a sibling VM action still running on this pool.
            CloudRuntimeException firstFailure = null;
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    String message = String.format("Failed to %s a VM in boot group %s: %s",
                            actionName, group.getName(), cause.getMessage());
                    if (haltOnFailure) {
                        if (firstFailure == null) {
                            firstFailure = new CloudRuntimeException(message, cause);
                        }
                    } else {
                        logger.warn(message, cause);
                        failures.add(message);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    String message = String.format("Interrupted while waiting to %s VMs in boot group %s",
                            actionName, group.getName());
                    if (haltOnFailure) {
                        if (firstFailure == null) {
                            firstFailure = new CloudRuntimeException(message, e);
                        }
                    } else {
                        logger.warn(message, e);
                        failures.add(message);
                    }
                }
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
            if (!failures.isEmpty()) {
                logger.warn("'{}' action for a tier of {} completed with {} failure(s) out of {} VM(s)",
                        actionName, group, failures.size(), vmIds.size());
            }
            logger.debug("'{}' action for a tier of {} completed for {} VM(s) in {}ms",
                    actionName, group, vmIds.size(), System.currentTimeMillis() - actionStartedAtMs);
            return failures;
        } finally {
            drainExecutor(executor, "'" + actionName + "' action", group);
        }
    }

    private Map<Integer, List<InstanceBootGroupMemberVO>> groupByOrder(List<InstanceBootGroupMemberVO> members) {
        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = new TreeMap<>();
        for (InstanceBootGroupMemberVO m : members) {
            tiers.computeIfAbsent(m.getBootOrder(), k -> new ArrayList<>()).add(m);
        }
        return tiers;
    }

    private Map<Integer, List<InstanceBootGroupMemberVO>> groupByOrderDescending(List<InstanceBootGroupMemberVO> members) {
        Map<Integer, List<InstanceBootGroupMemberVO>> tiers = new TreeMap<>(Comparator.reverseOrder());
        for (InstanceBootGroupMemberVO m : members) {
            tiers.computeIfAbsent(m.getBootOrder(), k -> new ArrayList<>()).add(m);
        }
        return tiers;
    }

    private List<Long> resolveVmIds(List<InstanceBootGroupMemberVO> tierMembers) {
        List<Long> vmIds = new ArrayList<>();
        for (InstanceBootGroupMemberVO member : tierMembers) {
            if (member.getMemberType() == InstanceBootGroupMember.MemberType.VirtualMachine) {
                vmIds.add(member.getMemberId());
            } else {
                instanceGroupVMMapDao.listByGroupId(member.getMemberId())
                        .forEach(map -> vmIds.add(map.getInstanceId()));
            }
        }
        return vmIds;
    }

    @FunctionalInterface
    private interface VmAction {
        void run(long vmId) throws Exception;
    }
}
