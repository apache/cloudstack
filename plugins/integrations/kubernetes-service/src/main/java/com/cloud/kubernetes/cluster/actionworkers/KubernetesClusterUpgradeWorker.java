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

package com.cloud.kubernetes.cluster.actionworkers;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;

import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.kubernetes.version.KubernetesVersionManagerImpl;
import com.cloud.network.Network;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.ssh.SshHelper;

public class KubernetesClusterUpgradeWorker extends KubernetesClusterActionWorker {

    /**
     * Cluster detail holding the id of the Kubernetes version that an upgrade, not finished yet, is upgrading to.
     * It is kept until the cluster is Running again, so that a failed upgrade can be told apart from other causes
     * of Alert.
     */
    public static final String UPGRADE_VERSION_DETAIL = "upgradeKubernetesVersionId";
    /** Prints the STATUS of a node, such as Ready, NotReady or Ready,SchedulingDisabled. */
    protected static final String NODE_STATUS_COMMAND = "sudo /opt/bin/kubectl get nodes | awk '{if ($1 == \"%s\") print $2}'";

    protected List<UserVm> clusterVMs = new ArrayList<>();
    private KubernetesSupportedVersion upgradeVersion;
    private final String upgradeScriptFilename = "upgrade-kubernetes.sh";
    private File upgradeScriptFile;
    protected long upgradeTimeoutTime;
    protected long addonApplyRetrySleepMs = 10000;

    protected static final String KUBECTL = "/opt/bin/kubectl ";
    protected static final int ADDON_APPLY_TIMEOUT_MS = 12 * 60 * 1000;
    /**
     * Sets kind to the provider's workload kind in the manifest: a Deployment, or a DaemonSet on the control nodes in
     * later provider releases.
     */
    protected static final String SET_PROVIDER_KIND = "kind=deployment; "
            + "grep -q \"^kind: DaemonSet\" /opt/provider/provider.yaml && kind=daemonset; ";
    /**
     * A provider pod without a readiness probe is available as soon as it starts, so one that exits at startup (for
     * example when its account is refused an API) passes rollout status and replaces the old pod. With minReadySeconds
     * the new pod must stay up that long first: a crash-looping pod never becomes available, the old pod keeps running
     * and rollout status times out. It is set before the apply, so that it covers the rollout the apply starts.
     */
    protected static final String SET_PROVIDER_MIN_READY = KUBECTL + "-n kube-system patch $kind cloud-controller-manager "
            + "-p \"{\\\"spec\\\":{\\\"minReadySeconds\\\":30}}\"";
    /**
     * kubectl apply of a DaemonSet leaves the old Deployment running, and its pod keeps the leader lease. It is deleted
     * once the DaemonSet is available, so that a new provider that exits at startup leaves the old one running. On the
     * host network the old pod holds the port the DaemonSet pod on its node needs, so it is deleted before the wait.
     */
    protected static final String DELETE_HOST_NETWORK_PROVIDER_DEPLOYMENT = "{ [ $kind = deployment ] || [ \"$("
            + KUBECTL + "-n kube-system get deployment cloud-controller-manager --ignore-not-found "
            + "-o jsonpath=\"{.spec.template.spec.hostNetwork}\")\" != true ] || "
            + KUBECTL + "-n kube-system delete deployment cloud-controller-manager; }";
    protected static final String DELETE_PROVIDER_DEPLOYMENT = "{ [ $kind = deployment ] || "
            + KUBECTL + "-n kube-system delete deployment cloud-controller-manager --ignore-not-found; }";
    protected static final String APPLY_PROVIDER_COMMAND = "sudo sh -c '"
            + "[ -e /opt/provider/from-upgrade-iso ] || { echo The binaries ISO has no provider manifest, not applied; exit 0; }; "
            + SET_PROVIDER_KIND
            + SET_PROVIDER_MIN_READY + " >/dev/null 2>&1; "
            + KUBECTL + "apply -f /opt/provider/provider.yaml && " + SET_PROVIDER_MIN_READY + " && "
            + DELETE_HOST_NETWORK_PROVIDER_DEPLOYMENT + " && "
            + "{ " + KUBECTL + "-n kube-system rollout status $kind/cloud-controller-manager --timeout=300s || "
            + "{ " + KUBECTL + "-n kube-system get pods -l k8s-app=cloud-controller-manager; exit 1; }; } && "
            + DELETE_PROVIDER_DEPLOYMENT + "'";
    /**
     * The snapshot CRDs are shared with anything else that takes snapshots, so the missing ones are created and the existing
     * ones left as they are. The node DaemonSet only warns: a node upgraded by hand, or one that is down, never imports the
     * images of the new ISO, so its pod may never become ready.
     */
    protected static final String APPLY_CSI_DRIVER_COMMAND = "sudo sh -c '"
            + "[ -e /opt/csi/from-upgrade-iso ] || { echo The binaries ISO has no CSI driver manifest, not applied; exit 0; }; "
            + KUBECTL + "create -f /opt/csi/snapshot-crds.yaml >/dev/null 2>&1; "
            + KUBECTL + "wait --for condition=established --timeout=60s -f /opt/csi/snapshot-crds.yaml || exit 1; "
            + KUBECTL + "apply -f /opt/csi/manifest.yaml && "
            + KUBECTL + "-n kube-system rollout status deployment/cloudstack-csi-controller --timeout=300s || exit 1; "
            + KUBECTL + "-n kube-system rollout status daemonset/cloudstack-csi-node --timeout=300s || "
            + "echo Warning: not every CSI node pod is ready; exit 0'";

    public KubernetesClusterUpgradeWorker(final KubernetesCluster kubernetesCluster,
                                          final KubernetesSupportedVersion upgradeVersion,
                                          final KubernetesClusterManagerImpl clusterManager,
                                          final String[] keys) {
        super(kubernetesCluster, clusterManager);
        this.upgradeVersion = upgradeVersion;
        this.keys = keys;
    }

    protected void retrieveScriptFiles() {
        super.retrieveScriptFiles();
        upgradeScriptFile = retrieveScriptFile(upgradeScriptFilename);
    }

    private Pair<Boolean, String> runInstallScriptOnVM(final UserVm vm, final int index, final Pair<String, Integer> nodeSshIpPort) throws Exception {
        String nodeAddress = nodeSshIpPort.first();
        int nodeSshPort = nodeSshIpPort.second();
        SshHelper.scpTo(nodeAddress, nodeSshPort, getControlNodeLoginUser(), sshKeyFile, null,
                "~/", upgradeScriptFile.getAbsolutePath(), "0755");
        String cmdStr = String.format("sudo ./%s %s %s %s %s %s",
                upgradeScriptFile.getName(),
                upgradeVersion.getSemanticVersion(),
                index == 0 ? "true" : "false",
                KubernetesVersionManagerImpl.compareSemanticVersions(upgradeVersion.getSemanticVersion(), "1.15.0") < 0 ? "true" : "false",
                Hypervisor.HypervisorType.VMware.equals(vm.getHypervisorType()), Objects.isNull(kubernetesCluster.getCniConfigId()));
        return SshHelper.sshExecute(nodeAddress, nodeSshPort, getControlNodeLoginUser(), sshKeyFile, null,
                cmdStr,
                10000, 10000, 10 * 60 * 1000);
    }

    /**
     * Upgrades the nodes one at a time: drain, upgrade, uncordon, then wait for the node to be Ready at the new
     * version before the next one is drained. A node that an earlier, failed, upgrade already upgraded is skipped.
     * If the drain fails, or the upgrade times out before the node's upgrade starts, the node is uncordoned only if
     * it was schedulable before, so that a node cordoned by someone else stays cordoned. A node whose upgrade fails
     * stays cordoned. Once a node is upgraded it is always uncordoned, also when the upgrade then times out: CKS
     * can't tell its own cordon, left by an earlier attempt, from someone else's.
     */
    protected void upgradeKubernetesClusterNodes(Map<Long, Pair<String, Integer>> nodeSshIpPorts) {
        for (int i = 0; i < clusterVMs.size(); ++i) {
            UserVm vm = clusterVMs.get(i);
            String hostName = getKubernetesNodeName(vm);
            Pair<Boolean, String> result;
            if (isNodeUpgraded(vm, hostName)) {
                logger.info("Skipping node {} on VM {} in Kubernetes cluster {}, it is already at Kubernetes version {}", hostName, vm, kubernetesCluster, upgradeVersion);
                continue;
            }
            if (logger.isInfoEnabled()) {
                logger.info("Upgrading node {} on VM {} in Kubernetes cluster {} with Kubernetes version {}", hostName, vm, kubernetesCluster, upgradeVersion);
            }
            if (System.currentTimeMillis() > upgradeTimeoutTime) {
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, upgrade action timed out on Kubernetes node : %s on VM : %s", kubernetesCluster.getName(), hostName, vm.getDisplayName()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            final List<UserVm> toUncordon = isNodeCordoned(vm) ? List.of() : List.of(vm);
            Pair<Boolean, String> drained = drainKubernetesClusterNode(publicIpAddress, sshPort, vm,
                    KubernetesClusterService.KubernetesClusterUpgradeRetries.value() + 1, DRAIN_RETRY_WAIT, upgradeTimeoutTime);
            if (!drained.first()) {
                uncordonNodes(toUncordon);
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, unable to drain Kubernetes node : %s on VM : %s: %s",
                        kubernetesCluster.getName(), hostName, vm.getDisplayName(), drained.second()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            if (System.currentTimeMillis() > upgradeTimeoutTime) {
                uncordonNodes(toUncordon);
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, upgrade action timed out on Kubernetes node : %s on VM : %s", kubernetesCluster.getName(), hostName, vm.getDisplayName()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            String errorMessage = String.format("Failed to upgrade Kubernetes cluster : %s, unable to upgrade Kubernetes node : %s on VM : %s", kubernetesCluster.getName(), hostName, vm.getDisplayName());
            for (int retry = KubernetesClusterService.KubernetesClusterUpgradeRetries.value(); retry >= 0; retry--) {
                try {
                    deployProvider();
                    result = runInstallScriptOnVM(vm, i, nodeSshIpPorts.get(vm.getId()));
                    if (result.first()) {
                        break;
                    }
                    if (retry > 0) {
                        logger.error(String.format("%s, retries left: %s", errorMessage, retry));
                    } else {
                        logTransitStateDetachIsoAndThrow(Level.ERROR, errorMessage, kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
                    }
                } catch (Exception e) {
                    if (retry > 0) {
                        logger.error(String.format("%s due to %s, retries left: %s", errorMessage, e, retry));
                    } else {
                        logTransitStateDetachIsoAndThrow(Level.ERROR, errorMessage, kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, e);
                    }
                }
            }
            if (System.currentTimeMillis() > upgradeTimeoutTime) {
                uncordonNodes(List.of(vm));
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, upgrade action timed out on Kubernetes node : %s on VM : %s", kubernetesCluster.getName(), hostName, vm.getDisplayName()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            if (!KubernetesClusterUtil.uncordonKubernetesClusterNode(kubernetesCluster, publicIpAddress, sshPort, getControlNodeLoginUser(), getManagementServerSshPublicKeyFile(), vm, upgradeTimeoutTime, 15000)) {
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, unable to uncordon Kubernetes node : %s on VM : %s", kubernetesCluster.getName(), hostName, vm.getDisplayName()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            if (!KubernetesClusterUtil.isKubernetesClusterNodeReady(kubernetesCluster, publicIpAddress, sshPort, getControlNodeLoginUser(), getManagementServerSshPublicKeyFile(), hostName, upgradeTimeoutTime, 15000)) {
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, unable to get Kubernetes node : %s on VM : %s in ready state", kubernetesCluster.getName(), hostName, vm.getDisplayName()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            if (!KubernetesClusterUtil.clusterNodeVersionMatches(upgradeVersion.getSemanticVersion(), publicIpAddress, sshPort, getControlNodeLoginUser(), getManagementServerSshPublicKeyFile(), hostName, upgradeTimeoutTime, 15000, vm.getId(), kubernetesClusterVmMapDao)) {
                logTransitStateDetachIsoAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, unable to get Kubernetes node : %s on VM : %s upgraded to version %s", kubernetesCluster.getName(), hostName, vm.getDisplayName(), upgradeVersion.getSemanticVersion()), kubernetesCluster, clusterVMs, KubernetesCluster.Event.OperationFailed, null);
            }
            if (logger.isInfoEnabled()) {
                logger.info("Successfully upgraded node on VM {} in Kubernetes cluster {} with Kubernetes version {}", vm, kubernetesCluster, upgradeVersion);
            }
        }
    }

    /**
     * The autoscaler on a binaries ISO matches the ISO's Kubernetes version, and the upgrade has
     * copied the new ISO's autoscaler manifest to the control node. Once the nodes in this upgrade
     * have imported the new ISO's images, redeploy the autoscaler from it with the cluster's
     * settings. A failure leaves the previous autoscaler running, so it doesn't fail the upgrade.
     * It runs while the cluster is still Upgrading, so autoscaling can't be changed meanwhile.
     */
    protected void updateAutoscaler() {
        if (!kubernetesCluster.getAutoscalingEnabled()) {
            return;
        }
        if (kubernetesCluster.getMinSize() == null || kubernetesCluster.getMaxSize() == null) {
            logger.warn("Not updating the autoscaler of Kubernetes cluster {}: its minimum or maximum size is not set", kubernetesCluster);
            return;
        }
        String command = getAutoscalerEnableCommand(kubernetesCluster.getMinSize(), kubernetesCluster.getMaxSize());
        try {
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                    sshKeyFile, null, command, 10000, 10000, 60000);
            if (!result.first()) {
                logger.warn("Unable to update the autoscaler of Kubernetes cluster {}: {}", kubernetesCluster, result.second());
            }
        } catch (Exception e) {
            logger.warn("Unable to update the autoscaler of Kubernetes cluster {}", kubernetesCluster, e);
        }
    }

    /**
     * Tells whether a node was upgraded to the target version by an earlier upgrade of the cluster that failed on a
     * later node, so that a retry can carry on from where that one stopped. The version recorded for the node is
     * only updated once the node has been upgraded, uncordoned and found Ready, but it is not trusted on its own:
     * the node must also report the target version to Kubernetes, and still be Ready. A node that is Ready but
     * cordoned (Ready,SchedulingDisabled) was cordoned by someone else after its upgrade, and is left as it is. On
     * the first control node, being upgraded also means that kubeadm upgrade apply has run, so the other nodes only
     * need kubeadm upgrade node.
     */
    protected boolean isNodeUpgraded(final UserVm vm, final String hostName) {
        KubernetesClusterVmMapVO vmMapVO = kubernetesClusterVmMapDao.getClusterMapFromVmId(vm.getId());
        String version = upgradeVersion.getSemanticVersion();
        if (vmMapVO == null || !KubernetesClusterUtil.isSameNodeVersion(vmMapVO.getNodeVersion(), version)) {
            return false;
        }
        try {
            Pair<Boolean, String> result = executeSshCommand(publicIpAddress, sshPort,
                    String.format(KubernetesClusterUtil.CLUSTER_NODE_VERSION_COMMAND, hostName), 10000, 10000, 20000);
            if (!Boolean.TRUE.equals(KubernetesClusterUtil.clusterNodeVersionMatches(result, version).first())) {
                logger.info("Node {} on VM {} in Kubernetes cluster {} is recorded at Kubernetes version {}, but reports: {}",
                        hostName, vm, kubernetesCluster, version, result.second());
                return false;
            }
            result = executeSshCommand(publicIpAddress, sshPort,
                    String.format(NODE_STATUS_COMMAND, hostName), 10000, 10000, 20000);
            if (Boolean.TRUE.equals(result.first()) && result.second() != null &&
                    result.second().lines().anyMatch(line -> Arrays.asList(line.trim().split(",")).contains("Ready"))) {
                return true;
            }
            logger.info("Node {} on VM {} in Kubernetes cluster {} is at Kubernetes version {}, but is not Ready, so it is upgraded again",
                    hostName, vm, kubernetesCluster, version);
        } catch (Exception e) {
            logger.warn("Unable to get the Kubernetes version of node {} on VM {} in Kubernetes cluster {}", hostName, vm, kubernetesCluster, e);
        }
        return false;
    }

    public boolean upgradeCluster() throws CloudRuntimeException {
        init();
        if (logger.isInfoEnabled()) {
            logger.info("Upgrading Kubernetes cluster: {}", kubernetesCluster);
        }
        upgradeTimeoutTime = System.currentTimeMillis() + KubernetesClusterService.KubernetesClusterUpgradeTimeout.value() * 1000;
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();
        if (StringUtils.isEmpty(publicIpAddress)) {
            logAndThrow(Level.ERROR, String.format("Upgrade failed for Kubernetes cluster: %s, unable to retrieve associated public IP", kubernetesCluster));
        }
        clusterVMs = getKubernetesClusterVMs();
        if (CollectionUtils.isEmpty(clusterVMs)) {
            logAndThrow(Level.ERROR, String.format("Upgrade failed for Kubernetes cluster: %s, unable to retrieve VMs for cluster", kubernetesCluster));
        }
        filterOutManualUpgradeNodesFromClusterUpgrade();
        Map<Long, Pair<String, Integer>> nodeSshIpPorts = resolveNodeSshIpPorts();
        retrieveScriptFiles();
        transitToOperationState(KubernetesCluster.Event.UpgradeRequested);
        kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), UPGRADE_VERSION_DETAIL, String.valueOf(upgradeVersion.getId()), false);
        attachIsoKubernetesVMs(clusterVMs, upgradeVersion);
        upgradeKubernetesClusterNodes(nodeSshIpPorts);
        detachIsoKubernetesVMs(clusterVMs);
        String error = applyAddons();
        if (error != null) {
            logTransitStateAndThrow(Level.ERROR, String.format("Failed to upgrade Kubernetes cluster : %s, %s", kubernetesCluster.getName(), error),
                    kubernetesCluster.getId(), KubernetesCluster.Event.OperationFailed);
        }
        KubernetesClusterVO kubernetesClusterVO = kubernetesClusterDao.findById(kubernetesCluster.getId());
        kubernetesClusterVO.setKubernetesVersionId(upgradeVersion.getId());
        boolean updated = kubernetesClusterDao.update(kubernetesCluster.getId(), kubernetesClusterVO);
        if (!updated) {
            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.OperationFailed);
        } else {
            updateAutoscaler();
            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.OperationSucceeded);
        }
        return updated;
    }

    protected Map<Long, Pair<String, Integer>> resolveNodeSshIpPorts() {
        try {
            return getClusterNodesSshIpPorts(clusterVMs);
        } catch (CloudRuntimeException e) {
            logAndThrow(Level.ERROR, String.format("Upgrade failed for Kubernetes cluster: %s, %s", kubernetesCluster, e.getMessage()), e);
            return null;
        }
    }

    /**
     * The provider (but on a shared network) and the CSI driver, which CloudStack deployed when the cluster was created.
     * The upgrade script copied the manifests of the new binaries ISO to the control node; they are applied once every
     * node has imported the images of the ISO. An add-on whose manifest the ISO lacks (an ISO built before the CSI driver
     * was added has none) is left running as it is: the manifest left on the node came from an earlier ISO or from the
     * download at create, and applying it would undo a newer driver installed since.
     */
    protected List<Pair<String, String>> getAddonApplyCommands() {
        List<Pair<String, String>> commands = new ArrayList<>();
        Network network = networkDao.findById(kubernetesCluster.getNetworkId());
        if (network != null && !manager.isDirectAccess(network)) {
            commands.add(new Pair<>("provider", APPLY_PROVIDER_COMMAND));
        }
        if (kubernetesCluster.isCsiEnabled()) {
            commands.add(new Pair<>("CSI driver", APPLY_CSI_DRIVER_COMMAND));
        }
        return commands;
    }

    /**
     * Applies the add-ons and waits for their pods; returns why it failed, or null.
     * Runs before the new version is recorded, so that upgrading to the same version again applies them again.
     * No attempt starts once the upgrade has timed out; an attempt already running is not cut short.
     */
    protected String applyAddons() {
        for (Pair<String, String> addon : getAddonApplyCommands()) {
            boolean applied = false;
            String output = null;
            for (int retry = KubernetesClusterService.KubernetesClusterUpgradeRetries.value(); retry >= 0; retry--) {
                if (System.currentTimeMillis() >= upgradeTimeoutTime) {
                    return addonTimedOutError(addon.first(), output);
                }
                try {
                    Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(), sshKeyFile, null,
                            addon.second(), 10000, 10000, ADDON_APPLY_TIMEOUT_MS);
                    applied = result.first();
                    output = result.second();
                } catch (Exception e) {
                    output = String.valueOf(e);
                }
                if (applied) {
                    logger.info("Finished the {} apply of Kubernetes version {} on Kubernetes cluster {}: {}", addon.first(), upgradeVersion.getSemanticVersion(), kubernetesCluster, output);
                    break;
                }
                if (retry == 0) {
                    break;
                }
                if (System.currentTimeMillis() >= upgradeTimeoutTime) {
                    return addonTimedOutError(addon.first(), output);
                }
                logger.warn("Unable to apply the {} to Kubernetes cluster {}, retries left: {}: {}", addon.first(), kubernetesCluster, retry, output);
                try {
                    Thread.sleep(addonApplyRetrySleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return String.format("interrupted while applying the %s", addon.first());
                }
            }
            if (!applied) {
                return String.format("unable to apply the %s of Kubernetes version %s: %s", addon.first(), upgradeVersion.getSemanticVersion(), output);
            }
        }
        return null;
    }

    private String addonTimedOutError(String addon, String output) {
        return String.format("upgrade action timed out before the %s was applied%s", addon, output == null ? "" : ": " + output);
    }

    protected void filterOutManualUpgradeNodesFromClusterUpgrade() {
        if (CollectionUtils.isEmpty(clusterVMs)) {
            return;
        }
        clusterVMs = clusterVMs.stream().filter(x -> {
            KubernetesClusterVmMapVO mapVO = kubernetesClusterVmMapDao.getClusterMapFromVmId(x.getId());
            return mapVO != null && !mapVO.isManualUpgrade();
        }).collect(Collectors.toList());
    }
}
