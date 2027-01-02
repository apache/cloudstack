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
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.inject.Inject;

import org.apache.cloudstack.alert.AlertService;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;

import com.cloud.alert.AlertManager;
import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventVO;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterEventTypes;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterCertificateUtil;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterCertificateUtil.CertificateExpiry;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterCertificateUtil.CertificateExpiryReport;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.kubernetes.version.KubernetesVersionManagerImpl;
import com.cloud.user.User;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.ssh.SshHelper;

/**
 * Checks the expiry of, and renews, the kubeadm-managed control plane certificates of a CKS cluster.
 * <p>
 * Renewal runs {@code kubeadm certs renew all} on one control node at a time, restarts that node's control plane
 * static pods so they load the new certificates and waits for its API server and the node to be ready before moving
 * to the next one. It stops at the first control node that fails. The certificate authorities are not rotated.
 * <p>
 * External etcd nodes created by CKS serve etcd over plain HTTP and hold no certificates, so there is nothing to
 * renew on them; only control nodes are touched.
 */
public class KubernetesClusterCertificateWorker extends KubernetesClusterActionWorker {

    public static final String ROTATION_SCRIPT_FILENAME = "rotate-kubernetes-certificates.sh";

    /** Epoch millis at which the expiry was last checked. */
    public static final String CERTIFICATE_CHECK_DETAIL = "certificateExpiryLastCheck";
    /** Epoch millis of the last alert that no control node could be checked; removed once a check works again. */
    public static final String CERTIFICATE_CHECK_FAILED_ALERT_DETAIL = "certificateExpiryCheckFailedAlert";
    /** Alert state of the first leaf certificate to expire, see {@link KubernetesClusterCertificateUtil#buildAlertState}. */
    public static final String CERTIFICATE_ALERT_DETAIL = "certificateExpiryAlert";
    /** Alert state of the client certificate of the operator-supplied user.conf. */
    public static final String USER_KUBECONFIG_ALERT_DETAIL = "userKubeConfigExpiryAlert";
    /** Alert state of the first certificate authority to expire. */
    public static final String CA_CERTIFICATE_ALERT_DETAIL = "caCertificateExpiryAlert";
    /** Epoch millis at which the running rotation started; removed when it ends. */
    public static final String ROTATION_STARTED_DETAIL = "certificateRotationStarted";
    /** ID of the management server running the rotation; removed when it ends. */
    public static final String ROTATION_OWNER_DETAIL = "certificateRotationOwner";
    /** Epoch millis of the last failed rotation, used to back off automatic renewal. */
    public static final String ROTATION_FAILED_DETAIL = "certificateRotationLastFailure";
    /** Epoch millis at which the scanner first saw a rotation that had not recorded its start yet. */
    public static final String ROTATION_SEEN_DETAIL = "certificateRotationFirstSeen";
    /** Epoch millis of the last successful rotation, so a queued automatic renewal doesn't renew again. */
    public static final String ROTATION_SUCCEEDED_DETAIL = "certificateRotationLastSuccess";

    protected static final int NODE_READY_POLL_INTERVAL_MS = 5000;
    private static final Set<String> CLIENT_ONLY_KUBECONFIGS = Set.of("admin.conf", "super-admin.conf");
    private static final String CHECK_OUTPUT_SEPARATOR = "----- cks root kubeconfig -----";
    private static final String USER_KUBECONFIG_SEPARATOR = "----- cks user kubeconfig -----";

    /** Clusters whose rotation runs in this management server. */
    private static final Set<Long> ACTIVE_ROTATIONS = ConcurrentHashMap.newKeySet();

    @Inject
    protected AlertManager alertManager;

    private File rotationScriptFile;
    private long rotationTimeoutTime;
    private boolean automatic = false;
    private boolean rescueMode = false;
    private String rotationStartedAt;
    private boolean startedFromAlert = false;

    public KubernetesClusterCertificateWorker(final KubernetesCluster kubernetesCluster, final KubernetesClusterManagerImpl clusterManager) {
        super(kubernetesCluster, clusterManager);
    }

    /** Marks a rotation started by the expiry check rather than by the API, which records its own event. */
    public void setAutomatic(boolean automatic) {
        this.automatic = automatic;
    }

    /** @return true if this management server is running a rotation of the cluster right now */
    public static boolean isRotationActive(long kubernetesClusterId) {
        return ACTIVE_ROTATIONS.contains(kubernetesClusterId);
    }

    /**
     * Only the SSH key is needed here; the templates and owner that the other workers load in their init() are not,
     * and loading them fails for a cluster whose template has since been removed.
     */
    @Override
    protected void init() {
        this.sshKeyFile = getManagementServerSshPublicKeyFile();
    }

    public static boolean isCertificateManagementSupported(KubernetesSupportedVersion version) {
        if (version == null || StringUtils.isEmpty(version.getSemanticVersion())) {
            return false;
        }
        try {
            return KubernetesVersionManagerImpl.compareSemanticVersions(version.getSemanticVersion(),
                    KubernetesClusterCertificateUtil.MIN_KUBERNETES_VERSION_CERTIFICATES_SUPPORT) >= 0;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    protected void resolveClusterEndpoints() {
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();
        apiPublicIpAddress = resolveApiPublicIpAddress(networkDao.findById(kubernetesCluster.getNetworkId()));
        if (StringUtils.isEmpty(publicIpAddress)) {
            throw new CloudRuntimeException(String.format("Unable to retrieve the SSH address of Kubernetes cluster %s", kubernetesCluster.getName()));
        }
    }

    protected Pair<Boolean, String> runOnNode(String address, int port, String command, int timeoutMs) throws Exception {
        return SshHelper.sshExecute(address, port, getControlNodeLoginUser(), sshKeyFile, null, command, 10000, 10000, timeoutMs);
    }

    /////////////////////////////////////////////////////
    //////////////// Expiry check ///////////////////////
    /////////////////////////////////////////////////////

    /**
     * Runs {@code kubeadm certs check-expiration} on every control node and reads the client certificate of root's
     * kubeconfig, which CKS itself uses for kubectl. Nodes that can't be checked are listed in the report.
     * Also refreshes the stored kubeConfigData when its admin certificate expires before the one on the cluster,
     * e.g. after the certificates were renewed by hand. The kubeconfig is read from the first control node, so that
     * is the one to compare with, and the refresh timeout is not spent on it when it is down.
     */
    public CertificateExpiryReport checkCertificateExpiry() {
        init();
        resolveClusterEndpoints();
        CertificateExpiryReport report = new CertificateExpiryReport();
        List<UserVm> controlVms = getControlNodeVMs();
        if (CollectionUtils.isEmpty(controlVms)) {
            logger.warn("No control nodes found for Kubernetes cluster {}", kubernetesCluster);
            report.addUncheckedNode("all control nodes");
            return report;
        }
        Date firstNodeKubeConfigExpiry = null;
        boolean firstNodeUnreachable = false;
        for (int i = 0; i < controlVms.size(); i++) {
            UserVm vm = controlVms.get(i);
            Pair<List<CertificateExpiry>, Date> node = checkControlNodeCertificates(vm, i);
            if (node == null) {
                report.addUncheckedNode(vm.getHostName());
                if (i == 0) {
                    firstNodeUnreachable = true;
                }
                continue;
            }
            if (i == 0) {
                firstNodeKubeConfigExpiry = node.second();
            }
            report.add(vm.getHostName(), node.first());
        }
        if (!firstNodeUnreachable) {
            refreshStaleKubeConfigData(firstNodeKubeConfigExpiry);
        }
        return report;
    }

    /**
     * Checks the certificates of one control node in one SSH session: kubeadm's exit status, then the certificate
     * lines of root's kubeconfig and, on the first control node, of user.conf. An operator-supplied user.conf is
     * monitored, but never renewed by kubeadm. Root's kubeconfig is a copy of admin.conf, so it is renewable only when
     * admin.conf is (not in external CA mode).
     *
     * @return the node's certificates and the expiry of the kubeconfig CKS reads from it, from user.conf rather than
     *         admin.conf when the operator put one there; null if the node could not be checked
     */
    private Pair<List<CertificateExpiry>, Date> checkControlNodeCertificates(UserVm vm, int controlNodeIndex) {
        Pair<String, Integer> endpoint = getControlNodeSshEndpoint(vm, controlNodeIndex);
        try {
            String command = String.format("%s; rc=$?; echo '%s'; %s; echo '%s'; %s; exit $rc", KubernetesClusterCertificateUtil.CHECK_EXPIRATION_COMMAND,
                    CHECK_OUTPUT_SEPARATOR, KubernetesClusterCertificateUtil.ROOT_KUBECONFIG_CERTIFICATE_COMMAND,
                    USER_KUBECONFIG_SEPARATOR, KubernetesClusterCertificateUtil.USER_KUBECONFIG_CERTIFICATE_COMMAND);
            Pair<Boolean, String> result = runOnNode(endpoint.first(), endpoint.second(), command, 60000);
            String output = StringUtils.defaultString(result.second());
            String kubeadmOutput = StringUtils.substringBefore(output, CHECK_OUTPUT_SEPARATOR);
            List<CertificateExpiry> entries = KubernetesClusterCertificateUtil.parseCheckExpirationOutput(kubeadmOutput);
            if (!result.first() || entries.isEmpty()) {
                logger.warn("Unable to check the certificate expiry on control node {} of Kubernetes cluster {}: {}", vm, kubernetesCluster, kubeadmOutput);
                return null;
            }
            String kubeConfigOutput = StringUtils.substringAfter(output, CHECK_OUTPUT_SEPARATOR);
            String userKubeConfigOutput = StringUtils.substringAfter(kubeConfigOutput, USER_KUBECONFIG_SEPARATOR);
            boolean userKubeConfig = controlNodeIndex == 0 && userKubeConfigOutput.contains(KubernetesClusterCertificateUtil.USER_KUBECONFIG_PRESENT);
            Date userKubeConfigExpiry = null;
            if (userKubeConfig) {
                userKubeConfigExpiry = KubernetesClusterCertificateUtil.getKubeConfigClientCertificateExpiry(userKubeConfigOutput);
                if (userKubeConfigExpiry != null) {
                    entries.add(new CertificateExpiry(KubernetesClusterCertificateUtil.USER_KUBECONFIG_ENTRY_NAME, userKubeConfigExpiry, false, true));
                }
            }
            Date rootKubeConfigExpiry = KubernetesClusterCertificateUtil.getKubeConfigClientCertificateExpiry(
                    StringUtils.substringBefore(kubeConfigOutput, USER_KUBECONFIG_SEPARATOR));
            if (rootKubeConfigExpiry != null) {
                boolean adminConfExternallyManaged = entries.stream().anyMatch(entry -> "admin.conf".equals(entry.getName()) && entry.isExternallyManaged());
                entries.add(new CertificateExpiry(KubernetesClusterCertificateUtil.ROOT_KUBECONFIG_ENTRY_NAME, rootKubeConfigExpiry, false,
                        adminConfExternallyManaged));
            }
            Date adminExpiry = null;
            for (CertificateExpiry entry : entries) {
                if ("admin.conf".equals(entry.getName()) && !entry.isMissing()) {
                    adminExpiry = entry.getExpires();
                }
            }
            return new Pair<>(entries, userKubeConfig ? userKubeConfigExpiry : adminExpiry);
        } catch (Exception e) {
            logger.warn("Unable to check the certificate expiry on control node {} of Kubernetes cluster {}", vm, kubernetesCluster, e);
            return null;
        }
    }

    protected Date getStoredKubeConfigExpiry() {
        KubernetesClusterDetailsVO detail = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), KUBE_CONFIG_DATA_DETAIL);
        if (detail == null || StringUtils.isEmpty(detail.getValue())) {
            return null;
        }
        return KubernetesClusterCertificateUtil.getKubeConfigClientCertificateExpiry(new String(Base64.decodeBase64(detail.getValue()),
                com.cloud.utils.StringUtils.getPreferredCharset()));
    }

    protected void refreshStaleKubeConfigData(Date clusterKubeConfigExpiry) {
        if (clusterKubeConfigExpiry == null) {
            return;
        }
        Date storedExpiry = getStoredKubeConfigExpiry();
        if (storedExpiry == null || !storedExpiry.before(clusterKubeConfigExpiry)) {
            return;
        }
        logger.info("The stored kubeconfig of Kubernetes cluster {} expires on {}, before the kubeconfig on the cluster ({}), refreshing it",
                kubernetesCluster, storedExpiry, clusterKubeConfigExpiry);
        if (!refreshKubeConfigData(System.currentTimeMillis() + KUBE_CONFIG_REFRESH_TIMEOUT_MS)) {
            logger.warn("Unable to refresh the stored kubeconfig of Kubernetes cluster {}", kubernetesCluster);
        }
    }

    /////////////////////////////////////////////////////
    //////////////// Rotation ///////////////////////////
    /////////////////////////////////////////////////////

    /**
     * Renews the control plane certificates, one control node at a time, then refreshes the stored kubeconfig.
     * The cluster must be Running, or Alert to retry a failed rotation; it is RotatingCertificates meanwhile, which keeps every other cluster operation out.
     * On failure the cluster moves to Alert, an alert is raised and a CloudRuntimeException is thrown.
     * The rotation is marked active before the transition, so the scanner never takes it for an interrupted rotation.
     * The transition only succeeds from Running or Alert, so it also keeps out any other operation already in progress.
     */
    public boolean rotateCertificates() throws CloudRuntimeException {
        init();
        KubernetesSupportedVersion version = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (!isCertificateManagementSupported(version)) {
            throw new CloudRuntimeException(String.format("Certificate rotation of Kubernetes cluster %s needs Kubernetes %s or later",
                    kubernetesCluster.getName(), KubernetesClusterCertificateUtil.MIN_KUBERNETES_VERSION_CERTIFICATES_SUPPORT));
        }
        if (!ACTIVE_ROTATIONS.add(kubernetesCluster.getId())) {
            throw new CloudRuntimeException(String.format("The certificates of Kubernetes cluster %s are already being rotated", kubernetesCluster.getName()));
        }
        try {
            KubernetesCluster before = kubernetesClusterDao.findById(kubernetesCluster.getId());
            startedFromAlert = before != null && KubernetesCluster.State.Alert.equals(before.getState());
            if (!stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.CertificateRotationRequested)) {
                KubernetesCluster current = kubernetesClusterDao.findById(kubernetesCluster.getId());
                throw new CloudRuntimeException(String.format("Unable to rotate the certificates of Kubernetes cluster %s, it is in state %s and must be Running or Alert",
                        kubernetesCluster.getName(), current == null ? null : current.getState()));
            }
            return doRotateCertificates();
        } finally {
            ACTIVE_ROTATIONS.remove(kubernetesCluster.getId());
        }
    }

    /**
     * With expired certificates, stacked etcd on a renewed node can't get quorum until the others are renewed too, so
     * in that case the certificates are renewed on every control node before waiting for the cluster. That is only
     * done then, as it restarts every control node at once.
     */
    private boolean doRotateCertificates() {
        rotationStartedAt = String.valueOf(System.currentTimeMillis());
        kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), ROTATION_STARTED_DETAIL, rotationStartedAt, false);
        kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), ROTATION_OWNER_DETAIL, String.valueOf(ManagementServerNode.getManagementServerId()), false);
        logger.info("Rotating the control plane certificates of Kubernetes cluster {}", kubernetesCluster);
        rotationTimeoutTime = System.currentTimeMillis() + KubernetesClusterService.KubernetesClusterCertificateRotationTimeout.value() * 1000;
        try {
            resolveClusterEndpoints();
            List<UserVm> controlVms = getControlNodeVMs();
            if (CollectionUtils.isEmpty(controlVms)) {
                failRotation(String.format("Unable to find the control nodes of Kubernetes cluster %s", kubernetesCluster.getName()), null);
            }
            rotationScriptFile = retrieveScriptFile(ROTATION_SCRIPT_FILENAME);
            rescueMode = areCertificatesExpired(controlVms);
            if (rescueMode) {
                logger.warn("Certificates of Kubernetes cluster {} have expired, renewing the certificates on every control node before waiting for it",
                        kubernetesCluster);
            }
            renewCertificatesOnControlNodes(controlVms);
            if (rescueMode) {
                waitForRenewedControlNodesReady(controlVms);
            }
            refreshKubeConfigDataAfterRotation();
        } catch (RotationFailedException e) {
            throw e;
        } catch (Exception e) {
            failRotation(String.format("Failed to rotate the certificates of Kubernetes cluster %s: %s", kubernetesCluster.getName(), e.getMessage()), e);
        } finally {
            if (rotationScriptFile != null) {
                rotationScriptFile.delete();
            }
        }
        completeRotation();
        logger.info("Rotated the control plane certificates of Kubernetes cluster {}", kubernetesCluster);
        return true;
    }

    private void renewCertificatesOnControlNodes(List<UserVm> controlVms) {
        for (int i = 0; i < controlVms.size(); i++) {
            UserVm vm = controlVms.get(i);
            if (System.currentTimeMillis() > rotationTimeoutTime) {
                failRotation(String.format("Certificate rotation of Kubernetes cluster %s timed out before control node %s",
                        kubernetesCluster.getName(), vm.getHostName()), null);
            }
            if (!renewCertificatesOnControlNode(vm, i)) {
                failRotation(String.format("Failed to renew the certificates on control node %s of Kubernetes cluster %s, " +
                                "the remaining control nodes were left untouched", vm.getHostName(), kubernetesCluster.getName()), null);
            }
            if (!rescueMode && !waitForControlNodeReady(vm)) {
                failRotation(String.format("Control node %s of Kubernetes cluster %s did not become ready after its certificates were renewed, " +
                                "the remaining control nodes were left untouched", vm.getHostName(), kubernetesCluster.getName()), null);
            }
            logger.info("Renewed the certificates on control node {} of Kubernetes cluster {}", vm, kubernetesCluster);
        }
    }

    private void waitForRenewedControlNodesReady(List<UserVm> controlVms) {
        for (UserVm vm : controlVms) {
            if (!waitForControlNodeReady(vm)) {
                failRotation(String.format("Renewed the certificates on every control node of Kubernetes cluster %s, but control node %s did not become ready",
                        kubernetesCluster.getName(), vm.getHostName()), null);
            }
        }
    }

    /**
     * Refreshes the stored kubeconfig with a timeout of its own: the certificates are renewed by now, even if that used
     * up the rotation timeout. A failure only raises an alert.
     */
    private void refreshKubeConfigDataAfterRotation() {
        if (!refreshKubeConfigData(System.currentTimeMillis() + KUBE_CONFIG_REFRESH_TIMEOUT_MS)) {
            logger.warn("Renewed the certificates of Kubernetes cluster {} but failed to refresh its stored kubeconfig", kubernetesCluster);
            sendAlert(String.format("Unable to refresh the kubeconfig of Kubernetes cluster %s after certificate rotation", kubernetesCluster.getName()),
                    String.format("The control plane certificates of Kubernetes cluster %s were renewed, but its stored kubeconfig could not be refreshed. " +
                            "The previous kubeconfig remains valid until its old certificate expires; the next certificate check retries the refresh.",
                            kubernetesCluster.getName()));
        }
    }

    /**
     * Ends the rotation if the cluster is still in it. The transition comes first, so the certificate scanner never
     * sees RotatingCertificates without its details. A cluster rotated from Alert goes back there: whatever else put it
     * in Alert hasn't been checked, and the status scanner moves it to Running once its nodes are ready. A cluster that
     * was taken out of this rotation meanwhile, for example as an interrupted rotation that may have been retried
     * since, keeps its state and details.
     */
    private void completeRotation() {
        if (!isStillOwnRotation()) {
            logger.warn("Renewed the certificates of Kubernetes cluster {}, but the cluster was taken out of this rotation meanwhile; leaving its state",
                    kubernetesCluster);
            return;
        }
        stateTransitTo(kubernetesCluster.getId(), startedFromAlert ? KubernetesCluster.Event.OperationFailed : KubernetesCluster.Event.OperationSucceeded);
        clearRotationDetails();
        kubernetesClusterDetailsDao.removeDetail(kubernetesCluster.getId(), ROTATION_FAILED_DETAIL);
        kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), ROTATION_SUCCEEDED_DETAIL, String.valueOf(System.currentTimeMillis()), false);
        if (automatic) {
            recordEvent(KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_CERTIFICATES_ROTATE, EventVO.LEVEL_INFO,
                    String.format("Automatically renewed the control plane certificates of Kubernetes cluster %s. Kubeconfigs downloaded " +
                            "before keep working only until their old certificate expires; download it again", kubernetesCluster.getName()));
        }
    }

    protected boolean renewCertificatesOnControlNode(UserVm vm, int controlNodeIndex) {
        Pair<String, Integer> endpoint = getControlNodeSshEndpoint(vm, controlNodeIndex);
        long remainingSeconds = Math.max(60, (rotationTimeoutTime - System.currentTimeMillis()) / 1000);
        try {
            SshHelper.scpTo(endpoint.first(), endpoint.second(), getControlNodeLoginUser(), sshKeyFile, null,
                    "~/", rotationScriptFile.getAbsolutePath(), "0755");
            String script = rotationScriptFile.getName();
            String command = String.format("sudo ./%s %d%s; rc=$?; rm -f ./%s; exit $rc", script, remainingSeconds, rescueMode ? " rescue" : "", script);
            int timeoutMs = (int) Math.min(Integer.MAX_VALUE, (remainingSeconds + 60) * 1000L);
            Pair<Boolean, String> result = runOnNode(endpoint.first(), endpoint.second(), command, timeoutMs);
            if (!result.first()) {
                logger.error("Certificate renewal failed on control node {} of Kubernetes cluster {}: {}", vm, kubernetesCluster, result.second());
            }
            return result.first();
        } catch (Exception e) {
            logger.error("Certificate renewal failed on control node {} of Kubernetes cluster {}", vm, kubernetesCluster, e);
            return false;
        }
    }

    /**
     * Whether a renewable leaf certificate on any control node has expired, per kubeadm. Every node counts: after an
     * interrupted rescue the first nodes are renewed while the others still hold etcd hostage. Nodes that can't be
     * checked are left out. Only what the control plane itself runs on counts: an expired admin.conf or
     * super-admin.conf breaks no node.
     */
    protected boolean areCertificatesExpired(List<UserVm> controlVms) {
        CertificateExpiryReport report = new CertificateExpiryReport();
        for (int i = 0; i < controlVms.size(); i++) {
            UserVm vm = controlVms.get(i);
            Pair<String, Integer> endpoint = getControlNodeSshEndpoint(vm, i);
            try {
                Pair<Boolean, String> result = runOnNode(endpoint.first(), endpoint.second(), KubernetesClusterCertificateUtil.CHECK_EXPIRATION_COMMAND, 60000);
                report.add(vm.getHostName(), KubernetesClusterCertificateUtil.parseCheckExpirationOutput(StringUtils.defaultString(result.second())));
            } catch (Exception e) {
                logger.warn("Unable to check whether the certificates on control node {} of Kubernetes cluster {} have expired", vm, kubernetesCluster, e);
            }
        }
        Date now = new Date();
        return report.getEntries().stream().anyMatch(entry -> !entry.isAuthority() && !entry.isMissing() && !entry.isExternallyManaged()
                && !CLIENT_ONLY_KUBECONFIGS.contains(StringUtils.substringBefore(entry.getName(), " on ")) && entry.getExpires().before(now));
    }

    /** Whether the cluster is still in the rotation this worker started, not moved on by recovery or a later rotation */
    protected boolean isStillOwnRotation() {
        KubernetesCluster current = kubernetesClusterDao.findById(kubernetesCluster.getId());
        KubernetesClusterDetailsVO started = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), ROTATION_STARTED_DETAIL);
        return current != null && KubernetesCluster.State.RotatingCertificates.equals(current.getState())
                && started != null && StringUtils.equals(rotationStartedAt, started.getValue());
    }

    /**
     * The rotation script already waited for this node's API server, controller manager and scheduler; this checks
     * the cluster API endpoint answers and the node reports Ready.
     */
    protected boolean waitForControlNodeReady(UserVm vm) {
        if (!KubernetesClusterUtil.isKubernetesClusterServerRunning(kubernetesCluster, apiPublicIpAddress, CLUSTER_API_PORT,
                rotationTimeoutTime, NODE_READY_POLL_INTERVAL_MS)) {
            return false;
        }
        String hostName = StringUtils.lowerCase(vm.getHostName());
        return KubernetesClusterUtil.isKubernetesClusterNodeReady(kubernetesCluster, publicIpAddress, sshPort, getControlNodeLoginUser(),
                sshKeyFile, hostName, rotationTimeoutTime, NODE_READY_POLL_INTERVAL_MS);
    }

    /**
     * Fails the rotation, if the cluster is still in it, and throws. Only an automatic rotation records an event, as
     * the API records the failure of its own async job event.
     */
    private void failRotation(String message, Exception e) {
        logMessage(Level.ERROR, message, e);
        if (isStillOwnRotation()) {
            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.OperationFailed);
            clearRotationDetails();
            kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), ROTATION_FAILED_DETAIL, String.valueOf(System.currentTimeMillis()), false);
            sendAlert(String.format("Certificate rotation failed for Kubernetes cluster %s", kubernetesCluster.getName()), message);
            if (automatic) {
                recordEvent(KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_CERTIFICATES_ROTATE, EventVO.LEVEL_ERROR, message);
            }
        }
        throw new RotationFailedException(message, e);
    }

    private void clearRotationDetails() {
        kubernetesClusterDetailsDao.removeDetail(kubernetesCluster.getId(), ROTATION_STARTED_DETAIL);
        kubernetesClusterDetailsDao.removeDetail(kubernetesCluster.getId(), ROTATION_OWNER_DETAIL);
        kubernetesClusterDetailsDao.removeDetail(kubernetesCluster.getId(), ROTATION_SEEN_DETAIL);
    }

    public void sendAlert(String subject, String body) {
        try {
            alertManager.sendAlert(AlertService.AlertType.ALERT_TYPE_KUBERNETES_CLUSTER_CERTIFICATE, kubernetesCluster.getZoneId(), null, subject, body);
        } catch (Exception e) {
            logger.warn("Unable to send the alert \"{}\" for Kubernetes cluster {}", subject, kubernetesCluster, e);
        }
    }

    public void recordEvent(String eventType, String level, String description) {
        try {
            ActionEventUtils.onCompletedActionEvent(User.UID_SYSTEM, kubernetesCluster.getAccountId(), level,
                    eventType, true, description,
                    kubernetesCluster.getId(), ApiCommandResourceType.KubernetesCluster.toString(), 0);
        } catch (Exception e) {
            logger.warn("Unable to record the event \"{}\" for Kubernetes cluster {}", description, kubernetesCluster, e);
        }
    }

    private static class RotationFailedException extends CloudRuntimeException {
        RotationFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
