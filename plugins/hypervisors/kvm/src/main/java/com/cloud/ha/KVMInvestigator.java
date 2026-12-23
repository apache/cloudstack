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
package com.cloud.ha;

import com.cloud.agent.AgentManager;
import com.cloud.host.Host;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.resource.ResourceManager;
import com.cloud.storage.StoragePoolHostVO;
import com.cloud.storage.dao.StoragePoolHostDao;
import com.cloud.utils.component.AdapterBase;

import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreDriver;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProvider;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreProviderManager;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreDriver;
import org.apache.cloudstack.ha.HAManager;
import org.apache.cloudstack.kvm.ha.KVMHAConfig;
import org.apache.cloudstack.kvm.ha.KVMHostActivityChecker;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;

import javax.inject.Inject;
import java.util.Collections;
import java.util.List;

public class KVMInvestigator extends AdapterBase implements Investigator {
    @Inject
    private HostDao _hostDao;
    @Inject
    private AgentManager _agentMgr;
    @Inject
    private ResourceManager _resourceMgr;
    @Inject
    private PrimaryDataStoreDao _storagePoolDao;
    @Inject
    private StoragePoolHostDao storagePoolHostDao;
    @Inject
    private HAManager haManager;
    @Inject
    private DataStoreProviderManager dataStoreProviderMgr;
    @Inject
    private KVMHostActivityChecker hostActivityChecker;

    @Override
    public boolean isVmAlive(com.cloud.vm.VirtualMachine vm, Host host) throws UnknownVM {
        if (haManager.isHAEligible(host)) {
            return haManager.isVMAliveOnHost(host);
        }
        // Host-exclusive managed block storage (e.g. Pure FlashArray/FiberChannel) cannot answer the agent-side
        // heartbeat, so decide from the storage array: write activity => alive; no activity (the agent is already
        // unreachable at this point) => dead, which lets HA skip the fencer and restart the VM elsewhere - its
        // volumes are detached from all storage nodes on restart, so it cannot keep writing the LUN.
        Boolean managedStorageAlive = getManagedStorageHostLiveness(host);
        if (Boolean.TRUE.equals(managedStorageAlive)) {
            return true;
        }
        if (Boolean.FALSE.equals(managedStorageAlive)) {
            logger.debug("HA: host {} shows no write activity on its managed storage and has no file-based HA storage; considering its VMs not alive", host);
            return false;
        }
        Status status = getHostAgentStatus(host);
        logger.debug("HA: HOST is ineligible legacy state {} for host {}", status, host);
        if (status == null) {
            throw new UnknownVM();
        }
        if (status == Status.Up) {
            return true;
        } else {
            throw new UnknownVM();
        }
    }

    @Override
    public Status getHostAgentStatus(Host host) {
        if (host.getHypervisorType() != Hypervisor.HypervisorType.KVM && host.getHypervisorType() != Hypervisor.HypervisorType.LXC) {
            return null;
        }

        if (haManager.isHAEligible(host)) {
            return haManager.getHostStatusFromHAConfig(host);
        }

        // Managed block storage (e.g. Pure FlashArray/FiberChannel): consult the storage array directly, since
        // the agent-side heartbeat check cannot see host-exclusive LUNs from a neighbour.
        Boolean managedStorageAlive = getManagedStorageHostLiveness(host);
        if (Boolean.TRUE.equals(managedStorageAlive)) {
            return Status.Up;
        }
        if (Boolean.FALSE.equals(managedStorageAlive)) {
            return Status.Down;
        }

        List<StoragePoolVO> clusterPools = _storagePoolDao.findPoolsInClusters(Collections.singletonList(host.getClusterId()), null);
        boolean storageSupportsHA = storageSupportsHA(clusterPools);
        if (!storageSupportsHA) {
            List<StoragePoolVO> zonePools = _storagePoolDao.findZoneWideStoragePoolsByHypervisor(host.getDataCenterId(), host.getHypervisorType());
            storageSupportsHA = storageSupportsHA(zonePools);
        }
        if (!storageSupportsHA) {
            logger.warn("Agent investigation was requested on host {}, but host does not support investigation" +
                    " because it has no HA supported storage. Skipping investigation.", host);
            return null;
        }

        return hostActivityChecker.getHostAgentStatus(host);
    }

    /**
     * Management-side liveness for a host on managed block storage (e.g. Pure FlashArray/FiberChannel): ask each
     * array-checkable pool's driver whether the host is still writing to the array, evaluating every storage pool
     * the host is connected to (regardless of pool status), so a pool that still has running VMs is counted as
     * storage the host could be alive on.
     *
     * The verdict is conservative so a live host is never fenced on incomplete evidence:
     *  - any array pool shows write activity => alive (TRUE);
     *  - the host is declared dead (FALSE) only when EVERY pool it uses is an array-checkable pool that positively
     *    reported inactivity - i.e. no active writes, no undetermined array result (e.g. an unreachable array),
     *    and no other storage (NFS, RBD, local, ...) on which the host could still be alive;
     *  - anything else => unknown (null), leaving the decision to the agent-side investigation / fencers.
     */
    private Boolean getManagedStorageHostLiveness(Host host) {
        long activityWindowInSeconds = getActivityCheckWindowInSeconds(host);

        List<StoragePoolHostVO> poolHostRefs = storagePoolHostDao.listByHostId(host.getId());
        if (poolHostRefs == null) {
            return null;
        }

        boolean anyArrayInactive = false;
        boolean anyArrayUnknown = false;
        boolean anyOtherStorage = false;

        for (StoragePoolHostVO poolHostRef : poolHostRefs) {
            StoragePoolVO pool = _storagePoolDao.findById(poolHostRef.getPoolId());
            if (pool == null) {
                continue;
            }
            PrimaryDataStoreDriver driver = getPrimaryStoreDriver(pool);
            if (driver != null && pool.isManaged() && driver.supportsHostStorageActivityCheck()) {
                Boolean active = driver.isHostActiveOnStorage(host, pool, activityWindowInSeconds);
                if (Boolean.TRUE.equals(active)) {
                    return true;
                } else if (Boolean.FALSE.equals(active)) {
                    anyArrayInactive = true;
                } else {
                    anyArrayUnknown = true;
                }
            } else {
                // Not an array-checkable pool (NFS/SharedMountPoint/RBD/local/...): the host could be alive on
                // this storage, so the array verdict must not be trusted as death.
                anyOtherStorage = true;
            }
        }

        if (anyArrayInactive && !anyArrayUnknown && !anyOtherStorage) {
            return false;
        }
        return null;
    }

    /**
     * Look-back window (seconds) for the array write-activity check, from the management-side setting
     * {@code kvm.ha.storage.activity.check.interval}. The NFS heartbeat timeout
     * ({@code kvm.heartbeat.checker.timeout}) is an agent-side property and is not available on the management
     * server where this investigation runs, so a dedicated management-side key is used. A momentary I/O lull
     * shorter than this window is not mistaken for the host being inactive.
     */
    protected long getActivityCheckWindowInSeconds(Host host) {
        Long window = KVMHAConfig.KvmHAStorageActivityCheckInterval.valueIn(host.getClusterId());
        return window != null ? window : 360L;
    }

    private PrimaryDataStoreDriver getPrimaryStoreDriver(StoragePoolVO pool) {
        DataStoreProvider storeProvider = dataStoreProviderMgr.getDataStoreProvider(pool.getStorageProviderName());
        DataStoreDriver storeDriver = storeProvider != null ? storeProvider.getDataStoreDriver() : null;
        return storeDriver instanceof PrimaryDataStoreDriver ? (PrimaryDataStoreDriver) storeDriver : null;
    }

    private boolean storageSupportsHA(List<StoragePoolVO> pools) {
        if (pools == null) {
            return false;
        }
        for (StoragePoolVO pool : pools) {
            DataStoreProvider storeProvider = dataStoreProviderMgr.getDataStoreProvider(pool.getStorageProviderName());
            DataStoreDriver storeDriver = storeProvider.getDataStoreDriver();
            if (storeDriver instanceof PrimaryDataStoreDriver) {
                PrimaryDataStoreDriver primaryStoreDriver = (PrimaryDataStoreDriver)storeDriver;
                if (primaryStoreDriver.isStorageSupportHA(pool.getPoolType())) {
                    return true;
                }
            }
        }
        return false;
    }
}
