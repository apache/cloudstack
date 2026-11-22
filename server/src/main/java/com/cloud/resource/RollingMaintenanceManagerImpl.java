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
package com.cloud.resource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import org.apache.cloudstack.affinity.AffinityGroupProcessor;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.command.admin.host.PrepareForHostMaintenanceCmd;
import org.apache.cloudstack.api.command.admin.resource.StartRollingMaintenanceCmd;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.framework.jobs.AsyncJobExecutionContext;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.ObjectUtils;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.RollingMaintenanceAnswer;
import com.cloud.agent.api.RollingMaintenanceCommand;
import com.cloud.alert.AlertManager;
import com.cloud.capacity.CapacityManager;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.ClusterDetailsVO;
import com.cloud.deploy.DeployDestination;
import com.cloud.deploy.DeploymentPlanningManager;
import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventVO;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostTagVO;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.host.dao.HostTagsDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.org.Cluster;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.utils.Pair;
import com.cloud.utils.StringUtils;
import com.cloud.utils.Ternary;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine.State;
import com.cloud.vm.VirtualMachineProfileImpl;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;

public class RollingMaintenanceManagerImpl extends ManagerBase implements RollingMaintenanceManager {

    @Inject
    private HostDao hostDao;
    @Inject
    private AgentManager agentManager;
    @Inject
    private ResourceManager resourceManager;
    @Inject
    private CapacityManager capacityManager;
    @Inject
    private VMInstanceDao vmInstanceDao;
    @Inject
    protected VMInstanceDetailsDao vmInstanceDetailsDao;
    @Inject
    private ServiceOfferingDao serviceOfferingDao;
    @Inject
    private ClusterDetailsDao clusterDetailsDao;
    @Inject
    private DeploymentPlanningManager deploymentPlanningManager;
    @Inject
    private HostTagsDao hostTagsDao;
    @Inject
    private AlertManager alertManager;
    @Inject
    private HostDetailsDao hostDetailsDao;

    private final ExecutorService hookExecutor = Executors.newCachedThreadPool(new NamedThreadFactory("HostMaintenanceHook"));


    protected List<AffinityGroupProcessor> _affinityProcessors;

    public void setAffinityGroupProcessors(List<AffinityGroupProcessor> affinityProcessors) {
        _affinityProcessors = affinityProcessors;
    }


    private Pair<ResourceType, List<Long>> getResourceTypeAndIdPair(List<Long> podIds, List<Long> clusterIds, List<Long> zoneIds, List<Long> hostIds) {
        Pair<ResourceType, List<Long>> pair = CollectionUtils.isNotEmpty(podIds) ? new Pair<>(ResourceType.Pod, podIds) :
               CollectionUtils.isNotEmpty(clusterIds) ? new Pair<>(ResourceType.Cluster, clusterIds) :
               CollectionUtils.isNotEmpty(zoneIds) ? new Pair<>(ResourceType.Zone, zoneIds) :
               CollectionUtils.isNotEmpty(hostIds) ? new Pair<>(ResourceType.Host, hostIds) : null;
        if (pair == null) {
            throw new CloudRuntimeException("Parameters podId, clusterId, zoneId, hostId are mutually exclusive, " +
                    "please set only one of them");
        }
        return pair;
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        return true;
    }

    @Override
    public boolean stop() {
        hookExecutor.shutdown();
        return true;
    }

    private void generateReportAndFinishingEvent(StartRollingMaintenanceCmd cmd, boolean success, String details,
                                                 List<HostUpdated> hostsUpdated, List<HostSkipped> hostsSkipped) {
        Pair<ResourceType, List<Long>> pair = getResourceTypeIdPair(cmd);
        ResourceType entity = pair.first();
        List<Long> ids = pair.second();
        String cmdResourceType = ApiCommandResourceType.fromString(entity.name()) != null ? ApiCommandResourceType.fromString(entity.name()).toString() : null;
        String description = String.format("Success: %s, details: %s, hosts updated: %s, hosts skipped: %s", success, details,
                generateReportHostsUpdated(hostsUpdated), generateReportHostsSkipped(hostsSkipped));
        ActionEventUtils.onCompletedActionEvent(CallContext.current().getCallingUserId(), CallContext.current().getCallingAccountId(),
                EventVO.LEVEL_INFO, cmd.getEventType(),
                "Completed rolling maintenance for entity " + entity + " with IDs: " + ids + " - " + description, ids.get(0), cmdResourceType, 0);
    }

    private String generateReportHostsUpdated(List<HostUpdated> hostsUpdated) {
        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(hostsUpdated.size());
        return stringBuilder.toString();
    }

    private String generateReportHostsSkipped(List<HostSkipped> hostsSkipped) {
        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(hostsSkipped.size());
        return stringBuilder.toString();
    }

    @Override
    public Ternary<Boolean, String, Pair<List<HostUpdated>, List<HostSkipped>>> startRollingMaintenance(StartRollingMaintenanceCmd cmd) {
        Pair<ResourceType, List<Long>> pair = getResourceTypeAndIdPair(cmd.getPodIds(), cmd.getClusterIds(), cmd.getZoneIds(), cmd.getHostIds());
        ResourceType type = pair.first();
        List<Long> ids = pair.second();
        int timeout = cmd.getTimeout() == null ? KvmRollingMaintenanceStageTimeout.value() : cmd.getTimeout();
        String payload = cmd.getPayload();
        Boolean forced = cmd.getForced();

        Map<Long, String> hostsToAvoidMaintenance = new HashMap<>();

        boolean success = false;
        String details = null;
        List<HostUpdated> hostsUpdated = new ArrayList<>();
        List<HostSkipped> hostsSkipped = new ArrayList<>();

        if (timeout <= KvmRollingMaintenancePingInterval.value()) {
            return new Ternary<>(success, "The timeout value provided must be greater or equal than the ping interval " +
                    "defined in '" + KvmRollingMaintenancePingInterval.key() + "'", new Pair<>(hostsUpdated, hostsSkipped));
        }

        try {
            Map<Long, List<Host>> hostsByCluster = getHostsByClusterForRollingMaintenance(type, ids);
            String placementPauseJobId = getPlacementPauseJobId();

            for (Long clusterId : hostsByCluster.keySet()) {
                Cluster cluster = resourceManager.getCluster(clusterId);
                List<Host> hosts = hostsByCluster.get(clusterId);

                if (!isMaintenanceAllowedByVMStates(cluster, hosts, hostsSkipped)) {
                    if (forced) {
                        continue;
                    }
                    success = false;
                    details = "VMs in invalid states in cluster: " + cluster.getUuid();
                    return new Ternary<>(success, details, new Pair<>(hostsUpdated, hostsSkipped));
                }
                pauseClusterVmPlacements(clusterId, placementPauseJobId);
                try {
                    logger.debug("State checks on the hosts in the cluster");
                    performStateChecks(cluster, hosts, forced, hostsSkipped);
                    logger.debug("Checking hosts capacity before attempting rolling maintenance");
                    performCapacityChecks(cluster, hosts, forced);
                    logger.debug("Attempting pre-flight stages on each host before starting rolling maintenance");
                    performPreFlightChecks(hosts, timeout, payload, forced, hostsToAvoidMaintenance);

                    for (Host host: hosts) {
                        Ternary<Boolean, Boolean, String> hostResult = startRollingMaintenanceHostInCluster(cluster, host,
                                timeout, payload, forced, hostsToAvoidMaintenance, hostsUpdated, hostsSkipped);
                        if (hostResult.second()) {
                            continue;
                        }
                        if (hostResult.first()) {
                            success = false;
                            details = hostResult.third();
                            return new Ternary<>(success, details, new Pair<>(hostsUpdated, hostsSkipped));
                        }
                    }
                } finally {
                    clusterDetailsDao.removeDetail(clusterId, ClusterDetailsDao.VM_PLACEMENT_PAUSE_JOB_ID, placementPauseJobId);
                }
            }
        } catch (AgentUnavailableException | InterruptedException | CloudRuntimeException e) {
            String err = "Error starting rolling maintenance: " + e.getMessage();
            logger.error(err, e);
            success = false;
            details = err;
            return new Ternary<>(success, details, new Pair<>(hostsUpdated, hostsSkipped));
        } finally {
            generateReportAndFinishingEvent(cmd, success, details, hostsUpdated, hostsSkipped);
        }
        success = true;
        details = "OK";
        return new Ternary<>(success, details, new Pair<>(hostsUpdated, hostsSkipped));
    }

    private String getPlacementPauseJobId() {
        AsyncJobExecutionContext context = AsyncJobExecutionContext.getCurrent();
        AsyncJob job = context == null ? null : context.getJob();
        if (job == null || job.getId() <= 0) {
            throw new CloudRuntimeException("Rolling maintenance requires an asynchronous job to track VM placement pauses.");
        }
        return Long.toString(job.getId());
    }

    /**
     * Claims the cluster's placement pause under a lock shared by management servers.
     */
    private void pauseClusterVmPlacements(long clusterId, String jobId) {
        GlobalLock lock = GlobalLock.getInternLock("rolling-maintenance-placement-pause-" + clusterId);
        try {
            if (!lock.lock(5)) {
                throw new CloudRuntimeException("Unable to acquire the rolling maintenance lock for cluster " + clusterId);
            }
            try {
                if (deploymentPlanningManager.isClusterPausedForNewVmPlacements(clusterId)) {
                    throw new CloudRuntimeException("Rolling maintenance is already running for cluster " + clusterId);
                }
                clusterDetailsDao.persist(clusterId, ClusterDetailsDao.VM_PLACEMENT_PAUSE_JOB_ID, jobId);
            } finally {
                lock.unlock();
            }
        } finally {
            lock.releaseRef();
        }
    }

    /**
     * Perform state checks on the hosts in a cluster
     */
    protected void performStateChecks(Cluster cluster, List<Host> hosts, Boolean forced, List<HostSkipped> hostsSkipped) {
        List<Host> hostsToDrop = new ArrayList<>();
        for (Host host : hosts) {
            if (host.getStatus() != Status.Up) {
                String msg = "Host " + host.getUuid() + " is not connected, state = " + host.getStatus().toString();
                if (forced) {
                    hostsSkipped.add(new HostSkipped(host, msg));
                    hostsToDrop.add(host);
                    continue;
                }
                throw new CloudRuntimeException(msg);
            }
            if (host.getResourceState() != ResourceState.Enabled) {
                String msg = "Host " + host.getUuid() + " is not enabled, state = " + host.getResourceState().toString();
                if (forced) {
                    hostsSkipped.add(new HostSkipped(host, msg));
                    hostsToDrop.add(host);
                    continue;
                }
                throw new CloudRuntimeException(msg);
            }
        }
        if (CollectionUtils.isNotEmpty(hostsToDrop)) {
            hosts.removeAll(hostsToDrop);
        }
    }

    /**
     * Do not allow rolling maintenance if there are VMs in Starting/Stopping/Migrating/Error/Unknown state
     */
    private boolean isMaintenanceAllowedByVMStates(Cluster cluster, List<Host> hosts, List<HostSkipped> hostsSkipped) {
        for (Host host : hosts) {
            List<VMInstanceVO> notAllowedStates = vmInstanceDao.findByHostInStates(host.getId(), State.Starting, State.Stopping,
                    State.Migrating, State.Error, State.Unknown);
            if (notAllowedStates.size() > 0) {
                String msg = "There are VMs in starting/stopping/migrating/error/unknown state, not allowing rolling maintenance in the cluster";
                HostSkipped skipped = new HostSkipped(host, msg);
                hostsSkipped.add(skipped);
                return false;
            }
        }
        return true;
    }

    /**
     * Start rolling maintenance for a single host
     * @return tuple: (FAIL, SKIP, DETAILS), where:
     *                  - FAIL: True if rolling maintenance must fail
     *                  - SKIP: True if host must be skipped
     *                  - DETAILS: Information retrieved by the host
     */
    private Ternary<Boolean, Boolean, String> startRollingMaintenanceHostInCluster(Cluster cluster, Host host, int timeout,
                                                                                   String payload, Boolean forced,
                                                                                   Map<Long, String> hostsToAvoidMaintenance,
                                                                                   List<HostUpdated> hostsUpdated,
                                                                                   List<HostSkipped> hostsSkipped) throws InterruptedException, AgentUnavailableException {
        Ternary<Boolean, Boolean, String> result;
        if (!isMaintenanceScriptDefinedOnHost(host, hostsSkipped)) {
            String msg = "There is no maintenance script on the host";
            hostsSkipped.add(new HostSkipped(host, msg));
            return new Ternary<>(false, true, msg);
        }

        result = performPreMaintenanceStageOnHost(host, timeout, payload, forced, hostsToAvoidMaintenance, hostsSkipped);
        if (result.first() || result.second()) {
            return result;
        }

        if (isMaintenanceStageAvoided(host, hostsToAvoidMaintenance, hostsSkipped)) {
            return new Ternary<>(false, true, "Maintenance stage must be avoided");
        }

        logger.debug("Updating capacity before re-checking capacity");
        alertManager.recalculateCapacity();
        result = reCheckCapacityBeforeMaintenanceOnHost(cluster, host, forced, hostsSkipped);
        if (result.first() || result.second()) {
            return result;
        }

        Date startTime = new Date();
        clearMaintenanceHooks(host);
        putHostIntoMaintenance(host);
        result = performMaintenanceStageOnHost(host, Stage.PostMigrate, timeout, payload, forced, hostsSkipped);
        if (!result.first() && !result.second()) {
            result = performMaintenanceStageOnHost(host, Stage.Maintenance, timeout, payload, forced, hostsSkipped);
        }
        if (result.first() || result.second()) {
            cancelHostMaintenance(host);
            return result;
        }
        cancelHostMaintenance(host);
        Date endTime = new Date();

        HostUpdated hostUpdated = new HostUpdated(host, startTime, endTime, result.third());
        hostsUpdated.add(hostUpdated);

        result = performPostMaintenanceStageOnHost(host, timeout, payload, forced, hostsToAvoidMaintenance, hostsSkipped);
        if (result.first() || result.second()) {
            return result;
        }
        return new Ternary<>(false, false, "Completed rolling maintenance on host " + host.getUuid());
    }

    /**
     * Perform Post-Maintenance stage on host
     * @return tuple: (FAIL, SKIP, DETAILS), where:
     *                  - FAIL: True if rolling maintenance must fail
     *                  - SKIP: True if host must be skipped
     *                  - DETAILS: Information retrieved by the host after executing the stage
     * @throws InterruptedException
     */
    private Ternary<Boolean, Boolean, String> performPostMaintenanceStageOnHost(Host host, int timeout, String payload, Boolean forced, Map<Long, String> hostsToAvoidMaintenance, List<HostSkipped> hostsSkipped) throws InterruptedException {
        Ternary<Boolean, String, Boolean> result = performStageOnHost(host, Stage.PostMaintenance, timeout, payload, forced);
        if (!result.first()) {
            if (forced) {
                String msg = "Post-maintenance script failed: " + result.second();
                hostsSkipped.add(new HostSkipped(host, msg));
                return new Ternary<>(true, true, msg);
            }
            return new Ternary<>(true, false, result.second());
        }
        return new Ternary<>(false, false, result.second());
    }

    /**
     * Cancel maintenance mode on host
     * @param host host
     */
    private void cancelHostMaintenance(Host host) {
        if (!resourceManager.cancelMaintenance(host.getId())) {
            String message = "Could not cancel maintenance on host " + host.getUuid();
            logger.error(message);
            throw new CloudRuntimeException(message);
        }
    }

    /**
     * Perform a stage on a host that is in maintenance (PostMigrate or Maintenance)
     * @return tuple: (FAIL, SKIP, DETAILS), where:
     *                  - FAIL: True if rolling maintenance must fail
     *                  - SKIP: True if host must be skipped
     *                  - DETAILS: Information retrieved by the host after executing the stage
     * @throws InterruptedException
     */
    private Ternary<Boolean, Boolean, String> performMaintenanceStageOnHost(Host host, Stage stage, int timeout, String payload, Boolean forced, List<HostSkipped> hostsSkipped) throws InterruptedException {
        Ternary<Boolean, String, Boolean> result = performStageOnHost(host, stage, timeout, payload, forced);
        if (!result.first()) {
            if (forced) {
                String msg = stage + " script failed: " + result.second();
                hostsSkipped.add(new HostSkipped(host, msg));
                return new Ternary<>(true, true, msg);
            }
            return new Ternary<>(true, false, result.second());
        }
        return new Ternary<>(false, false, result.second());
    }

    /**
     * Puts host into maintenance and waits for its completion
     * @param host host
     * @throws InterruptedException
     * @throws AgentUnavailableException
     */
    private void putHostIntoMaintenance(Host host) throws InterruptedException, AgentUnavailableException {
        logger.debug(String.format("Trying to set %s into maintenance", host));
        PrepareForHostMaintenanceCmd cmd = new PrepareForHostMaintenanceCmd();
        cmd.setId(host.getId());
        resourceManager.maintain(cmd, false);
        waitForHostInMaintenance(host.getId());
    }

    /**
     * Re-check capacity to ensure the host can transit into maintenance state
     * @return tuple: (FAIL, SKIP, DETAILS), where:
     *                  - FAIL: True if rolling maintenance must fail
     *                  - SKIP: True if host must be skipped
     *                  - DETAILS: Information retrieved after capacity checks
     */
    private Ternary<Boolean, Boolean, String> reCheckCapacityBeforeMaintenanceOnHost(Cluster cluster, Host host, Boolean forced, List<HostSkipped> hostsSkipped) {
        Pair<Boolean, String> capacityCheckBeforeMaintenance = performCapacityChecksBeforeHostInMaintenance(host, cluster);
        if (!capacityCheckBeforeMaintenance.first()) {
            String errorMsg = String.format("Capacity check failed for %s: %s", host, capacityCheckBeforeMaintenance.second());
            if (forced) {
                logger.info(String.format("Skipping %s as: %s", host, errorMsg));
                hostsSkipped.add(new HostSkipped(host, errorMsg));
                return new Ternary<>(true, true, capacityCheckBeforeMaintenance.second());
            }
            return new Ternary<>(true, false, capacityCheckBeforeMaintenance.second());
        }
        return new Ternary<>(false, false, capacityCheckBeforeMaintenance.second());
    }

    /**
     * Indicates if the maintenance stage must be avoided
     */
    private boolean isMaintenanceStageAvoided(Host host, Map<Long, String> hostsToAvoidMaintenance, List<HostSkipped> hostsSkipped) {
        if (hostsToAvoidMaintenance.containsKey(host.getId())) {
            HostSkipped hostSkipped = new HostSkipped(host, hostsToAvoidMaintenance.get(host.getId()));
            hostsSkipped.add(hostSkipped);
            logger.debug(String.format("%s is in avoid maintenance list [hosts skipped: %d], skipping its maintenance.", host, hostsSkipped.size()));
            return true;
        }
        return false;
    }

    /**
     * Perform Pre-Maintenance stage on host
     * @return tuple: (FAIL, SKIP, DETAILS), where:
     *                  - FAIL: True if rolling maintenance must fail
     *                  - SKIP: True if host must be skipped
     *                  - DETAILS: Information retrieved by the host after executing the stage
     * @throws InterruptedException
     */
    private Ternary<Boolean, Boolean, String> performPreMaintenanceStageOnHost(Host host, int timeout, String payload, Boolean forced,
                                                                               Map<Long, String> hostsToAvoidMaintenance,
                                                                               List<HostSkipped> hostsSkipped) throws InterruptedException {
        Ternary<Boolean, String, Boolean> result = performStageOnHost(host, Stage.PreMaintenance, timeout, payload, forced);
        if (!result.first()) {
            if (forced) {
                String msg = "Pre-maintenance script failed: " + result.second();
                hostsSkipped.add(new HostSkipped(host, msg));
                return new Ternary<>(true, true, result.second());
            }
            return new Ternary<>(true, false, result.second());
        }
        if (result.third() && !hostsToAvoidMaintenance.containsKey(host.getId())) {
            logHostAddedToAvoidMaintenanceSet(host);
            hostsToAvoidMaintenance.put(host.getId(), "Pre-maintenance stage set to avoid maintenance");
        }
        return new Ternary<>(false, false, result.second());
    }

    private boolean isMaintenanceScriptDefinedOnHost(Host host, List<HostSkipped> hostsSkipped) {
        try {
            RollingMaintenanceAnswer answer = (RollingMaintenanceAnswer) agentManager.send(host.getId(), new RollingMaintenanceCommand(true));
            return answer.isMaintenaceScriptDefined();
        } catch (AgentUnavailableException | OperationTimedoutException e) {
            String msg = String.format("Could not check for maintenance script on %s due to: %s", host, e.getMessage());
            logger.error(msg, e);
            return false;
        }
    }

    /**
     * Execute stage on host
     * @return tuple: (SUCCESS, DETAILS, AVOID_MAINTENANCE) where:
     *                  - SUCCESS: True if stage is successful
     *                  - DETAILS: Information retrieved by the host after executing the stage
     *                  - AVOID_MAINTENANCE: True if maintenance stage must be avoided
     */
    private Ternary<Boolean, String, Boolean> performStageOnHost(Host host, Stage stage, int timeout,
                                                                String payload, Boolean forced) throws InterruptedException {
        Ternary<Boolean, String, Boolean> result = sendRollingMaintenanceCommandToHost(host, stage, timeout, payload);
        if (!result.first() && !forced) {
            throw new CloudRuntimeException("Stage: " + stage.toString() + " failed on host " + host.getUuid() + ": " + result.second());
        }
        return result;
    }

    /**
     * Send rolling maintenance command to a host to perform a certain stage specified in cmd
     * @return tuple: (SUCCESS, DETAILS, AVOID_MAINTENANCE) where:
     *                  - SUCCESS: True if stage is successful
     *                  - DETAILS: Information retrieved by the host after executing the stage
     *                  - AVOID_MAINTENANCE: True if maintenance stage must be avoided
     */
    protected Ternary<Boolean, String, Boolean> sendRollingMaintenanceCommandToHost(Host host, Stage stage,
                                                                                 int timeout, String payload) throws InterruptedException {
        GlobalLock lock = getHooksLock(host);
        try {
            if (!lock.lock(getHooksLockTimeout())) {
                return new Ternary<>(false, "Timed out waiting for another maintenance hook to finish on host " + host.getUuid(), false);
            }
            try {
                return doSendRollingMaintenanceCommandToHost(host, stage, timeout, payload);
            } finally {
                lock.unlock();
            }
        } finally {
            lock.releaseRef();
        }
    }

    protected Ternary<Boolean, String, Boolean> doSendRollingMaintenanceCommandToHost(Host host, Stage stage,
                                                                                 int timeout, String payload) throws InterruptedException {
        boolean completed = false;
        Answer answer = null;
        long timeSpent = 0L;
        long pingInterval = KvmRollingMaintenancePingInterval.value() * 1000L;
        boolean avoidMaintenance = false;

        RollingMaintenanceCommand cmd = new RollingMaintenanceCommand(stage.toString());
        cmd.setWait(timeout);
        cmd.setPayload(payload);

        while (!completed && timeSpent < timeout * 1000L) {
            try {
                answer = agentManager.send(host.getId(), cmd);
            } catch (AgentUnavailableException | OperationTimedoutException e) {
                // Agent may be restarted on the scripts - continue polling until it is up
                String msg = String.format("Cannot send command to %s, waiting %sms - %s", host, pingInterval, e.getMessage());
                logger.warn(msg, e);
                cmd.setStarted(true);
                Thread.sleep(pingInterval);
                timeSpent += pingInterval;
                continue;
            }
            cmd.setStarted(true);

            RollingMaintenanceAnswer rollingMaintenanceAnswer = (RollingMaintenanceAnswer) answer;
            completed = rollingMaintenanceAnswer.isFinished();
            if (!completed) {
                Thread.sleep(pingInterval);
                timeSpent += pingInterval;
            } else {
                avoidMaintenance = rollingMaintenanceAnswer.isAvoidMaintenance();
            }
        }
        if (timeSpent >= timeout * 1000L) {
            return new Ternary<>(false,
                    "Timeout exceeded for rolling maintenance on host " + host.getUuid() + " and stage " + stage.toString(),
                    avoidMaintenance);
        }
        return new Ternary<>(answer.getResult(), answer.getDetails(), avoidMaintenance);
    }

    /**
     * Pre flight checks on hosts
     */
    private void performPreFlightChecks(List<Host> hosts, int timeout, String payload, Boolean forced,
                                        Map<Long, String> hostsToAvoidMaintenance) throws InterruptedException {
        for (Host host : hosts) {
            Ternary<Boolean, String, Boolean> result = performStageOnHost(host, Stage.PreFlight, timeout, payload, forced);
            if (result.third() && !hostsToAvoidMaintenance.containsKey(host.getId())) {
                logHostAddedToAvoidMaintenanceSet(host);
                hostsToAvoidMaintenance.put(host.getId(), "Pre-flight stage set to avoid maintenance");
            }
        }
    }

    private void logHostAddedToAvoidMaintenanceSet(Host host) {
        logger.debug(String.format("%s added to the avoid maintenance set.", host));
    }

    /**
     * Capacity checks on hosts
     */
    private void performCapacityChecks(Cluster cluster, List<Host> hosts, Boolean forced) {
        for (Host host : hosts) {
            Pair<Boolean, String> result = performCapacityChecksBeforeHostInMaintenance(host, cluster);
            if (!result.first() && !forced) {
                throw new CloudRuntimeException(String.format("Capacity check failed for %s : %s", host, result.second()));
            }
        }
    }

    /**
     * Check if there is enough capacity for host to enter maintenance
     */
    private Pair<Boolean, String> performCapacityChecksBeforeHostInMaintenance(Host host, Cluster cluster) {
        List<HostVO> hosts = hostDao.findByClusterId(cluster.getId());
        List<Host> hostsInCluster = hosts.stream()
                .filter(x -> x.getId() != host.getId() &&
                        x.getClusterId().equals(cluster.getId()) &&
                        x.getResourceState() == ResourceState.Enabled &&
                        x.getStatus() == Status.Up)
                .collect(Collectors.toList());
        if (CollectionUtils.isEmpty(hostsInCluster)) {
            throw new CloudRuntimeException("No host available in cluster " + cluster.getUuid() + " (" + cluster.getName() + ") to support host " +
                    host.getUuid() + " (" + host.getName() + ") in maintenance");
        }
        List<VMInstanceVO> vmsRunning = vmInstanceDao.listByHostId(host.getId());
        if (CollectionUtils.isEmpty(vmsRunning)) {
            return new Pair<>(true, "OK");
        }
        List<HostTagVO> hostTags = hostTagsDao.getHostTags(host.getId());

        int successfullyCheckedVmMigrations = 0;
        for (VMInstanceVO runningVM : vmsRunning) {
            boolean canMigrateVm = false;
            Ternary<Integer, Integer, Integer> cpuSpeedAndRamSize = getComputeResourcesCpuSpeedAndRamSize(runningVM);
            Integer cpu = cpuSpeedAndRamSize.first();
            Integer speed = cpuSpeedAndRamSize.second();
            Integer ramSize = cpuSpeedAndRamSize.third();
            if (ObjectUtils.anyNull(cpu, speed, ramSize)) {
                logger.warn("Cannot fetch compute resources for the VM {}, skipping it from the capacity check", runningVM);
                continue;
            }

            ServiceOfferingVO serviceOffering = serviceOfferingDao.findById(runningVM.getServiceOfferingId());
            for (Host hostInCluster : hostsInCluster) {
                if (!checkHostTags(hostTags, hostTagsDao.getHostTags(hostInCluster.getId()), serviceOffering.getHostTag())) {
                    logger.debug("Host tags mismatch between {} and {} Skipping it from the capacity check", host, hostInCluster);
                    continue;
                }
                DeployDestination deployDestination = new DeployDestination(null, null, null, host);
                VirtualMachineProfileImpl vmProfile = new VirtualMachineProfileImpl(runningVM);
                boolean affinityChecks = true;
                for (AffinityGroupProcessor affinityProcessor : _affinityProcessors) {
                    affinityChecks = affinityChecks && affinityProcessor.check(vmProfile, deployDestination);
                }
                if (!affinityChecks) {
                    logger.debug("Affinity check failed between {} and {} Skipping it from the capacity check", host, hostInCluster);
                    continue;
                }
                boolean maxGuestLimit = capacityManager.checkIfHostReachMaxGuestLimit(host);
                boolean hostHasCPUCapacity = capacityManager.checkIfHostHasCpuCapability(hostInCluster, cpu, speed);
                int cpuRequested = cpu * speed;
                long ramRequested = ramSize * 1024L * 1024L;
                ClusterDetailsVO clusterDetailsCpuOvercommit = clusterDetailsDao.findDetail(cluster.getId(), "cpuOvercommitRatio");
                ClusterDetailsVO clusterDetailsRamOvercommmt = clusterDetailsDao.findDetail(cluster.getId(), "memoryOvercommitRatio");
                Float cpuOvercommitRatio = Float.parseFloat(clusterDetailsCpuOvercommit.getValue());
                Float memoryOvercommitRatio = Float.parseFloat(clusterDetailsRamOvercommmt.getValue());
                boolean hostHasCapacity = capacityManager.checkIfHostHasCapacity(hostInCluster, cpuRequested, ramRequested, false,
                        cpuOvercommitRatio, memoryOvercommitRatio, false);
                if (!maxGuestLimit && hostHasCPUCapacity && hostHasCapacity) {
                    canMigrateVm = true;
                    break;
                }
            }
            if (!canMigrateVm) {
                String msg = String.format("%s cannot be migrated away from %s to any other host in the cluster", runningVM, host);
                logger.error(msg);
                return new Pair<>(false, msg);
            }
            successfullyCheckedVmMigrations++;
        }
        if (successfullyCheckedVmMigrations != vmsRunning.size()) {
            String migrationCheckDetails = String.format("%s cannot enter maintenance mode as capacity check failed for hosts in cluster %s", host, cluster);
            return new Pair<>(false, migrationCheckDetails);
        }
        return new Pair<>(true, "OK");
    }

    protected Ternary<Integer, Integer, Integer> getComputeResourcesCpuSpeedAndRamSize(VMInstanceVO runningVM) {
        ServiceOfferingVO serviceOffering = serviceOfferingDao.findById(runningVM.getServiceOfferingId());
        Integer cpu = serviceOffering.getCpu();
        Integer speed = serviceOffering.getSpeed();
        Integer ramSize = serviceOffering.getRamSize();
        if (!serviceOffering.isDynamic()) {
            return new Ternary<>(cpu, speed, ramSize);
        }

        List<VMInstanceDetailVO> vmDetails = vmInstanceDetailsDao.listDetails(runningVM.getId());
        if (CollectionUtils.isEmpty(vmDetails)) {
            return new Ternary<>(cpu, speed, ramSize);
        }

        for (VMInstanceDetailVO vmDetail : vmDetails) {
            if (StringUtils.isBlank(vmDetail.getName()) || StringUtils.isBlank(vmDetail.getValue())) {
                continue;
            }

            if (cpu == null && VmDetailConstants.CPU_NUMBER.equals(vmDetail.getName())) {
                cpu = Integer.valueOf(vmDetail.getValue());
            } else if (speed == null && VmDetailConstants.CPU_SPEED.equals(vmDetail.getName())) {
                speed = Integer.valueOf(vmDetail.getValue());
            } else if (ramSize == null && VmDetailConstants.MEMORY.equals(vmDetail.getName())) {
                ramSize = Integer.valueOf(vmDetail.getValue());
            }
        }

        return new Ternary<>(cpu, speed, ramSize);
    }

    /**
     * Check hosts tags
     */
    private boolean checkHostTags(List<HostTagVO> hostTags, List<HostTagVO> hostInClusterTags, String offeringTag) {
        if ((CollectionUtils.isEmpty(hostTags) && CollectionUtils.isEmpty(hostInClusterTags)) || StringUtils.isBlank(offeringTag)) {
            return true;
        } else if ((CollectionUtils.isNotEmpty(hostTags) && CollectionUtils.isEmpty(hostInClusterTags)) ||
                (CollectionUtils.isEmpty(hostTags) && CollectionUtils.isNotEmpty(hostInClusterTags))) {
            return false;
        } else {
            return hostInClusterTags.parallelStream().anyMatch(hostTagVO -> offeringTag.equals(hostTagVO.getTag()));
        }
    }

    /**
     * Retrieve all the hosts in 'Up' state within the scope for starting rolling maintenance
     */
    protected Map<Long, List<Host>> getHostsByClusterForRollingMaintenance(ResourceType type, List<Long> ids) {
        Set<Host> hosts = new HashSet<>();
        List<HostVO> hostsInScope = null;
        for (Long id : ids) {
            if (type == ResourceType.Host) {
                hostsInScope = Collections.singletonList(hostDao.findById(id));
            } else if (type == ResourceType.Cluster) {
                hostsInScope = hostDao.findByClusterId(id);
            } else if (type == ResourceType.Pod) {
                hostsInScope = hostDao.findByPodId(id);
            } else if (type == ResourceType.Zone) {
                hostsInScope = hostDao.findByDataCenterId(id);
            }
            List<HostVO> hostsUp = hostsInScope.stream()
                    .filter(x -> x.getHypervisorType() == Hypervisor.HypervisorType.KVM)
                    .collect(Collectors.toList());
            hosts.addAll(hostsUp);
        }
        return hosts.stream().collect(Collectors.groupingBy(Host::getClusterId));
    }

    @Override
    public Pair<ResourceType, List<Long>> getResourceTypeIdPair(StartRollingMaintenanceCmd cmd) {
        return getResourceTypeAndIdPair(cmd.getPodIds(), cmd.getClusterIds(), cmd.getZoneIds(), cmd.getHostIds());
    }

    /*
        Wait for to be in maintenance mode
     */
    private void waitForHostInMaintenance(long hostId) throws CloudRuntimeException, InterruptedException {
        HostVO host = hostDao.findById(hostId);
        long timeout = KvmRollingMaintenanceWaitForMaintenanceTimeout.value() * 1000L;
        long timeSpent = 0;
        long step = 30 * 1000L;
        while (timeSpent < timeout && host.getResourceState() != ResourceState.Maintenance) {
            Thread.sleep(step);
            timeSpent += step;
            host = hostDao.findById(hostId);
        }

        if (host.getResourceState() != ResourceState.Maintenance) {
            String errorMsg = "Timeout: waited " + timeout + "ms for host " + host.getUuid() + "(" + host.getName() + ")" +
                    " to be in Maintenance state, but after timeout it is in " + host.getResourceState().toString() + " state";
            logger.error(errorMsg);
            throw new CloudRuntimeException(errorMsg);
        }
        logger.debug("Host " + host.getUuid() + "(" + host.getName() + ") is in maintenance");
    }

    protected boolean isHostMaintenanceHooksEnabled(Host host) {
        return host.getHypervisorType() == Hypervisor.HypervisorType.KVM && host.getClusterId() != null &&
                Boolean.TRUE.equals(KvmHostMaintenanceRunHooks.valueIn(host.getClusterId()));
    }

    /**
     * Run a hook stage on a host outside rolling maintenance; the caller holds the hooks lock
     * @return tuple: (SUCCESS, DETAILS, AVOID_MAINTENANCE), as {@link #sendRollingMaintenanceCommandToHost}
     */
    protected Ternary<Boolean, String, Boolean> runHookOnHost(Host host, Stage stage) {
        logger.info("Running maintenance hook {} on {}", stage, host);
        try {
            return doSendRollingMaintenanceCommandToHost(host, stage, KvmRollingMaintenanceStageTimeout.value(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Ternary<>(false, "Interrupted while running stage " + stage, false);
        } catch (RuntimeException e) {
            logger.error("Error running maintenance hook {} on {}", stage, host, e);
            return new Ternary<>(false, e.getMessage(), false);
        }
    }

    private void alert(Host host, String subject, String body) {
        logger.error("{}: {}", subject, body);
        alertManager.sendAlert(AlertManager.AlertType.ALERT_TYPE_HOST, host.getDataCenterId(), host.getPodId(), subject, body);
    }

    private void runHookOrAlert(Host host, Stage stage) {
        Ternary<Boolean, String, Boolean> result = runHookOnHost(host, stage);
        if (result.first()) {
            logger.info("Maintenance hook {} finished on {}: {}", stage, host, result.second());
            return;
        }
        alert(host, String.format("Maintenance hook %s failed on host %s", stage, host.getName()),
                String.format("Stage %s failed on host %s: %s", stage, host.getUuid(), result.second()));
    }

    private DetailVO findHooksDetail(Host host) {
        return hostDetailsDao.findDetail(host.getId(), HOST_MAINTENANCE_HOOKS_DETAIL);
    }

    /**
     * Cluster-wide lock held while a hook runs, so that two stages never run on the host at the same time
     */
    protected GlobalLock getHooksLock(Host host) {
        return GlobalLock.getInternLock("host.maintenance.hooks." + host.getId());
    }

    private int getHooksLockTimeout() {
        long seconds = 3L * KvmRollingMaintenanceStageTimeout.value() + KvmRollingMaintenancePingInterval.value();
        return (int) Math.min(seconds, Integer.MAX_VALUE / 1000);
    }

    /**
     * Run body holding the host's hooks lock
     * @return false if the lock could not be taken within timeoutSeconds
     */
    private boolean withHooksLock(Host host, int timeoutSeconds, Runnable body) {
        GlobalLock lock = getHooksLock(host);
        try {
            if (!lock.lock(timeoutSeconds)) {
                return false;
            }
            try {
                body.run();
            } finally {
                lock.unlock();
            }
            return true;
        } finally {
            lock.releaseRef();
        }
    }

    @Override
    public boolean runPreMaintenanceHooks(Host host) {
        DetailVO detail = findHooksDetail(host);
        boolean inMaintenance = ResourceState.isMaintenanceState(host.getResourceState());
        if (!isHostMaintenanceHooksEnabled(host)) {
            if (detail != null && !inMaintenance) {
                clearMaintenanceHooks(host);
            }
            return false;
        }
        if (inMaintenance && detail != null) {
            logger.debug("Pre-maintenance hooks already ran on {}", host);
            return false;
        }
        if (host.getStatus() != Status.Up) {
            throw new CloudRuntimeException(String.format("%s is %s, cannot run the maintenance hooks required by %s",
                    host, host.getStatus(), KvmHostMaintenanceRunHooks.key()));
        }
        boolean locked = withHooksLock(host, 1, () -> {
            for (Stage stage : Arrays.asList(Stage.PreFlight, Stage.PreMaintenance)) {
                Ternary<Boolean, String, Boolean> result = runHookOnHost(host, stage);
                if (!result.first()) {
                    throw new CloudRuntimeException(String.format("Maintenance hook %s failed on %s: %s", stage, host, result.second()));
                }
                if (result.third()) {
                    throw new CloudRuntimeException(String.format("Maintenance hook %s on %s refused maintenance: %s", stage, host, result.second()));
                }
            }
            hostDetailsDao.persist(host.getId(), Map.of(HOST_MAINTENANCE_HOOKS_DETAIL, String.valueOf(System.currentTimeMillis())));
        });
        if (!locked) {
            throw new CloudRuntimeException(String.format("Maintenance hooks are already running on %s", host));
        }
        return true;
    }

    @Override
    public void runPostMigrateHook(Host host) {
        DetailVO detail = findHooksDetail(host);
        if (detail == null) {
            return;
        }
        String maintenanceId = detail.getValue();
        try {
            hookExecutor.submit(new ManagedContextRunnable() {
                @Override
                protected void runInContext() {
                    try {
                        runPostMigrateHookWithLock(host, maintenanceId);
                    } catch (RuntimeException e) {
                        logger.error("Error running maintenance hook {} on {}", Stage.PostMigrate, host, e);
                        alert(host, String.format("Maintenance hook %s failed on host %s", Stage.PostMigrate, host.getName()), e.getMessage());
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            alert(host, String.format("Maintenance hook %s not run on host %s", Stage.PostMigrate, host.getName()),
                    "The management server is shutting down");
        }
    }

    /**
     * @param maintenanceId marker value of the maintenance that reached Maintenance, so that a task that waited out a
     *                      cancel never runs for a later maintenance
     */
    protected void runPostMigrateHookWithLock(Host host, String maintenanceId) {
        boolean locked = withHooksLock(host, getHooksLockTimeout(), () -> {
            DetailVO detail = findHooksDetail(host);
            HostVO current = hostDao.findById(host.getId());
            if (detail == null || !detail.getValue().equals(maintenanceId) || current == null ||
                    current.getResourceState() != ResourceState.Maintenance) {
                logger.debug("{} is no longer in that maintenance, not running hook {}", host, Stage.PostMigrate);
                return;
            }
            if (current.getStatus() != Status.Up) {
                alert(host, String.format("Maintenance hook %s not run on host %s", Stage.PostMigrate, host.getName()),
                        String.format("Host %s is %s", host.getUuid(), current.getStatus()));
                return;
            }
            runHookOrAlert(current, Stage.PostMigrate);
        });
        if (!locked) {
            alert(host, String.format("Maintenance hook %s not run on host %s", Stage.PostMigrate, host.getName()),
                    "Timed out waiting for another maintenance hook to finish");
        }
    }

    @Override
    public boolean isMaintenanceHooksActive(Host host) {
        return findHooksDetail(host) != null;
    }

    /**
     * Wait for the agent to connect, e.g. after a reboot during maintenance or an agent restart
     */
    protected HostVO waitForHostUp(Host host) {
        long timeout = KvmRollingMaintenanceStageTimeout.value() * 1000L;
        long step = Math.max(1, KvmRollingMaintenancePingInterval.value()) * 1000L;
        HostVO current = hostDao.findById(host.getId());
        for (long waited = 0; current != null && current.getStatus() != Status.Up && waited < timeout; waited += step) {
            try {
                Thread.sleep(step);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudRuntimeException("Interrupted while waiting for " + host + " to connect");
            }
            current = hostDao.findById(host.getId());
        }
        return current;
    }

    @Override
    public void runPostMaintenanceHook(Host host) {
        DetailVO detail = findHooksDetail(host);
        if (detail == null) {
            return;
        }
        String maintenanceId = detail.getValue();
        waitForHostUp(host);
        boolean locked = withHooksLock(host, getHooksLockTimeout(), () -> {
            if (!isSameMaintenance(host, maintenanceId)) {
                logger.warn("{} is no longer in the maintenance whose pre-maintenance hooks ran, not running hook {}",
                        host, Stage.PostMaintenance);
                return;
            }
            HostVO current = hostDao.findById(host.getId());
            if (current == null) {
                return;
            }
            if (current.getStatus() == Status.Up) {
                runHookOrAlert(current, Stage.PostMaintenance);
                if (Thread.currentThread().isInterrupted()) {
                    throw new CloudRuntimeException(String.format("Interrupted while running the %s maintenance hook on %s", Stage.PostMaintenance, host));
                }
            } else if (isHostMaintenanceHooksEnabled(current)) {
                throw new CloudRuntimeException(String.format("%s is %s; the %s maintenance hook needs its agent. Connect the agent, " +
                        "or disable %s for the cluster to leave maintenance without the hook", current, current.getStatus(),
                        Stage.PostMaintenance, KvmHostMaintenanceRunHooks.key()));
            } else {
                alert(host, String.format("Maintenance hook %s not run on host %s", Stage.PostMaintenance, host.getName()),
                        String.format("Host %s is not Up, stage %s was skipped", host.getUuid(), Stage.PostMaintenance));
            }
            clearMaintenanceHooks(host);
        });
        if (!locked) {
            throw new CloudRuntimeException(String.format("A maintenance hook is still running on %s, try again later", host));
        }
    }

    /**
     * The wait for the agent can take minutes and holds no lock, so the host can enter another maintenance meanwhile;
     * its marker then has a new value, and its PreMaintenance is left for its own PostMaintenance.
     *
     * @param maintenanceId marker value read before the wait
     */
    private boolean isSameMaintenance(Host host, String maintenanceId) {
        DetailVO detail = findHooksDetail(host);
        return detail != null && Objects.equals(detail.getValue(), maintenanceId);
    }

    @Override
    public void clearMaintenanceHooks(Host host) {
        DetailVO detail = findHooksDetail(host);
        if (detail != null) {
            hostDetailsDao.remove(detail.getId());
        }
    }

    @Override
    public String getConfigComponentName() {
        return RollingMaintenanceManagerImpl.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {KvmRollingMaintenanceStageTimeout, KvmRollingMaintenancePingInterval, KvmRollingMaintenanceWaitForMaintenanceTimeout,
                KvmHostMaintenanceRunHooks};
    }
}
