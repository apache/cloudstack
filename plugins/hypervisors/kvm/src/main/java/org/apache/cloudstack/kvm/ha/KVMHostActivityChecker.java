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

package org.apache.cloudstack.kvm.ha;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckOnHostAnswer;
import com.cloud.agent.api.CheckOnHostCommand;
import com.cloud.agent.api.CheckVMActivityOnStoragePoolCommand;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.exception.StorageUnavailableException;
import com.cloud.ha.HighAvailabilityManager;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.resource.ResourceManager;
import com.cloud.storage.clvm.ClvmPoolManager;
import com.cloud.storage.StorageManager;
import com.cloud.storage.StoragePool;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.utils.component.AdapterBase;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.VMInstanceDao;
import org.apache.cloudstack.ha.provider.ActivityCheckerInterface;
import org.apache.cloudstack.ha.provider.HACheckerException;
import org.apache.cloudstack.ha.provider.HealthCheckerInterface;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.commons.lang.ArrayUtils;

import javax.inject.Inject;
import java.util.ArrayList;
import org.joda.time.DateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class KVMHostActivityChecker extends AdapterBase implements ActivityCheckerInterface<Host>, HealthCheckerInterface<Host> {

    private static final long CLVM_LEASE_CHECK_INTERVAL_SECONDS = 10;
    private static final long CLVM_LEASE_MIN_WAIT_SECONDS = 180;

    private final Set<Long> hostsWaitingForClvmLease = ConcurrentHashMap.newKeySet();

    @Inject
    private ClusterDao clusterDao;
    @Inject
    private VolumeDao volumeDao;
    @Inject
    private VMInstanceDao vmInstanceDao;
    @Inject
    private AgentManager agentMgr;
    @Inject
    private PrimaryDataStoreDao storagePoolDao;
    @Inject
    private StorageManager storageManager;
    @Inject
    private ResourceManager resourceManager;
    @Inject
    private ClvmPoolManager clvmPoolManager;

    @Override
    public boolean isActive(Host r, DateTime suspectTime) throws HACheckerException {
        try {
            return hasVMActivityOnHost(r, suspectTime);
        } catch (HACheckerException e) {
            //Re-throwing the exception to avoid polluting the 'HACheckerException' already thrown
            throw e;
        } catch (Exception e) {
            String message = String.format("Operation timed out, probably the %s is not reachable.", r.toString());
            logger.warn(message, e);
            throw new HACheckerException(message, e);
        }
    }

    /**
     * Only the host's own answer can make it healthy; asking neighbours and waiting for the CLVM lease
     * would outlast the health check timeout.
     */
    @Override
    public boolean isHealthy(Host r) {
        return isHostAgentUp(r);
    }

    private boolean isHostAgentUp(Host host) {
        if (host.getHypervisorType() != Hypervisor.HypervisorType.KVM && host.getHypervisorType() != Hypervisor.HypervisorType.LXC) {
            throw new IllegalStateException(String.format("Calling KVM investigator for non KVM Host of type [%s].", host.getHypervisorType()));
        }

        Status hostStatus = checkHostStatusWithSameHost(host);

        logger.debug("{} has the status [{}].", host.toString(), hostStatus);
        return hostStatus == Status.Up;
    }

    public Status getHostAgentStatus(Host host) {
        if (host.getHypervisorType() != Hypervisor.HypervisorType.KVM && host.getHypervisorType() != Hypervisor.HypervisorType.LXC) {
            return null;
        }

        Status hostStatusFromItself = checkHostStatusWithSameHost(host);
        if (hostStatusFromItself == Status.Up) {
            return Status.Up;
        }

        Status hostStatusFromNeighbour = checkHostStatusWithNeighbourHosts(host);
        logger.debug("{} status reported from itself: {} and neighbor: {}", host.toString(), hostStatusFromItself, hostStatusFromNeighbour);
        Status hostStatus = combineHostStatus(hostStatusFromItself, hostStatusFromNeighbour);
        if (hostStatus == Status.Disconnected && hostStatusFromNeighbour == Status.Up && hasClvmVolumes(host)) {
            hostStatus = waitOnceForClvmLeaseExpiry(host, hostStatusFromItself);
        }

        logger.debug("HA: HOST is ineligible legacy state {} for host {}", hostStatus, host);
        return hostStatus;
    }

    private boolean hasClvmVolumes(Host host) {
        return clvmPoolManager.hasClvmPool(host) && !clvmPoolManager.getClvmVolumesByPool(host).isEmpty();
    }

    private Status combineHostStatus(Status hostStatusFromItself, Status hostStatusFromNeighbour) {
        boolean unreachableByItself = hostStatusFromItself == Status.Disconnected || hostStatusFromItself == Status.Down;
        if (hostStatusFromNeighbour == Status.Up && unreachableByItself) {
            return Status.Disconnected;
        }
        if (hostStatusFromNeighbour == Status.Down && unreachableByItself) {
            return Status.Down;
        }
        return hostStatusFromItself;
    }

    /** Only one investigation per host waits; the host is investigated again every ping interval while it is still Up. */
    private Status waitOnceForClvmLeaseExpiry(Host host, Status hostStatusFromItself) {
        if (!hostsWaitingForClvmLease.add(host.getId())) {
            return Status.Disconnected;
        }
        try {
            Status hostStatus = waitForClvmLeaseExpiry(host, hostStatusFromItself);
            // the agent may have reconnected during the wait; a Down host is not asked again, so its restarts are not delayed
            if (hostStatus != Status.Down && checkHostStatusWithSameHost(host) == Status.Up) {
                return Status.Up;
            }
            return hostStatus;
        } finally {
            hostsWaitingForClvmLease.remove(host.getId());
        }
    }

    /** A host that is not Up is not investigated again once Alert, so wait here for its sanlock lease to expire. */
    private Status waitForClvmLeaseExpiry(Host host, Status hostStatusFromItself) {
        long waitSeconds = getClvmLeaseWaitSeconds(ClvmPoolManager.ClvmLockRecoveryRetryTimeout.value());
        for (long i = 0; i < waitSeconds / CLVM_LEASE_CHECK_INTERVAL_SECONDS; i++) {
            if (!sleep(CLVM_LEASE_CHECK_INTERVAL_SECONDS * 1000)) {
                break;
            }
            Status hostStatusFromNeighbour = checkHostStatusWithNeighbourHosts(host);
            logger.debug("{} status reported by neighbor after waiting for its CLVM lease to expire: {}", host.toString(), hostStatusFromNeighbour);
            // Unknown means no neighbour answered this poll, so keep waiting
            if (hostStatusFromNeighbour == Status.Down) {
                return combineHostStatus(hostStatusFromItself, hostStatusFromNeighbour);
            }
        }
        return Status.Disconnected;
    }

    /** The lock recovery timeout can only extend the wait (for a longer sanlock io_timeout), never cut it below the lease expiry. */
    static long getClvmLeaseWaitSeconds(long lockRecoveryTimeoutSeconds) {
        return Math.max(CLVM_LEASE_MIN_WAIT_SECONDS, lockRecoveryTimeoutSeconds);
    }

    protected boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Status checkHostStatusWithSameHost(Host host) {
        Status hostStatus;
        boolean reportFailureIfOneStorageIsDown = HighAvailabilityManager.KvmHAFenceHostIfHeartbeatFailsOnStorage.value();
        final CheckOnHostCommand cmd = new CheckOnHostCommand(host, reportFailureIfOneStorageIsDown);
        clvmPoolManager.addSanlockHostId(cmd.getHost(), host);
        clvmPoolManager.addClvmVolumes(cmd.getHost(), host);
        try {
            logger.debug("Checking {} status...", host.toString());
            Answer answer = agentMgr.easySend(host.getId(), cmd);
            if (answer != null) {
                if (answer.getResult()) {
                    hostStatus = ((CheckOnHostAnswer)answer).isAlive() ? Status.Up : Status.Down;
                } else {
                    logger.debug("{} is not active according to itself, details: {}.", host.toString(), answer.getDetails());
                    hostStatus = Status.Down;
                }
                logger.debug("{} has the status [{}].", host.toString(), hostStatus);
            } else {
                logger.debug("Setting {} to \"Disconnected\" status.", host.toString());
                hostStatus = Status.Disconnected;
            }
        } catch (Exception e) {
            logger.warn("Failed to send command CheckOnHostCommand to {}.", host.toString(), e);
            hostStatus = Status.Disconnected;
        }

        return hostStatus;
    }

    private Status checkHostStatusWithNeighbourHosts(Host host) {
        Status hostStatusFromNeighbour = Status.Unknown;
        boolean reportFailureIfOneStorageIsDown = HighAvailabilityManager.KvmHAFenceHostIfHeartbeatFailsOnStorage.value();
        final CheckOnHostCommand cmd = new CheckOnHostCommand(host, reportFailureIfOneStorageIsDown);
        clvmPoolManager.addSanlockHostId(cmd.getHost(), host);
        clvmPoolManager.addClvmVolumes(cmd.getHost(), host);
        List<HostVO> neighbors = resourceManager.listHostsInClusterByStatus(host.getClusterId(), Status.Up);
        for (HostVO neighbor : neighbors) {
            if (neighbor.getId() == host.getId()
                    || (neighbor.getHypervisorType() != Hypervisor.HypervisorType.KVM && neighbor.getHypervisorType() != Hypervisor.HypervisorType.LXC)) {
                continue;
            }

            try {
                logger.debug("Investigating {} via neighboring {}.", host.toString(), neighbor.toString());
                Answer answer = agentMgr.easySend(neighbor.getId(), cmd);
                if (answer != null) {
                    if (answer.getResult()) {
                        hostStatusFromNeighbour = ((CheckOnHostAnswer)answer).isAlive() ? Status.Up : Status.Down;
                        logger.debug("Neighboring {} returned status [{}] for the investigated {}.", neighbor.toString(), hostStatusFromNeighbour, host.toString());
                        if (hostStatusFromNeighbour == Status.Up) {
                            return hostStatusFromNeighbour;
                        }
                    } else {
                        logger.debug("{} is not active according to neighbor {}, details: {}.", host.toString(), neighbor.toString(), answer.getDetails());
                    }
                } else {
                    logger.debug("Neighboring {} is Disconnected.", neighbor.toString());
                }
            } catch (Exception e) {
                logger.warn("Failed to send command CheckOnHostCommand to neighbor {}.", neighbor.toString(), e);
            }
        }

        return hostStatusFromNeighbour;
    }

    private boolean hasVMActivityOnHost(Host host, DateTime suspectTime) throws HACheckerException {
        if (host.getHypervisorType() != Hypervisor.HypervisorType.KVM && host.getHypervisorType() != Hypervisor.HypervisorType.LXC) {
            throw new IllegalStateException(String.format("Calling KVM investigator for non KVM Host of type [%s].", host.getHypervisorType()));
        }
        boolean activityStatus = true;
        HashMap<StoragePool, List<Volume>> poolVolumeMap = getStoragePoolAndVolumeInfoOnHost(host);
        for (StoragePool pool : poolVolumeMap.keySet()) {
            activityStatus = verifyActivityOfStorageOnHost(poolVolumeMap, pool, host, suspectTime, activityStatus);
            if (!activityStatus) {
                logger.warn("It seems that the storage pool [{}] does not have activity on {}.", pool, host);
                break;
            }
        }

        return activityStatus;
    }

    protected boolean verifyActivityOfStorageOnHost(HashMap<StoragePool, List<Volume>> poolVolMap, StoragePool pool, Host host, DateTime suspectTime, boolean activityStatus) throws HACheckerException, IllegalStateException {
        List<Volume> volume_list = poolVolMap.get(pool);
        final CheckVMActivityOnStoragePoolCommand cmd = new CheckVMActivityOnStoragePoolCommand(host, pool, volume_list, suspectTime);
        if (ClvmPoolManager.isClvmPoolType(pool.getPoolType())) {
            clvmPoolManager.addSanlockHostId(cmd.getHost(), host);
        }

        logger.debug("Checking VM activity for {} on storage pool [{}].", host.toString(), pool);
        try {
            Answer answer = storageManager.sendToPool(pool, getNeighbors(host), cmd);
            if (answer != null) {
                activityStatus = !answer.getResult();
                logger.debug("{} {} activity on storage pool [{}]", host.toString(), activityStatus ? "has" : "does not have", pool);
            } else {
                String message = String.format("Did not get a valid response for VM activity check for %s on storage pool [%s].", host.toString(), pool);
                logger.debug(message);
                throw new IllegalStateException(message);
            }
        } catch (StorageUnavailableException e) {
            String message = String.format("Storage [%s] is unavailable to do the check, probably the %s is not reachable.", pool, host);
            logger.warn(message, e);
            throw new HACheckerException(message, e);
        }
        return activityStatus;
    }

    private HashMap<StoragePool, List<Volume>> getStoragePoolAndVolumeInfoOnHost(Host host) {
        List<VMInstanceVO> vmListOnHost = vmInstanceDao.listByHostId(host.getId());
        List<VolumeVO> volumeListOnHost = new ArrayList<>();
        for (VirtualMachine vm : vmListOnHost) {
            logger.debug("Retrieving volumes of VM [{}]...", vm);
            List<VolumeVO> volumeListOfVM = volumeDao.findByInstance(vm.getId());
            volumeListOnHost.addAll(volumeListOfVM);
        }

        HashMap<StoragePool, List<Volume>> poolVolumeMap = new HashMap<>();
        for (Volume volume : volumeListOnHost) {
            StoragePool pool = storagePoolDao.findById(volume.getPoolId());
            logger.debug("Retrieving storage pool [{}] of volume [{}]...", pool, volume);
            if (!poolVolumeMap.containsKey(pool)) {
                List<Volume> volList = new ArrayList<>();
                volList.add(volume);

                poolVolumeMap.put(pool, volList);
            } else {
                poolVolumeMap.get(pool).add(volume);
            }
        }
        return poolVolumeMap;
    }

    public long[] getNeighbors(Host host) {
        List<Long> neighbors = new ArrayList<>();
        List<HostVO> clusterHosts = resourceManager.listHostsInClusterByStatus(host.getClusterId(), Status.Up);
        logger.debug("Retrieving all \"Up\" hosts from cluster [{}]...", clusterDao.findById(host.getClusterId()));
        for (HostVO clusterHost : clusterHosts) {
            if (clusterHost.getId() == host.getId() || (clusterHost.getHypervisorType() != Hypervisor.HypervisorType.KVM && clusterHost.getHypervisorType() != Hypervisor.HypervisorType.LXC)) {
                continue;
            }
            neighbors.add(clusterHost.getId());
        }
        return ArrayUtils.toPrimitive(neighbors.toArray(new Long[neighbors.size()]));
    }
}
