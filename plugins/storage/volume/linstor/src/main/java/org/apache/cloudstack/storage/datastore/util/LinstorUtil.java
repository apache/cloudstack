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
package org.apache.cloudstack.storage.datastore.util;

import com.linbit.linstor.api.ApiClient;
import com.linbit.linstor.api.ApiConsts;
import com.linbit.linstor.api.ApiException;
import com.linbit.linstor.api.DevelopersApi;
import com.linbit.linstor.api.model.ApiCallRc;
import com.linbit.linstor.api.model.ApiCallRcList;
import com.linbit.linstor.api.model.AutoSelectFilter;
import com.linbit.linstor.api.model.LayerType;
import com.linbit.linstor.api.model.Node;
import com.linbit.linstor.api.model.Properties;
import com.linbit.linstor.api.model.ProviderKind;
import com.linbit.linstor.api.model.Resource;
import com.linbit.linstor.api.model.ResourceDefinition;
import com.linbit.linstor.api.model.ResourceDefinitionModify;
import com.linbit.linstor.api.model.ResourceGroup;
import com.linbit.linstor.api.model.ResourceGroupSpawn;
import com.linbit.linstor.api.model.ResourceWithVolumes;
import com.linbit.linstor.api.model.StoragePool;
import com.linbit.linstor.api.model.Volume;
import com.linbit.linstor.api.model.VolumeDefinition;
import com.linbit.linstor.api.model.VolumeDefinitionModify;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.cloud.hypervisor.kvm.storage.KVMStoragePool;
import com.cloud.hypervisor.kvm.storage.LinstorStoragePool;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import org.apache.cloudstack.engine.subsystem.api.storage.VolumeInfo;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;

public class LinstorUtil {
    protected static Logger LOGGER = LogManager.getLogger(LinstorUtil.class);

    public final static String PROVIDER_NAME = "Linstor";
    public static final String RSC_PREFIX = "cs-";
    public static final String RSC_GROUP = "resourceGroup";
    public static final String CS_TEMPLATE_FOR_PREFIX = "_cs-template-for-";

    public static final String LIN_PROP_DRBDOPT_EXACT_SIZE = "DrbdOptions/ExactSize";

    public static final String TEMP_VOLUME_ID = "tempVolumeId";

    public static final String CLUSTER_DEFAULT_MIN_IOPS = "clusterDefaultMinIops";
    public static final String CLUSTER_DEFAULT_MAX_IOPS = "clusterDefaultMaxIops";

    // extents source of a backup export: the CBT session of the snapshot of the resource, its extents mode and
    // for mode dirty the CBT id the changes have to be relative to
    public static final String CBT_EXTENTS_RESOURCE = "resource";
    public static final String CBT_EXTENTS_SNAPSHOT = "snapshot";
    public static final String CBT_EXTENTS_MODE = "mode";
    public static final String CBT_EXTENTS_BASE_CBT_ID = "baseCbtId";
    // the changed and the never written extents, of an incremental backup
    public static final String CBT_EXTENTS_MODE_DIRTY = "dirty";
    // only the never written extents, of a full backup
    public static final String CBT_EXTENTS_MODE_ZERO = "zero";

    public static DevelopersApi getLinstorAPI(String linstorUrl) {
        return getLinstorAPI(linstorUrl, null, false);
    }

    public static DevelopersApi getLinstorAPI(String linstorUrl, String apiToken) {
        return getLinstorAPI(linstorUrl, apiToken, false);
    }

    public static DevelopersApi getLinstorAPI(String linstorUrl, String apiToken, boolean insecureSsl) {
        ApiClient client = new ApiClient();
        client.setBasePath(linstorUrl);
        // An explicit (non-empty) token wins; otherwise the client falls back to the auth.json file
        // on the local host (used on the agent side). No token at all -> unauthenticated controller.
        client.setAccessTokenWithFallback(apiToken);
        // Trust self-signed/untrusted controller certificates when explicitly allowed (rebuilds the
        // http client, so set this before discovering HTTPS).
        if (insecureSsl) {
            client.setInsecureSsl();
        }
        client.discoverHttps();
        return new DevelopersApi(client);
    }

    /**
     * The REST API version of the connected controller, e.g. "1.29.1".
     * @throws ApiException if the controller could not be queried.
     */
    public static String getRestApiVersion(DevelopersApi api) throws ApiException {
        return api.controllerVersion().getRestApiVersion();
    }

    /**
     * Check if the connected controller supports the live-migration attach/detach API:
     * make-available with auto_manage_dual_primary and unmake-available, added with REST API 1.29.0.
     * @throws ApiException if the controller version could not be queried; callers must not guess
     *                      an API level then, a later call would pick a different one.
     */
    public static boolean supportsLiveMigrateApi(DevelopersApi api) throws ApiException {
        return isVersionAtLeast(getRestApiVersion(api), 1, 29, 0);
    }

    /**
     * Check if the connected controller accepts volume_sizes on a resource-definition clone request
     * (REST API 1.29.1, LINSTOR 1.35.0). With it the grow happens inside the clone, before an optional
     * Clone/BalanceAfterClone placement, so it cannot race the balance replica's sync.
     * An unreachable controller is treated as not supporting it, the grow then happens after the clone.
     */
    public static boolean supportsCloneVolumeSizes(DevelopersApi api) {
        try {
            return isVersionAtLeast(getRestApiVersion(api), 1, 29, 1);
        } catch (ApiException apiExc) {
            LOGGER.warn("Unable to query controller API version: {}", apiExc.getBestMessage());
            return false;
        }
    }

    /**
     * Check if the connected controller has changed block tracking snapshots and sessions, added with
     * REST API 1.30.0.
     * @throws ApiException if the controller version could not be queried.
     */
    public static boolean supportsCbt(DevelopersApi api) throws ApiException {
        return isVersionAtLeast(getRestApiVersion(api), 1, 30, 0);
    }

    static boolean isVersionAtLeast(String version, int major, int minor, int patch) {
        if (version == null || version.isEmpty()) {
            return false;
        }
        String[] parts = version.split("\\.");
        try {
            int maj = Integer.parseInt(parts[0]);
            int min = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int pat = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            if (maj != major) {
                return maj > major;
            }
            if (min != minor) {
                return min > minor;
            }
            return pat >= patch;
        } catch (NumberFormatException nfExc) {
            LOGGER.warn("Unable to parse controller API version '{}'", version);
            return false;
        }
    }

    public static String getBestErrorMessage(ApiCallRcList answers) {
        return answers != null && !answers.isEmpty() ?
            answers.stream()
                .filter(ApiCallRc::isError)
                .findFirst()
                .map(ApiCallRc::getMessage)
                .orElse((answers.get(0)).getMessage()) : null;
    }

    public static void logLinstorAnswer(@Nonnull ApiCallRc answer) {
        if (answer.isError()) {
            LOGGER.error(answer.getMessage());
        } else if (answer.isWarning()) {
            LOGGER.warn(answer.getMessage());
        } else if (answer.isInfo()) {
            LOGGER.info(answer.getMessage());
        }
    }

    public static void logLinstorAnswers(@Nonnull ApiCallRcList answers) {
        answers.forEach(LinstorUtil::logLinstorAnswer);
    }

    public static void checkLinstorAnswersThrow(@Nonnull ApiCallRcList answers) {
        logLinstorAnswers(answers);
        if (answers.hasError())
        {
            String errMsg = answers.stream()
                    .filter(ApiCallRc::isError)
                    .findFirst()
                    .map(ApiCallRc::getMessage).orElse("Unknown linstor error");
            throw new CloudRuntimeException(errMsg);
        }
    }

    public static List<String> getLinstorNodeNames(@Nonnull DevelopersApi api) throws ApiException
    {
        List<Node> nodes = api.nodeList(
            Collections.emptyList(),
            Collections.emptyList(),
            null,
            null
        );

        return nodes.stream().map(Node::getName).collect(Collectors.toList());
    }

    /**
     * How suitable a diskful resource is for reading its data (snapshots, volume copies):
     * the node it is in use on is best, then nodes with an active resource, then inactive ones.
     * Thick LVM snapshots on shared storage pools (dm-snapshot) are not cluster aware, so they
     * must be read on the node the origin volume is active on - callers must honor this order.
     */
    private static int diskfulPreference(ResourceWithVolumes rwv) {
        if (rwv.getState() != null && Boolean.TRUE.equals(rwv.getState().isInUse())) {
            return 2;
        }
        return rwv.getFlags() == null || !rwv.getFlags().contains(ApiConsts.FLAG_RSC_INACTIVE) ? 1 : 0;
    }

    /**
     * All storage pools holding a diskful copy of the resource, best suited first
     * (see {@link #diskfulPreference}). Callers that need a single pool should take the first
     * one, callers picking a host should walk the list in order and use the first usable one.
     */
    public static List<com.linbit.linstor.api.model.StoragePool>
    getDiskfulStoragePoolsByPreference(@Nonnull DevelopersApi api, @Nonnull String rscName) throws ApiException
    {
        List<ResourceWithVolumes> resources = api.viewResources(
                Collections.emptyList(),
                Collections.singletonList(rscName),
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                null);

        // node name -> storage pool name, ordered by how suited the copy is
        List<Pair<String, String>> candidates = resources.stream()
                .filter(rwv -> !rwv.getVolumes().isEmpty()
                        && rwv.getVolumes().get(0).getProviderKind() != ProviderKind.DISKLESS)
                .sorted(Comparator.comparingInt(LinstorUtil::diskfulPreference).reversed())
                .map(rwv -> new Pair<>(rwv.getNodeName(), rwv.getVolumes().get(0).getStoragePoolName()))
                .collect(Collectors.toList());

        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        List<com.linbit.linstor.api.model.StoragePool> sps = api.viewStoragePools(
                candidates.stream().map(Pair::first).distinct().collect(Collectors.toList()),
                candidates.stream().map(Pair::second).distinct().collect(Collectors.toList()),
                Collections.emptyList(),
                null,
                null,
                true
        );
        if (sps == null) {
            return Collections.emptyList();
        }

        // viewStoragePools does not keep our ordering, so re-apply it
        List<com.linbit.linstor.api.model.StoragePool> ordered = new ArrayList<>();
        for (Pair<String, String> candidate : candidates) {
            sps.stream()
                    .filter(sp -> candidate.first().equals(sp.getNodeName())
                            && candidate.second().equals(sp.getStoragePoolName()))
                    .findFirst()
                    .ifPresent(ordered::add);
        }
        return ordered;
    }

    /**
     * The storage pool of the best suited diskful copy, null if the resource has none.
     */
    public static com.linbit.linstor.api.model.StoragePool
    getDiskfulStoragePool(@Nonnull DevelopersApi api, @Nonnull String rscName) throws ApiException
    {
        List<com.linbit.linstor.api.model.StoragePool> sps = getDiskfulStoragePoolsByPreference(api, rscName);
        return !sps.isEmpty() ? sps.get(0) : null;
    }

    public static String getSnapshotPath(com.linbit.linstor.api.model.StoragePool sp, String rscName, String snapshotName) {
        final String suffix = "00000";
        final String backingPool = sp.getProps().get("StorDriver/StorPoolName");
        final String path;
        switch (sp.getProviderKind()) {
            case LVM:  // thick LVM snapshot LVs use the same naming scheme as thin
            case LVM_THIN:
                // device-mapper doubles every dash in the VG and LV name, so the VG part needs escaping too
                final String vgName = backingPool.split("/")[0];
                path = String.format("/dev/mapper/%s-%s_%s_%s",
                    vgName.replace("-", "--"), rscName.replace("-", "--"), suffix, snapshotName.replace("-", "--"));
                break;
            case ZFS:
            case ZFS_THIN:
                path = String.format("zfs://%s/%s_%s@%s", backingPool.split("/")[0], rscName, suffix, snapshotName);
                break;
            default:
                throw new CloudRuntimeException(
                    String.format("Linstor: storage pool type %s doesn't support snapshots.", sp.getProviderKind()));
        }
        return path;
    }

    public static List<StoragePool> getRscGroupStoragePools(DevelopersApi api, String rscGroupName)
            throws ApiException {
        List<ResourceGroup> rscGrps = api.resourceGroupList(
                Collections.singletonList(rscGroupName),
                null,
                null,
                null);

        if (rscGrps.isEmpty()) {
            final String errMsg = String.format("Linstor: Resource group '%s' not found", rscGroupName);
            LOGGER.error(errMsg);
            throw new CloudRuntimeException(errMsg);
        }

        return api.viewStoragePools(
                Collections.emptyList(),
                rscGrps.get(0).getSelectFilter().getStoragePoolList(),
                null,
                null,
                null,
                true
        );
    }

    /**
     * Diskful storage pools that contribute capacity, counting storage shared by multiple
     * nodes only once. Nodes accessing the same shared space (e.g. a LUN with a shared LVM
     * volume group) all report the full capacity of that space, so summing them as-is
     * multiplies the real capacity by the number of nodes.
     *
     * Deduplication uses the free space manager name: node local storage pools get a
     * per-node name ("node;pool"), pools sharing a space all report the shared space name.
     */
    public static List<StoragePool> getCapacityStoragePools(
            @Nonnull DevelopersApi api, String rscGroupName) throws ApiException {
        List<StoragePool> storagePools = getRscGroupStoragePools(api, rscGroupName);
        List<StoragePool> distinct = new ArrayList<>();
        Set<String> seenSpaces = new HashSet<>();
        for (StoragePool sp : storagePools) {
            if (sp.getProviderKind() == ProviderKind.DISKLESS) {
                continue;
            }
            if (StringUtils.isEmpty(sp.getFreeSpaceMgrName()) || seenSpaces.add(sp.getFreeSpaceMgrName())) {
                distinct.add(sp);
            }
        }
        return distinct;
    }

    /**
     * Storage provider kinds that allocate the full volume size up front. Such pools cannot be
     * over-provisioned: their capacity is the real limit.
     */
    private static final Collection<ProviderKind> THICK_PROVIDER_KINDS = Arrays.asList(
            ProviderKind.LVM, ProviderKind.ZFS, ProviderKind.FILE);

    /**
     * Check if all storage pools backing the resource group are thickly provisioned.
     * Unknown/mixed setups are reported as thin, keeping the over-provisioning default.
     */
    public static boolean isThicklyProvisioned(String linstorUrl, String rscGroupName, String apiToken,
                                               boolean insecureSsl) {
        DevelopersApi api = getLinstorAPI(linstorUrl, apiToken, insecureSsl);
        try {
            return isThicklyProvisionedPools(getCapacityStoragePools(api, rscGroupName));
        } catch (ApiException apiEx) {
            LOGGER.warn("Unable to query storage pool provider kinds: {}", apiEx.getBestMessage());
            return false;
        }
    }

    static boolean isThicklyProvisionedPools(List<StoragePool> storagePools) {
        return !storagePools.isEmpty() && storagePools.stream()
                .allMatch(sp -> THICK_PROVIDER_KINDS.contains(sp.getProviderKind()));
    }

    private static long sumTotalCapacity(List<StoragePool> storagePools) {
        return storagePools.stream()
                .mapToLong(sp -> sp.getTotalCapacity() != null ? sp.getTotalCapacity() : 0L)
                .sum() * 1024;  // linstor uses KiB
    }

    private static long sumUsedCapacity(List<StoragePool> storagePools) {
        return storagePools.stream()
                .mapToLong(sp -> sp.getTotalCapacity() != null && sp.getFreeCapacity() != null ?
                        sp.getTotalCapacity() - sp.getFreeCapacity() : 0L)
                .sum() * 1024;  // linstor uses KiB
    }

    private static long sumFreeCapacity(List<StoragePool> storagePools) {
        return storagePools.stream()
                .mapToLong(sp -> sp.getFreeCapacity() != null ? sp.getFreeCapacity() : 0L)
                .sum() * 1024;  // linstor uses KiB
    }

    public static long getFreeCapacityBytes(@Nonnull DevelopersApi api, String rscGroupName) throws ApiException {
        return sumFreeCapacity(getCapacityStoragePools(api, rscGroupName));
    }

    public static long getUsedCapacityBytes(@Nonnull DevelopersApi api, String rscGroupName) throws ApiException {
        return sumUsedCapacity(getCapacityStoragePools(api, rscGroupName));
    }

    public static long getCapacityBytes(String linstorUrl, String rscGroupName, String apiToken, boolean insecureSsl) {
        DevelopersApi linstorApi = getLinstorAPI(linstorUrl, apiToken, insecureSsl);
        try {
            return sumTotalCapacity(getCapacityStoragePools(linstorApi, rscGroupName));
        } catch (ApiException apiEx) {
            LOGGER.error(apiEx.getMessage());
            throw new CloudRuntimeException(apiEx);
        }
    }

    public static Pair<Long, Long> getStorageStats(String linstorUrl, String rscGroupName, String apiToken, boolean insecureSsl) {
        DevelopersApi linstorApi = getLinstorAPI(linstorUrl, apiToken, insecureSsl);
        try {
            List<StoragePool> storagePools = getCapacityStoragePools(linstorApi, rscGroupName);

            long capacity = sumTotalCapacity(storagePools);
            long used = sumUsedCapacity(storagePools);
            LOGGER.debug(
                    String.format("Linstor(%s;%s): storageStats -> %d/%d", linstorUrl, rscGroupName, capacity, used));
            return new Pair<>(capacity, used);
        } catch (ApiException apiEx) {
            LOGGER.error(apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    /**
     * Check if any resource of the given name is InUse on any host.
     *
     * @param api developer api object to use
     * @param rscName resource name to check in use state.
     * @return NodeName where the resource is inUse, if not in use `null`
     * @throws ApiException forwards api errors
     */
    public static String isResourceInUse(DevelopersApi api, String rscName) throws ApiException {
        List<Resource> rscs = api.resourceList(rscName, null, null);
        if (rscs != null) {
            return rscs.stream()
                    .filter(rsc -> rsc.getState() != null && Boolean.TRUE.equals(rsc.getState().isInUse()))
                    .map(Resource::getNodeName)
                    .findFirst()
                    .orElse(null);
        }
        LOGGER.error("isResourceInUse: null returned from resourceList");
        return null;
    }

    /**
     * Cluster-wide in-use check by pool (builds the API from the pool, mirroring
     * {@link #resourceSupportZeroBlocks}). Unlike a host-local qemu-img file lock, this
     * reflects the DRBD InUse state across every node, so a volume attached to a running
     * VM on another host is detected.
     *
     * Fails closed: if the controller cannot be reached, or returns nothing, the state is
     * unknown rather than "free", and {@link KVMStoragePool#IN_USE_NODE_UNKNOWN} is returned.
     *
     * @return the node the resource is in use on, {@code null} if it is provably not in use,
     *         or {@link KVMStoragePool#IN_USE_NODE_UNKNOWN} if that could not be determined.
     */
    public static String isResourceInUse(KVMStoragePool pool, String resName) {
        final boolean insecureSsl = pool instanceof LinstorStoragePool && ((LinstorStoragePool) pool).isInsecureSsl();
        final DevelopersApi api = getLinstorAPI(pool.getSourceHost(), null, insecureSsl);
        try {
            List<Resource> rscs = api.resourceList(resName, null, null);
            if (rscs == null) {
                LOGGER.error("isResourceInUse: null returned from resourceList for {}; treating in-use state as unknown",
                        resName);
                return KVMStoragePool.IN_USE_NODE_UNKNOWN;
            }
            return rscs.stream()
                    .filter(rsc -> rsc.getState() != null && Boolean.TRUE.equals(rsc.getState().isInUse()))
                    .map(Resource::getNodeName)
                    .findFirst()
                    .orElse(null);
        } catch (ApiException apiExc) {
            LOGGER.error("isResourceInUse: {}; treating in-use state of {} as unknown",
                    apiExc.getBestMessage(), resName);
            return KVMStoragePool.IN_USE_NODE_UNKNOWN;
        }
    }

    /**
     * If the resource has no active diskful deployment, return a node with an inactive
     * diskful resource that could be activated (e.g. an unused template on a shared
     * storage pool). Returns null if an active diskful resource exists or none is deployed.
     */
    public static String getDiskfulNodeToActivate(DevelopersApi api, String rscName) throws ApiException {
        List<Resource> rscs = api.resourceList(rscName, null, null);
        if (rscs == null) {
            return null;
        }
        String inactiveDiskfulNode = null;
        for (Resource rsc : rscs) {
            List<String> flags = rsc.getFlags();
            boolean diskless = flags != null &&
                    (flags.contains(ApiConsts.FLAG_DISKLESS) || flags.contains(ApiConsts.FLAG_DRBD_DISKLESS));
            if (diskless) {
                continue;
            }
            if (flags == null || !flags.contains(ApiConsts.FLAG_RSC_INACTIVE)) {
                return null; // active diskful resource exists
            }
            inactiveDiskfulNode = rsc.getNodeName();
        }
        return inactiveDiskfulNode;
    }

    /**
     * Check if the resource is deployed but inactive on the given node (e.g. a shared
     * storage pool resource of a stopped VM).
     */
    public static boolean isResourceInactiveOnNode(DevelopersApi api, String rscName, String nodeName)
            throws ApiException {
        List<Resource> rscs = api.resourceList(rscName, null, null);
        if (rscs == null) {
            return false;
        }
        return rscs.stream().anyMatch(rsc -> nodeName.equalsIgnoreCase(rsc.getNodeName()) &&
                rsc.getFlags() != null && rsc.getFlags().contains(ApiConsts.FLAG_RSC_INACTIVE));
    }

    /**
     * Check if the given resources are diskless.
     *
     * @param api developer api object to use
     * @param rscName resource name to check in use state.
     * @return NodeName where the resource is inUse, if not in use `null`
     * @throws ApiException forwards api errors
     */
    public static boolean areResourcesDiskless(DevelopersApi api, String rscName, Collection<String> nodeNames)
            throws ApiException {
        List<Resource> rscs = api.resourceList(rscName, null, null);
        if (rscs != null) {
            Collection<String> disklessNodes = rscs.stream()
                .filter(rsc -> rsc.getFlags() != null && (rsc.getFlags().contains(ApiConsts.FLAG_DISKLESS) ||
                        rsc.getFlags().contains(ApiConsts.FLAG_DRBD_DISKLESS)))
                    .map(rsc -> rsc.getNodeName().toLowerCase())
                    .collect(Collectors.toList());
            return disklessNodes.containsAll(nodeNames.stream().map(String::toLowerCase).collect(Collectors.toList()));
        }
        return false;
    }

    /**
     * Format the device path for DRBD resources.
     * @param rscName
     * @return
     */
    public static String formatDrbdByResDevicePath(String rscName)
    {
        return String.format("/dev/drbd/by-res/%s/0", rscName);
    }

    /**
     * The device path of the given resource, empty if there is none.
     * DRBD resources always have one (/dev/drbd/by-res/...). For all other layer stacks it is the
     * path Linstor reports, and Linstor only reports one for active resources, so a shared storage
     * pool resource that is INACTIVE on all its nodes has none.
     * @param api developer api object to use
     * @param rscName resource name to get the device path
     * @throws ApiException if Linstor API call failed.
     */
    public static Optional<String> findDevicePath(DevelopersApi api, String rscName) throws ApiException {
        List<ResourceWithVolumes> resources = api.viewResources(
                Collections.emptyList(),
                Collections.singletonList(rscName),
                Collections.emptyList(),
                null,
                null,
                null);
        for (ResourceWithVolumes rsc : resources) {
            if (rsc.getVolumes().isEmpty()) {
                continue;
            }
            // DRBD devices are addressed by resource name and DRBD resources are never inactive, so
            // they do not depend on the reported path (which the controller only knows once the
            // satellite has reported it, e.g. not right after a controller restart).
            final boolean drbd = rsc.getLayerObject() != null && rsc.getLayerObject().getDrbd() != null;
            if (drbd || rsc.getVolumes().get(0).getDevicePath() != null) {
                return Optional.of(LinstorUtil.getDevicePathFromResource(rsc));
            }
        }
        return Optional.empty();
    }

    /**
     * Get the device path Linstor reports for the given resource name.
     * The resource has to be active on at least one node; a caller that may be asking for a resource
     * that is inactive everywhere has to make it available first, see {@link #findDevicePath}.
     * @param api developer api object to use
     * @param rscName resource name to get the device path
     * @return The device path of the resource.
     * @throws ApiException if Linstor API call failed.
     * @throws CloudRuntimeException if no device path could be found.
     */
    public static String getDevicePath(DevelopersApi api, String rscName) throws ApiException, CloudRuntimeException {
        Optional<String> devicePath = findDevicePath(api, rscName);
        if (devicePath.isPresent()) {
            return devicePath.get();
        }

        final String errMsg = "viewResources didn't return resources or volumes for " + rscName + " with a device path";
        LOGGER.error(errMsg);
        throw new CloudRuntimeException("Linstor: " + errMsg);
    }

    /**
     * Check if the resource has DRBD or not and deliver the correct device path.
     * @param rsc
     * @return
     */
    public static String getDevicePathFromResource(ResourceWithVolumes rsc) {
        if (!rsc.getVolumes().isEmpty()) {
            // CloudStack resource always only have 1 volume
            if (rsc.getLayerObject().getDrbd() != null) {
                return formatDrbdByResDevicePath(rsc.getName());
            } else {
                return rsc.getVolumes().get(0).getDevicePath();
            }
        }
        throw new CloudRuntimeException(
                String.format("getDevicePath: Resource %s/%s doesn't have volumes", rsc.getNodeName(), rsc.getName()));
    }

    public static ApiCallRcList applyAuxProps(DevelopersApi api, String rscName, String dispName, String vmName)
            throws ApiException
    {
        ResourceDefinitionModify rdm = new ResourceDefinitionModify();
        Properties props = new Properties();
        if (dispName != null)
        {
            props.put("Aux/cs-name", dispName);
        }
        if (vmName != null)
        {
            props.put("Aux/cs-vm-name", vmName);
        }
        ApiCallRcList answers = new ApiCallRcList();
        if (!props.isEmpty())
        {
            rdm.setOverrideProps(props);
            answers = api.resourceDefinitionModify(rscName, rdm);
        }
        return answers;
    }

    /**
     * Returns all resource definitions that start with the given `startWith` name.
     * @param api
     * @param startWith startWith String
     * @return a List with all ResourceDefinition starting with `startWith`
     * @throws ApiException
     */
    public static List<ResourceDefinition> getRDListStartingWith(DevelopersApi api, String startWith)
            throws ApiException
    {
        List<ResourceDefinition> rscDfns = api.resourceDefinitionList(null, false, null, null, null);

        return rscDfns.stream()
                .filter(rscDfn -> rscDfn.getName().toLowerCase().startsWith(startWith.toLowerCase()))
                .collect(Collectors.toList());
    }

    /**
     * Default per-call timeout for {@link #waitForResourceDefinitionDeleted}. Long enough for a
     * healthy LINSTOR controller to finish a normal delete; short enough not to block the calling
     * thread for too long if the delete is genuinely stuck. Used both from the management server
     * (e.g. {@code LinstorPrimaryDataStoreDriverImpl}) and from KVM agent paths.
     */
    public static final long DEFAULT_RD_DELETE_VERIFY_TIMEOUT_MILLIS = 30_000L;

    /**
     * Returns {@code true} if the named resource definition is no longer present on the LINSTOR
     * controller. Used after a {@code resourceDefinitionDelete} to verify the delete actually
     * completed (LINSTOR can return success on the API call while the resource lingers in
     * DELETING state due to peer issues, lost quorum, or down satellites). Uses the
     * controller-side name filter rather than scanning every RD on the cluster (cheap even
     * when polled once per second from {@link #waitForResourceDefinitionDeleted}).
     */
    public static boolean isResourceDefinitionGone(DevelopersApi api, String rscName) throws ApiException {
        List<ResourceDefinition> matching =
                api.resourceDefinitionList(Collections.singletonList(rscName), false, null, null, null);
        return matching == null || matching.isEmpty();
    }

    /**
     * Polls the controller until the named resource definition is gone or the timeout elapses.
     * Returns {@code true} if the resource was confirmed gone, {@code false} if it was still
     * present (or the controller kept erroring) at the deadline. Callers should NOT throw on a
     * {@code false} return — the upstream API call already reported success and the operator
     * may need to investigate manually. Log a WARN with the resource name instead.
     */
    public static boolean waitForResourceDefinitionDeleted(DevelopersApi api, String rscName, long timeoutMillis) {
        final long deadline = System.currentTimeMillis() + timeoutMillis;
        while (true) {
            try {
                if (isResourceDefinitionGone(api, rscName)) {
                    return true;
                }
            } catch (ApiException e) {
                LOGGER.debug("LINSTOR delete-verify poll failed for {}: {}", rscName, e.getMessage());
                // Keep polling — controller may be transiently unavailable.
            }
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(1_000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * Returns a pair list of resource-definitions with ther 1:1 mapped resource-group objects that start with the
     * resource name `startWith`
     * @param api
     * @param startWith
     * @return
     * @throws ApiException
     */
    public static List<Pair<ResourceDefinition, ResourceGroup>> getRDAndRGListStartingWith(DevelopersApi api, String startWith)
            throws ApiException
    {
        List<ResourceDefinition> foundRDs = getRDListStartingWith(api, startWith);

        List<String> rscGrpStrings = foundRDs.stream()
                .map(ResourceDefinition::getResourceGroupName)
                .collect(Collectors.toList());

        Map<String, ResourceGroup> rscGrps = api.resourceGroupList(rscGrpStrings, null, null, null).stream()
                .collect(Collectors.toMap(ResourceGroup::getName, rscGrp -> rscGrp));

        return foundRDs.stream()
                .map(rd -> new Pair<>(rd, rscGrps.get(rd.getResourceGroupName())))
                .collect(Collectors.toList());
    }

    /**
     * The full name of template-for aux property key.
     * @param rscGrpName
     * @return
     */
    public static String getTemplateForAuxPropKey(String rscGrpName) {
        return String.format("Aux/%s%s", CS_TEMPLATE_FOR_PREFIX, rscGrpName);
    }

    /**
     * Template resource should have a _cs-template-for-... property, that indicates to which resource-group
     * this template belongs, it works like a refcount to keep it alive if there are still such properties on the
     * template resource. That methods set the correct property on the given resource.
     * @param api
     * @param rscName Resource name to set the property.
     * @param rscGrpName Resource group this template should belong too.
     * @throws ApiException
     */
    public static void setAuxTemplateForProperty(DevelopersApi api, String rscName, String rscGrpName)
            throws ApiException
    {
        ResourceDefinitionModify rdm = new ResourceDefinitionModify();
        Properties props = new Properties();
        String propKey = LinstorUtil.getTemplateForAuxPropKey(rscGrpName);
        props.put(propKey, "true");
        rdm.setOverrideProps(props);
        ApiCallRcList answers = api.resourceDefinitionModify(rscName, rdm);

        if (answers.hasError()) {
            String bestError = LinstorUtil.getBestErrorMessage(answers);
            LOGGER.error("Set {} on {} error: {}", propKey, rscName, bestError);
            throw new CloudRuntimeException(bestError);
        } else {
            LOGGER.info("Set {} property on {}", propKey, rscName);
        }
    }

    /**
     * Find the correct resource definition to clone from.
     * There could be multiple resource definitions for the same template, with the same prefix.
     * This method searches for which resource group the resource definition was intended and returns that.
     * If no exact resource definition could be found, we return the first with a similar name as a fallback.
     * If there is not even one with the correct prefix, we return null.
     * @param api
     * @param rscName
     * @param rscGrpName
     * @return The resource-definition to clone from, if no template and no match, return null.
     * @throws ApiException
     */
    public static ResourceDefinition findResourceDefinition(DevelopersApi api, String rscName, String rscGrpName)
            throws ApiException {
        List<ResourceDefinition> rscDfns = api.resourceDefinitionList(null, false, null, null, null);

        List<ResourceDefinition> rdsStartingWith = rscDfns.stream()
                .filter(rscDfn -> rscDfn.getName().toLowerCase().startsWith(rscName.toLowerCase()))
                .collect(Collectors.toList());

        if (rdsStartingWith.isEmpty()) {
            return null;
        }

        Optional<ResourceDefinition> rd = rdsStartingWith.stream()
                .filter(rscDfn -> rscDfn.getProps().containsKey(LinstorUtil.getTemplateForAuxPropKey(rscGrpName)))
                .findFirst();

        if (rd.isPresent()) {
            return rd.get();
        }
        // Fallback: no resource has the exact "_cs-template-for-<rscGrpName>" property.
        // This happens when (a) the matched resource is a legacy template created before that
        // convention was introduced, or (b) the template was cached by a different resource
        // group and the operator hopes to share it. Log so the ambiguity is visible — silent
        // first-match fallback has previously routed clones to the wrong template when
        // multiple resource groups coexisted on the same controller.
        ResourceDefinition fallback = rdsStartingWith.get(0);
        LOGGER.warn("LINSTOR findResourceDefinition: no resource for '{}' has the expected " +
                        "Aux property '{}' for resource group '{}'; falling back to first match '{}' " +
                        "(present aux properties: {}). If this is wrong, set the property explicitly " +
                        "or remove the unrelated resource definition.",
                rscName, getTemplateForAuxPropKey(rscGrpName), rscGrpName,
                fallback.getName(),
                fallback.getProps().keySet().stream()
                        .filter(k -> k.startsWith("Aux/" + CS_TEMPLATE_FOR_PREFIX))
                        .collect(Collectors.toList()));
        return fallback;
    }

    public static boolean isRscDiskless(ResourceWithVolumes rsc) {
        return rsc.getFlags() != null && rsc.getFlags().contains(ApiConsts.FLAG_DISKLESS);
    }

    /**
     * Checks if all diskful resources are on a zeroed block device.
     *
     * Fails closed: this result enables skipping zero writes (nbdcopy --destination-is-zero /
     * qemu-img --target-is-zero), so anything we cannot positively prove must return false.
     * An unknown, empty or malformed answer is not proof, and a purely diskless view says
     * nothing about the backing storage of its diskful peers.
     *
     * @param pool Linstor pool to use
     * @param resName Linstor resource name
     * @return true only if at least one diskful volume was seen and every diskful volume is on a
     *         provider that hands out zeroed blocks.
     */
    public static boolean resourceSupportZeroBlocks(KVMStoragePool pool, String resName) {
        final boolean insecureSsl = pool instanceof LinstorStoragePool && ((LinstorStoragePool) pool).isInsecureSsl();
        final DevelopersApi api = getLinstorAPI(pool.getSourceHost(), null, insecureSsl);
        try {
            List<ResourceWithVolumes> resWithVols = api.viewResources(
                    Collections.emptyList(),
                    Collections.singletonList(resName),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    null,
                    null);

            if (resWithVols == null || resWithVols.isEmpty()) {
                LOGGER.warn("resourceSupportZeroBlocks: no resource view returned for {}; assuming blocks are not zeroed",
                        resName);
                return false;
            }

            boolean sawDiskful = false;
            for (ResourceWithVolumes res : resWithVols) {
                List<Volume> volumes = res.getVolumes();
                if (volumes == null || volumes.isEmpty()) {
                    LOGGER.warn("resourceSupportZeroBlocks: resource {} reported no volumes; assuming blocks are not zeroed",
                            resName);
                    return false;
                }
                Volume vol0 = volumes.get(0);
                ProviderKind kind = vol0 == null ? null : vol0.getProviderKind();
                if (kind == null) {
                    LOGGER.warn("resourceSupportZeroBlocks: resource {} reported no provider kind; assuming blocks are not zeroed",
                            resName);
                    return false;
                }
                if (kind == ProviderKind.DISKLESS) {
                    // A diskless replica stores nothing locally, so it neither proves nor
                    // disproves anything about the data; the diskful peers decide.
                    continue;
                }
                if (kind != ProviderKind.LVM_THIN && kind != ProviderKind.ZFS && kind != ProviderKind.ZFS_THIN) {
                    return false;
                }
                sawDiskful = true;
            }
            return sawDiskful;
        } catch (ApiException apiExc) {
            LOGGER.error(apiExc.getMessage());
        }
        return false;
    }

    public static String getRscGrp(com.cloud.storage.StoragePool storagePool) {
        return storagePool.getUserInfo() != null && !storagePool.getUserInfo().isEmpty() ?
                storagePool.getUserInfo() : "DfltRscGrp";
    }

    /**
     * Condition if a template resource can be shared with the given resource group.
     * @param tgtRscGrp
     * @param tgtLayerStack
     * @param rg
     * @return True if the template resource can be shared, else false.
     */
    private static boolean canShareTemplateForResourceGroup(
            ResourceGroup tgtRscGrp, List<String> tgtLayerStack, ResourceGroup rg) {
        List<String> rgLayerStack = rg.getSelectFilter() != null ?
                rg.getSelectFilter().getLayerStack() : null;
        return Objects.equals(tgtLayerStack, rgLayerStack) &&
                Objects.equals(tgtRscGrp.getSelectFilter().getStoragePoolList(),
                        rg.getSelectFilter().getStoragePoolList());
    }

    /**
     * Searches for a shareable template for this rscGrpName and sets the aux template property.
     * @param api
     * @param rscName
     * @param rscGrpName
     * @param existingRDs
     * @return
     * @throws ApiException
     */
    private static boolean foundShareableTemplate(
            DevelopersApi api, String rscName, String rscGrpName,
            List<Pair<ResourceDefinition, ResourceGroup>> existingRDs) throws ApiException {
        if (!existingRDs.isEmpty()) {
            ResourceGroup tgtRscGrp = api.resourceGroupList(
                    Collections.singletonList(rscGrpName), null, null, null).get(0);
            List<String> tgtLayerStack = tgtRscGrp.getSelectFilter() != null ?
                    tgtRscGrp.getSelectFilter().getLayerStack() : null;

            // check if there is already a template copy, that we could reuse
            // this means if select filters are similar enough to allow cloning from
            for (Pair<ResourceDefinition, ResourceGroup> rdPair : existingRDs) {
                ResourceGroup rg = rdPair.second();
                if (canShareTemplateForResourceGroup(tgtRscGrp, tgtLayerStack, rg)) {
                    LinstorUtil.setAuxTemplateForProperty(api, rscName, rscGrpName);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns the layerlist of the resourceGroup with encryption(LUKS) added above STORAGE.
     * If the resourceGroup layer list already contains LUKS this layer list will be returned.
     * @param api Linstor developers API
     * @param resourceGroup Resource group to get the encryption layer list
     * @return layer list with LUKS added
     */
    /**
     * The layer stack configured on the resource group, empty if none is set.
     */
    public static List<LayerType> getRscGrpLayerList(DevelopersApi api, String resourceGroup) {
        try {
            List<ResourceGroup> rscGrps = api.resourceGroupList(
                    Collections.singletonList(resourceGroup), Collections.emptyList(), null, null);

            if (CollectionUtils.isEmpty(rscGrps)) {
                throw new CloudRuntimeException(
                        String.format("Resource Group %s not found on Linstor cluster.", resourceGroup));
            }

            List<String> layerStack = rscGrps.get(0).getSelectFilter() != null ?
                    rscGrps.get(0).getSelectFilter().getLayerStack() : Collections.emptyList();
            return CollectionUtils.isNotEmpty(layerStack) ?
                    layerStack.stream().map(LayerType::valueOf).collect(Collectors.toList()) :
                    Collections.emptyList();
        } catch (ApiException apiEx) {
            LOGGER.error(apiEx.getBestMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    public static List<LayerType> getEncryptedLayerList(DevelopersApi api, String resourceGroup) {
        try {
            List<ResourceGroup> rscGrps = api.resourceGroupList(
                    Collections.singletonList(resourceGroup), Collections.emptyList(), null, null);

            if (CollectionUtils.isEmpty(rscGrps)) {
                throw new CloudRuntimeException(
                        String.format("Resource Group %s not found on Linstor cluster.", resourceGroup));
            }

            final ResourceGroup rscGrp = rscGrps.get(0);
            List<LayerType> layers = Arrays.asList(LayerType.DRBD, LayerType.LUKS, LayerType.STORAGE);
            List<String> curLayerStack = rscGrp.getSelectFilter() != null ?
                    rscGrp.getSelectFilter().getLayerStack() : Collections.emptyList();
            if (CollectionUtils.isNotEmpty(curLayerStack)) {
                layers = curLayerStack.stream().map(LayerType::valueOf).collect(Collectors.toList());
                if (!layers.contains(LayerType.LUKS)) {
                    layers.add(layers.size() - 1, LayerType.LUKS); // lowest layer is STORAGE
                }
            }
            return layers;
        } catch (ApiException e) {
            throw new CloudRuntimeException(
                    String.format("Resource Group %s not found on Linstor cluster.", resourceGroup));
        }
    }

    /**
     * Spawns a new Linstor resource with the given arguments.
     * @param api
     * @param newRscName
     * @param sizeInBytes
     * @param isTemplate
     * @param rscGrpName
     * @param volName
     * @param vmName
     * @throws ApiException
     */
    private static void spawnResource(
            DevelopersApi api, String newRscName, long sizeInBytes, boolean isTemplate, String rscGrpName,
            String volName, String vmName, @Nullable Long passPhraseId, @Nullable byte[] passPhrase,
            boolean exactSize) throws ApiException
    {
        ResourceGroupSpawn rscGrpSpawn = new ResourceGroupSpawn();
        rscGrpSpawn.setResourceDefinitionName(newRscName);
        rscGrpSpawn.addVolumeSizesItem(sizeInBytes / 1024);
        if (passPhraseId != null) {
            AutoSelectFilter asf = new AutoSelectFilter();
            List<LayerType> luksLayers = getEncryptedLayerList(api, rscGrpName);
            asf.setLayerStack(luksLayers.stream().map(LayerType::toString).collect(Collectors.toList()));
            rscGrpSpawn.setSelectFilter(asf);
            if (passPhrase != null) {
                String utf8Passphrase = new String(passPhrase, StandardCharsets.UTF_8);
                rscGrpSpawn.setVolumePassphrases(Collections.singletonList(utf8Passphrase));
            }
        } else {
            // spell out the resource group's layer stack instead of relying on the implicit
            // default: a template spawned with a DRBD stack cannot be cloned into a
            // STORAGE/LUKS resource of a shared storage pool later on
            List<LayerType> rgLayers = getRscGrpLayerList(api, rscGrpName);
            if (!rgLayers.isEmpty()) {
                AutoSelectFilter asf = new AutoSelectFilter();
                asf.setLayerStack(rgLayers.stream().map(LayerType::toString).collect(Collectors.toList()));
                rscGrpSpawn.setSelectFilter(asf);
            }
        }

        Properties props = new Properties();
        if (isTemplate) {
            props.put(LinstorUtil.getTemplateForAuxPropKey(rscGrpName), "true");
        }
        if (exactSize) {
            props.put(LIN_PROP_DRBDOPT_EXACT_SIZE, "true");
        }
        rscGrpSpawn.setResourceDefinitionProps(props);

        LOGGER.info("Linstor: Spawn resource " + newRscName);
        ApiCallRcList answers = api.resourceGroupSpawn(rscGrpName, rscGrpSpawn);
        checkLinstorAnswersThrow(answers);

        answers = LinstorUtil.applyAuxProps(api, newRscName, volName, vmName);
        checkLinstorAnswersThrow(answers);
    }

    /**
     * Creates a new Linstor resource.
     * @param rscName
     * @param sizeInBytes
     * @param volName
     * @param vmName
     * @param api
     * @param rscGrp
     * @param poolId
     * @param isTemplate indicates if the resource is a template
     * @return true if a new resource was created, false if it already existed or was reused.
     */
    public static Pair<String, Boolean> createResourceBase(
            String rscName, long sizeInBytes, String volName, String vmName,
            @Nullable Long passPhraseId, @Nullable byte[] passPhrase, DevelopersApi api,
            String rscGrp, long poolId, boolean isTemplate, boolean exactSize)
    {
        try
        {
            LOGGER.debug("createRscBase: {} :: {} :: {} :: {}", rscName, rscGrp, isTemplate, exactSize);
            List<Pair<ResourceDefinition, ResourceGroup>> existingRDs = LinstorUtil.getRDAndRGListStartingWith(api, rscName);

            String fullRscName = String.format("%s-%d", rscName, poolId);
            boolean alreadyCreated = existingRDs.stream()
                    .anyMatch(p -> p.first().getName().equalsIgnoreCase(fullRscName)) ||
                    existingRDs.stream().anyMatch(p -> p.first().getProps().containsKey(LinstorUtil.getTemplateForAuxPropKey(rscGrp)));
            if (!alreadyCreated) {
                boolean createNewRsc = !foundShareableTemplate(api, rscName, rscGrp, existingRDs);
                String newRscName = existingRDs.isEmpty() ? rscName : fullRscName;
                if (createNewRsc) {
                    spawnResource(api, newRscName, sizeInBytes, isTemplate, rscGrp,
                            volName, vmName, passPhraseId, passPhrase, exactSize);
                }
                return new Pair<>(newRscName, createNewRsc);
            }
            return new Pair<>(rscName, false);
        } catch (ApiException apiEx)
        {
            LOGGER.error("Linstor: ApiEx - {}", apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }

    public static void applyQoSSettings(PrimaryDataStoreDao primaryDataStoreDao,
                                  StoragePoolVO storagePool, DevelopersApi api, String rscName, Long maxIops)
            throws ApiException
    {
        Long currentQosIops = null;
        List<VolumeDefinition> vlmDfns = api.volumeDefinitionList(rscName, null, null);
        if (!vlmDfns.isEmpty())
        {
            Properties props = vlmDfns.get(0).getProps();
            long iops = Long.parseLong(props.getOrDefault("sys/fs/blkio_throttle_write_iops", "0"));
            currentQosIops = iops > 0 ? iops : null;
        }

        if (!Objects.equals(maxIops, currentQosIops))
        {
            VolumeDefinitionModify vdm = new VolumeDefinitionModify();
            if (maxIops != null)
            {
                Properties props = new Properties();
                props.put("sys/fs/blkio_throttle_read_iops", "" + maxIops);
                props.put("sys/fs/blkio_throttle_write_iops", "" + maxIops);
                vdm.overrideProps(props);
                LOGGER.info("Apply qos setting: {} to {}", maxIops, rscName);
            }
            else
            {
                LOGGER.info("Remove QoS setting for {}", rscName);
                vdm.deleteProps(Arrays.asList("sys/fs/blkio_throttle_read_iops", "sys/fs/blkio_throttle_write_iops"));
            }
            ApiCallRcList answers = api.volumeDefinitionModify(rscName, 0, vdm);
            LinstorUtil.checkLinstorAnswersThrow(answers);

            Long capacityIops = storagePool.getCapacityIops();
            if (capacityIops != null)
            {
                long vcIops = currentQosIops != null ? currentQosIops * -1 : 0;
                long vMaxIops = maxIops != null ? maxIops : 0;
                long newIops = vcIops + vMaxIops;
                capacityIops -= newIops;
                LOGGER.info("Current storagepool {} iops capacity:  {}", storagePool, capacityIops);
                storagePool.setCapacityIops(Math.max(0, capacityIops));
                primaryDataStoreDao.update(storagePool.getId(), storagePool);
            }
        }
    }

    public static String createResource(VolumeInfo vol, StoragePoolVO storagePoolVO,
                                        PrimaryDataStoreDao primaryDataStoreDao) {
        return createResource(vol, storagePoolVO, primaryDataStoreDao, false);
    }

    public static String createResource(VolumeInfo vol, StoragePoolVO storagePoolVO,
                                        PrimaryDataStoreDao primaryDataStoreDao, boolean exactSize) {
        DevelopersApi linstorApi = LinstorUtil.getLinstorAPI(storagePoolVO.getHostAddress(),
                LinstorConfigurationManager.ApiToken.valueIn(storagePoolVO.getId()),
                Boolean.TRUE.equals(LinstorConfigurationManager.InsecureSsl.valueIn(storagePoolVO.getId())));
        final String rscGrp = getRscGrp(storagePoolVO);

        final String rscName = LinstorUtil.RSC_PREFIX + vol.getUuid();
        createResourceBase(
                rscName, vol.getSize(), vol.getName(), vol.getAttachedVmName(), vol.getPassphraseId(), vol.getPassphrase(),
                linstorApi, rscGrp, storagePoolVO.getId(), false, exactSize);

        try
        {
            applyQoSSettings(primaryDataStoreDao, storagePoolVO, linstorApi, rscName, vol.getMaxIops());

            return LinstorUtil.getDevicePath(linstorApi, rscName);
        } catch (ApiException apiEx)
        {
            LOGGER.error("Linstor: ApiEx - " + apiEx.getMessage());
            throw new CloudRuntimeException(apiEx.getBestMessage(), apiEx);
        }
    }
}
