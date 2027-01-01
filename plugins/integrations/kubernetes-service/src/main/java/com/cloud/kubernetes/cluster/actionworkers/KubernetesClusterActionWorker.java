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

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BinaryOperator;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

import javax.inject.Inject;

import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.KubernetesClusterService;
import com.cloud.network.dao.NetworkVO;
import com.cloud.offering.ServiceOffering;
import com.cloud.exception.ManagementServerException;
import com.cloud.exception.NetworkRuleConflictException;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterUtil;
import com.cloud.network.firewall.FirewallService;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.RulesService;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.user.SSHKeyPairVO;
import com.cloud.user.dao.UserDataDao;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.db.TransactionCallbackWithException;
import com.cloud.utils.net.Ip;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.Nic;
import com.cloud.vm.NicVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.UserVmManager;
import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.command.user.firewall.CreateFirewallRuleCmd;
import org.apache.cloudstack.ca.CAManager;
import org.apache.cloudstack.config.ApiServiceConfiguration;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.resourcedetail.dao.FirewallRuleDetailsDao;
import org.apache.cloudstack.userdata.UserDataManager;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;

import com.cloud.dc.DataCenterVO;
import com.cloud.dc.Vlan.VlanType;
import com.cloud.dc.VlanVO;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.VlanDao;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterDetailsVO;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.kubernetes.cluster.KubernetesClusterVO;
import com.cloud.kubernetes.cluster.KubernetesClusterVmMapVO;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.IpAddressManager;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.NetworkService;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.vpc.VpcService;
import com.cloud.projects.ProjectService;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.Storage;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.LaunchPermissionDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.template.TemplateApiService;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.SSHKeyPairDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.utils.ssh.SshHelper;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.UserVmService;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.CONTROL;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.ETCD;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;


public class KubernetesClusterActionWorker {

    public static final String CLUSTER_NODE_VM_USER = "cloud";
    public static final int CLUSTER_API_PORT = 6443;
    public static final int DEFAULT_SSH_PORT = 22;
    public static final int CLUSTER_NODES_DEFAULT_START_SSH_PORT = 2222;
    public static final int ETCD_NODE_CLIENT_REQUEST_PORT = 2379;
    public static final int ETCD_NODE_PEER_COMM_PORT = 2380;
    public static final int CLUSTER_NODES_DEFAULT_SSH_PORT_SG = DEFAULT_SSH_PORT;
    /** How long to wait before retrying a failed drain of a node, in milliseconds. */
    protected static final long DRAIN_RETRY_WAIT = 30000;
    /** How much of the output of a failed drain to put in the error, in characters. */
    protected static final int MAX_DRAIN_OUTPUT_IN_ERROR = 2000;
    /** How much longer than kubectl drain's own timeout the SSH call waits, in seconds. */
    protected static final long DRAIN_SSH_MARGIN = 60;

    public static final String CKS_CLUSTER_SECURITY_GROUP_NAME = "CKSSecurityGroup";
    public static final String CKS_SECURITY_GROUP_DESCRIPTION = "Security group for CKS nodes";
    public static final String CKS_CONFIG_PATH = "/usr/share/cloudstack-management/cks";
    /**
     * Only clusters created with the cloud controller manager wired up get the kubelet flag, so nodes
     * added to older clusters are not left tainted waiting for a CCM that may never initialise them.
     */
    public static final String EXTERNAL_CLOUD_PROVIDER_DETAIL = "externalCloudProvider";
    protected static final String KUBELET_CLOUD_PROVIDER_ARG_KEY = "{{ k8s.kubelet.cloud.provider.arg }}";
    /**
     * Kubelets 1.29+ leave a node without an InternalIP until the CCM sets one unless --node-ip is given.
     */
    protected static final String KUBELET_CLOUD_PROVIDER_ARGS = " --cloud-provider=external$(ip -4 route get 1.1.1.1 | awk '{for (i = 1; i < NF; i++) if ($i == \"src\") print \" --node-ip=\" $(i + 1)}')";

    protected Logger logger = LogManager.getLogger(getClass());

    protected final static List<KubernetesClusterNodeType> CLUSTER_NODES_TYPES_LIST = Arrays.asList(WORKER, CONTROL, ETCD);

    protected StateMachine2<KubernetesCluster.State, KubernetesCluster.Event, KubernetesCluster> _stateMachine = KubernetesCluster.State.getStateMachine();
    /** Whether this worker has started its operation with {@link #transitToOperationState}. */
    private boolean operationStarted = false;
    /**
     * The state the operation moved the cluster to and has not moved it out of yet. The operation holds it until
     * another operation moves the cluster on; null once another operation has.
     */
    private KubernetesCluster.State ownedState;

    @Inject
    protected CAManager caManager;
    @Inject
    protected ConfigurationDao configurationDao;
    @Inject
    protected DataCenterDao dataCenterDao;
    @Inject
    protected AccountDao accountDao;
    @Inject
    protected IpAddressManager ipAddressManager;
    @Inject
    protected IPAddressDao ipAddressDao;
    @Inject
    protected NetworkOrchestrationService networkMgr;
    @Inject
    protected NetworkDao networkDao;
    @Inject
    protected NetworkModel networkModel;
    @Inject
    protected NetworkService networkService;
    @Inject
    protected ServiceOfferingDao serviceOfferingDao;
    @Inject
    protected SSHKeyPairDao sshKeyPairDao;
    @Inject
    protected VMTemplateDao templateDao;
    @Inject
    protected TemplateApiService templateService;
    @Inject
    protected UserVmDao userVmDao;
    @Inject
    protected VMInstanceDetailsDao vmInstanceDetailsDao;
    @Inject
    protected UserVmService userVmService;
    @Inject
    protected UserDataManager userDataManager;
    @Inject
    protected UserDataDao userDataDao;
    @Inject
    protected UserVmManager userVmManager;
    @Inject
    protected VlanDao vlanDao;
    @Inject
    protected LaunchPermissionDao launchPermissionDao;
    @Inject
    public ProjectService projectService;
    @Inject
    public VpcService vpcService;
    @Inject
    public PortForwardingRulesDao portForwardingRulesDao;
    @Inject
    protected RulesService rulesService;
    @Inject
    protected FirewallService firewallService;
    @Inject
    private NicDao nicDao;
    @Inject
    protected AffinityGroupDao affinityGroupDao;
    @Inject
    protected FirewallRuleDetailsDao firewallRuleDetailsDao;

    protected KubernetesClusterDao kubernetesClusterDao;
    protected KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    protected KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    protected KubernetesSupportedVersionDao kubernetesSupportedVersionDao;

    protected KubernetesCluster kubernetesCluster;
    protected Account owner;
    protected VirtualMachineTemplate clusterTemplate;
    protected VirtualMachineTemplate controlNodeTemplate;
    protected VirtualMachineTemplate workerNodeTemplate;
    protected VirtualMachineTemplate etcdTemplate;
    protected File sshKeyFile;
    protected String publicIpAddress;
    /** For Netris VPC-tier clusters the Kubernetes API is exposed via the L4 LB rule on the LB IP.
     *  For all other clusters: same value as {@link #publicIpAddress}. */
    protected String apiPublicIpAddress;
    protected int sshPort;
    protected String joinToken;
    protected String joinCaCertHash;
    protected String joinEndpointIp;

    /**
     * Returns the public IP that Kubernetes nodes should use as the API server cluster endpoint.
     * For Netris VPC-tier clusters this is the LB IP (stored under {@code PUBLIC_IP_ID}); for all
     * other clusters it falls back to {@link #publicIpAddress}.
     * {@link #publicIpAddress} must be set before calling this method.
     */
    protected String resolveApiPublicIpAddress(Network network) {
        if (network != null && network.getVpcId() != null && manager.isNetrisNetwork(network)) {
            IpAddress lbIp = getVpcTierKubernetesPublicIp(network);
            if (lbIp != null) {
                return lbIp.getAddress().addr();
            }
        }
        return publicIpAddress;
    }


    protected final String deploySecretsScriptFilename = "deploy-cloudstack-secret";
    protected final String deployProviderScriptFilename = "deploy-provider";
    protected final String deployCsiDriverScriptFilename = "deploy-csi-driver";
    protected final String deletePvScriptFilename = "delete-pv-reclaimpolicy-delete";
    protected final String autoscaleScriptFilename = "autoscale-kube-cluster";
    protected final String validateNodeScript = "validate-cks-node";
    protected final String removeNodeFromClusterScript = "remove-node-from-cluster";
    protected final String scriptPath = "/opt/bin/";
    protected File deploySecretsScriptFile;
    protected File deployProviderScriptFile;
    protected File deployCsiDriverScriptFile;
    protected File autoscaleScriptFile;
    protected File deletePvScriptFile;
    protected KubernetesClusterManagerImpl manager;
    protected String[] keys;

    protected KubernetesClusterActionWorker(final KubernetesCluster kubernetesCluster, final KubernetesClusterManagerImpl clusterManager) {
        this.kubernetesCluster = kubernetesCluster;
        this.kubernetesClusterDao = clusterManager.kubernetesClusterDao;
        this.kubernetesClusterDetailsDao = clusterManager.kubernetesClusterDetailsDao;
        this.kubernetesClusterVmMapDao = clusterManager.kubernetesClusterVmMapDao;
        this.kubernetesSupportedVersionDao = clusterManager.kubernetesSupportedVersionDao;
        this.manager = clusterManager;
    }

    protected void init() {
        this.owner = accountDao.findById(kubernetesCluster.getAccountId());
        long zoneId = this.kubernetesCluster.getZoneId();
        long templateId = this.kubernetesCluster.getTemplateId();
        DataCenterVO dataCenterVO = dataCenterDao.findById(zoneId);
        VMTemplateVO template = templateDao.findById(templateId);
        Hypervisor.HypervisorType type = template.getHypervisorType();
        KubernetesSupportedVersionVO kubernetesSupportedVersion = kubernetesSupportedVersionDao.findById(this.kubernetesCluster.getKubernetesVersionId());
        this.clusterTemplate = manager.getKubernetesServiceTemplate(dataCenterVO, type, null, KubernetesClusterNodeType.DEFAULT, kubernetesSupportedVersion);
        this.controlNodeTemplate = getNodeTypeTemplate(this.kubernetesCluster.getControlNodeTemplateId());
        this.workerNodeTemplate = getNodeTypeTemplate(this.kubernetesCluster.getWorkerNodeTemplateId());
        this.etcdTemplate = getNodeTypeTemplate(this.kubernetesCluster.getEtcdNodeTemplateId());
        this.sshKeyFile = getManagementServerSshPublicKeyFile();
    }

    /**
     * A cluster created before 4.21 has no template set for its node types. Its nodes are deployed from the default
     * template, as they were before.
     */
    protected VirtualMachineTemplate getNodeTypeTemplate(Long nodeTypeTemplateId) {
        return nodeTypeTemplateId != null ? templateDao.findById(nodeTypeTemplateId) : clusterTemplate;
    }

    protected String readResourceFile(String resource) throws IOException {
        return IOUtils.toString(Objects.requireNonNull(Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)), com.cloud.utils.StringUtils.getPreferredCharset());
    }

    protected String readK8sConfigFile(String resource) throws IOException {
        Path path = Paths.get(String.format("%s%s", CKS_CONFIG_PATH, resource));
        return Files.readString(path);
    }

    protected String getKubernetesNodeName(UserVm vm) {
        if (vm == null || StringUtils.isBlank(vm.getHostName())) {
            return null;
        }
        return vm.getHostName().toLowerCase(Locale.ROOT);
    }

    protected String getControlNodeLoginUser() {
        List<KubernetesClusterVmMapVO> vmMapVOList = getKubernetesClusterVMMaps();
        if (!vmMapVOList.isEmpty()) {
            long vmId = vmMapVOList.get(0).getVmId();
            UserVmVO userVM = userVmDao.findById(vmId);
            if (userVM == null) {
                throw new CloudRuntimeException("Failed to find login user, Unable to log in to node to fetch details");
            }
            VMInstanceDetailVO vmDetail = vmInstanceDetailsDao.findDetail(vmId, VmDetailConstants.CKS_CONTROL_NODE_LOGIN_USER);
            if (vmDetail != null && !org.apache.commons.lang3.StringUtils.isEmpty(vmDetail.getValue())) {
                return vmDetail.getValue();
            } else {
                return CLUSTER_NODE_VM_USER;
            }
        } else {
            return CLUSTER_NODE_VM_USER;
        }
    }

    protected void logMessage(final Level logLevel, final String message, final Exception e) {
        if (logLevel == Level.INFO) {
            if (logger.isInfoEnabled()) {
                if (e != null) {
                    logger.info(message, e);
                } else {
                    logger.info(message);
                }
            }
        } else if (logLevel == Level.DEBUG) {
            if (logger.isDebugEnabled()) {
                if (e != null) {
                    logger.debug(message, e);
                } else {
                    logger.debug(message);
                }
            }
        } else if (logLevel == Level.WARN) {
            if (e != null) {
                logger.warn(message, e);
            } else {
                logger.warn(message);
            }
        } else {
            if (e != null) {
                logger.error(message, e);
            } else {
                logger.error(message);
            }
        }
    }

    /**
     * Logs the message, detaches the binaries ISO, moves the cluster on with the event and throws. The ISO is
     * detached before the state changes: once the cluster is in Alert, a retry of the upgrade may attach it again.
     */
    protected void logTransitStateDetachIsoAndThrow(final Level logLevel, final String message, final KubernetesCluster kubernetesCluster,
                                                    final List<UserVm> clusterVMs, final KubernetesCluster.Event event, final Exception e) throws CloudRuntimeException {
        logMessage(logLevel, message, e);
        detachIsoKubernetesVMs(clusterVMs);
        stateTransitTo(kubernetesCluster.getId(), event);
        if (e == null) {
            throw new CloudRuntimeException(message);
        }
        throw new CloudRuntimeException(message, e);
    }

    protected void deleteTemplateLaunchPermission() {
        if (isDefaultTemplateUsed() && owner != null) {
            logger.info("Revoking launch permission for systemVM Template");
            launchPermissionDao.removePermissions(clusterTemplate.getId(), Collections.singletonList(owner.getId()));
        }
    }

    protected void logTransitStateAndThrow(final Level logLevel, final String message, final Long kubernetesClusterId, final KubernetesCluster.Event event, final Exception e) throws CloudRuntimeException {
        logMessage(logLevel, message, e);
        if (kubernetesClusterId != null && event != null) {
            stateTransitTo(kubernetesClusterId, event);
        }
        deleteTemplateLaunchPermission();
        if (e == null) {
            throw new CloudRuntimeException(message);
        }
        if (e instanceof InvalidParameterValueException && StringUtils.isNotBlank(e.getMessage()) && !message.contains(e.getMessage())) {
            throw new CloudRuntimeException(String.format("%s: %s", message, e.getMessage()), e);
        }
        throw new CloudRuntimeException(message, e);
    }

    protected void logTransitStateAndThrow(final Level logLevel, final String message, final Long kubernetesClusterId, final KubernetesCluster.Event event) throws CloudRuntimeException {
        logTransitStateAndThrow(logLevel, message, kubernetesClusterId, event, null);
    }

    protected void logAndThrow(final Level logLevel, final String message) throws CloudRuntimeException {
        logTransitStateAndThrow(logLevel, message, null, null, null);
    }

    protected void logAndThrow(final Level logLevel, final String message, final Exception ex) throws CloudRuntimeException {
        logTransitStateAndThrow(logLevel, message, null, null, ex);
    }

    protected String getAutoscalerEnableCommand(Long minSize, Long maxSize) {
        return String.format("sudo /opt/bin/autoscale-kube-cluster -i %s -e -M %d -m %d",
                kubernetesCluster.getUuid(), maxSize, minSize);
    }

    protected void validateNodeUserDataLength(final String base64UserData, final KubernetesClusterNodeType nodeType) {
        int maxLength = UserDataManager.VM_USERDATA_MAX_LENGTH.value();
        if (base64UserData.length() > maxLength) {
            throw new InvalidParameterValueException(String.format("User data for %s node of Kubernetes cluster %s is %d bytes after base64 encoding, over %s (%d). Raise %s.",
                    nodeType.name().toLowerCase(), kubernetesCluster.getName(), base64UserData.length(), UserDataManager.VM_USERDATA_MAX_LENGTH_STRING, maxLength,
                    UserDataManager.VM_USERDATA_MAX_LENGTH_STRING));
        }
    }

    /**
     * Base64 user data of a node, with the literal content of its write_files entries encoded as gz+b64 where that is
     * shorter. The node scripts shrink to about a third, which keeps the node user data under
     * vm.userdata.max.length; certificates and keys barely compress.
     */
    protected static String encodeNodeUserData(final String cloudConfig) {
        return Base64.encodeBase64String(compressWriteFilesContent(cloudConfig).getBytes(com.cloud.utils.StringUtils.getPreferredCharset()));
    }

    /**
     * Replaces each "content: |" block of an entry in the top-level write_files list with "encoding: gz+b64" and the
     * block's value, gzipped and base64 encoded, when that is shorter. A block that holds a jinja delimiter is left
     * for cloud-init to render, and an entry that already sets its encoding is left as it is. Nothing outside
     * write_files changes, nor any other block scalar, such as a script in runcmd that writes YAML itself.
     */
    static String compressWriteFilesContent(final String cloudConfig) {
        List<String> lines = Arrays.asList(cloudConfig.split("\n", -1));
        List<String> result = new ArrayList<>(lines.size());
        boolean inWriteFiles = false;
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            int keyIndent = indentOf(line);
            String text = line.substring(keyIndent);
            if (keyIndent == 0 && !text.isEmpty() && !text.startsWith("-") && !text.startsWith("#") && !text.startsWith("{")) {
                inWriteFiles = text.equals("write_files:");
            }
            int end = i + 1;
            while (end < lines.size() && (lines.get(end).isBlank() || indentOf(lines.get(end)) > keyIndent)) {
                end++;
            }
            if (!inWriteFiles || !text.equals("content: |")) {
                List<String> kept = isBlockScalarKey(text) ? lines.subList(i, end) : lines.subList(i, i + 1);
                result.addAll(kept);
                i += kept.size();
                continue;
            }
            String content = getLiteralBlockValue(lines.subList(i + 1, end));
            String key = line.substring(0, keyIndent);
            String encoded = content == null || hasEncodingKey(lines, i, end, keyIndent) ? null : gzipBase64(content);
            String compressed = encoded == null ? null : key + "encoding: gz+b64\n" + key + "content: " + encoded;
            if (compressed != null && compressed.length() < String.join("\n", lines.subList(i, end)).length()) {
                result.add(compressed);
            } else {
                result.addAll(lines.subList(i, end));
            }
            i = end;
        }
        return String.join("\n", result);
    }

    /**
     * Whether the line, without its indent, is a key whose value is a block scalar. Such a block is kept whole, so
     * that a line in it is never taken for a key.
     */
    private static boolean isBlockScalarKey(final String text) {
        return text.matches("(- )?[^\\s:#]+:\\s+[|>].*");
    }

    private static int indentOf(final String line) {
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') {
            indent++;
        }
        return indent;
    }

    /**
     * The value of a literal block scalar with clip chomping, or null if it is empty or holds a jinja delimiter. A
     * block with carriage returns, which YAML would normalize, or with whitespace-only lines that carry content is
     * also null, so it is left to cloud-init.
     */
    private static String getLiteralBlockValue(final List<String> block) {
        int last = block.size() - 1;
        while (last >= 0 && block.get(last).isBlank()) {
            last--;
        }
        if (last < 0) {
            return null;
        }
        int indent = indentOf(block.stream().filter(l -> !l.isBlank()).findFirst().orElse(""));
        if (block.stream().anyMatch(l -> l.indexOf('\r') >= 0 || (l.isBlank() && l.length() > indent))) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        for (String l : block.subList(0, last + 1)) {
            if (!l.isBlank() && indentOf(l) < indent) {
                return null;
            }
            value.append(l.length() > indent ? l.substring(indent) : "").append('\n');
        }
        String content = value.toString();
        return content.contains("{{") || content.contains("{%") || content.contains("{#") ? null : content;
    }

    /**
     * Whether the write_files entry around the content key at line contentLine already has an encoding key, either
     * among the entry's other keys or as its first key, on its "- " line.
     */
    private static boolean hasEncodingKey(final List<String> lines, final int contentLine, final int blockEnd, final int keyIndent) {
        int j = contentLine - 1;
        for (; j >= 0 && (lines.get(j).isBlank() || indentOf(lines.get(j)) >= keyIndent); j--) {
            if (lines.get(j).startsWith("encoding:", keyIndent)) {
                return true;
            }
        }
        if (j >= 0 && keyIndent >= 2 && lines.get(j).startsWith("- encoding:", keyIndent - 2)) {
            return true;
        }
        for (j = blockEnd; j < lines.size() && (lines.get(j).isBlank() || indentOf(lines.get(j)) >= keyIndent); j++) {
            if (lines.get(j).startsWith("encoding:", keyIndent)) {
                return true;
            }
        }
        return false;
    }

    private static String gzipBase64(final String content) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new CloudRuntimeException("Failed to compress the node user data", e);
        }
        return Base64.encodeBase64String(bytes.toByteArray());
    }

    protected File getManagementServerSshPublicKeyFile() {
        boolean devel = Boolean.parseBoolean(configurationDao.getValue("developer"));
        String keyFile = String.format("%s/.ssh/id_rsa", System.getProperty("user.home"));
        if (devel) {
            keyFile += ".cloud";
        }
        return new File(keyFile);
    }

    protected KubernetesClusterVmMapVO addKubernetesClusterVm(final long kubernetesClusterId, final long vmId,
                                                              boolean isControlNode, boolean isExternalNode,
                                                              boolean isEtcdNode,  boolean markForManualUpgrade) {
        KubernetesSupportedVersion kubernetesVersion = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        return Transaction.execute(new TransactionCallback<KubernetesClusterVmMapVO>() {
            @Override
            public KubernetesClusterVmMapVO doInTransaction(TransactionStatus status) {
                KubernetesClusterVmMapVO newClusterVmMap = new KubernetesClusterVmMapVO(kubernetesClusterId, vmId, isControlNode);
                newClusterVmMap.setExternalNode(isExternalNode);
                newClusterVmMap.setManualUpgrade(markForManualUpgrade);
                newClusterVmMap.setEtcdNode(isEtcdNode);
                if (!isEtcdNode) {
                    newClusterVmMap.setNodeVersion(kubernetesVersion.getSemanticVersion());
                }
                kubernetesClusterVmMapDao.persist(newClusterVmMap);
                return newClusterVmMap;
            }
        });
    }

    private UserVm fetchControlVmIfMissing(final UserVm controlVm) {
        if (controlVm != null) {
            return controlVm;
        }
        List<KubernetesClusterVmMapVO> clusterVMs = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
        if (CollectionUtils.isEmpty(clusterVMs)) {
            logger.warn(String.format("Unable to retrieve VMs for Kubernetes cluster : %s", kubernetesCluster.getName()));
            return null;
        }
        for (Long vmId : getControlVmIds(clusterVMs)) {
            UserVm vm = userVmDao.findById(vmId);
            if (vm != null) {
                return vm;
            }
        }
        logger.warn(String.format("Unable to find a control node VM for Kubernetes cluster : %s", kubernetesCluster.getName()));
        return null;
    }

    /**
     * Returns the ids of the cluster's control VMs, lowest first: the VMs flagged as control nodes.
     * <p>
     * When no VM is flagged, returns the lowest id among the VMs CKS created that are not etcd nodes. This covers
     * clusters created before the control node flag existed, and ExternalManaged clusters whose VMs were added
     * without it. Nodes added with addNodesToKubernetesCluster are never picked.
     */
    protected List<Long> getControlVmIds(List<KubernetesClusterVmMapVO> clusterVMs) {
        List<KubernetesClusterVmMapVO> nodeVMs = clusterVMs.stream()
                .filter(vmMap -> !vmMap.isEtcdNode() && !vmMap.isExternalNode())
                .sorted(Comparator.comparingLong(KubernetesClusterVmMapVO::getVmId))
                .collect(Collectors.toList());
        List<Long> controlVmIds = nodeVMs.stream()
                .filter(KubernetesClusterVmMapVO::isControlNode)
                .map(KubernetesClusterVmMapVO::getVmId)
                .collect(Collectors.toList());
        if (controlVmIds.isEmpty() && !nodeVMs.isEmpty()) {
            return List.of(nodeVMs.get(0).getVmId());
        }
        return controlVmIds;
    }

    protected String getControlVmPrivateIp() {
        String ip = null;
        UserVm vm = fetchControlVmIfMissing(null);
        if (vm != null) {
            ip = vm.getPrivateIpAddress();
        }
        return ip;
    }

    protected IpAddress getNetworkSourceNatIp(Network network) {
        List<? extends IpAddress> addresses = networkModel.listPublicIpsAssignedToGuestNtwk(network.getId(), true);
        if (CollectionUtils.isNotEmpty(addresses)) {
            return addresses.get(0);
        }
        logger.warn(String.format("No public IP addresses found for network : %s, Kubernetes cluster : %s", network.getName(), kubernetesCluster.getName()));
        return null;
    }

    protected IpAddress getVpcTierKubernetesPublicIp(Network network) {
        return getVpcTierKubernetesPublicIp(network, ApiConstants.PUBLIC_IP_ID);
    }

    protected IpAddress getVpcTierKubernetesPublicIp(Network network, String detailKey) {
        KubernetesClusterDetailsVO detailsVO = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), detailKey);
        if (detailsVO == null || StringUtils.isEmpty(detailsVO.getValue())) {
            return null;
        }
        IpAddress address = ipAddressDao.findByUuid(detailsVO.getValue());
        if (address == null || !Objects.equals(network.getVpcId(), address.getVpcId())) {
            logger.warn("Public IP with ID: {} linked to the Kubernetes cluster: {} is not usable", detailsVO.getValue(), kubernetesCluster.getName());
            if (address == null) {
                logger.warn("Public IP with ID: {} was not found by uuid", detailsVO.getValue());
            } else {
                logger.warn("Public IP with ID: {} was associated with vpc {} instead of {}", detailsVO.getValue(), address.getVpcId(), network.getVpcId());
            }
            return null;
        }
        return address;
    }

    protected IpAddress getPublicIp(Network network) throws ManagementServerException {
        if (network.getVpcId() != null) {
            String detailKey = manager.isNetrisNetwork(network) ? ApiConstants.NETRIS_NAT_PUBLIC_IP_ID : ApiConstants.PUBLIC_IP_ID;
            IpAddress publicIp = getVpcTierKubernetesPublicIp(network, detailKey);
            if (publicIp == null) {
                throw new ManagementServerException(String.format("No public IP addresses found for VPC tier : %s, Kubernetes cluster : %s", network.getName(), kubernetesCluster.getName()));
            }
            return publicIp;
        }
        IpAddress publicIp = getNetworkSourceNatIp(network);
        if (publicIp == null) {
            throw new ManagementServerException(String.format("No source NAT IP addresses found for network : %s, Kubernetes cluster : %s",
                    network.getName(), kubernetesCluster.getName()));
        }
        return publicIp;
    }

    protected IpAddress acquireVpcTierKubernetesPublicIp(Network network, boolean forEtcd) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        return acquireVpcTierKubernetesPublicIp(network, forEtcd ? null : ApiConstants.PUBLIC_IP_ID);
    }

    protected IpAddress acquireVpcTierKubernetesPublicIp(Network network, String detailKey) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        IpAddress ip;
        if (manager.isNetrisNetwork(network)) {
            ip = allocateIpFromNetrisRange(network);
        } else {
            ip = networkService.allocateIP(owner, kubernetesCluster.getZoneId(), network.getId(), null, null);
        }
        if (ip == null) {
            return null;
        }
        ip = vpcService.associateIPToVpc(ip.getId(), network.getVpcId());
        ip = ipAddressManager.associateIPToGuestNetwork(ip.getId(), network.getId(), false);
        if (detailKey != null) {
            kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), detailKey, ip.getUuid(), false);
        }
        return ip;
    }

    protected IpAddress acquirePublicIpForIsolatedNetwork(Network network) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        IpAddress ip = networkService.allocateIP(owner, kubernetesCluster.getZoneId(), network.getId(), null, null);
        if (ip == null) {
            return null;
        }
        ip = networkService.associateIPToNetwork(ip.getId(), network.getId());
        return ip;
    }

    /**
     * Finds and allocates a free public IP from the Netris-reserved VLAN range in the cluster's
     * zone. Used for both the LB IP ({@code PUBLIC_IP_ID}) and the NAT IP
     * ({@code NETRIS_NAT_PUBLIC_IP_ID}): all IPs acquired for a Netris cluster must come from
     * VLANs tagged {@code forNetris=true} in {@code vlan_details}. The actual allocation is
     * delegated to {@link NetworkService#allocateIP} with the discovered address so that the
     * normal account-lock / state-transition path is preserved.
     *
     * @return the allocated {@link IpAddress}, or {@code null} if the Netris range is exhausted
     */
    private IpAddress allocateIpFromNetrisRange(Network network) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        long dcId = kubernetesCluster.getZoneId();
        List<Long> netrisVlanIds = vlanDao.listVlansForExternalNetworkProvider(dcId, ApiConstants.NETRIS_DETAIL_KEY)
                .stream().map(VlanVO::getId).collect(Collectors.toList());
        if (netrisVlanIds.isEmpty()) {
            throw new CloudRuntimeException(String.format(
                    "Cannot allocate Netris LB IP for Kubernetes cluster %s: no VLANs tagged " +
                    "'forNetris=true' found in zone %d", kubernetesCluster.getName(), dcId));
        }
        List<IPAddressVO> available = ipAddressManager.listAvailablePublicIps(
                dcId, null, netrisVlanIds, owner, VlanType.VirtualNetwork,
                network.getId(), false, false, false, null, null, false,
                null, null, false, false);
        if (available.isEmpty()) {
            logger.warn(String.format("No available IPs in the Netris range for zone %d, " +
                    "Kubernetes cluster %s", dcId, kubernetesCluster.getName()));
            return null;
        }
        String requestedIp = available.get(0).getAddress().addr();
        return networkService.allocateIP(owner, dcId, network.getId(), null, requestedIp);
    }

    protected Pair<String, Integer> getKubernetesClusterServerIpSshPortForIsolatedNetwork(Network network) {
        String ip = null;
        IpAddress address = getNetworkSourceNatIp(network);
        if (address != null) {
            ip = address.getAddress().addr();
        }
        return new Pair<>(ip, CLUSTER_NODES_DEFAULT_START_SSH_PORT);
    }

    protected Pair<String, Integer> getKubernetesClusterServerIpSshPortForSharedNetwork(UserVm controlVm) {
        int port = DEFAULT_SSH_PORT;
        controlVm = fetchControlVmIfMissing(controlVm);
        if (controlVm == null) {
            logger.warn(String.format("Unable to retrieve control VM for Kubernetes cluster : %s", kubernetesCluster.getName()));
            return new Pair<>(null, port);
        }
        return new Pair<>(controlVm.getPrivateIpAddress(), port);
    }

    protected Pair<String, Integer> getKubernetesClusterServerIpSshPortForVpcTier(Network network,
                                                                                  boolean acquireNewPublicIpForVpcTierIfNeeded) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        int port = CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        if (manager.isNetrisNetwork(network)) {
            // For Netris:
            // NAT IP is the SSH/API/port-forwarding endpoint.
            // LB IP (PUBLIC_IP_ID) is reserved for Kubernetes LoadBalancer
            IpAddress natIp = getVpcTierKubernetesPublicIp(network, ApiConstants.NETRIS_NAT_PUBLIC_IP_ID);
            if (natIp != null) {
                return new Pair<>(natIp.getAddress().addr(), port);
            }
            if (acquireNewPublicIpForVpcTierIfNeeded) {
                // Acquire LB IP first so it is stored under PUBLIC_IP_ID for Netris
                if (getVpcTierKubernetesPublicIp(network) == null) {
                    acquireVpcTierKubernetesPublicIp(network, false);
                }
                natIp = acquireVpcTierKubernetesPublicIp(network, ApiConstants.NETRIS_NAT_PUBLIC_IP_ID);
                if (natIp != null) {
                    return new Pair<>(natIp.getAddress().addr(), port);
                }
            }
            logger.warn(String.format("No NAT public IP found for Netris VPC tier: %s, Kubernetes cluster: %s", network, kubernetesCluster.getName()));
            return new Pair<>(null, port);
        }
        IpAddress address = getVpcTierKubernetesPublicIp(network);
        if (address != null) {
            return new Pair<>(address.getAddress().addr(), port);
        }
        if (acquireNewPublicIpForVpcTierIfNeeded) {
            address = acquireVpcTierKubernetesPublicIp(network, false);
            if (address != null) {
                return new Pair<>(address.getAddress().addr(), port);
            }
        }
        logger.warn(String.format("No public IP found for the VPC tier: %s, Kubernetes cluster : %s", network, kubernetesCluster.getName()));
        return new Pair<>(null, port);
    }

    protected Pair<String, Integer> getKubernetesClusterServerIpSshPort(UserVm controlVm, boolean acquireNewPublicIpForVpcTierIfNeeded) throws
            InsufficientAddressCapacityException, ResourceAllocationException, ResourceUnavailableException {
        int port = CLUSTER_NODES_DEFAULT_START_SSH_PORT;
        KubernetesClusterDetailsVO detail = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS);
        if (detail != null && StringUtils.isNotEmpty(detail.getValue())) {
            return new Pair<>(detail.getValue(), port);
        }
        Network network = networkDao.findById(kubernetesCluster.getNetworkId());
        if (network == null) {
            logger.warn(String.format("Network for Kubernetes cluster : %s cannot be found", kubernetesCluster.getName()));
            return new Pair<>(null, port);
        }
        if (manager.isDirectAccess(network)) {
            return getKubernetesClusterServerIpSshPortForSharedNetwork(controlVm);
        }
        if (network.getVpcId() != null) {
            return getKubernetesClusterServerIpSshPortForVpcTier(network, acquireNewPublicIpForVpcTierIfNeeded);
        }
        if (Network.GuestType.Isolated.equals(network.getGuestType())) {
            return getKubernetesClusterServerIpSshPortForIsolatedNetwork(network);
        }
        logger.warn(String.format("Unable to retrieve server IP address for Kubernetes cluster : %s", kubernetesCluster.getName()));
        return  new Pair<>(null, port);
    }

    protected Pair<String, Integer> getKubernetesClusterServerIpSshPort(UserVm controlVm) {
        try {
            return getKubernetesClusterServerIpSshPort(controlVm, false);
        } catch (InsufficientAddressCapacityException | ResourceAllocationException | ResourceUnavailableException e) {
            logger.debug("This exception should not have occurred", e);
        }
        return new Pair<>(null, CLUSTER_NODES_DEFAULT_START_SSH_PORT);
    }

    /**
     * Address and port to reach each of the given nodes over SSH, by VM id, once {@link #publicIpAddress} and
     * {@link #sshPort} hold the cluster's SSH endpoint from {@link #getKubernetesClusterServerIpSshPort(UserVm)}.
     * <ul>
     *   <li>direct access (port 22): the node's own IP on port 22</li>
     *   <li>external load balancer: the load balancer's port for the node's place among the cluster's non-etcd nodes,
     *   as documented for operators</li>
     *   <li>otherwise: the public port (from 2222 up, any port for etcd nodes, whose rules follow the etcd start port
     *   setting at their creation; rules the cluster created, then Active, then Add, then Staged rules first) of the
     *   node's port forwarding rule to port 22 on the cluster's SSH IP</li>
     * </ul>
     * @throws CloudRuntimeException when a node has no such port forwarding rule
     */
    protected Map<Long, Pair<String, Integer>> getClusterNodesSshIpPorts(List<UserVm> vms) {
        Map<Long, Pair<String, Integer>> result = new HashMap<>();
        if (sshPort == DEFAULT_SSH_PORT) {
            vms.forEach(vm -> result.put(vm.getId(), new Pair<>(vm.getPrivateIpAddress(), DEFAULT_SSH_PORT)));
            return result;
        }
        KubernetesClusterDetailsVO externalLb = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS);
        if (externalLb != null && StringUtils.isNotEmpty(externalLb.getValue())) {
            List<Long> nodeIds = getKubernetesClusterVMMaps().stream().filter(map -> !map.isEtcdNode())
                    .map(KubernetesClusterVmMapVO::getVmId).collect(Collectors.toList());
            for (UserVm vm : vms) {
                int position = nodeIds.indexOf(vm.getId());
                if (position < 0) {
                    throw new CloudRuntimeException(String.format("No SSH port on the external load balancer %s is known for node %s of Kubernetes cluster %s; only control and worker nodes are mapped",
                            publicIpAddress, vm.getHostName(), kubernetesCluster.getName()));
                }
                result.put(vm.getId(), new Pair<>(publicIpAddress, sshPort + position));
            }
            return result;
        }
        IpAddress sshIp = ipAddressDao.findByIpAndDcId(kubernetesCluster.getZoneId(), publicIpAddress);
        if (sshIp == null) {
            throw new CloudRuntimeException(String.format("Unable to find the SSH IP address %s of Kubernetes cluster %s", publicIpAddress, kubernetesCluster.getName()));
        }
        Map<Long, PortForwardingRuleVO> sshRules = getPreferredNodeSshRules(sshIp);
        for (UserVm vm : vms) {
            PortForwardingRuleVO rule = sshRules.get(vm.getId());
            if (rule == null) {
                throw new CloudRuntimeException(String.format("No port forwarding rule to port %d of node %s found on %s",
                        DEFAULT_SSH_PORT, vm.getHostName(), publicIpAddress));
            }
            result.put(vm.getId(), new Pair<>(publicIpAddress, rule.getSourcePortStart()));
        }
        return result;
    }

    /**
     * Each node's port forwarding rule to TCP port 22 on the given IP, by VM id: from port 2222 up, any port for an
     * etcd node. Of several rules for a node, one the cluster created comes first, as a user's own rule to port 22 of
     * a node may not be reachable from the management server; then Active, then Add, then Staged rules, then the
     * lowest port.
     */
    protected Map<Long, PortForwardingRuleVO> getPreferredNodeSshRules(IpAddress sshIp) {
        List<FirewallRule.State> stateOrder = List.of(FirewallRule.State.Active, FirewallRule.State.Add, FirewallRule.State.Staged);
        Set<Long> clusterRuleIds = getClusterRuleIds();
        Comparator<PortForwardingRuleVO> preferred = Comparator
                .comparing((PortForwardingRuleVO rule) -> !clusterRuleIds.contains(rule.getId()))
                .thenComparing(rule -> stateOrder.indexOf(rule.getState()))
                .thenComparing(PortForwardingRuleVO::getSourcePortStart);
        Set<Long> etcdVmIds = getKubernetesClusterVMMaps().stream().filter(KubernetesClusterVmMapVO::isEtcdNode)
                .map(KubernetesClusterVmMapVO::getVmId).collect(Collectors.toSet());
        Map<Long, PortForwardingRuleVO> sshRules = new HashMap<>();
        for (PortForwardingRuleVO rule : portForwardingRulesDao.listByIpAndNotRevoked(sshIp.getId())) {
            if (stateOrder.contains(rule.getState())
                    && NetUtils.TCP_PROTO.equalsIgnoreCase(rule.getProtocol())
                    && rule.getDestinationPortStart() == DEFAULT_SSH_PORT && rule.getDestinationPortEnd() == DEFAULT_SSH_PORT
                    && rule.getSourcePortStart() != null
                    && (rule.getSourcePortStart() >= CLUSTER_NODES_DEFAULT_START_SSH_PORT || etcdVmIds.contains(rule.getVirtualMachineId()))) {
                sshRules.merge(rule.getVirtualMachineId(), rule, BinaryOperator.minBy(preferred));
            }
        }
        return sshRules;
    }

    protected void attachIsoKubernetesVMs(List<UserVm> clusterVMs, final KubernetesSupportedVersion kubernetesSupportedVersion) throws CloudRuntimeException {
        KubernetesSupportedVersion version = kubernetesSupportedVersion;
        if (kubernetesSupportedVersion == null) {
            version = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        }
        KubernetesCluster.Event failedEvent = KubernetesCluster.Event.OperationFailed;
        KubernetesCluster cluster = kubernetesClusterDao.findById(kubernetesCluster.getId());
        if (cluster != null && cluster.getState() == KubernetesCluster.State.Starting) {
            failedEvent = KubernetesCluster.Event.CreateFailed;
        }
        if (version == null) {
            logTransitStateAndThrow(Level.ERROR, String .format("Unable to find Kubernetes version for cluster : %s", kubernetesCluster.getName()), kubernetesCluster.getId(), failedEvent);
        }
        VMTemplateVO iso = templateDao.findById(version.getIsoId());
        if (iso == null) {
            logTransitStateAndThrow(Level.ERROR, String.format("Unable to attach ISO to Kubernetes cluster : %s. Binaries ISO not found.",  kubernetesCluster.getName()), kubernetesCluster.getId(), failedEvent);
        }
        if (!iso.getFormat().equals(Storage.ImageFormat.ISO)) {
            logTransitStateAndThrow(Level.ERROR, String.format("Unable to attach ISO to Kubernetes cluster : %s. Invalid Binaries ISO.",  kubernetesCluster.getName()), kubernetesCluster.getId(), failedEvent);
        }
        if (!iso.getState().equals(VirtualMachineTemplate.State.Active)) {
            logTransitStateAndThrow(Level.ERROR, String.format("Unable to attach ISO to Kubernetes cluster : %s. Binaries ISO not active.",  kubernetesCluster.getName()), kubernetesCluster.getId(), failedEvent);
        }

        for (UserVm vm : clusterVMs) {
            CallContext vmContext  = CallContext.register(CallContext.current(), ApiCommandResourceType.VirtualMachine);
            vmContext.putContextParameter(VirtualMachine.class, vm.getUuid());
            try {
                templateService.attachIso(iso.getId(), vm.getId(), true);
                if (logger.isInfoEnabled()) {
                    logger.info("Attached binaries ISO for VM: {} in cluster: {}", vm, kubernetesCluster);
                }
            } catch (CloudRuntimeException ex) {
                logTransitStateAndThrow(Level.ERROR, String.format("Failed to attach binaries ISO for VM : %s in the Kubernetes cluster name: %s", vm.getDisplayName(), kubernetesCluster.getName()), kubernetesCluster.getId(), failedEvent, ex);
            } finally {
                CallContext.unregister();
            }
        }
    }

    protected void attachIsoKubernetesVMs(List<UserVm> clusterVMs) throws CloudRuntimeException {
        attachIsoKubernetesVMs(clusterVMs, null);
    }

    protected void detachIsoKubernetesVMs(List<UserVm> clusterVMs) {
        for (UserVm vm : clusterVMs) {
            boolean result = false;
            CallContext vmContext  = CallContext.register(CallContext.current(), ApiCommandResourceType.VirtualMachine);
            vmContext.putContextParameter(VirtualMachine.class, vm.getUuid());
            try {
                result = templateService.detachIso(vm.getId(), null, true);
            } catch (CloudRuntimeException ex) {
                logger.warn("Failed to detach binaries ISO from VM: {} in the Kubernetes cluster: {} ", vm, kubernetesCluster, ex);
            } finally {
                CallContext.unregister();
            }
            if (result) {
                if (logger.isInfoEnabled()) {
                    logger.info("Detached Kubernetes binaries from VM: {} in the Kubernetes cluster: {}", vm, kubernetesCluster);
                }
                continue;
            }
            logger.warn("Failed to detach binaries ISO from VM: {} in the Kubernetes cluster: {} ", vm, kubernetesCluster);
        }
    }

    protected List<KubernetesClusterVmMapVO> getKubernetesClusterVMMaps() {
        return kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
    }

    protected List<KubernetesClusterVmMapVO> getKubernetesClusterVMMapsForNodes(List<Long> nodeIds) {
        return kubernetesClusterVmMapDao.listByClusterIdAndVmIdsIn(kubernetesCluster.getId(), nodeIds);
    }

    protected List<UserVm> getKubernetesClusterVMs() {
        List<UserVm> vmList = new ArrayList<>();
        List<KubernetesClusterVmMapVO> clusterVMs = getKubernetesClusterVMMaps();
        if (!CollectionUtils.isEmpty(clusterVMs)) {
            for (KubernetesClusterVmMapVO vmMap : clusterVMs) {
                vmList.add(userVmDao.findById(vmMap.getVmId()));
            }
        }
        return vmList;
    }

    protected void updateLoginUserDetails(List<Long> clusterVMs) {
        if (clusterVMs == null) {
            clusterVMs = getKubernetesClusterVMMaps().stream().map(KubernetesClusterVmMapVO::getVmId).collect(Collectors.toList());
        }
        if (!CollectionUtils.isEmpty(clusterVMs)) {
            for (Long vmId : clusterVMs) {
                UserVm controlNode = userVmDao.findById(vmId);
                if (controlNode != null) {
                    vmInstanceDetailsDao.addDetail(vmId, VmDetailConstants.CKS_CONTROL_NODE_LOGIN_USER, CLUSTER_NODE_VM_USER, true);
                }
            }
        }
    }

    /** Runs a command on a cluster node over SSH, as the cluster's login user with the management server's key. */
    protected Pair<Boolean, String> executeSshCommand(final String ipAddress, final int port, final String command,
                                                      final int connectTimeout, final int kexTimeout, final int waitTimeout) throws Exception {
        return SshHelper.sshExecute(ipAddress, port, getControlNodeLoginUser(), getManagementServerSshPublicKeyFile(), null,
                command, connectTimeout, kexTimeout, waitTimeout);
    }

    /** Waits before a retry. Returns false if the thread was interrupted, in which case the caller should stop retrying. */
    protected boolean sleepBeforeRetry(final long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException ie) {
            logger.warn("Interrupted while waiting to retry an operation on Kubernetes cluster: {}", kubernetesCluster, ie);
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Drains a Kubernetes node through the cluster's API endpoint, so that it can be removed or upgraded.
     * Each attempt runs "kubectl drain" with the timeout of the cloud.kubernetes.cluster.node.drain.timeout setting,
     * and the SSH call waits a little longer than that. A failed attempt, whether the command fails or the SSH call
     * does, is retried after waiting, until the attempts are used up or the deadline has passed. A retry waits only
     * if an attempt can still start after the wait. No attempt runs past the deadline, which would evict pods for
     * nothing. A failed drain leaves the node cordoned: the caller uncordons it if it cordoned it, as only
     * the caller knows whether the node was cordoned before.
     *
     * @return whether the node was drained, and the end of the output of the last attempt, which explains a
     * failure: a drain blocked by a PodDisruptionBudget logs every retry of every eviction
     */
    protected Pair<Boolean, String> drainKubernetesClusterNode(final String ipAddress, final int port, final UserVm vm,
                                                              final int attempts, final long retryWait, final long deadline) {
        final String nodeName = getKubernetesNodeName(vm);
        Long configuredTimeout = KubernetesClusterService.KubernetesClusterNodeDrainTimeout.value();
        final long drainTimeout = configuredTimeout != null && configuredTimeout >= 1 ? configuredTimeout :
                Long.parseLong(KubernetesClusterService.KubernetesClusterNodeDrainTimeout.defaultValue());
        String output = "no time was left to drain the node before the operation timed out";
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (attempt > 1) {
                if (System.currentTimeMillis() + retryWait + (DRAIN_SSH_MARGIN + 1) * 1000 > deadline || !sleepBeforeRetry(retryWait)) {
                    break;
                }
            }
            final long secondsLeft = (deadline - System.currentTimeMillis()) / 1000 - DRAIN_SSH_MARGIN;
            if (secondsLeft < 1) {
                break;
            }
            final long timeout = Math.min(drainTimeout, secondsLeft);
            final String command = String.format("sudo /opt/bin/kubectl drain %s --ignore-daemonsets --delete-emptydir-data --timeout=%ds",
                    nodeName, timeout);
            final int sshWaitTimeout = (int) Math.min(Integer.MAX_VALUE, (timeout + DRAIN_SSH_MARGIN) * 1000);
            try {
                Pair<Boolean, String> result = executeSshCommand(ipAddress, port, command, 10000, 10000, sshWaitTimeout);
                output = result.second();
                if (Boolean.TRUE.equals(result.first())) {
                    return new Pair<>(true, output);
                }
                logger.warn("Draining node: {} on VM: {} in Kubernetes cluster: {} failed (attempt {} of {}): {}",
                        nodeName, vm, kubernetesCluster, attempt, attempts, output);
            } catch (Exception e) {
                output = e.getMessage();
                logger.warn("Draining node: {} on VM: {} in Kubernetes cluster: {} failed (attempt {} of {})",
                        nodeName, vm, kubernetesCluster, attempt, attempts, e);
            }
        }
        return new Pair<>(false, StringUtils.right(output, MAX_DRAIN_OUTPUT_IN_ERROR));
    }

    /**
     * Tells whether a node is cordoned already. If that can't be found out, it is taken as cordoned, so that a
     * rollback doesn't uncordon a node that someone else may have cordoned.
     */
    protected boolean isNodeCordoned(final UserVm vm) {
        try {
            Pair<Boolean, String> result = executeSshCommand(publicIpAddress, sshPort,
                    String.format("sudo /opt/bin/kubectl get node %s -o jsonpath='{.spec.unschedulable}'", getKubernetesNodeName(vm)), 10000, 10000, 30000);
            if (!Boolean.TRUE.equals(result.first()) || result.second() == null) {
                logger.warn("Unable to find out whether node: {} on VM: {} in Kubernetes cluster: {} is cordoned, taking it as cordoned: {}",
                        getKubernetesNodeName(vm), vm, kubernetesCluster, result.second());
                return true;
            }
            return outputHasLine(result.second(), "true");
        } catch (Exception e) {
            logger.warn("Unable to find out whether node: {} on VM: {} in Kubernetes cluster: {} is cordoned, taking it as cordoned", getKubernetesNodeName(vm), vm, kubernetesCluster, e);
            return true;
        }
    }

    /**
     * Tells whether the output of a command run over SSH has a line that is the given text, ignoring surrounding
     * whitespace. The output also holds anything written to stderr, such as a warning from sudo.
     */
    protected static boolean outputHasLine(final String output, final String line) {
        return output != null && output.lines().anyMatch(l -> line.equals(l.trim()));
    }

    /** Uncordons nodes, only logging a warning for the ones that can't be uncordoned. */
    protected void uncordonNodes(final List<? extends UserVm> vms) {
        for (UserVm vm : vms) {
            if (!uncordonKubernetesClusterNode(publicIpAddress, sshPort, vm)) {
                logger.warn("Unable to uncordon node: {} on VM: {} in Kubernetes cluster: {}", getKubernetesNodeName(vm), vm, kubernetesCluster);
            }
        }
    }

    /** Uncordons a node, trying for up to a minute. */
    protected boolean uncordonKubernetesClusterNode(final String ipAddress, final int port, final UserVm vm) {
        return KubernetesClusterUtil.uncordonKubernetesClusterNode(kubernetesCluster, ipAddress, port, getControlNodeLoginUser(),
                getManagementServerSshPublicKeyFile(), vm, System.currentTimeMillis() + 60000, 10000);
    }

    /**
     * Whether the rule is on the given public IP address.
     */
    protected boolean isRuleOnAddress(final PortForwardingRuleVO rule, final String address) {
        IPAddressVO ip = ipAddressDao.findById(rule.getSourceIpAddressId());
        return ip != null && ip.getAddress() != null && ip.getAddress().addr().equals(address);
    }

    /**
     * Moves the cluster on with the given event. Once this worker has started its operation with
     * {@link #transitToOperationState}, it only moves the cluster out of the state that the operation last moved it
     * to: a cluster it never moved, or that has moved on since, may be held by another operation by now.
     * A cluster that is Running or Stopped again is no longer in Alert because of a failed upgrade, so the detail
     * recording that upgrade is removed.
     */
    protected boolean stateTransitTo(long kubernetesClusterId, KubernetesCluster.Event e) {
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (kubernetesCluster == null) {
            logger.warn("Unable to find Kubernetes cluster with ID {} to apply event {}", kubernetesClusterId, e);
            return false;
        }
        if (operationStarted) {
            if (ownedState == null || kubernetesCluster.getState() != ownedState) {
                logger.debug("Not applying event {} to Kubernetes cluster {} in state {}, which its operation does not hold", e, kubernetesCluster, kubernetesCluster.getState());
                return false;
            }
        }
        try {
            boolean transitioned = _stateMachine.transitTo(kubernetesCluster, e, null, kubernetesClusterDao);
            if (operationStarted) {
                ownedState = transitioned ? kubernetesCluster.getState() : null;
            }
            if (transitioned && (KubernetesCluster.State.Running.equals(kubernetesCluster.getState()) ||
                    KubernetesCluster.State.Stopped.equals(kubernetesCluster.getState()))) {
                kubernetesClusterDetailsDao.removeDetail(kubernetesClusterId, KubernetesClusterUpgradeWorker.UPGRADE_VERSION_DETAIL);
            }
            return transitioned;
        } catch (NoTransitionException nte) {
            logger.warn(String.format("Failed to transition state of the Kubernetes cluster : %s in state %s on event %s",
                kubernetesCluster.getName(), kubernetesCluster.getState().toString(), e.toString()), nte);
            return false;
        }
    }

    /**
     * Moves the cluster into the state of the operation that is starting, failing if another operation got there first.
     * The state is compared and set in one update, so of two operations started on the cluster at once only one gets
     * past this point. The other fails without changing the state, and without undoing anything that the operation in
     * progress may still need.
     * <p>
     * From then on the worker only moves the cluster out of that state, see {@link #stateTransitTo}.
     *
     * @param statesToGoOnWithout the states with no transition for the event in which the operation still goes on,
     *                            without a state change, as it did before; in any other such state it fails. Going on
     *                            this way, the operation holds no state, and does not move the cluster when it ends.
     * @return whether the cluster was moved to the operation's state
     */
    protected boolean transitToOperationState(final KubernetesCluster.Event event, final KubernetesCluster.State... statesToGoOnWithout) throws CloudRuntimeException {
        operationStarted = true;
        KubernetesClusterVO cluster = kubernetesClusterDao.findById(kubernetesCluster.getId());
        if (cluster == null) {
            throw new CloudRuntimeException(String.format("Unable to find Kubernetes cluster %s", kubernetesCluster.getName()));
        }
        final KubernetesCluster.State state = cluster.getState();
        boolean transitioned;
        try {
            transitioned = _stateMachine.transitTo(cluster, event, null, kubernetesClusterDao);
        } catch (NoTransitionException e) {
            if (Arrays.asList(statesToGoOnWithout).contains(state)) {
                return false;
            }
            String message = String.format("Kubernetes cluster %s is in state %s, which does not allow %s", kubernetesCluster.getName(), state, event);
            logger.warn(message);
            throw new CloudRuntimeException(message);
        }
        if (!transitioned) {
            KubernetesClusterVO current = kubernetesClusterDao.findById(cluster.getId());
            throw operationRaced(state, current == null ? null : current.getState(), event);
        }
        ownedState = cluster.getState();
        return true;
    }

    /**
     * Makes the operation hold a state it went on in without moving the cluster, so that it moves the cluster out of
     * it when it ends: a retried destroy completes the Destroying state.
     */
    protected void holdOperationState(final KubernetesCluster.State state) {
        ownedState = state;
    }

    protected boolean isOperationStarted() {
        return operationStarted;
    }

    protected CloudRuntimeException operationRaced(final KubernetesCluster.State from, final KubernetesCluster.State to, final KubernetesCluster.Event event) {
        String message = String.format("Kubernetes cluster %s changed from state %s to %s before %s could start; another operation may be in progress, please retry once it has finished",
                kubernetesCluster.getName(), from, to, event);
        logger.warn(message);
        return new CloudRuntimeException(message);
    }

    protected boolean createCloudStackSecret(String[] keys) {
        File pkFile = getManagementServerSshPublicKeyFile();
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();

        try {
            String command = String.format("sudo %s/%s -u '%s' -k '%s' -s '%s'",
                scriptPath, deploySecretsScriptFilename, ApiServiceConfiguration.getApiServletPathValue(), keys[0], keys[1]);
            Account account = accountDao.findById(kubernetesCluster.getAccountId());
            if (account != null && account.getType() == Account.Type.PROJECT) {
                String projectId = projectService.findByProjectAccountId(account.getId()).getUuid();
                command = String.format("%s -p '%s'", command, projectId);
            }
            DataCenterVO zone = dataCenterDao.findById(kubernetesCluster.getZoneId());
            if (zone != null) {
                command = String.format("%s -z '%s'", command, zone.getName().replace("'", "'\\''"));
            }
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                    pkFile, null, command, 10000, 10000, 60000);
            return result.first();
        } catch (Exception e) {
            String msg = String.format("Failed to add cloudstack-secret to Kubernetes cluster: %s", kubernetesCluster.getName());
            logger.warn(msg, e);
        }
        return false;
    }

    /**
     * Creates a bootstrap token on the control node for nodes about to join, and reads the
     * cluster CA hash they pin with --discovery-token-ca-cert-hash.
     */
    protected void createJoinToken(final long ttlSeconds) {
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        String command = String.format("sudo /opt/bin/kubeadm token create --ttl %s --print-join-command", KubernetesClusterUtil.getJoinTokenTtl(ttlSeconds));
        Pair<String, String> tokenAndHash = null;
        try {
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpSshPort.first(), publicIpSshPort.second(), getControlNodeLoginUser(),
                    getManagementServerSshPublicKeyFile(), null, command, 10000, 10000, 60000);
            if (result.first()) {
                tokenAndHash = KubernetesClusterUtil.parseJoinCommand(result.second());
                joinEndpointIp = KubernetesClusterUtil.parseJoinEndpointIp(result.second());
            } else {
                logger.warn("Failed to create a join token on Kubernetes cluster {}: {}", kubernetesCluster, result.second());
            }
        } catch (Exception e) {
            logger.warn("Failed to create a join token on Kubernetes cluster: {}", kubernetesCluster, e);
        }
        if (tokenAndHash == null) {
            throw new CloudRuntimeException(String.format("Failed to create a join token on Kubernetes cluster: %s", kubernetesCluster.getName()));
        }
        joinToken = tokenAndHash.first();
        joinCaCertHash = tokenAndHash.second();
    }

    /**
     * Whether the API server certificate served on the IP is valid for it, as a join that pins the CA needs,
     * or null if that can not be told.
     */
    protected Boolean isApiServerCertificateValidFor(final String ip) {
        String command = String.format("echo | timeout 10 openssl s_client -connect %s:%d 2>/dev/null | openssl x509 -noout -checkip %s; true",
                ip, CLUSTER_API_PORT, ip);
        try {
            Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpSshPort.first(), publicIpSshPort.second(), getControlNodeLoginUser(),
                    getManagementServerSshPublicKeyFile(), null, command, 10000, 10000, 30000);
            return KubernetesClusterUtil.parseCertificateCheckIp(result.second(), ip);
        } catch (Exception e) {
            logger.warn("Unable to check the API server certificate of Kubernetes cluster {} on {}", kubernetesCluster, ip, e);
            return null;
        }
    }

    /**
     * The API server address nodes join on: the control node's own IP, as at create, unless the API server
     * certificate is known not to be valid for it (external etcd clusters created before it was added).
     * Then the address kubeadm prints with the join command, which the certificate always covers.
     */
    protected String getNodeJoinIp() {
        final String controlNodeIp = getControlVmPrivateIp();
        if (controlNodeIp == null) {
            return joinEndpointIp;
        }
        if (joinEndpointIp == null || joinEndpointIp.equals(controlNodeIp) || !Boolean.FALSE.equals(isApiServerCertificateValidFor(controlNodeIp))) {
            return controlNodeIp;
        }
        logger.info("The API server certificate of Kubernetes cluster {} is not valid for {}, nodes join on {}", kubernetesCluster, controlNodeIp, joinEndpointIp);
        return joinEndpointIp;
    }

    /**
     * Deletes the join token on the control node. Called when an operation that joins nodes ends,
     * failed or not, as the token would otherwise stay valid until its TTL runs out.
     */
    protected void deleteJoinToken() {
        if (joinToken == null) {
            return;
        }
        try {
            String command = String.format("sudo /opt/bin/kubeadm token delete %s", joinToken.substring(0, 6));
            Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpSshPort.first(), publicIpSshPort.second(), getControlNodeLoginUser(),
                    getManagementServerSshPublicKeyFile(), null, command, 10000, 10000, 60000);
            if (!result.first()) {
                logger.warn("Failed to delete the join token on Kubernetes cluster {}, it expires on its own: {}", kubernetesCluster, result.second());
            }
        } catch (Exception e) {
            logger.warn("Failed to delete the join token on Kubernetes cluster {}, it expires on its own", kubernetesCluster, e);
        }
        joinToken = null;
        joinCaCertHash = null;
    }

    protected File retrieveScriptFile(String filename) {
        File file = null;
        try {
            String data = readResourceFile("/script/" + filename);
            file = File.createTempFile(filename, ".sh");
            BufferedWriter writer = new BufferedWriter(new FileWriter(file));
            writer.write(data);
            writer.close();
        } catch (IOException e) {
            logAndThrow(Level.ERROR, String.format("Kubernetes Cluster %s : Failed to fetch script %s",
                    kubernetesCluster.getName(), filename), e);
        }
        return file;
    }

    protected void retrieveScriptFiles() {
        deploySecretsScriptFile = retrieveScriptFile(deploySecretsScriptFilename);
        deployProviderScriptFile = retrieveScriptFile(deployProviderScriptFilename);
        deployCsiDriverScriptFile = retrieveScriptFile(deployCsiDriverScriptFilename);
        deletePvScriptFile = retrieveScriptFile(deletePvScriptFilename);
        autoscaleScriptFile = retrieveScriptFile(autoscaleScriptFilename);
    }

    protected void copyScripts(String nodeAddress, final int sshPort) {
        copyScriptFile(nodeAddress, sshPort, deploySecretsScriptFile, deploySecretsScriptFilename);
        copyScriptFile(nodeAddress, sshPort, deployProviderScriptFile, deployProviderScriptFilename);
        copyScriptFile(nodeAddress, sshPort, deployCsiDriverScriptFile, deployCsiDriverScriptFilename);
        copyScriptFile(nodeAddress, sshPort, deletePvScriptFile, deletePvScriptFilename);
        copyScriptFile(nodeAddress, sshPort, autoscaleScriptFile, autoscaleScriptFilename);
    }

    protected void copyScriptFile(String nodeAddress, final int sshPort, File file, String destination) {
        try {
            if (Objects.isNull(sshKeyFile)) {
                sshKeyFile = getManagementServerSshPublicKeyFile();
            }
            SshHelper.scpTo(nodeAddress, sshPort, getControlNodeLoginUser(), sshKeyFile, null,
                    "~/", file.getAbsolutePath(), "0755", 20000, 30 * 60 * 1000);
            // Ensure destination dir scriptPath exists and copy file to destination
            String cmdStr = String.format("sudo mkdir -p %s ; sudo mv ~/%s %s/%s", scriptPath, file.getName(), scriptPath, destination);
            SshHelper.sshExecute(nodeAddress, sshPort, getControlNodeLoginUser(), sshKeyFile, null,
                    cmdStr, 10000, 10000, 10 * 60 * 1000);
        } catch (Exception e) {
            throw new CloudRuntimeException(e);
        }
    }

    protected boolean taintControlNodes() {
        StringBuilder commands = new StringBuilder();
        List<KubernetesClusterVmMapVO> vmMapVOList = getKubernetesClusterVMMaps();
        for(KubernetesClusterVmMapVO vmMap :vmMapVOList) {
            if(!vmMap.isControlNode()) {
                continue;
            }
            String name = getKubernetesNodeName(userVmDao.findById(vmMap.getVmId()));
            if (name == null) {
                throw new CloudRuntimeException(String.format("Unable to find the Kubernetes node name of control node VM ID %d of Kubernetes cluster %s",
                        vmMap.getVmId(), kubernetesCluster.getName()));
            }
            String command = String.format("sudo /opt/bin/kubectl annotate node %s cluster-autoscaler.kubernetes.io/scale-down-disabled=true ; ", name);
            commands.append(command);
        }
        int retryCounter = 0;
        while (retryCounter < 3) {
            retryCounter++;
            try {
                File pkFile = getManagementServerSshPublicKeyFile();
                Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
                publicIpAddress = publicIpSshPort.first();
                sshPort = publicIpSshPort.second();

                Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                        pkFile, null, commands.toString(), 10000, 10000, 60000);
                return result.first();
            } catch (Exception e) {
                String msg = String.format("Failed to taint control nodes on : %s : %s", kubernetesCluster.getName(), e.getMessage());
                logMessage(Level.ERROR, msg, e);
            }
            try {
                Thread.sleep(5 * 1000L);
            } catch (InterruptedException ie) {
                logger.error(String.format("Error while attempting to taint nodes on Kubernetes cluster: %s", kubernetesCluster.getName()), ie);
            }
            retryCounter++;
        }
        return false;
    }

    protected boolean isExternalCloudProviderEnabled() {
        KubernetesClusterDetailsVO detail = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), EXTERNAL_CLOUD_PROVIDER_DETAIL);
        return detail != null && Boolean.parseBoolean(detail.getValue());
    }

    protected String replaceKubeletCloudProviderArg(String k8sConfig) {
        return k8sConfig.replace(KUBELET_CLOUD_PROVIDER_ARG_KEY, isExternalCloudProviderEnabled() ? KUBELET_CLOUD_PROVIDER_ARGS : "");
    }

    protected boolean deployProvider() {
        Network network = networkDao.findById(kubernetesCluster.getNetworkId());
        // Since the provider creates IP addresses, don't deploy it unless the underlying network supports it
        if (manager.isDirectAccess(network)) {
            logMessage(Level.INFO, String.format("Skipping adding the provider as %s is not on an isolated network",
                    kubernetesCluster.getName()), null);
            return true;
        }
        File pkFile = getManagementServerSshPublicKeyFile();
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();

        try {
            String command = String.format("sudo %s/%s", scriptPath, deployProviderScriptFilename);
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                    pkFile, null, command, 10000, 10000, 60000);

            // Maybe the file isn't present. Try and copy it
            if (!result.first()) {
                logMessage(Level.INFO, "Provider files missing. Adding them now", null);
                retrieveScriptFiles();
                copyScripts(publicIpAddress, sshPort);

                if (!createCloudStackSecret(keys)) {
                    throw new CloudRuntimeException(String.format("Failed to setup keys for Kubernetes cluster %s", kubernetesCluster.getName()));
                }

                // If at first you don't succeed ...
                result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                        pkFile, null, command, 10000, 10000, 60000);
                if (!result.first()) {
                    throw new CloudRuntimeException(result.second());
                }
            }
            return true;
        } catch (Exception e) {
            String msg = String.format("Failed to deploy kubernetes provider: %s : %s", kubernetesCluster.getName(), e.getMessage());
            logAndThrow(Level.ERROR, msg, e);
            return false;
        }
    }

    protected boolean deployCsiDriver() {
        File pkFile = getManagementServerSshPublicKeyFile();
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();

        try {
            String command = String.format("sudo %s/%s", scriptPath, deployCsiDriverScriptFilename);
            Pair<Boolean, String> result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                    pkFile, null, command, 10000, 10000, 60000);

            // Maybe the file isn't present. Try and copy it
            if (!result.first()) {
                logMessage(Level.INFO, "CSI files missing. Adding them now", null);
                retrieveScriptFiles();
                copyScripts(publicIpAddress, sshPort);

                if (!createCloudStackSecret(keys)) {
                    logTransitStateAndThrow(Level.ERROR, String.format("Failed to setup keys for Kubernetes cluster %s",
                            kubernetesCluster.getName()), kubernetesCluster.getId(), KubernetesCluster.Event.OperationFailed);
                }

                // If at first you don't succeed ...
                result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(),
                        pkFile, null, command, 10000, 10000, 60000);
                if (!result.first()) {
                    throw new CloudRuntimeException(result.second());
                }
            }
            return true;
        } catch (Exception e) {
            String msg = String.format("Failed to deploy kubernetes provider: %s : %s", kubernetesCluster.getName(), e.getMessage());
            logAndThrow(Level.ERROR, msg);
            return false;
        }
    }

    public void setKeys(String[] keys) {
        this.keys = keys;
    }

    protected ServiceOffering getServiceOfferingForNodeTypeOnCluster(KubernetesClusterNodeType nodeType,
                                                                     KubernetesCluster cluster) {
        Long offeringId = null;
        Long defaultOfferingId = cluster.getServiceOfferingId();
        Long controlOfferingId = cluster.getControlNodeServiceOfferingId();
        Long workerOfferingId = cluster.getWorkerNodeServiceOfferingId();
        Long etcdOfferingId = cluster.getEtcdNodeServiceOfferingId();
        if (KubernetesClusterNodeType.CONTROL == nodeType) {
            offeringId = controlOfferingId != null ? controlOfferingId : defaultOfferingId;
        } else if (KubernetesClusterNodeType.WORKER == nodeType) {
            offeringId = workerOfferingId != null ? workerOfferingId : defaultOfferingId;
        } else if (KubernetesClusterNodeType.ETCD == nodeType && cluster.getEtcdNodeCount() != null && cluster.getEtcdNodeCount() > 0) {
            offeringId = etcdOfferingId != null ? etcdOfferingId : defaultOfferingId;
        }

        if (offeringId == null) {
            String msg = String.format("Cannot find a service offering for the %s nodes on the Kubernetes cluster %s", nodeType.name(), cluster.getName());
            logger.error(msg);
            throw new CloudRuntimeException(msg);
        }
        return serviceOfferingDao.findById(offeringId);
    }

    /**
     * A cluster created before 4.21 has no control or worker node template, so it uses the default template, see
     * {@link #getNodeTypeTemplate(Long)}.
     */
    protected boolean isDefaultTemplateUsed() {
        if (kubernetesCluster.getControlNodeTemplateId() == null || kubernetesCluster.getWorkerNodeTemplateId() == null) {
            return true;
        }
        if (Arrays.asList(kubernetesCluster.getControlNodeTemplateId(), kubernetesCluster.getWorkerNodeTemplateId(), kubernetesCluster.getEtcdNodeTemplateId()).contains(kubernetesCluster.getTemplateId())) {
            return true;
        }
        return false;
    }

    /**
     * Detail of a port forwarding rule CKS created, with the cluster's id as its value. It tells the rule from a rule
     * the user created for the same VM and port, which otherwise looks the same.
     */
    public static final String KUBERNETES_CLUSTER_RULE_DETAIL = "kubernetesclusterid";

    protected void markAsClusterRule(final long ruleId) {
        firewallRuleDetailsDao.addDetail(ruleId, KUBERNETES_CLUSTER_RULE_DETAIL, String.valueOf(kubernetesCluster.getId()), false);
    }

    /** Ids of the port forwarding rules this cluster created. Rules created before CKS marked its rules are not among them. */
    protected Set<Long> getClusterRuleIds() {
        return new HashSet<>(firewallRuleDetailsDao.findResourceIdsByNameAndValueIn(KUBERNETES_CLUSTER_RULE_DETAIL,
                new Object[]{String.valueOf(kubernetesCluster.getId())}));
    }

    /**
     * Of the given node SSH rules, the ones the cluster created, for each node that has one. A user's own rule to a
     * node must not be opened or revoked by CKS. The rules of a node with no marked rule, made before CKS marked its
     * rules, are all kept: they can't be told from a user's.
     */
    protected List<PortForwardingRuleVO> filterClusterSshRules(List<PortForwardingRuleVO> rules) {
        if (rules.isEmpty()) {
            return rules;
        }
        Set<Long> clusterRuleIds = getClusterRuleIds();
        Set<Long> markedVmIds = rules.stream().filter(rule -> clusterRuleIds.contains(rule.getId()))
                .map(PortForwardingRuleVO::getVirtualMachineId).collect(Collectors.toSet());
        return rules.stream().filter(rule -> clusterRuleIds.contains(rule.getId()) || !markedVmIds.contains(rule.getVirtualMachineId()))
                .collect(Collectors.toList());
    }

    protected void provisionPublicIpPortForwardingRule(IpAddress publicIp, Network network, Account account,
                                                       final long vmId, final int sourcePort, final int destPort) throws NetworkRuleConflictException, ResourceUnavailableException {
        final long publicIpId = publicIp.getId();
        final long networkId = network.getId();
        final long accountId = account.getId();
        final long domainId = account.getDomainId();
        Nic vmNic = networkModel.getNicInNetwork(vmId, networkId);
        final Ip vmIp = new Ip(vmNic.getIPv4Address());
        PortForwardingRuleVO pfRule = Transaction.execute((TransactionCallbackWithException<PortForwardingRuleVO, NetworkRuleConflictException>) status -> {
            PortForwardingRuleVO newRule =
                    new PortForwardingRuleVO(null, publicIpId,
                            sourcePort, sourcePort,
                            vmIp,
                            destPort, destPort,
                            "tcp", networkId, accountId, domainId, vmId);
            newRule.setDisplay(true);
            newRule.setState(FirewallRule.State.Add);
            newRule = portForwardingRulesDao.persist(newRule);
            markAsClusterRule(newRule.getId());
            return newRule;
        });
        rulesService.applyPortForwardingRules(publicIp.getId(), account);
        if (logger.isInfoEnabled()) {
            logger.info(String.format("Provisioned SSH port forwarding rule: %s from port %d to %d on %s to the VM IP : %s in Kubernetes cluster : %s", pfRule.getUuid(), sourcePort, destPort, publicIp.getAddress().addr(), vmIp.toString(), kubernetesCluster.getName()));
        }
    }

    public String getKubernetesNodeConfig(final String joinIp, final boolean ejectIso, final boolean mountCksIsoOnVR) throws IOException {
        return setNodeJoinValues(getKubernetesNodeConfigWithoutJoinValues(ejectIso, mountCksIsoOnVR), joinIp, joinToken, joinCaCertHash);
    }

    /**
     * The worker node cloud-config with everything but the values a node joins with, which are only known once the
     * join token exists; {@link #setNodeJoinValues} fills those in.
     */
    protected String getKubernetesNodeConfigWithoutJoinValues(final boolean ejectIso, final boolean mountCksIsoOnVR) throws IOException {
        String k8sNodeConfig = readK8sConfigFile("/conf/k8s-node.yml");
        final String sshPubKey = "{{ k8s.ssh.pub.key }}";
        final String ejectIsoKey = "{{ k8s.eject.iso }}";
        final String routerIpKey = "{{ k8s.vr.iso.mounted.ip }}";
        final String installWaitTime = "{{ k8s.install.wait.time }}";
        final String installReattemptsCount = "{{ k8s.install.reattempts.count }}";
        final String k8sVersionKey = "{{ k8s.version }}";

        final Long waitTime = KubernetesClusterService.KubernetesWorkerNodeInstallAttemptWait.value();
        final Long reattempts = KubernetesClusterService.KubernetesWorkerNodeInstallReattempts.value();
        String routerIp = "";
        if (mountCksIsoOnVR) {
            NicVO routerNicOnNetwork = getVirtualRouterNicOnKubernetesClusterNetwork(kubernetesCluster);
            if (Objects.nonNull(routerNicOnNetwork)) {
                routerIp = routerNicOnNetwork.getIPv4Address();
            }
        }
        String pubKey = "- \"" + configurationDao.getValue("ssh.publickey") + "\"";
        String sshKeyPair = kubernetesCluster.getKeyPair();
        if (StringUtils.isNotEmpty(sshKeyPair)) {
            SSHKeyPairVO sshkp = sshKeyPairDao.findByName(owner.getAccountId(), owner.getDomainId(), sshKeyPair);
            if (sshkp != null) {
                pubKey += "\n      - \"" + sshkp.getPublicKey() + "\"";
            }
        }
        k8sNodeConfig = k8sNodeConfig.replace(sshPubKey, pubKey);
        k8sNodeConfig = k8sNodeConfig.replace(ejectIsoKey, String.valueOf(ejectIso));
        k8sNodeConfig = k8sNodeConfig.replace(routerIpKey, routerIp);
        k8sNodeConfig = k8sNodeConfig.replace(installWaitTime, String.valueOf(waitTime));
        k8sNodeConfig = k8sNodeConfig.replace(installReattemptsCount, String.valueOf(reattempts));
        k8sNodeConfig = replaceKubeletCloudProviderArg(k8sNodeConfig);
        KubernetesSupportedVersion version = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        k8sNodeConfig = k8sNodeConfig.replace(k8sVersionKey, version == null ? "" : version.getSemanticVersion());

        k8sNodeConfig = updateKubeConfigWithRegistryDetails(k8sNodeConfig);

        return k8sNodeConfig;
    }

    protected static String setNodeJoinValues(final String k8sNodeConfig, final String joinIp, final String token, final String caCertHash) {
        return k8sNodeConfig.replace("{{ k8s_control_node.join_ip }}", joinIp)
                .replace("{{ k8s_control_node.cluster.token }}", token)
                .replace("{{ k8s_control_node.cluster.ca_cert_hash }}", caCertHash);
    }

    /**
     * Fills the cluster's registry details into a node's cloud-config, when the cluster has them.
     * <p>
     * setup-containerd runs without {@code bash -x}: the trace would write the registry credentials to the cloud-init
     * output log.
     */
    protected String updateKubeConfigWithRegistryDetails(String k8sConfig) {
        String registryUsername = null;
        String registryPassword = null;
        String registryUrl = null;

        List<KubernetesClusterDetailsVO> details = kubernetesClusterDetailsDao.listDetails(kubernetesCluster.getId());
        for (KubernetesClusterDetailsVO detail : details) {
            if (detail.getName().equals(ApiConstants.DOCKER_REGISTRY_USER_NAME)) {
                registryUsername = detail.getValue();
            }
            if (detail.getName().equals(ApiConstants.DOCKER_REGISTRY_PASSWORD)) {
                registryPassword = detail.getValue();
            }
            if (detail.getName().equals(ApiConstants.DOCKER_REGISTRY_URL)) {
                registryUrl = detail.getValue();
            }
        }

        final String registryEnabledKey = "{{ registry.enabled }}";
        boolean registryEnabled = StringUtils.isNoneEmpty(registryUsername, registryPassword, registryUrl);
        k8sConfig = k8sConfig.replace(registryEnabledKey, String.valueOf(registryEnabled));
        if (registryEnabled) {
            // Update runcmd in the cloud-init configuration to run a script that updates the containerd config with provided registry details
            String runCmd = "- bash /opt/bin/setup-containerd";

            String registryEp = registryUrl.split("://")[1];
            final String systemdCgroupCmd = "- sed -i 's/SystemdCgroup = false/SystemdCgroup = true/g' /etc/containerd/config.toml";
            k8sConfig = k8sConfig.replace(systemdCgroupCmd, systemdCgroupCmd + "\n  " + runCmd);
            final String registryUrlKey = "{{registry.url}}";
            final String registryUrlEpKey = "{{registry.url.endpoint}}";
            final String registryAuthKey = "{{registry.token}}";

            k8sConfig = k8sConfig.replace(registryUrlKey, encodeBase64(registryUrl));
            k8sConfig = k8sConfig.replace(registryUrlEpKey, encodeBase64(registryEp));
            k8sConfig = k8sConfig.replace(registryAuthKey, encodeBase64(registryUsername + ":" + registryPassword));
        }
        return k8sConfig;
    }

    /**
     * Base64 keeps any character in a registry value from breaking the cloud-config, the template engine or the shell.
     */
    private static String encodeBase64(String value) {
        return Base64.encodeBase64String(value.getBytes(com.cloud.utils.StringUtils.getPreferredCharset()));
    }

    public Map<Long, Integer> addFirewallRulesForNodes(IpAddress publicIp, int size) throws ManagementServerException {
        Map<Long, Integer> vmIdPortMap = new HashMap<>();
        CallContext.register(CallContext.current(), null);
        try {
            List<KubernetesClusterVmMapVO> clusterVmList = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
            List<KubernetesClusterVmMapVO> externalNodes = clusterVmList.stream().filter(KubernetesClusterVmMapVO::isExternalNode).collect(Collectors.toList());
            int endPort = (CLUSTER_NODES_DEFAULT_START_SSH_PORT + clusterVmList.size() - externalNodes.size() - kubernetesCluster.getEtcdNodeCount().intValue() - 1);
            provisionFirewallRules(publicIp, owner, CLUSTER_NODES_DEFAULT_START_SSH_PORT, endPort);
            if (logger.isInfoEnabled()) {
                logger.info(String.format("Provisioned firewall rule to open up port %d to %d on %s for Kubernetes cluster : %s", CLUSTER_NODES_DEFAULT_START_SSH_PORT, endPort, publicIp.getAddress().addr(), kubernetesCluster.getName()));
            }
            if (!externalNodes.isEmpty()) {
                AtomicInteger additionalNodes = new AtomicInteger(1);
                externalNodes.forEach(externalNode -> {
                    int port = endPort + additionalNodes.get();
                    try {
                        provisionFirewallRules(publicIp, owner, port, port);
                        vmIdPortMap.put(externalNode.getVmId(), port);
                    } catch (NoSuchFieldException | IllegalAccessException | ResourceUnavailableException | NetworkRuleConflictException e) {
                        throw new CloudRuntimeException(String.format("Failed to provision firewall rules for SSH access for the Kubernetes cluster : %s", kubernetesCluster.getName()), e);
                    }
                    additionalNodes.addAndGet(1);
                });
            }
        } catch (NoSuchFieldException | IllegalAccessException | ResourceUnavailableException | NetworkRuleConflictException e) {
            throw new ManagementServerException(String.format("Failed to provision firewall rules for SSH access for the Kubernetes cluster : %s", kubernetesCluster.getName()), e);
        } finally {
            CallContext.unregister();
        }
        return vmIdPortMap;
    }

    protected void provisionFirewallRules(final IpAddress publicIp, final Account account, int startPort, int endPort) throws NoSuchFieldException,
            IllegalAccessException, ResourceUnavailableException, NetworkRuleConflictException {
        List<String> sourceCidrList = new ArrayList<String>();
        sourceCidrList.add("0.0.0.0/0");

        CreateFirewallRuleCmd rule = new CreateFirewallRuleCmd();
        rule = ComponentContext.inject(rule);

        Field addressField = rule.getClass().getDeclaredField("ipAddressId");
        addressField.setAccessible(true);
        addressField.set(rule, publicIp.getId());

        Field protocolField = rule.getClass().getDeclaredField("protocol");
        protocolField.setAccessible(true);
        protocolField.set(rule, "TCP");

        Field startPortField = rule.getClass().getDeclaredField("publicStartPort");
        startPortField.setAccessible(true);
        startPortField.set(rule, startPort);

        Field endPortField = rule.getClass().getDeclaredField("publicEndPort");
        endPortField.setAccessible(true);
        endPortField.set(rule, endPort);

        Field cidrField = rule.getClass().getDeclaredField("cidrlist");
        cidrField.setAccessible(true);
        cidrField.set(rule, sourceCidrList);

        firewallService.createIngressFirewallRule(rule);
        firewallService.applyIngressFwRules(publicIp.getId(), account);
    }

    protected NicVO getVirtualRouterNicOnKubernetesClusterNetwork(KubernetesCluster kubernetesCluster) {
        long networkId = kubernetesCluster.getNetworkId();
        NetworkVO kubernetesClusterNetwork = networkDao.findById(networkId);
        if (kubernetesClusterNetwork == null) {
            logAndThrow(Level.ERROR, String.format("Cannot find network %s set on Kubernetes Cluster %s", networkId, kubernetesCluster.getName()));
        }
        NicVO routerNicOnNetwork = nicDao.findByNetworkIdAndType(networkId, VirtualMachine.Type.DomainRouter);
        if (routerNicOnNetwork == null) {
            logAndThrow(Level.ERROR, String.format("Cannot find a Virtual Router on Kubernetes Cluster %s network %s", kubernetesCluster.getName(), kubernetesClusterNetwork.getName()));
        }
        return routerNicOnNetwork;
    }

    protected Map<Long, Integer> getVmPortMap() {
        List<KubernetesClusterVmMapVO> clusterVmList = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
        List<KubernetesClusterVmMapVO> externalNodes = clusterVmList.stream().filter(KubernetesClusterVmMapVO::isExternalNode).collect(Collectors.toList());
        Map<Long, Integer> vmIdPortMap = new HashMap<>();
        int defaultNodesCount = clusterVmList.size() - externalNodes.size();
        AtomicInteger i = new AtomicInteger(0);
        externalNodes.forEach(node -> {
            vmIdPortMap.put(node.getVmId(), CLUSTER_NODES_DEFAULT_START_SSH_PORT + defaultNodesCount + i.get());
            i.addAndGet(1);
        });
        return vmIdPortMap;
    }

    public Long getExplicitAffinityGroup(Long domainId, Long accountId) {
        AffinityGroupVO groupVO = null;
        if (Objects.nonNull(accountId)) {
            groupVO = affinityGroupDao.findByAccountAndType(accountId, "ExplicitDedication");
        }
        if (Objects.isNull(groupVO)) {
            groupVO = affinityGroupDao.findDomainLevelGroupByType(domainId, "ExplicitDedication");
        }
        if (Objects.nonNull(groupVO)) {
            return groupVO.getId();
        }
        return null;
    }
}
