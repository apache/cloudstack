/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.cloudstack.cluster;

import com.cloud.agent.api.VlanTrunkMigrationHelper;
import com.cloud.api.ApiGsonHelper;
import com.cloud.api.query.dao.HostJoinDao;
import com.cloud.api.query.vo.HostJoinVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.deploy.DataCenterDeployment;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.deploy.DeploymentPlanner.ExcludeList;
import com.cloud.domain.Domain;
import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventTypes;
import com.cloud.event.EventVO;
import com.cloud.event.dao.EventDao;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.host.Host;
import com.cloud.host.HostLoad;
import com.cloud.host.HostLoadService;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.network.dao.NetworkDao;
import com.cloud.offering.ServiceOffering;
import com.cloud.org.Cluster;
import com.cloud.server.ManagementServer;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.DateUtil;
import com.cloud.utils.Pair;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.Ternary;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.component.PluggableService;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.NicVO;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;
import com.cloud.vm.VirtualMachineProfileImpl;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.command.admin.cluster.ExecuteClusterDrsPlanCmd;
import org.apache.cloudstack.api.command.admin.cluster.GenerateClusterDrsPlanCmd;
import org.apache.cloudstack.api.command.admin.cluster.ListClusterDrsPlanCmd;
import org.apache.cloudstack.api.command.admin.vm.MigrateVMCmd;
import org.apache.cloudstack.api.response.ClusterDrsPlanMigrationResponse;
import org.apache.cloudstack.api.response.ClusterDrsPlanResponse;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.affinity.AffinityGroupVMMapVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.apache.cloudstack.cluster.dao.ClusterDrsPlanDao;
import org.apache.cloudstack.cluster.dao.ClusterDrsPlanMigrationDao;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.jobs.AsyncJobDispatcher;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.managed.context.ManagedContextTimerTask;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.time.DateUtils;

import javax.inject.Inject;
import javax.naming.ConfigurationException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.stream.Collectors;

import static com.cloud.org.Grouping.AllocationState.Disabled;
import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getClusterImbalance;
import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getClusterDrsMetric;
import static org.apache.cloudstack.cluster.ClusterDrsAlgorithm.getMetricValue;

public class ClusterDrsServiceImpl extends ManagerBase implements ClusterDrsService, PluggableService {

    private static final String CLUSTER_LOCK_STR = "drs.plan.cluster.%s";

    AsyncJobDispatcher asyncJobDispatcher;

    @Inject
    AsyncJobManager asyncJobManager;

    @Inject
    ClusterDao clusterDao;

    @Inject
    HostDao hostDao;

    @Inject
    EventDao eventDao;

    @Inject
    HostJoinDao hostJoinDao;

    @Inject
    VMInstanceDao vmInstanceDao;

    @Inject
    ClusterDrsPlanDao drsPlanDao;

    @Inject
    ClusterDrsPlanMigrationDao drsPlanMigrationDao;

    @Inject
    ServiceOfferingDao serviceOfferingDao;

    @Inject
    VMInstanceDetailsDao vmInstanceDetailsDao;

    @Inject
    ManagementServer managementServer;

    @Inject
    AffinityGroupVMMapDao affinityGroupVMMapDao;

    @Inject
    VolumeDao volumeDao;

    @Inject
    HostLoadService hostLoadService;

    @Inject
    NicDao nicDao;

    @Inject
    NetworkDao networkDao;

    List<ClusterDrsAlgorithm> drsAlgorithms = new ArrayList<>();

    Map<String, ClusterDrsAlgorithm> drsAlgorithmMap = new HashMap<>();

    public AsyncJobDispatcher getAsyncJobDispatcher() {
        return asyncJobDispatcher;
    }

    public void setAsyncJobDispatcher(final AsyncJobDispatcher dispatcher) {
        asyncJobDispatcher = dispatcher;
    }

    public void setDrsAlgorithms(final List<ClusterDrsAlgorithm> drsAlgorithms) {
        this.drsAlgorithms = drsAlgorithms;
    }

    @Override
    public boolean start() {
        drsAlgorithmMap.clear();
        for (final ClusterDrsAlgorithm algorithm : drsAlgorithms) {
            drsAlgorithmMap.put(algorithm.getName(), algorithm);
        }

        final TimerTask schedulerPollTask = new ManagedContextTimerTask() {
            @Override
            protected void runInContext() {
                try {
                    poll(new Date());
                } catch (final Exception e) {
                    logger.error("Error while running DRS", e);
                }
            }
        };
        Timer vmSchedulerTimer = new Timer("VMSchedulerPollTask");
        vmSchedulerTimer.schedule(schedulerPollTask, 5000L, 60 * 1000L);
        return true;
    }

    @Override
    public void poll(Date timestamp) {
        Date currentTimestamp = DateUtils.round(timestamp, Calendar.MINUTE);
        String displayTime = DateUtil.displayDateInTimezone(DateUtil.GMT_TIMEZONE, currentTimestamp);
        logger.debug(String.format("ClusterDRS.poll is being called at %s", displayTime));

        GlobalLock lock = GlobalLock.getInternLock("clusterDRS.poll");
        try {
            if (lock.lock(30)) {
                try {
                    updateOldPlanMigrations();
                    // Executing processPlans() twice to update the migration status of plans which
                    // are completed and
                    // if required generate new plans.
                    processPlans();
                    generateDrsPlanForAllClusters();
                    processPlans();
                } finally {
                    lock.unlock();
                }
            }
        } finally {
            lock.releaseRef();
        }
        GlobalLock cleanupLock = GlobalLock.getInternLock("clusterDRS.cleanup");
        try {
            if (cleanupLock.lock(30)) {
                try {
                    cleanUpOldDrsPlans();
                } finally {
                    cleanupLock.unlock();
                }
            }
        } finally {
            cleanupLock.releaseRef();
        }
    }

    /**
     * Fetches the plans which are in progress and updates their migration status.
     */
    void updateOldPlanMigrations() {
        List<ClusterDrsPlanVO> plans = drsPlanDao.listByStatus(ClusterDrsPlan.Status.IN_PROGRESS);
        for (ClusterDrsPlanVO plan : plans) {
            try {
                updateDrsPlanMigrations(plan);
            } catch (Exception e) {
                logger.error("Unable to update DRS plan details {}", plan, e);
            }
        }
    }

    /**
     * Updates the job status of the plan details for the given plan.
     *
     * @param plan
     *         the plan to update
     */
    void updateDrsPlanMigrations(ClusterDrsPlanVO plan) {
        List<ClusterDrsPlanMigrationVO> migrations = drsPlanMigrationDao.listPlanMigrationsInProgress(plan.getId());
        if (migrations == null || migrations.isEmpty()) {
            plan.setStatus(ClusterDrsPlan.Status.COMPLETED);
            drsPlanDao.update(plan.getId(), plan);
            ActionEventUtils.onCompletedActionEvent(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM, EventVO.LEVEL_INFO,
                    EventTypes.EVENT_CLUSTER_DRS, true,
                    String.format("DRS execution task completed for cluster %s", clusterDao.findById(plan.getClusterId())),
                    plan.getClusterId(), ApiCommandResourceType.Cluster.toString(), plan.getEventId());
            return;
        }

        for (ClusterDrsPlanMigrationVO migration : migrations) {
            try {
                AsyncJobVO job = asyncJobManager.getAsyncJob(migration.getJobId());
                if (job == null) {
                    logger.warn("Unable to find async job [id={}] for DRS plan migration {}", migration.getJobId(), migration);
                    migration.setStatus(JobInfo.Status.FAILED);
                    drsPlanMigrationDao.update(migration.getId(), migration);
                    continue;
                }
                if (job.getStatus() != JobInfo.Status.IN_PROGRESS) {
                    migration.setStatus(job.getStatus());
                    drsPlanMigrationDao.update(migration.getId(), migration);
                }
            } catch (Exception e) {
                logger.error("Unable to update DRS plan migration {}", migration, e);
            }
        }
    }

    /**
     * Generates DRS for all clusters that meet the criteria for automated DRS.
     */
    void generateDrsPlanForAllClusters() {
        List<ClusterVO> clusterList = clusterDao.listAll();

        for (ClusterVO cluster : clusterList) {
            if (cluster.getAllocationState() == Disabled || ClusterDrsEnabled.valueIn(
                    cluster.getId()).equals(Boolean.FALSE)) {
                continue;
            }

            ClusterDrsPlanVO lastPlan = drsPlanDao.listLatestPlanForClusterId(cluster.getId());

            // If the last plan is ready or in progress or was executed within the last interval, skip this cluster.
            // This is to avoid generating plans for clusters which are already being processed and to avoid
            // generating plans for clusters which have been processed recently.This doesn't consider the type
            // (manual or automated) of the last plan.
            if (lastPlan != null && (lastPlan.getStatus() == ClusterDrsPlan.Status.READY ||
                    lastPlan.getStatus() == ClusterDrsPlan.Status.IN_PROGRESS ||
                    (lastPlan.getStatus() == ClusterDrsPlan.Status.COMPLETED &&
                            lastPlan.getCreated().compareTo(DateUtils.addMinutes(new Date(), -1 * ClusterDrsInterval.valueIn(cluster.getId()))) > 0)
            )) {
                continue;
            }

            long eventId = ActionEventUtils.onStartedActionEvent(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM,
                    EventTypes.EVENT_CLUSTER_DRS,
                    String.format("Generating DRS plan for cluster %s", cluster.getUuid()), cluster.getId(),
                    ApiCommandResourceType.Cluster.toString(), true, 0);
            GlobalLock clusterLock = GlobalLock.getInternLock(String.format(CLUSTER_LOCK_STR, cluster.getId()));
            try {
                if (clusterLock.lock(30)) {
                    try {
                        List<Ternary<VirtualMachine, Host, Host>> plan = getDrsPlan(cluster,
                                ClusterDrsMaxMigrations.valueIn(cluster.getId()));
                        savePlan(cluster.getId(), plan, eventId, ClusterDrsPlan.Type.AUTOMATED,
                                ClusterDrsPlan.Status.READY);
                        logger.info("Generated DRS plan for cluster {}", cluster);
                    } catch (Exception e) {
                        logger.error("Unable to generate DRS plans for cluster {}", cluster, e);
                    } finally {
                        clusterLock.unlock();
                    }
                }
            } finally {
                clusterLock.releaseRef();
            }
        }
    }

    /**
     * Generate DRS plan for the given cluster with the specified iteration percentage.
     *
     * @param cluster
     *         The cluster to generate DRS for.
     * @param maxIterations
     *         The percentage of VMs to consider for migration
     *         during each iteration. Value between 0 and 1.
     *
     * @return List of Ternary object containing VM to be migrated, source host and
     *         destination host.
     *
     * @throws ConfigurationException
     *         If there is an error in the DRS configuration.
     */
    List<Ternary<VirtualMachine, Host, Host>> getDrsPlan(Cluster cluster, int maxIterations) throws ConfigurationException {

        if (cluster.getAllocationState() == Disabled || maxIterations <= 0) {
            return Collections.emptyList();
        }
        List<HostVO> hostList = hostDao.findByClusterId(cluster.getId());
        List<VirtualMachine> vmList = new ArrayList<>(vmInstanceDao.listByClusterId(cluster.getId()));

        Map<Long, Host> hostMap = hostList.stream().collect(Collectors.toMap(HostVO::getId, host -> host));

        Map<Long, List<VirtualMachine>> hostVmMap = getHostVmMap(hostList, vmList);
        Map<Long, List<Long>> originalHostIdVmIdMap = new HashMap<>();
        for (HostVO host : hostList) {
            originalHostIdVmIdMap.put(host.getId(), new ArrayList<>());
            for (VirtualMachine vm : hostVmMap.get(host.getId())) {
                originalHostIdVmIdMap.get(host.getId()).add(vm.getId());
            }
        }

        List<HostJoinVO> hostJoinList = hostJoinDao.searchByIds(
                hostList.stream().map(HostVO::getId).toArray(Long[]::new));

        Map<Long, Ternary<Long, Long, Long>> hostCpuMap = hostJoinList.stream().collect(Collectors.toMap(HostJoinVO::getId,
                hostJoin -> new Ternary<>(hostJoin.getCpuUsedCapacity(), hostJoin.getCpuReservedCapacity(), hostJoin.getCpus() * hostJoin.getSpeed())));
        Map<Long, Ternary<Long, Long, Long>> hostMemoryMap = hostJoinList.stream().collect(Collectors.toMap(HostJoinVO::getId,
                hostJoin -> new Ternary<>(hostJoin.getMemUsedCapacity(), hostJoin.getMemReservedCapacity(), hostJoin.getTotalMemory())));

        Map<Long, ServiceOffering> vmIdServiceOfferingMap = new HashMap<>();

        for (VirtualMachine vm : vmList) {
            vmIdServiceOfferingMap.put(vm.getId(),
                    serviceOfferingDao.findByIdIncludingRemoved(vm.getId(), vm.getServiceOfferingId()));
        }

        Pair<Map<Long, List<? extends Host>>, Map<Long, Map<Host, Boolean>>> hostCache = getCompatibleHostAndVmStorageMotionCache(vmList);
        Map<Long, List<? extends Host>> vmToCompatibleHostsCache = hostCache.first();
        Map<Long, Map<Host, Boolean>> vmToStorageMotionCache = hostCache.second();

        Set<Long> vmsWithAffinityGroups = getVmsWithAffinityGroups(vmList, vmToCompatibleHostsCache);

        return getMigrationPlans(maxIterations, cluster, hostMap, vmList, vmsWithAffinityGroups, vmToCompatibleHostsCache,
                vmToStorageMotionCache, vmIdServiceOfferingMap, originalHostIdVmIdMap, hostVmMap, hostCpuMap, hostMemoryMap);
    }

    private Map<Long, HostLoad> getHostLoadMap(Map<Long, Ternary<Long, Long, Long>> hostCpuMap) {
        Map<Long, HostLoad> hostLoadMap = new HashMap<>();
        for (Long hostId : hostCpuMap.keySet()) {
            hostLoadMap.put(hostId, hostLoadService.getLoad(hostId));
        }
        return hostLoadMap;
    }

    /**
     * Returns the exclusions of the VMs for the next DRS iteration. Affinity only changes for VMs that share a group
     * with the one just moved, so after the first pass only those are re-evaluated rather than every VM in the
     * cluster.
     */
    private Map<Long, ExcludeList> updateVmToExcludesMap(Map<Long, ExcludeList> vmToExcludesMap, Set<Long> staleAffinityVmIds,
            List<VirtualMachine> vmList, Map<Long, Host> hostMap, Set<Long> vmsWithAffinityGroups,
            Map<Long, List<? extends Host>> vmToCompatibleHostsCache, Map<Long, ServiceOffering> vmIdServiceOfferingMap) {
        if (vmToExcludesMap == null) {
            return getVmToExcludesMap(vmList, hostMap, vmsWithAffinityGroups, vmToCompatibleHostsCache, vmIdServiceOfferingMap, null);
        }
        if (!staleAffinityVmIds.isEmpty()) {
            vmToExcludesMap.putAll(getVmToExcludesMap(vmList, hostMap, vmsWithAffinityGroups,
                    vmToCompatibleHostsCache, vmIdServiceOfferingMap, staleAffinityVmIds));
        }
        return vmToExcludesMap;
    }

    private List<Ternary<VirtualMachine, Host, Host>> getMigrationPlans(
            long maxIterations, Cluster cluster, Map<Long, Host> hostMap, List<VirtualMachine> vmList,
            Set<Long> vmsWithAffinityGroups, Map<Long, List<? extends Host>> vmToCompatibleHostsCache,
            Map<Long, Map<Host, Boolean>> vmToStorageMotionCache, Map<Long, ServiceOffering> vmIdServiceOfferingMap,
            Map<Long, List<Long>> originalHostIdVmIdMap, Map<Long, List<VirtualMachine>> hostVmMap,
            Map<Long, Ternary<Long, Long, Long>> hostCpuMap, Map<Long, Ternary<Long, Long, Long>> hostMemoryMap
    ) throws ConfigurationException {
        ClusterDrsAlgorithm algorithm = getDrsAlgorithm(ClusterDrsAlgorithm.valueIn(cluster.getId()));
        int iteration = 0;
        List<Ternary<VirtualMachine, Host, Host>> migrationPlan = new ArrayList<>();
        Map<Long, ExcludeList> vmToExcludesMap = null;
        Set<Long> staleAffinityVmIds = new HashSet<>();
        Map<Long, HostLoad> hostLoadMap = getHostLoadMap(hostCpuMap);
        algorithm.prepare(cluster, hostCpuMap, hostMemoryMap, hostLoadMap);

        while (iteration < maxIterations && algorithm.needsDrs(cluster, hostCpuMap, hostMemoryMap, hostLoadMap)) {

            logger.debug("Starting DRS iteration {} for cluster {}", iteration + 1, cluster);
            vmToExcludesMap = updateVmToExcludesMap(vmToExcludesMap, staleAffinityVmIds, vmList, hostMap, vmsWithAffinityGroups,
                    vmToCompatibleHostsCache, vmIdServiceOfferingMap);

            logger.debug("Completed affinity evaluation for DRS iteration {} for cluster {}", iteration + 1, cluster);

            Pair<VirtualMachine, Host> bestMigration = getBestMigration(cluster, algorithm, vmList,
                    vmIdServiceOfferingMap, hostCpuMap, hostMemoryMap,
                    vmToCompatibleHostsCache, vmToStorageMotionCache, vmToExcludesMap);
            VirtualMachine vm = bestMigration.first();
            Host destHost = bestMigration.second();
            if (destHost == null || vm == null || originalHostIdVmIdMap.get(destHost.getId()).contains(vm.getId())) {
                logger.debug("VM migrating to it's original host or no host found for migration");
                break;
            }
            logger.debug("Plan for VM {} to migrate from host {} to host {}", vm, hostMap.get(vm.getHostId()), destHost);

            ServiceOffering serviceOffering = vmIdServiceOfferingMap.get(vm.getId());
            migrationPlan.add(new Ternary<>(vm, hostMap.get(vm.getHostId()), hostMap.get(destHost.getId())));

            hostVmMap.get(vm.getHostId()).remove(vm);
            hostVmMap.get(destHost.getId()).add(vm);

            long vmCpu = (long) serviceOffering.getCpu() * serviceOffering.getSpeed();
            long vmMemory = serviceOffering.getRamSize() * 1024L * 1024L;

            // Updating the map as per the migration
            hostCpuMap.get(vm.getHostId()).first(hostCpuMap.get(vm.getHostId()).first() - vmCpu);
            hostCpuMap.get(destHost.getId()).first(hostCpuMap.get(destHost.getId()).first() + vmCpu);
            hostMemoryMap.get(vm.getHostId()).first(hostMemoryMap.get(vm.getHostId()).first() - vmMemory);
            hostMemoryMap.get(destHost.getId()).first(hostMemoryMap.get(destHost.getId()).first() + vmMemory);
            vm.setHostId(destHost.getId());
            staleAffinityVmIds = affinityPeersOf(vm, vmsWithAffinityGroups);
            iteration++;
        }
        return migrationPlan;
    }

    /**
     * Turns the non-strict affinity preferences recorded on the plan into exclusions.
     *
     * Non-strict groups express themselves by lowering a host's priority rather than by excluding
     * it, and DRS only reads the exclude list - so the preference was being discarded. Rebalancing
     * is never a reason to make it worse: leaving the VM where it is is always available to DRS.
     *
     * A host is excluded only when it is dispreferred more than the VM's current host, so a move
     * never adds to the group members the VM shares a host with. Comparing against the source
     * rather than against an untouched host matters when a group has more VMs than there are
     * hosts: then every host is dispreferred, and excluding all of them would stop DRS moving
     * those VMs at all, which it did before non-strict groups were honoured.
     *
     * @param sourceHostId
     *         the host the VM is on now, in the placements the priorities were computed from
     */
    protected void excludeHostsDispreferredByAffinity(DeploymentPlan plan, ExcludeList excludes, Long sourceHostId) {
        Map<Long, Integer> priorities = plan.getHostPriorities();
        if (MapUtils.isEmpty(priorities)) {
            return;
        }
        // a raised priority (non-strict host affinity) is not a penalty, so never compare above the default
        Integer sourcePriority = priorities.get(sourceHostId);
        int threshold = sourcePriority == null ? DeploymentPlan.DEFAULT_HOST_PRIORITY
                : Math.min(sourcePriority, DeploymentPlan.DEFAULT_HOST_PRIORITY);
        for (Map.Entry<Long, Integer> entry : priorities.entrySet()) {
            if (entry.getValue() != null && entry.getValue() < threshold) {
                excludes.addHost(entry.getKey());
                logger.debug("Host {} is dispreferred by a non-strict affinity group more than the current host {}, "
                        + "so DRS will not migrate onto it", entry.getKey(), sourceHostId);
            }
        }
    }

    /**
     * The VMs whose affinity picture changes when the given VM moves: the VM itself, and everything
     * sharing an affinity group with it.
     */
    protected Set<Long> affinityPeersOf(VirtualMachine vm, Set<Long> vmsWithAffinityGroups) {
        Set<Long> peers = new HashSet<>();
        peers.add(vm.getId());
        if (!vmsWithAffinityGroups.contains(vm.getId())) {
            return peers;
        }
        for (AffinityGroupVMMapVO mapping : affinityGroupVMMapDao.listByInstanceId(vm.getId())) {
            peers.addAll(affinityGroupVMMapDao.listVmIdsByAffinityGroup(mapping.getAffinityGroupId()));
        }
        return peers;
    }

    /**
     * @param onlyVmIds
     *         when set, re-evaluates just these VMs rather than the whole cluster
     */
    private Map<Long, ExcludeList> getVmToExcludesMap(List<VirtualMachine> vmList, Map<Long, Host> hostMap,
            Set<Long> vmsWithAffinityGroups, Map<Long, List<? extends Host>> vmToCompatibleHostsCache,
            Map<Long, ServiceOffering> vmIdServiceOfferingMap, Set<Long> onlyVmIds) {
        Map<Long, ExcludeList> vmToExcludesMap = new HashMap<>();
        for (VirtualMachine vm : vmList) {
            if (onlyVmIds != null && !onlyVmIds.contains(vm.getId())) {
                continue;
            }
            if (vmToCompatibleHostsCache.containsKey(vm.getId())) {
                Host srcHost = hostMap.get(vm.getHostId());
                if (srcHost != null) {
                    // Only call expensive applyAffinityConstraints for VMs with affinity groups
                    // For VMs without affinity groups, create minimal ExcludeList (just source host)
                    ExcludeList excludes;
                    if (vmsWithAffinityGroups.contains(vm.getId())) {
                        DataCenterDeployment plan = new DataCenterDeployment(
                                srcHost.getDataCenterId(), srcHost.getPodId(), srcHost.getClusterId(),
                                null, null, null);
                        VirtualMachineProfile vmProfile = new VirtualMachineProfileImpl(vm, null,
                                vmIdServiceOfferingMap.get(vm.getId()), null, null);

                        excludes = managementServer.applyAffinityConstraints(
                                vm, vmProfile, plan, vmList);
                        excludeHostsDispreferredByAffinity(plan, excludes, vm.getHostId());
                    } else {
                        // VM has no affinity groups - create minimal ExcludeList (just source host)
                        excludes = new ExcludeList();
                        excludes.addHost(vm.getHostId());
                    }
                    vmToExcludesMap.put(vm.getId(), excludes);
                }
            }
        }
        return vmToExcludesMap;
    }


    /**
     * Pre-compute suitable hosts (once per eligible VM - never changes)
     * Use listHostsForMigrationOfVM to get hosts validated by getCapableSuitableHosts
     * This ensures DRS uses the same validation as "find host for migration" command
     *
     * Working out where a VM could go is the expensive part of planning: it runs the host allocators and inspects
     * every volume. VMs that would get the same answer are grouped and the work is done once for the group. In a
     * cluster of similar VMs this is the difference between one pass per VM and one pass per handful.
     *
     * @param vmList List of VMs to pre-compute suitable hosts for
     * @return Pair of VM to compatible hosts map and VM to storage motion requirement map
     */
    private Pair<Map<Long, List<? extends Host>>, Map<Long, Map<Host, Boolean>>> getCompatibleHostAndVmStorageMotionCache(
            List<VirtualMachine> vmList
    ) {
        Map<Long, List<? extends Host>> vmToCompatibleHostsCache = new HashMap<>();
        Map<Long, Map<Host, Boolean>> vmToStorageMotionCache = new HashMap<>();

        List<Long> vmIds = vmList.stream().map(VirtualMachine::getId).collect(Collectors.toList());
        Set<Long> skipDrsVmIds = vmInstanceDetailsDao.listDetailsForResourceIdsAndKey(vmIds, VmDetailConstants.SKIP_DRS)
                .stream().filter(d -> "true".equalsIgnoreCase(d.getValue()))
                .map(VMInstanceDetailVO::getResourceId)
                .collect(Collectors.toSet());

        Map<String, Ternary<Pair<List<? extends Host>, Integer>, List<? extends Host>, Map<Host, Boolean>>> byEquivalence =
                new HashMap<>();
        int computed = 0;

        for (VirtualMachine vm : vmList) {
            if (shouldSkipVMForDRS(vm, skipDrsVmIds)) {
                logger.debug("Skipping VM {} for DRS as it is ineligible.", vm);
                continue;
            }

            String key = migrationEquivalenceKeyOrOwn(vm);

            try {
                Ternary<Pair<List<? extends Host>, Integer>, List<? extends Host>, Map<Host, Boolean>> hostsForMigration =
                        byEquivalence.get(key);
                if (hostsForMigration == null) {
                    hostsForMigration = managementServer.listHostsForMigrationOfVM(vm, 0L, 500L, null, vmList);
                    byEquivalence.put(key, hostsForMigration);
                    computed++;
                }

                List<? extends Host> suitableHosts = hostsForMigration.second();
                Map<Host, Boolean> requiresStorageMotion = hostsForMigration.third();

                if (suitableHosts != null && !suitableHosts.isEmpty()) {
                    vmToCompatibleHostsCache.put(vm.getId(), suitableHosts);
                    vmToStorageMotionCache.put(vm.getId(), requiresStorageMotion);
                }
            } catch (Exception e) {
                logger.debug("Could not get suitable hosts for VM {}: {}", vm, e.getMessage());
            }
        }
        logger.debug("Worked out candidate hosts for {} VMs in {} passes", vmToCompatibleHostsCache.size(), computed);
        return new Pair<>(vmToCompatibleHostsCache, vmToStorageMotionCache);
    }

    /**
     * The migration equivalence key of the VM. A VM whose key cannot be worked out is treated as one of a kind rather
     * than dropped.
     */
    private String migrationEquivalenceKeyOrOwn(VirtualMachine vm) {
        try {
            return migrationEquivalenceKey(vm);
        } catch (Exception e) {
            logger.debug("Could not group VM {} with others, considering it on its own", vm, e);
            return "vm-" + vm.getId();
        }
    }

    /**
     * VM details that narrow which hosts a VM can run on. Matched as prefixes and case
     * insensitively, so that related keys are covered without listing each one.
     */
    private static final List<String> PLACEMENT_AFFECTING_DETAIL_PREFIXES = List.of(
            "uefi", "boot", "dpdk", "cpunumber", "cpuspeed", "memory", "rootdisk", "nic", "gpu", "vgpu",
            "extraconfig", "hypervisortoolsversion", "kvm", "vmware", "hyperv");

    /**
     * Identifies VMs that would get the same answer from listHostsForMigrationOfVM.
     *
     * The answer depends on what the VM asks for, where it is now, the volumes that would have to
     * follow it, its affinity groups, and its owner, because hosts dedicated to an account or domain
     * are open only to that owner's VMs. Rather than enumerate everything that could possibly
     * matter and risk missing one, a VM is only grouped when it has none of the per-VM inputs that
     * are known to change the answer - a custom offering whose size comes from the VM rather than
     * the offering, a boot mode or device setting, and so on. Anything else is worked out on its
     * own, which costs what it always did.
     *
     * @return a key shared with equivalent VMs, or one unique to this VM when it cannot be grouped
     */
    protected String migrationEquivalenceKey(VirtualMachine vm) {
        ServiceOffering offering = serviceOfferingDao.findByIdIncludingRemoved(vm.getId(), vm.getServiceOfferingId());
        if (offering == null || offering.isDynamic() || hasPlacementAffectingDetails(vm) || hasPlacementAffectingNics(vm)) {
            return "vm-" + vm.getId();
        }

        List<String> volumes = volumeDao.findCreatedByInstance(vm.getId()).stream()
                .filter(volume -> volume.getPoolId() != null)
                .map(volume -> volume.getPoolId() + ":" + volume.getDiskOfferingId() + ":" + volume.getSize())
                .sorted()
                .collect(Collectors.toList());
        List<Long> groupIds = affinityGroupVMMapDao.listByInstanceId(vm.getId()).stream()
                .map(AffinityGroupVMMapVO::getAffinityGroupId)
                .sorted()
                .collect(Collectors.toList());
        return String.format("%s|%s|%s|%s|%s|%s|%s|%s", vm.getServiceOfferingId(), vm.getTemplateId(), vm.getHostId(),
                vm.getHypervisorType(), vm.getAccountId(), vm.getDomainId(), volumes, groupIds);
    }

    /**
     * Whether the VM carries any detail that narrows the hosts it can run on. Such a VM is never
     * grouped with another, because the details are per VM and two VMs on the same offering can
     * differ entirely.
     */
    protected boolean hasPlacementAffectingDetails(VirtualMachine vm) {
        Map<String, String> details = vmInstanceDetailsDao.listDetailsKeyPairs(vm.getId());
        if (MapUtils.isEmpty(details)) {
            return false;
        }
        for (String key : details.keySet()) {
            if (PLACEMENT_AFFECTING_DETAIL_PREFIXES.stream().anyMatch(prefix -> key.toLowerCase().startsWith(prefix))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the VM has a multi-VLAN trunk nic or a VLAN 1 guest nic. Either one limits the VM to
     * hosts with or without VLAN filtering, so it cannot share another VM's candidate hosts.
     */
    protected boolean hasPlacementAffectingNics(VirtualMachine vm) {
        List<NicVO> nics = nicDao.listByVmId(vm.getId());
        return VlanTrunkMigrationHelper.hasTrunkNic(nics) || VlanTrunkMigrationHelper.hasNativeVlanGuestNic(nics, networkDao);
    }

    /**
     * Pre-fetch affinity group mappings for all eligible VMs (once, before iterations)
     * This allows us to skip expensive affinity processing for VMs without affinity groups
     *
     * @param vmList List of VMs to check for affinity groups
     * @param vmToCompatibleHostsCache Cached map of VM IDs to their compatible hosts
     * @return Set of VM IDs that have affinity groups
     */
    private Set<Long> getVmsWithAffinityGroups(
            List<VirtualMachine> vmList, Map<Long, List<? extends Host>> vmToCompatibleHostsCache
    ) {
        Set<Long> vmsWithAffinityGroups = new HashSet<>();
        for (VirtualMachine vm : vmList) {
            if (vmToCompatibleHostsCache.containsKey(vm.getId())) {
                // Check if VM has any affinity groups - if list is empty, VM has no affinity groups
                List<AffinityGroupVMMapVO> affinityGroupMappings = affinityGroupVMMapDao.listByInstanceId(vm.getId());
                if (CollectionUtils.isNotEmpty(affinityGroupMappings)) {
                    vmsWithAffinityGroups.add(vm.getId());
                }
            }
        }
        return vmsWithAffinityGroups;
    }

    private ClusterDrsAlgorithm getDrsAlgorithm(String algoName) {
        if (drsAlgorithmMap.containsKey(algoName)) {
            return drsAlgorithmMap.get(algoName);
        }
        throw new CloudRuntimeException("Invalid algorithm configured!");
    }

    Map<Long, List<VirtualMachine>> getHostVmMap(List<HostVO> hostList, List<VirtualMachine> vmList) {
        Map<Long, List<VirtualMachine>> hostVmMap = new HashMap<>();
        for (HostVO host : hostList) {
            hostVmMap.put(host.getId(), new ArrayList<>());
        }
        for (VirtualMachine vm : vmList) {
            hostVmMap.get(vm.getHostId()).add(vm);
        }
        return hostVmMap;
    }

    /**
     * Returns the best migration for a given cluster using the specified DRS
     * algorithm.
     *
     * @param cluster
     *         the cluster to perform DRS on
     * @param algorithm
     *         the DRS algorithm to use
     * @param vmList
     *         the list of virtual machines to consider for
     *         migration
     * @param vmIdServiceOfferingMap
     *         a map of virtual machine IDs to their
     *         corresponding service offerings
     * @param hostCpuCapacityMap
     *         a map of host IDs to their corresponding CPU
     *         capacity
     * @param hostMemoryCapacityMap
     *         a map of host IDs to their corresponding memory
     *         capacity
     * @param vmToCompatibleHostsCache
     *         cached map of VM IDs to their compatible hosts
     * @param vmToStorageMotionCache
     *         cached map of VM IDs to storage motion requirements
     * @param vmToExcludesMap
     *         map of VM IDs to their ExcludeList (affinity constraints)
     *
     * @return a pair of the virtual machine and host that represent the best
     *         migration, or null if no migration is
     *         possible
     */
    Pair<VirtualMachine, Host> getBestMigration(Cluster cluster, ClusterDrsAlgorithm algorithm,
            List<VirtualMachine> vmList,
            Map<Long, ServiceOffering> vmIdServiceOfferingMap,
            Map<Long, Ternary<Long, Long, Long>> hostCpuCapacityMap,
            Map<Long, Ternary<Long, Long, Long>> hostMemoryCapacityMap,
            Map<Long, List<? extends Host>> vmToCompatibleHostsCache,
            Map<Long, Map<Host, Boolean>> vmToStorageMotionCache,
            Map<Long, ExcludeList> vmToExcludesMap) throws ConfigurationException {
        // Pre-calculate cluster imbalance once per iteration (same for all VM-host combinations)
        Double preImbalance = getClusterImbalance(cluster.getId(),
                new ArrayList<>(hostCpuCapacityMap.values()),
                new ArrayList<>(hostMemoryCapacityMap.values()),
                null);

        // Pre-calculate base metrics array once per iteration for optimized imbalance calculation
        String metricType = getClusterDrsMetric(cluster.getId());
        Map<Long, Ternary<Long, Long, Long>> baseMetricsMap = "cpu".equals(metricType) ? hostCpuCapacityMap : hostMemoryCapacityMap;
        Pair<double[], Map<Long, Integer>> baseMetricsAndIndexMap = getBaseMetricsArrayAndHostIdIndexMap(cluster, baseMetricsMap);
        double[] baseMetricsArray = baseMetricsAndIndexMap.first();
        Map<Long, Integer> hostIdToIndexMap = baseMetricsAndIndexMap.second();

        double improvement = 0;
        Pair<VirtualMachine, Host> bestMigration = new Pair<>(null, null);

        for (VirtualMachine vm : vmList) {
            List<? extends Host> compatibleHosts = vmToCompatibleHostsCache.get(vm.getId());
            Map<Host, Boolean> requiresStorageMotion = vmToStorageMotionCache.get(vm.getId());
            ExcludeList excludes = vmToExcludesMap.get(vm.getId());

            ServiceOffering serviceOffering = vmIdServiceOfferingMap.get(vm.getId());
            if (CollectionUtils.isEmpty(compatibleHosts) || serviceOffering == null) {
                continue;
            }

            long vmCpu = (long) serviceOffering.getCpu() * serviceOffering.getSpeed();
            long vmMemory = serviceOffering.getRamSize() * 1024L * 1024L;

            for (Host destHost : compatibleHosts) {
                Ternary<Double, Double, Double> metrics = getMetricsForMigration(cluster, algorithm, vm, vmCpu,
                        vmMemory, serviceOffering, destHost, hostCpuCapacityMap, hostMemoryCapacityMap,
                        requiresStorageMotion, preImbalance, baseMetricsArray, hostIdToIndexMap, excludes);
                if (metrics == null) {
                    continue;
                }
                Double currentImprovement = metrics.first();
                Double cost = metrics.second();
                Double benefit = metrics.third();
                if (benefit > cost && (currentImprovement > improvement)) {
                    bestMigration = new Pair<>(vm, destHost);
                    improvement = currentImprovement;
                }
            }
        }
        return bestMigration;
    }

    private boolean shouldSkipVMForDRS(VirtualMachine vm, Set<Long> skipDrsVmIds) {
        if (vm.getType().isUsedBySystem() || vm.getState() != VirtualMachine.State.Running) {
            return true;
        }
        return skipDrsVmIds.contains(vm.getId());
    }

    private Pair<double[], Map<Long, Integer>> getBaseMetricsArrayAndHostIdIndexMap(
            Cluster cluster, Map<Long, Ternary<Long, Long, Long>> baseMetricsMap
    ) {
        double[] baseMetricsArray = new double[baseMetricsMap.size()];
        Map<Long, Integer> hostIdToIndexMap = new HashMap<>();

        int index = 0;
        for (Map.Entry<Long, Ternary<Long, Long, Long>> entry : baseMetricsMap.entrySet()) {
            Long hostId = entry.getKey();
            Ternary<Long, Long, Long> metrics = entry.getValue();
            long used = metrics.first();
            long actualTotal = metrics.third() - metrics.second();
            long free = actualTotal - metrics.first();
            Double metricValue = getMetricValue(cluster.getId(), used, free, actualTotal, null);
            if (metricValue != null) {
                baseMetricsArray[index] = metricValue;
                hostIdToIndexMap.put(hostId, index);
                index++;
            }
        }

        // Trim array if some values were null
        if (index < baseMetricsArray.length) {
            double[] trimmed = new double[index];
            System.arraycopy(baseMetricsArray, 0, trimmed, 0, index);
            baseMetricsArray = trimmed;
        }
        return new Pair<>(baseMetricsArray, hostIdToIndexMap);
    }

    private Ternary<Double, Double, Double> getMetricsForMigration(
            Cluster cluster, ClusterDrsAlgorithm algorithm, VirtualMachine vm, long vmCpu, long vmMemory,
            ServiceOffering serviceOffering, Host destHost, Map<Long, Ternary<Long, Long, Long>> hostCpuCapacityMap,
            Map<Long, Ternary<Long, Long, Long>> hostMemoryCapacityMap, Map<Host, Boolean> requiresStorageMotion,
            Double preImbalance, double[] baseMetricsArray, Map<Long, Integer> hostIdToIndexMap, ExcludeList excludes
    ) throws ConfigurationException {
        if (cluster.getId() != destHost.getClusterId()) {
            return null;
        }

        // Check affinity constraints
        if (excludes != null && excludes.shouldAvoid(destHost)) {
            return null;
        }

        // Quick capacity pre-filter: skip hosts that don't have enough capacity
        Ternary<Long, Long, Long> destHostCpu = hostCpuCapacityMap.get(destHost.getId());
        Ternary<Long, Long, Long> destHostMemory = hostMemoryCapacityMap.get(destHost.getId());
        if (destHostCpu == null || destHostMemory == null) {
            return null;
        }

        long destHostAvailableCpu = (destHostCpu.third() - destHostCpu.second()) - destHostCpu.first();
        long destHostAvailableMemory = (destHostMemory.third() - destHostMemory.second()) - destHostMemory.first();

        if (destHostAvailableCpu < vmCpu || destHostAvailableMemory < vmMemory) {
            return null; // Skip hosts without sufficient capacity
        }

        return algorithm.getMetrics(cluster, vm, serviceOffering, destHost, hostCpuCapacityMap, hostMemoryCapacityMap,
                requiresStorageMotion.getOrDefault(destHost, false), preImbalance, baseMetricsArray, hostIdToIndexMap);
    }


    /**
     * Saves a DRS plan for a given cluster and returns the saved plan along with the list of migrations to be executed.
     *
     * @param clusterId
     *         the ID of the cluster for which the DRS plan is being saved
     * @param plan
     *         the list of virtual machine migrations to be executed as part of the DRS plan
     * @param eventId
     *         the ID of the event that triggered the DRS plan
     * @param type
     *         the type of the DRS plan
     *
     * @return a pair of the saved DRS plan and the list of migrations to be executed
     */
    Pair<ClusterDrsPlanVO, List<ClusterDrsPlanMigrationVO>> savePlan(Long clusterId,
            List<Ternary<VirtualMachine, Host, Host>> plan,
            Long eventId, ClusterDrsPlan.Type type,
            ClusterDrsPlan.Status status) {
        return Transaction.execute(
                (TransactionCallback<Pair<ClusterDrsPlanVO, List<ClusterDrsPlanMigrationVO>>>) txStatus -> {
                    ClusterDrsPlanVO drsPlan = drsPlanDao.persist(
                            new ClusterDrsPlanVO(clusterId, eventId, type, status));
                    List<ClusterDrsPlanMigrationVO> planMigrations = new ArrayList<>();
                    for (Ternary<VirtualMachine, Host, Host> migration : plan) {
                        VirtualMachine vm = migration.first();
                        Host srcHost = migration.second();
                        Host destHost = migration.third();
                        planMigrations.add(drsPlanMigrationDao.persist(
                                new ClusterDrsPlanMigrationVO(drsPlan.getId(), vm.getId(), srcHost.getId(),
                                        destHost.getId())));
                    }
                    return new Pair<>(drsPlan, planMigrations);
                });
    }

    /**
     * Processes all DRS plans that are in the READY status.
     */
    void processPlans() {
        List<ClusterDrsPlanVO> plans = drsPlanDao.listByStatus(ClusterDrsPlan.Status.READY);
        for (ClusterDrsPlanVO plan : plans) {
            try {
                executeDrsPlan(plan);
            } catch (Exception e) {
                logger.error("Unable to execute DRS plan {}", plan, e);
            }
        }
    }

    /**
     * Checks a planned migration against the placement rules as they stand now.
     *
     * A plan is generated once and executed later, so state can have moved on: VMs may have been
     * created, migrated or destroyed in between. Anti-affinity in particular is only meaningful
     * against current placements, and nothing downstream re-checks it - migrateVirtualMachine does
     * not enforce affinity groups.
     *
     * Checked for every VM, not only those in an affinity group: applyAffinityConstraints also
     * applies DPDK and dedicated-resource exclusions, which apply regardless of group membership.
     * A refusal here is therefore not necessarily about an affinity group.
     *
     * A queued migration occupies both of its hosts until it completes, and may never complete, so
     * the check is made twice: against where queued VMs are headed, and against the database, which
     * still shows them on the host they are leaving. Both go through the affinity processors, so
     * only VMs that actually share a group with this one constrain it.
     *
     * @param vm
     *         the VM the plan wants to move
     * @param destHost
     *         where the plan wants to move it
     * @param dispatched
     *         migrations already queued by this run, placed on their destination hosts
     * @return true when the migration should not go ahead
     */
    protected boolean destinationViolatesAffinity(VirtualMachine vm, Host destHost, List<VirtualMachine> dispatched) {
        if (vm.getHostId() == null) {
            logger.debug("VM {} is no longer running, so its planned migration is out of date", vm);
            return true;
        }
        if (destinationExcluded(vm, destHost, dispatched)) {
            return true;
        }
        if (!dispatched.isEmpty() && destinationExcluded(vm, destHost, Collections.emptyList())) {
            logger.debug("Host {} is still occupied by a VM whose migration away from it is only queued", destHost);
            return true;
        }
        return false;
    }

    private boolean destinationExcluded(VirtualMachine vm, Host destHost, List<VirtualMachine> placements) {
        DataCenterDeployment plan = new DataCenterDeployment(destHost.getDataCenterId(), destHost.getPodId(),
                destHost.getClusterId(), null, null, null);
        VirtualMachineProfile vmProfile = new VirtualMachineProfileImpl(vm, null,
                serviceOfferingDao.findByIdIncludingRemoved(vm.getId(), vm.getServiceOfferingId()), null, null);
        ExcludeList excludes = managementServer.applyAffinityConstraints(vm, vmProfile, plan, placements);
        excludeHostsDispreferredByAffinity(plan, excludes, vm.getHostId());
        return excludes.shouldAvoid(destHost);
    }

    /**
     * Executes the DRS plan by migrating virtual machines to their destination hosts.
     * If there are no migrations to be executed, the plan is marked as completed.
     *
     * @param plan
     *         the DRS plan to be executed
     */
    void executeDrsPlan(ClusterDrsPlanVO plan) {
        List<ClusterDrsPlanMigrationVO> planMigrations = drsPlanMigrationDao.listPlanMigrationsToExecute(plan.getId());
        if (planMigrations == null || planMigrations.isEmpty()) {
            plan.setStatus(ClusterDrsPlan.Status.COMPLETED);
            drsPlanDao.update(plan.getId(), plan);
            ActionEventUtils.onCompletedActionEvent(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM, EventVO.LEVEL_INFO,
                    EventTypes.EVENT_CLUSTER_DRS, true,
                    String.format("DRS execution task completed for cluster [id=%s]", plan.getClusterId()),
                    plan.getClusterId(), ApiCommandResourceType.Cluster.toString(), plan.getEventId());
            return;
        }

        plan.setStatus(ClusterDrsPlan.Status.IN_PROGRESS);
        drsPlanDao.update(plan.getId(), plan);

        // a queued migration occupies both ends until it completes, and it may not complete at all
        List<VirtualMachine> dispatched = new ArrayList<>();

        for (ClusterDrsPlanMigrationVO migration : planMigrations) {
            try {
                VMInstanceVO vm = vmInstanceDao.findById(migration.getVmId());
                Host host = hostDao.findById(migration.getDestHostId());
                if (vm == null || host == null) {
                    throw new CloudRuntimeException(String.format("vm %s or host %s is not found", migration.getVmId(),
                            migration.getDestHostId()));
                }

                if (destinationViolatesAffinity(vm, host, dispatched)) {
                    String reason = String.format("Skipped DRS migration of %s to %s: the destination no longer "
                            + "satisfies the placement rules for that VM. The plan was generated against older "
                            + "state.", vm, host);
                    logger.warn(reason);
                    // cancelled rather than failed: nothing went wrong, the plan went out of date
                    migration.setStatus(JobInfo.Status.CANCELLED);
                    drsPlanMigrationDao.update(migration.getId(), migration);
                    ActionEventUtils.onCompletedActionEvent(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM,
                            EventVO.LEVEL_WARN, EventTypes.EVENT_CLUSTER_DRS, false, reason,
                            plan.getClusterId(), ApiCommandResourceType.Cluster.toString(), plan.getEventId());
                    continue;
                }

                logger.debug("Executing DRS plan {} for vm {} to host {}", plan, vm, host);
                long jobId = createMigrateVMAsyncJob(vm, host, plan.getEventId());
                AsyncJobVO job = asyncJobManager.getAsyncJob(jobId);
                migration.setJobId(jobId);
                migration.setStatus(job.getStatus());
                drsPlanMigrationDao.update(migration.getId(), migration);

                // the migration job has only been queued, so the database still shows the old host,
                // which covers the source end; record the destination end here. if the job fails the
                // VM never leaves the source, which the database check keeps honouring.
                vm.setHostId(host.getId());
                dispatched.add(vm);
            } catch (Exception e) {
                logger.warn("Unable to execute DRS plan {}", plan, e);
                migration.setStatus(JobInfo.Status.FAILED);
                drsPlanMigrationDao.update(migration.getId(), migration);
            }
        }
    }

    /**
     * Creates an asynchronous job to migrate a virtual machine to a specified host.
     *
     * @param vm
     *         the virtual machine to be migrated
     * @param host
     *         the destination host for the virtual machine
     * @param eventId
     *         the ID of the event that triggered the migration
     *
     * @return the ID of the created asynchronous job
     */
    long createMigrateVMAsyncJob(VirtualMachine vm, Host host, long eventId) {
        final Map<String, String> params = new HashMap<>();
        params.put("ctxUserId", String.valueOf(User.UID_SYSTEM));
        params.put("ctxAccountId", String.valueOf(Account.ACCOUNT_ID_SYSTEM));
        params.put(ApiConstants.CTX_START_EVENT_ID, String.valueOf(eventId));
        params.put(ApiConstants.HOST_ID, String.valueOf(host.getId()));
        params.put(ApiConstants.VIRTUAL_MACHINE_ID, String.valueOf(vm.getId()));

        final MigrateVMCmd cmd = new MigrateVMCmd();
        ComponentContext.inject(cmd);

        AsyncJobVO job = new AsyncJobVO("", User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM, MigrateVMCmd.class.getName(),
                ApiGsonHelper.getBuilder().create().toJson(params), vm.getId(),
                ApiCommandResourceType.VirtualMachine.toString(), null);
        job.setDispatcher(asyncJobDispatcher.getName());

        return asyncJobManager.submitAsyncJob(job);
    }

    /**
     * Removes old DRS migrations records that have expired based on the configured interval.
     */
    void cleanUpOldDrsPlans() {
        Date date = DateUtils.addDays(new Date(), -1 * ClusterDrsPlanExpireInterval.value());
        int rowsRemoved = drsPlanDao.expungeBeforeDate(date);
        logger.debug(String.format("Removed %d old drs migration plans", rowsRemoved));
    }

    @Override
    public String getConfigComponentName() {
        return ClusterDrsService.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{ClusterDrsPlanExpireInterval, ClusterDrsEnabled, ClusterDrsInterval, ClusterDrsMaxMigrations,
                ClusterDrsAlgorithm, ClusterDrsImbalanceThreshold, ClusterDrsMetric, ClusterDrsMetricType, ClusterDrsMetricUseRatio,
                ClusterDrsImbalanceSkipThreshold};
    }

    @Override
    public List<Class<?>> getCommands() {
        List<Class<?>> cmdList = new ArrayList<>();
        cmdList.add(ListClusterDrsPlanCmd.class);
        cmdList.add(GenerateClusterDrsPlanCmd.class);
        cmdList.add(ExecuteClusterDrsPlanCmd.class);
        return cmdList;
    }

    /**
     * Generates a DRS plan for the given cluster and returns a list of migration responses.
     *
     * @param cmd
     *         the command containing the cluster ID and number of migrations for the DRS plan
     *
     * @return a list response of migration responses for the generated DRS plan
     *
     * @throws InvalidParameterValueException
     *         if the cluster is not found, is disabled, or is not a cloud stack managed cluster, or if the number of
     *         migrations is invalid
     * @throws CloudRuntimeException
     *         if there is an error scheduling the DRS plan
     */
    @Override
    public ClusterDrsPlanResponse generateDrsPlan(GenerateClusterDrsPlanCmd cmd) {
        Cluster cluster = clusterDao.findById(cmd.getId());
        if (cluster == null) {
            throw new InvalidParameterValueException("Unable to find the cluster by id=" + cmd.getId());
        }
        if (cluster.getAllocationState() == Disabled) {
            throw new InvalidParameterValueException(
                    String.format("Unable to execute DRS on the cluster %s as it is disabled", cluster.getName()));
        }
        if (cmd.getMaxMigrations() <= 0) {
            throw new InvalidParameterValueException(
                    String.format("Unable to execute DRS on the cluster %s as the number of migrations [%s] is invalid",
                            cluster.getName(), cmd.getMaxMigrations()));
        }

        try {
            List<Ternary<VirtualMachine, Host, Host>> plan = getDrsPlan(cluster, cmd.getMaxMigrations());
            long eventId = ActionEventUtils.onActionEvent(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM,
                    Domain.ROOT_DOMAIN,
                    EventTypes.EVENT_CLUSTER_DRS_GENERATE,
                    String.format("Generating DRS plan for cluster %s", cluster.getUuid()), cluster.getId(),
                    ApiCommandResourceType.Cluster.toString());
            List<ClusterDrsPlanMigrationVO> migrations;
            ClusterDrsPlanVO drsPlan = new ClusterDrsPlanVO(
                    cluster.getId(), eventId, ClusterDrsPlan.Type.MANUAL, ClusterDrsPlan.Status.UNDER_REVIEW);
            migrations = new ArrayList<>();
            for (Ternary<VirtualMachine, Host, Host> migration : plan) {
                VirtualMachine vm = migration.first();
                Host srcHost = migration.second();
                Host destHost = migration.third();
                migrations.add(new ClusterDrsPlanMigrationVO(0L, vm.getId(), srcHost.getId(), destHost.getId()));
            }

            CallContext.current().setEventResourceType(ApiCommandResourceType.Cluster);
            CallContext.current().setEventResourceId(cluster.getId());

            String eventUuid = null;
            EventVO event = eventDao.findById(drsPlan.getEventId());
            if (event != null) {
                eventUuid = event.getUuid();
            }

            return new ClusterDrsPlanResponse(
                    cluster.getUuid(), drsPlan, eventUuid, getResponseObjectForMigrations(migrations));
        } catch (ConfigurationException e) {
            throw new CloudRuntimeException("Unable to schedule DRS", e);
        }
    }

    /**
     * Returns a list of ClusterDrsPlanMigrationResponse objects for the given list of ClusterDrsPlanMigrationVO
     * objects.
     *
     * @param migrations
     *         the list of ClusterDrsPlanMigrationVO objects
     *
     * @return a list of ClusterDrsPlanMigrationResponse objects
     */
    List<ClusterDrsPlanMigrationResponse> getResponseObjectForMigrations(List<ClusterDrsPlanMigrationVO> migrations) {
        if (migrations == null) {
            return Collections.emptyList();
        }
        List<ClusterDrsPlanMigrationResponse> responses = new ArrayList<>();

        for (ClusterDrsPlanMigrationVO migration : migrations) {
            VMInstanceVO vm = vmInstanceDao.findByIdIncludingRemoved(migration.getVmId());
            HostVO srcHost = hostDao.findByIdIncludingRemoved(migration.getSrcHostId());
            HostVO destHost = hostDao.findByIdIncludingRemoved(migration.getDestHostId());
            responses.add(new ClusterDrsPlanMigrationResponse(
                    vm.getUuid(), vm.getInstanceName(),
                    srcHost.getUuid(), srcHost.getName(),
                    destHost.getUuid(), destHost.getName(),
                    migration.getJobId(), migration.getStatus()));
        }

        return responses;
    }

    @Override
    public ClusterDrsPlanResponse executeDrsPlan(ExecuteClusterDrsPlanCmd cmd) {

        Map<VirtualMachine, Host> vmToHostMap = cmd.getVmToHostMap();
        Long clusterId = cmd.getId();

        if (vmToHostMap.isEmpty()) {
            throw new InvalidParameterValueException("migrateto can not be empty.");
        }

        Cluster cluster = clusterDao.findById(clusterId);

        if (cluster == null) {
            throw new InvalidParameterValueException("cluster not found");
        }

        return executeDrsPlan(cluster, vmToHostMap);

    }

    private ClusterDrsPlanResponse executeDrsPlan(Cluster cluster, Map<VirtualMachine, Host> vmToHostMap) {
        // To ensure that no other plan is generated for this cluster, we take a lock
        GlobalLock clusterLock = GlobalLock.getInternLock(String.format(CLUSTER_LOCK_STR, cluster.getId()));
        ClusterDrsPlanVO drsPlan = null;
        List<ClusterDrsPlanMigrationVO> migrations = null;
        try {
            if (clusterLock.lock(5)) {
                try {
                    List<ClusterDrsPlanVO> readyPlans = drsPlanDao.listByClusterIdAndStatus(cluster.getId(),
                            ClusterDrsPlan.Status.READY);
                    if (readyPlans != null && !readyPlans.isEmpty()) {
                        throw new InvalidParameterValueException(
                                String.format(
                                        "Unable to execute DRS plan as there is already a plan [id=%s] in READY state",
                                        readyPlans.get(0).getUuid()));
                    }
                    List<ClusterDrsPlanVO> inProgressPlans = drsPlanDao.listByClusterIdAndStatus(cluster.getId(),
                            ClusterDrsPlan.Status.IN_PROGRESS);

                    if (inProgressPlans != null && !inProgressPlans.isEmpty()) {
                        throw new InvalidParameterValueException(
                                String.format("Unable to execute DRS plan as there is already a plan [id=%s] in In " +
                                                "Progress",
                                        inProgressPlans.get(0).getUuid()));
                    }

                    List<Ternary<VirtualMachine, Host, Host>> plan = new ArrayList<>();
                    for (Map.Entry<VirtualMachine, Host> entry : vmToHostMap.entrySet()) {
                        VirtualMachine vm = entry.getKey();
                        Host destHost = entry.getValue();
                        Host srcHost = hostDao.findById(vm.getHostId());
                        plan.add(new Ternary<>(vm, srcHost, destHost));
                    }

                    Pair<ClusterDrsPlanVO, List<ClusterDrsPlanMigrationVO>> pair = savePlan(cluster.getId(), plan,
                            CallContext.current().getStartEventId(), ClusterDrsPlan.Type.MANUAL,
                            ClusterDrsPlan.Status.READY);
                    drsPlan = pair.first();
                    migrations = pair.second();

                    executeDrsPlan(drsPlan);
                } finally {
                    clusterLock.unlock();
                }
            }
        } finally {
            clusterLock.releaseRef();
        }

        String eventId = null;
        if (drsPlan != null) {
            EventVO event = eventDao.findById(drsPlan.getEventId());
            eventId = event.getUuid();
        }

        return new ClusterDrsPlanResponse(
                cluster.getUuid(), drsPlan, eventId, getResponseObjectForMigrations(migrations));
    }

    @Override
    public ListResponse<ClusterDrsPlanResponse> listDrsPlan(ListClusterDrsPlanCmd cmd) {
        Long clusterId = cmd.getClusterId();
        Long planId = cmd.getId();

        if (planId != null && clusterId != null) {
            throw new InvalidParameterValueException("Only one of clusterId or planId can be specified");
        }

        ClusterVO cluster = clusterDao.findById(clusterId);
        if (clusterId != null && cluster == null) {
            throw new InvalidParameterValueException("Unable to find the cluster by id=" + clusterId);
        }

        Pair<List<ClusterDrsPlanVO>, Integer> result = drsPlanDao.searchAndCount(clusterId, planId, cmd.getStartIndex(),
                cmd.getPageSizeVal());

        ListResponse<ClusterDrsPlanResponse> response = new ListResponse<>();
        List<ClusterDrsPlanResponse> responseList = new ArrayList<>();

        for (ClusterDrsPlan plan : result.first()) {
            if (cluster == null || plan.getClusterId() != cluster.getId()) {
                cluster = clusterDao.findById(plan.getClusterId());
            }
            List<ClusterDrsPlanMigrationVO> migrations = drsPlanMigrationDao.listByPlanId(plan.getId());
            EventVO event = eventDao.findById(plan.getEventId());

            responseList.add(new ClusterDrsPlanResponse(
                    cluster.getUuid(), plan, event.getUuid(), getResponseObjectForMigrations(migrations)));
        }

        response.setResponses(responseList, result.second());
        return response;
    }
}
