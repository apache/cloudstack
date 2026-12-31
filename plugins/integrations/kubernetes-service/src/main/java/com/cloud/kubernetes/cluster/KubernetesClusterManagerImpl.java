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
package com.cloud.kubernetes.cluster;

import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.CONTROL;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.DEFAULT;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.ETCD;
import static com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType.WORKER;
import static com.cloud.utils.NumbersUtil.toHumanReadableSize;
import static com.cloud.vm.UserVmManager.AllowUserExpungeRecoverVm;

import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import com.cloud.configuration.Resource;
import com.cloud.user.ResourceLimitService;
import org.apache.cloudstack.acl.ApiKeyPairVO;
import org.apache.cloudstack.acl.ControlledEntity;
import org.apache.cloudstack.acl.Role;
import org.apache.cloudstack.acl.RolePermissionEntity;
import org.apache.cloudstack.acl.RoleService;
import org.apache.cloudstack.acl.RoleType;
import org.apache.cloudstack.acl.Rule;
import org.apache.cloudstack.acl.SecurityChecker;
import org.apache.cloudstack.affinity.AffinityGroupService;
import org.apache.cloudstack.affinity.AffinityGroupVO;
import org.apache.cloudstack.affinity.AffinityProcessorBase;
import org.apache.cloudstack.affinity.dao.AffinityGroupDao;
import org.apache.cloudstack.affinity.dao.AffinityGroupVMMapDao;
import org.apache.cloudstack.annotation.AnnotationService;
import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiConstants.VMDetails;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.ResponseObject.ResponseView;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.command.user.address.AssociateIPAddrCmd;
import org.apache.cloudstack.api.command.user.address.DisassociateIPAddrCmd;
import org.apache.cloudstack.api.command.user.address.ListPublicIpAddressesCmd;
import org.apache.cloudstack.api.command.user.firewall.CreateFirewallRuleCmd;
import org.apache.cloudstack.api.command.user.firewall.DeleteFirewallRuleCmd;
import org.apache.cloudstack.api.command.user.firewall.ListFirewallRulesCmd;
import org.apache.cloudstack.api.command.user.firewall.UpdateFirewallRuleCmd;
import org.apache.cloudstack.api.command.user.job.QueryAsyncJobResultCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.AddNodesToKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.AddVirtualMachinesToKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.CreateKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.DeleteKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.GetKubernetesClusterConfigCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.ListKubernetesClustersCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.RemoveNodesFromKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.RemoveVirtualMachinesFromKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.ScaleKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.StartKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.StopKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.UpdateKubernetesClusterAffinityGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.UpgradeKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.CreateKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.DeleteKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.ListKubernetesClusterNodeGroupsCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.ScaleKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.UpdateKubernetesClusterNodeCmd;
import org.apache.cloudstack.api.command.user.kubernetes.nodegroup.UpdateKubernetesClusterNodeGroupCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.AssignToLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.CreateLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.DeleteLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.ListLoadBalancerRuleInstancesCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.ListLoadBalancerRulesCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.RemoveFromLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.UpdateLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.network.CreateNetworkACLCmd;
import org.apache.cloudstack.api.command.user.network.DeleteNetworkACLCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworkACLsCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworksCmd;
import org.apache.cloudstack.api.command.user.snapshot.CreateSnapshotCmd;
import org.apache.cloudstack.api.command.user.snapshot.DeleteSnapshotCmd;
import org.apache.cloudstack.api.command.user.snapshot.ListSnapshotsCmd;
import org.apache.cloudstack.api.command.user.vm.ListVMsCmd;
import org.apache.cloudstack.api.command.user.volume.AttachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.CreateVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DeleteVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DetachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.ListVolumesCmd;
import org.apache.cloudstack.api.command.user.volume.ResizeVolumeCmd;
import org.apache.cloudstack.api.response.KubernetesClusterConfigResponse;
import org.apache.cloudstack.api.response.KubernetesClusterNodeGroupResponse;
import org.apache.cloudstack.api.response.KubernetesClusterNodeResponse;
import org.apache.cloudstack.api.response.KubernetesClusterResponse;
import org.apache.cloudstack.api.response.KubernetesUserVmResponse;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.api.response.RemoveVirtualMachinesFromKubernetesClusterResponse;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.apache.cloudstack.config.ApiServiceConfiguration;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import org.apache.cloudstack.network.RoutedIpv4Manager;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.logging.log4j.Level;

import com.cloud.api.ApiDBUtils;
import com.cloud.api.ApiResponseHelper;
import com.cloud.api.query.dao.NetworkOfferingJoinDao;
import com.cloud.api.query.dao.TemplateJoinDao;
import com.cloud.api.query.dao.UserVmJoinDao;
import com.cloud.api.query.vo.NetworkOfferingJoinVO;
import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.bgp.BGPService;
import com.cloud.capacity.CapacityManager;
import com.cloud.dc.ClusterDetailsDao;
import com.cloud.dc.ClusterDetailsVO;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.DedicatedResourceVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.DedicatedResourceDao;
import com.cloud.deploy.DeployDestination;
import com.cloud.event.ActionEvent;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InsufficientServerCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ManagementServerException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.kubernetes.cluster.KubernetesServiceHelper.KubernetesClusterNodeType;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterActionWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterAddWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterDestroyWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterNodeGroupWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterRemoveWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterScaleWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterStartWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterStopWorker;
import com.cloud.kubernetes.cluster.actionworkers.KubernetesClusterUpgradeWorker;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterAffinityGroupMapDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterDetailsDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterNodeGroupDao;
import com.cloud.kubernetes.cluster.dao.KubernetesClusterVmMapDao;
import com.cloud.kubernetes.cluster.utils.KubernetesClusterNodeGroupUtil;
import com.cloud.kubernetes.version.KubernetesSupportedVersion;
import com.cloud.kubernetes.version.KubernetesSupportedVersionVO;
import com.cloud.kubernetes.version.KubernetesVersionManagerImpl;
import com.cloud.kubernetes.version.dao.KubernetesSupportedVersionDao;
import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.Network.Service;
import com.cloud.network.NetworkModel;
import com.cloud.network.NetworkService;
import com.cloud.network.Networks;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.NsxProviderDao;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.network.element.NsxProviderVO;
import com.cloud.network.router.NetworkHelper;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.FirewallRuleVO;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.network.security.SecurityGroup;
import com.cloud.network.security.SecurityGroupManager;
import com.cloud.network.security.SecurityGroupService;
import com.cloud.network.security.SecurityRule;
import com.cloud.network.vpc.NetworkACL;
import com.cloud.offering.NetworkOffering;
import com.cloud.offering.ServiceOffering;
import com.cloud.offerings.NetworkOfferingServiceMapVO;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.offerings.dao.NetworkOfferingServiceMapDao;
import com.cloud.org.Cluster;
import com.cloud.org.Grouping;
import com.cloud.projects.Project;
import com.cloud.projects.ProjectAccount;
import com.cloud.projects.ProjectManager;
import com.cloud.resource.ResourceManager;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.LaunchPermissionVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.dao.LaunchPermissionDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.template.TemplateApiService;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.AccountService;
import com.cloud.user.AccountVO;
import com.cloud.user.SSHKeyPairVO;
import com.cloud.user.User;
import com.cloud.user.UserAccount;
import com.cloud.user.UserDataVO;
import com.cloud.user.UserVO;
import com.cloud.user.dao.AccountDao;
import com.cloud.user.dao.SSHKeyPairDao;
import com.cloud.user.dao.UserDao;
import com.cloud.user.dao.UserDataDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.UuidUtils;
import com.cloud.utils.component.ComponentContext;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionCallbackNoReturn;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.NicVO;
import com.cloud.vm.UserVmService;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.VMInstanceDao;

public class KubernetesClusterManagerImpl extends ManagerBase implements KubernetesClusterService {

    private static final String DEFAULT_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME = "DefaultNetworkOfferingforKubernetesService";
    private static final List<Class<?>> PROJECT_KUBERNETES_ACCOUNT_ROLE_ALLOWED_APIS = Arrays.asList(
            QueryAsyncJobResultCmd.class,
            ListVMsCmd.class,
            ListVolumesCmd.class,
            CreateVolumeCmd.class,
            DeleteVolumeCmd.class,
            AttachVolumeCmd.class,
            DetachVolumeCmd.class,
            ResizeVolumeCmd.class,
            ListNetworksCmd.class,
            CreateSnapshotCmd.class,
            ListSnapshotsCmd.class,
            DeleteSnapshotCmd.class,
            ListPublicIpAddressesCmd.class,
            AssociateIPAddrCmd.class,
            DisassociateIPAddrCmd.class,
            ListLoadBalancerRulesCmd.class,
            CreateLoadBalancerRuleCmd.class,
            UpdateLoadBalancerRuleCmd.class,
            DeleteLoadBalancerRuleCmd.class,
            AssignToLoadBalancerRuleCmd.class,
            RemoveFromLoadBalancerRuleCmd.class,
            ListLoadBalancerRuleInstancesCmd.class,
            ListFirewallRulesCmd.class,
            CreateFirewallRuleCmd.class,
            UpdateFirewallRuleCmd.class,
            DeleteFirewallRuleCmd.class,
            ListNetworkACLsCmd.class,
            CreateNetworkACLCmd.class,
            DeleteNetworkACLCmd.class,
            ListKubernetesClustersCmd.class,
            ScaleKubernetesClusterCmd.class,
            ListKubernetesClusterNodeGroupsCmd.class,
            ScaleKubernetesClusterNodeGroupCmd.class
    );
    private static final String PROJECT_KUBERNETES_ACCOUNT_FIRST_NAME = "Kubernetes";
    private static final String PROJECT_KUBERNETES_ACCOUNT_LAST_NAME = "Service User";
    private static final String DEFAULT_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT = "Network Offering used for CloudStack Kubernetes service";
    private static final String DEFAULT_NSX_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME = "DefaultNSXNetworkOfferingforKubernetesService";
    private static final String DEFAULT_NSX_VPC_TIER_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME = "DefaultNSXVPCNetworkOfferingforKubernetesService";
    private static final String DEFAULT_NSX_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT = "Network Offering for NSX CloudStack Kubernetes Service";
    private static final String DEFAULT_NSX_VPC_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT = "Network Offering for NSX CloudStack Kubernetes service on VPC";
    private static final String DEFAULT_NETRIS_VPC_TIER_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME = "DefaultNetrisVPCNetworkOfferingforKubernetesService";
    private static final String DEFAULT_NETRIS_VPC_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT = "Network Offering for Netris CloudStack Kubernetes Service on VPC";

    protected StateMachine2<KubernetesCluster.State, KubernetesCluster.Event, KubernetesCluster> _stateMachine = KubernetesCluster.State.getStateMachine();

    protected final static List<String> CLUSTER_NODES_TYPES_LIST = Arrays.asList(WORKER.name(), CONTROL.name(), ETCD.name());
    private static final Set<VirtualMachine.State> GONE_VM_STATES = EnumSet.of(VirtualMachine.State.Destroyed,
            VirtualMachine.State.Expunging, VirtualMachine.State.Error);

    /**
     * Locks of a Kubernetes cluster: the node groups lock serializes the start and completion of the operations on
     * its node groups and the start of the operations on the cluster itself, the network rules lock the updates of its
     * SSH rules and the autoscaler lock the deployments of its cluster autoscaler
     */
    public static final String NODE_GROUPS_LOCK = "NodeGroups";
    public static final String NETWORK_RULES_LOCK = "NetworkRules";
    public static final String AUTOSCALER_LOCK = "Autoscaler";
    protected static final int KUBERNETES_CLUSTER_LOCK_TIMEOUT = 600;
    // Set by the database upgrade for the clusters whose existing worker nodes do not have the node group label yet
    protected static final String DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL = "defaultNodeGroupLabelPending";
    private static final long DEFAULT_NODE_GROUP_LABEL_INTERVAL = 600;
    private static final long DEFAULT_NODE_GROUP_LABEL_MAX_INTERVAL = 24 * 3600;
    // ID of the template whose launch permission is relied on by the operation in progress on the cluster itself
    protected static final String TEMPLATE_PERMISSION_HELD_DETAIL = "templateLaunchPermissionHeld";
    // States of a cluster while an operation is in progress on it
    private static final List<KubernetesCluster.State> CLUSTER_OPERATION_STATES = List.of(KubernetesCluster.State.Starting,
            KubernetesCluster.State.Stopping, KubernetesCluster.State.Scaling, KubernetesCluster.State.ScalingStoppedCluster,
            KubernetesCluster.State.Upgrading, KubernetesCluster.State.Importing, KubernetesCluster.State.RemovingNodes,
            KubernetesCluster.State.Recovering, KubernetesCluster.State.Destroying);
    private static final List<KubernetesCluster.State> TEMPLATE_PERMISSION_CLUSTER_STATES = List.of(KubernetesCluster.State.Starting,
            KubernetesCluster.State.Scaling, KubernetesCluster.State.ScalingStoppedCluster);

    ScheduledExecutorService _gcExecutor;
    ScheduledExecutorService _stateScanner;
    ScheduledExecutorService _nodeGroupExecutor;

    // IDs of the node groups whose operation in progress is run by this management server
    private final Set<Long> runningNodeGroupOperations = ConcurrentHashMap.newKeySet();

    @Inject
    public KubernetesClusterDao kubernetesClusterDao;
    @Inject
    public KubernetesClusterVmMapDao kubernetesClusterVmMapDao;
    @Inject
    public KubernetesClusterDetailsDao kubernetesClusterDetailsDao;
    @Inject
    public KubernetesClusterAffinityGroupMapDao kubernetesClusterAffinityGroupMapDao;
    @Inject
    public KubernetesClusterNodeGroupDao kubernetesClusterNodeGroupDao;
    @Inject
    protected LaunchPermissionDao launchPermissionDao;
    @Inject
    public KubernetesSupportedVersionDao kubernetesSupportedVersionDao;
    @Inject
    protected SSHKeyPairDao sshKeyPairDao;
    @Inject
    protected DataCenterDao dataCenterDao;
    @Inject
    protected ClusterDao clusterDao;
    @Inject
    protected ClusterDetailsDao clusterDetailsDao;
    @Inject
    protected HostDao hostDao;
    @Inject
    protected AffinityGroupDao affinityGroupDao;
    @Inject
    protected AffinityGroupVMMapDao affinityGroupVMMapDao;
    @Inject
    protected AffinityGroupService affinityGroupService;
    @Inject
    protected ServiceOfferingDao serviceOfferingDao;
    @Inject
    protected UserDataDao userDataDao;
    @Inject
    protected VMTemplateDao templateDao;
    @Inject
    protected TemplateJoinDao templateJoinDao;
    @Inject
    protected DedicatedResourceDao dedicatedResourceDao;
    @Inject
    protected AccountDao accountDao;
    @Inject
    protected AccountService accountService;
    @Inject
    protected AccountManager accountManager;
    @Inject
    protected UserDao userDao;
    @Inject
    protected VMInstanceDao vmInstanceDao;
    @Inject
    protected UserVmJoinDao userVmJoinDao;
    @Inject
    protected NetworkOfferingDao networkOfferingDao;
    @Inject
    protected NetworkOfferingJoinDao networkOfferingJoinDao;
    @Inject
    protected NetworkOfferingServiceMapDao networkOfferingServiceMapDao;
    @Inject
    protected NetworkService networkService;
    @Inject
    protected NetworkModel networkModel;
    @Inject
    protected PhysicalNetworkDao physicalNetworkDao;
    @Inject
    protected NetworkOrchestrationService networkMgr;
    @Inject
    protected NetworkDao networkDao;
    @Inject
    protected IPAddressDao ipAddressDao;
    @Inject
    protected CapacityManager capacityManager;
    @Inject
    protected ResourceManager resourceManager;
    @Inject
    protected FirewallRulesDao firewallRulesDao;
    @Inject
    private AnnotationDao annotationDao;
    @Inject
    private SecurityGroupManager securityGroupManager;
    @Inject
    public SecurityGroupService securityGroupService;
    @Inject
    public NetworkHelper networkHelper;
    @Inject
    private NsxProviderDao nsxProviderDao;
    @Inject
    private NicDao nicDao;
    @Inject
    private UserVmService userVmService;
    @Inject
    private TemplateApiService templateService;
    @Inject
    private PortForwardingRulesDao pfRuleDao;
    @Inject
    RoutedIpv4Manager routedIpv4Manager;
    @Inject
    private BGPService bgpService;
    @Inject
    public ProjectManager projectManager;
    @Inject
    RoleService roleService;
    @Inject
    ResourceLimitService resourceLimitService;

    private void logMessage(final Level logLevel, final String message, final Exception e) {
        if (logLevel == Level.WARN) {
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

    private void logTransitStateAndThrow(final Level logLevel, final String message, final Long kubernetesClusterId, final KubernetesCluster.Event event, final Exception e) throws CloudRuntimeException {
        logMessage(logLevel, message, e);
        if (kubernetesClusterId != null && event != null) {
            stateTransitTo(kubernetesClusterId, event);
        }
        if (e == null) {
            throw new CloudRuntimeException(message);
        }
        throw new CloudRuntimeException(message, e);
    }

    private void logAndThrow(final Level logLevel, final String message) throws CloudRuntimeException {
        logTransitStateAndThrow(logLevel, message, null, null, null);
    }

    private void logAndThrow(final Level logLevel, final String message, final Exception ex) throws CloudRuntimeException {
        logTransitStateAndThrow(logLevel, message, null, null, ex);
    }

    private boolean isKubernetesServiceNetworkOfferingConfigured(DataCenter zone, Long networkId) {
        // Check network offering
        String networkOfferingName = KubernetesClusterNetworkOffering.value();
        if (StringUtils.isEmpty(networkOfferingName) && networkId == null) {
            logger.warn("Global setting: {} is empty. Admin has not yet specified the network offering to be used for provisioning isolated network for the cluster nor has a pre-created network been passed", KubernetesClusterNetworkOffering.key());
            return false;
        }
        NetworkOfferingVO networkOffering = null;
        if (networkId != null) {
            NetworkVO network = networkDao.findById(networkId);
            if (network == null) {
                logger.warn("Unable to find the network with ID: {} passed for the Kubernetes cluster", networkId);
                return false;
            }
            if (isDirectAccess(network)) {
                return true;
            }
            networkOffering = networkOfferingDao.findById(network.getNetworkOfferingId());
            if (networkOffering == null) {
                logger.warn("Unable to find the network offering of the network: {} ({}) to be used for provisioning Kubernetes cluster", network.getName(), network.getUuid());
                return false;
            }
        } else if (StringUtils.isNotEmpty(networkOfferingName)) {
            networkOffering = networkOfferingDao.findByUniqueName(networkOfferingName);
            if (networkOffering == null) {
                logger.warn("Unable to find the network offering: {} to be used for provisioning Kubernetes cluster", networkOfferingName);
                return false;
            }
        }

        if (networkOffering.getState() == NetworkOffering.State.Disabled) {
            logger.warn("Network offering: {} is not enabled", networkOffering);
            return false;
        }
        List<String> services = networkOfferingServiceMapDao.listServicesForNetworkOffering(networkOffering.getId());
        if (services == null || services.isEmpty() || !services.contains("SourceNat")) {
            logger.warn("Network offering: {} does not have necessary services to provision Kubernetes cluster", networkOffering);
            return false;
        }
        if (!networkOffering.isForVpc() && !networkOffering.isEgressDefaultPolicy()) {
            logger.warn("Network offering: {} has egress default policy turned off should be on to provision Kubernetes cluster", networkOffering);
            return false;
        }
        boolean offeringAvailableForZone = false;
        List<NetworkOfferingJoinVO> networkOfferingJoinVOs = networkOfferingJoinDao.findByZoneId(zone.getId(), true);
        for (NetworkOfferingJoinVO networkOfferingJoinVO : networkOfferingJoinVOs) {
            if (networkOffering.getId() == networkOfferingJoinVO.getId()) {
                offeringAvailableForZone = true;
                break;
            }
        }
        if (!offeringAvailableForZone) {
            logger.warn("Network offering: {} is not available for zone: {}", networkOffering, zone);
            return false;
        }
        long physicalNetworkId = networkModel.findPhysicalNetworkId(zone.getId(), networkOffering.getTags(), networkOffering.getTrafficType());
        PhysicalNetwork physicalNetwork = physicalNetworkDao.findById(physicalNetworkId);
        if (physicalNetwork == null) {
            logger.warn(String.format("Unable to find physical network with tag: %s", networkOffering.getTags()));
            return false;
        }
        return true;
    }

    private boolean isKubernetesServiceConfigured(DataCenter zone, Long networkId) {
        if (!isKubernetesServiceNetworkOfferingConfigured(zone, networkId)) {
            return false;
        }
        return true;
    }

    private IpAddress getSourceNatIp(Network network) {
        List<? extends IpAddress> addresses = networkModel.listPublicIpsAssignedToGuestNtwk(network.getId(), true);
        if (CollectionUtils.isEmpty(addresses)) {
            return null;
        }
        for (IpAddress address : addresses) {
            if (address.isSourceNat()) {
                return address;
            }
        }
        return null;
    }

    public VMTemplateVO getKubernetesServiceTemplate(DataCenter dataCenter, Hypervisor.HypervisorType hypervisorType, Map<String, Long> templateNodeTypeMap, KubernetesClusterNodeType nodeType,
                                                     KubernetesSupportedVersion clusterKubernetesVersion) {
        String systemVMPreferredArchitecture = ResourceManager.SystemVmPreferredArchitecture.valueIn(dataCenter.getId());
        VMTemplateVO cksIso = clusterKubernetesVersion != null ?
                templateDao.findById(clusterKubernetesVersion.getIsoId()) :
                null;
        String preferredArchitecture = getCksClusterPreferredArch(systemVMPreferredArchitecture, cksIso);
        VMTemplateVO template = templateDao.findSystemVMReadyTemplate(dataCenter.getId(), hypervisorType, preferredArchitecture);
        if (DataCenter.Type.Edge.equals(dataCenter.getType()) && template != null && !template.isDirectDownload()) {
            logger.debug(String.format("Template %s can not be used for edge zone %s", template, dataCenter));
            template = templateDao.findRoutingTemplate(hypervisorType, networkHelper.getHypervisorRouterTemplateConfigMap().get(hypervisorType).valueIn(dataCenter.getId()));
        }
        switch (nodeType) {
            case CONTROL:
            case ETCD:
            case WORKER:
                VMTemplateVO nodeTemplate = Objects.nonNull(templateNodeTypeMap) ? templateDao.findById(templateNodeTypeMap.getOrDefault(nodeType.name(), 0L)) : template;
                template = Objects.nonNull(nodeTemplate) ? nodeTemplate : template;
                if (Objects.isNull(template)) {
                    throwDefaultCksTemplateNotFound(dataCenter.getUuid());
                }
                return template;
            default:
                if (Objects.isNull(template)) {
                    throwDefaultCksTemplateNotFound(dataCenter.getUuid());
                }
                return template;
        }
    }

    public void throwDefaultCksTemplateNotFound(String datacenterId) {
        throw new CloudRuntimeException("Not able to find the System or Routing template in ready state for the zone " + datacenterId);
    }

    protected String getCksClusterPreferredArch(String systemVMPreferredArchitecture, VMTemplateVO cksIso) {
        if (cksIso == null) {
            return systemVMPreferredArchitecture;
        }
        String cksIsoArchName = cksIso.getArch().getType();
        return cksIsoArchName.equals(systemVMPreferredArchitecture) ? systemVMPreferredArchitecture : cksIsoArchName;
    }

    protected void validateIsolatedNetworkIpRules(long ipId, FirewallRule.Purpose purpose, Network network, int clusterTotalNodeCount) {
        List<FirewallRuleVO> rules = firewallRulesDao.listByIpPurposeProtocolAndNotRevoked(ipId, purpose, NetUtils.TCP_PROTO);
        for (FirewallRuleVO rule : rules) {
            int startPort = ObjectUtils.defaultIfNull(rule.getSourcePortStart(), 1);
            int endPort = ObjectUtils.defaultIfNull(rule.getSourcePortEnd(), NetUtils.PORT_RANGE_MAX);
            if (logger.isDebugEnabled()) {
                logger.debug("Validating rule with purpose: {} for network: {} with ports: {}-{}", purpose.toString(), network, startPort, endPort);
            }
            if (startPort <= KubernetesClusterActionWorker.CLUSTER_API_PORT && KubernetesClusterActionWorker.CLUSTER_API_PORT <= endPort) {
                throw new InvalidParameterValueException(String.format("Network: %s has conflicting %s rules to provision Kubernetes cluster for API access", network, purpose.toString().toLowerCase()));
            }
            int expectedSshStart = KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_START_SSH_PORT;
            int expectedSshEnd = expectedSshStart + clusterTotalNodeCount - 1;
            if (Math.max(expectedSshStart, startPort) <= Math.min(expectedSshEnd, endPort)) {
                throw new InvalidParameterValueException(String.format("Network: %s has conflicting %s rules to provision Kubernetes cluster for node VM SSH access", network, purpose.toString().toLowerCase()));
            }
        }
    }

    private void validateIsolatedNetwork(Network network, int clusterTotalNodeCount) {
        if (!Network.GuestType.Isolated.equals(network.getGuestType())) {
            return;
        }
        if (Network.State.Allocated.equals(network.getState())) { // Allocated networks won't have IP and rules
            return;
        }
        IpAddress sourceNatIp = getSourceNatIp(network);
        if (sourceNatIp == null) {
            throw new InvalidParameterValueException(String.format("Network ID: %s does not have a source NAT IP associated with it. To provision a Kubernetes Cluster, source NAT IP is required", network.getUuid()));
        }
        validateIsolatedNetworkIpRules(sourceNatIp.getId(), FirewallRule.Purpose.Firewall, network, clusterTotalNodeCount);
        validateIsolatedNetworkIpRules(sourceNatIp.getId(), FirewallRule.Purpose.PortForwarding, network, clusterTotalNodeCount);
    }

    public boolean isNetrisNetwork(Network network) {
        return networkModel.isProviderSupportServiceInNetwork(
                network.getId(), Service.Lb, Network.Provider.Netris);
    }

    protected void validateNetrisNetwork(Network network) {
        if (network.getVpcId() == null) {
            throw new InvalidParameterValueException(String.format(
                    "Netris Kubernetes provider supports only VPC networks / tiers. " +
                            "Network '%s' (id: %s) is not part of a VPC. " +
                            "Please create the cluster within a VPC tier.",
                    network.getName(), network.getUuid()));
        }
    }

    protected void validateVpcTier(Network network) {
        if (Network.State.Allocated.equals(network.getState())) { // Allocated networks won't have IP and rules
            return;
        }
        if (network.getNetworkACLId() == NetworkACL.DEFAULT_DENY) {
            throw new InvalidParameterValueException(String.format("Network ID: %s can not be used for Kubernetes cluster as it uses default deny ACL", network.getUuid()));
        }
    }

    private void validateNetwork(Network network, int clusterTotalNodeCount) {
        NetworkOffering networkOffering = networkOfferingDao.findById(network.getNetworkOfferingId());
        if (networkOffering.isSystemOnly()) {
            throw new InvalidParameterValueException(String.format("Network ID: %s is for system use only", network.getUuid()));
        }
        if (!networkModel.areServicesSupportedInNetwork(network.getId(), Service.UserData)) {
            throw new InvalidParameterValueException(String.format("Network ID: %s does not support userdata that is required for Kubernetes cluster", network.getUuid()));
        }
        if (!networkModel.areServicesSupportedInNetwork(network.getId(), Service.Dhcp)) {
            throw new InvalidParameterValueException(String.format("Network ID: %s does not support DHCP that is required for Kubernetes cluster", network.getUuid()));
        }
        if (routedIpv4Manager.isRoutedNetwork(network)) {
            logger.debug("No need to add firewall and port forwarding rules for ROUTED network. Assume the VMs are reachable.");
            return;
        }
        Long vpcId = network.getVpcId();
        if (vpcId == null && !networkModel.areServicesSupportedInNetwork(network.getId(), Service.Firewall)) {
            throw new InvalidParameterValueException(String.format("Network ID: %s does not support firewall that is required for Kubernetes cluster", network.getUuid()));
        }
        if (!networkModel.areServicesSupportedInNetwork(network.getId(), Service.PortForwarding)) {
            throw new InvalidParameterValueException(String.format("Network ID: %s does not support port forwarding that is required for Kubernetes cluster", network.getUuid()));
        }
        if (network.getVpcId() != null) {
            validateVpcTier(network);
            return;
        }
        validateIsolatedNetwork(network, clusterTotalNodeCount);
    }

    protected void validateServiceOffering(final ServiceOffering serviceOffering, final KubernetesSupportedVersion version) throws InvalidParameterValueException {
        if (serviceOffering.isDynamic()) {
            throw new InvalidParameterValueException(String.format("Custom service offerings are not supported for creating clusters, service offering ID: %s", serviceOffering.getUuid()));
        }
        if (serviceOffering.getCpu() < MIN_KUBERNETES_CLUSTER_NODE_CPU || serviceOffering.getRamSize() < MIN_KUBERNETES_CLUSTER_NODE_RAM_SIZE) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster cannot be created with service offering ID: %s, Kubernetes cluster Template needs minimum %d vCPUs and %d MB RAM", serviceOffering.getUuid(), MIN_KUBERNETES_CLUSTER_NODE_CPU, MIN_KUBERNETES_CLUSTER_NODE_RAM_SIZE));
        }
        if (serviceOffering.getCpu() < version.getMinimumCpu()) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster cannot be created with service offering ID: %s, Kubernetes version ID: %s needs minimum %d vCPUs", serviceOffering.getUuid(), version.getUuid(), version.getMinimumCpu()));
        }
        if (serviceOffering.getRamSize() < version.getMinimumRamSize()) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster cannot be created with service offering ID: %s, associated Kubernetes version ID: %s needs minimum %d MB RAM", serviceOffering.getUuid(), version.getUuid(), version.getMinimumRamSize()));
        }
    }

    private void validateDockerRegistryParams(final String dockerRegistryUserName,
                                              final String dockerRegistryPassword,
                                              final String dockerRegistryUrl) {
        // if no params related to docker registry specified then nothing to validate so return true
        if ((dockerRegistryUserName == null || dockerRegistryUserName.isEmpty()) &&
                (dockerRegistryPassword == null || dockerRegistryPassword.isEmpty()) &&
                (dockerRegistryUrl == null || dockerRegistryUrl.isEmpty())) {
            return;
        }

        // all params related to docker registry must be specified or nothing
        if (!((dockerRegistryUserName != null && !dockerRegistryUserName.isEmpty()) &&
                (dockerRegistryPassword != null && !dockerRegistryPassword.isEmpty()) &&
                (dockerRegistryUrl != null && !dockerRegistryUrl.isEmpty()))) {

            throw new InvalidParameterValueException("All the docker private registry parameters (username, password, url) required are specified");
        }

        try {
            URL url = new URL(dockerRegistryUrl);
        } catch (MalformedURLException e) {
            throw new InvalidParameterValueException("Invalid docker registry url specified");
        }
    }

    public Long getExplicitAffinityGroup(Long domainId) {
        AffinityGroupVO groupVO = affinityGroupDao.findDomainLevelGroupByType(domainId, "ExplicitDedication");
        if (Objects.nonNull(groupVO)) {
            return groupVO.getId();
        }
        return null;
    }

    private DeployDestination plan(final long nodesCount, final DataCenter zone, final ServiceOffering offering,
                                   final Long domainId, final Long accountId, Hypervisor.HypervisorType hypervisorType) throws InsufficientServerCapacityException {
        final int cpu_requested = offering.getCpu() * offering.getSpeed();
        final long ram_requested = offering.getRamSize() * 1024L * 1024L;
        boolean useDedicatedHosts = false;
        Long group = getExplicitAffinityGroup(domainId);
        List<HostVO> hosts = new ArrayList<>();
        if (Objects.nonNull(group)) {
            List<DedicatedResourceVO> dedicatedHosts = new ArrayList<>();
            if (Objects.nonNull(accountId)) {
                dedicatedHosts = dedicatedResourceDao.listByAccountId(accountId);
            } else if (Objects.nonNull(domainId)) {
                dedicatedHosts = dedicatedResourceDao.listByDomainId(domainId);
            }
            for (DedicatedResourceVO dedicatedResource : dedicatedHosts) {
                hosts.addAll(getHostsForDedicatedResource(dedicatedResource, zone));
                useDedicatedHosts = true;
            }
        }
        if (hosts.isEmpty()) {
            hosts = resourceManager.listAllHostsInOneZoneByType(Host.Type.Routing, zone.getId());
        }
        if (hypervisorType != null) {
            hosts = hosts.stream().filter(x -> x.getHypervisorType() == hypervisorType).collect(Collectors.toList());
        }
        final Map<String, Pair<HostVO, Integer>> hosts_with_resevered_capacity = new ConcurrentHashMap<String, Pair<HostVO, Integer>>();
        for (HostVO h : hosts) {
            hosts_with_resevered_capacity.put(h.getUuid(), new Pair<HostVO, Integer>(h, 0));
        }
        boolean suitable_host_found = false;
        Cluster planCluster = null;
        HostVO suitableHost = null;
        for (int i = 1; i <= nodesCount; i++) {
            suitable_host_found = false;
            for (Map.Entry<String, Pair<HostVO, Integer>> hostEntry : hosts_with_resevered_capacity.entrySet()) {
                Pair<HostVO, Integer> hp = hostEntry.getValue();
                HostVO hostVO = hp.first();
                hostDao.loadHostTags(hostVO);
                if (!hostVO.checkHostServiceOfferingTags(offering)) {
                    continue;
                }
                int reserved = hp.second();
                reserved++;
                ClusterVO cluster = clusterDao.findById(hostVO.getClusterId());
                ClusterDetailsVO cluster_detail_cpu = clusterDetailsDao.findDetail(cluster.getId(), "cpuOvercommitRatio");
                ClusterDetailsVO cluster_detail_ram = clusterDetailsDao.findDetail(cluster.getId(), "memoryOvercommitRatio");
                Float cpuOvercommitRatio = Float.parseFloat(cluster_detail_cpu.getValue());
                Float memoryOvercommitRatio = Float.parseFloat(cluster_detail_ram.getValue());
                if (logger.isDebugEnabled()) {
                    logger.debug("Checking host: {} for capacity already reserved {}", hostVO, reserved);
                }
                if (capacityManager.checkIfHostHasCapacity(hostVO, cpu_requested * reserved, ram_requested * reserved, false, cpuOvercommitRatio, memoryOvercommitRatio, true)) {
                    logger.debug("Found host {} to have enough capacity, CPU={} RAM={}", hostVO, cpu_requested * reserved, toHumanReadableSize(ram_requested * reserved));
                    hostEntry.setValue(new Pair<HostVO, Integer>(hostVO, reserved));
                    suitable_host_found = true;
                    suitableHost = hostVO;
                    planCluster = cluster;
                    break;
                }
            }
            if (!suitable_host_found) {
                if (logger.isInfoEnabled()) {
                    logger.info("Suitable hosts not found in datacenter: {} for node {} with offering: {}", zone, i, offering);
                }
                break;
            }
        }
        if (suitable_host_found) {
            if (logger.isInfoEnabled()) {
                logger.info("Suitable hosts found in datacenter: {}, creating deployment destination", zone);
            }
            if (useDedicatedHosts) {
                planCluster = clusterDao.findById(suitableHost.getClusterId());
                return new DeployDestination(zone, null, planCluster, suitableHost);
            }
            return new DeployDestination(zone, null, planCluster, null);
        }
        String msg = String.format("Cannot find enough capacity for Kubernetes cluster(requested cpu=%d memory=%s) with offering: %s",
                cpu_requested * nodesCount, toHumanReadableSize(ram_requested * nodesCount), offering);
        logger.warn(msg);
        throw new InsufficientServerCapacityException(msg, DataCenter.class, zone.getId());
    }

    public List<HostVO> getHostsForDedicatedResource(DedicatedResourceVO dedicatedResource, DataCenter zone) {
        if (dedicatedResource.getHostId() != null) {
            HostVO host = hostDao.findById(dedicatedResource.getHostId());
            return host != null ? List.of(host) : Collections.emptyList();
        }
        if (dedicatedResource.getClusterId() != null) {
            return hostDao.findByClusterId(dedicatedResource.getClusterId());
        }
        if (dedicatedResource.getPodId() != null) {
            return hostDao.findByPodId(dedicatedResource.getPodId(), Host.Type.Routing);
        }
        if (dedicatedResource.getDataCenterId() != null) {
            return resourceManager.listAllHostsInOneZoneByType(Host.Type.Routing, dedicatedResource.getDataCenterId());
        }
        return Collections.emptyList();
    }

    protected void setNodeTypeServiceOfferingResponse(KubernetesClusterResponse response,
                                                      KubernetesClusterNodeType nodeType,
                                                      Long offeringId) {
        if (offeringId == null) {
            return;
        }
        ServiceOfferingVO offering = serviceOfferingDao.findById(offeringId);
        if (offering != null) {
            setServiceOfferingResponseForNodeType(response, offering, nodeType);
        }
    }

    protected void setServiceOfferingResponseForNodeType(KubernetesClusterResponse response,
                                                         ServiceOfferingVO offering,
                                                         KubernetesClusterNodeType nodeType) {
        if (CONTROL == nodeType) {
            response.setControlOfferingId(offering.getUuid());
            response.setControlOfferingName(offering.getName());
        } else if (WORKER == nodeType) {
            response.setWorkerOfferingId(offering.getUuid());
            response.setWorkerOfferingName(offering.getName());
        } else if (ETCD == nodeType) {
            response.setEtcdOfferingId(offering.getUuid());
            response.setEtcdOfferingName(offering.getName());
        }
    }

    @Override
    public KubernetesClusterResponse createKubernetesClusterResponse(long kubernetesClusterId) {
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        KubernetesClusterResponse response = new KubernetesClusterResponse();
        response.setObjectName(KubernetesCluster.class.getSimpleName().toLowerCase());
        response.setId(kubernetesCluster.getUuid());
        response.setName(kubernetesCluster.getName());
        response.setDescription(kubernetesCluster.getDescription());
        DataCenterVO zone = ApiDBUtils.findZoneById(kubernetesCluster.getZoneId());
        response.setZoneId(zone.getUuid());
        response.setZoneName(zone.getName());
        response.setMasterNodes(kubernetesCluster.getControlNodeCount());
        response.setControlNodes(kubernetesCluster.getControlNodeCount());
        response.setClusterSize(kubernetesCluster.getNodeCount());
        response.setWorkerNodes(kubernetesCluster.getNodeCount() + kubernetesCluster.getNodeGroupNodeCount());
        VMTemplateVO template = ApiDBUtils.findTemplateById(kubernetesCluster.getTemplateId());
        if (template != null) {
            response.setTemplateId(template.getUuid());
            response.setTemplateName(template.getName());
        }
        ServiceOfferingVO offering = serviceOfferingDao.findByIdIncludingRemoved(kubernetesCluster.getServiceOfferingId());
        if (offering != null) {
            response.setServiceOfferingId(offering.getUuid());
            response.setServiceOfferingName(offering.getName());
        }

        Long cniConfigId = kubernetesCluster.getCniConfigId();
        if (Objects.nonNull(cniConfigId)) {
            UserDataVO cniConfig = userDataDao.findById(cniConfigId);
            response.setCniConfigId(cniConfig.getUuid());
            response.setCniConfigName(cniConfig.getName());
        }
        setNodeTypeServiceOfferingResponse(response, WORKER, kubernetesCluster.getWorkerNodeServiceOfferingId());
        setNodeTypeServiceOfferingResponse(response, CONTROL, kubernetesCluster.getControlNodeServiceOfferingId());
        setNodeTypeServiceOfferingResponse(response, ETCD, kubernetesCluster.getEtcdNodeServiceOfferingId());

        if (kubernetesCluster.getEtcdNodeCount() != null) {
            response.setEtcdNodes(kubernetesCluster.getEtcdNodeCount());
        }
        KubernetesSupportedVersionVO version = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (version != null) {
            response.setKubernetesVersionId(version.getUuid());
            response.setKubernetesVersionName(version.getName());
        }
        ApiResponseHelper.populateOwner(response, kubernetesCluster);
        response.setKeypair(kubernetesCluster.getKeyPair());
        response.setState(kubernetesCluster.getState().toString());
        response.setCores(String.valueOf(kubernetesCluster.getCores()));
        response.setMemory(String.valueOf(kubernetesCluster.getMemory()));
        NetworkVO ntwk = networkDao.findByIdIncludingRemoved(kubernetesCluster.getNetworkId());
        response.setEndpoint(kubernetesCluster.getEndpoint());
        if (ntwk != null) {
            response.setNetworkId(ntwk.getUuid());
            response.setAssociatedNetworkName(ntwk.getName());
            if (!isDirectAccess(ntwk)) {
                List<IPAddressVO> ipAddresses = ipAddressDao.listByAssociatedNetwork(ntwk.getId(), true);
                if (ipAddresses != null && ipAddresses.size() == 1) {
                    response.setIpAddress(ipAddresses.get(0).getAddress().addr());
                    response.setIpAddressId(ipAddresses.get(0).getUuid());
                }
            }
        }

        List<KubernetesClusterNodeGroupVO> nodeGroups = kubernetesClusterNodeGroupDao.listByClusterId(kubernetesCluster.getId());
        Map<Long, KubernetesClusterNodeGroupVO> nodeGroupById = nodeGroups.stream()
                .collect(Collectors.toMap(KubernetesClusterNodeGroupVO::getId, group -> group));
        // The nodes are not part of these responses, they are already in the virtual machines of the cluster
        response.setNodeGroups(nodeGroups.stream().map(group -> createNodeGroupSummaryResponse(group, kubernetesCluster)).collect(Collectors.toList()));

        List<KubernetesUserVmResponse> vmResponses = new ArrayList<>();
        List<KubernetesClusterVmMapVO> vmList = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
        ResponseView userVmResponseView = ResponseView.Restricted;
        Account caller = CallContext.current().getCallingAccount();
        if (accountService.isRootAdmin(caller.getId())) {
            userVmResponseView = ResponseView.Full;
        }
        final String responseName = "virtualmachine";
        if (vmList != null && !vmList.isEmpty()) {
            Map<Long, KubernetesClusterVmMapVO> vmMapById = vmList.stream()
                    .collect(Collectors.toMap(KubernetesClusterVmMapVO::getVmId, vm -> vm));
            Long[] vmIds = vmMapById.keySet().toArray(new Long[0]);
            List<UserVmJoinVO> userVmJoinVOs = userVmJoinDao.searchByIds(vmIds);
            if (userVmJoinVOs != null && !userVmJoinVOs.isEmpty()) {
                Map<Long, UserVmResponse> vmResponseMap = new HashMap<>();
                for (UserVmJoinVO userVM : userVmJoinVOs) {
                    Long vmId = userVM.getId();
                    UserVmResponse vmResponse = vmResponseMap.get(vmId);
                    if (vmResponse == null) {
                        vmResponse = ApiDBUtils.newUserVmResponse(userVmResponseView, responseName, userVM,
                                EnumSet.of(VMDetails.nics, VMDetails.affgrp), caller);
                        vmResponseMap.put(vmId, vmResponse);
                    } else {
                        ApiDBUtils.fillVmDetails(userVmResponseView, vmResponse, userVM);
                    }
                }
                for (Map.Entry<Long, UserVmResponse> vmIdResponseEntry : vmResponseMap.entrySet()) {
                    KubernetesUserVmResponse kubernetesUserVmResponse = new KubernetesUserVmResponse();
                    try {
                        BeanUtils.copyProperties(kubernetesUserVmResponse, vmIdResponseEntry.getValue());
                    } catch (IllegalAccessException | InvocationTargetException e) {
                        throw new ServerApiException(ApiErrorCode.INTERNAL_ERROR, "Failed to generate zone metrics response");
                    }
                    KubernetesClusterVmMapVO vmMapVO = vmMapById.get(vmIdResponseEntry.getKey());
                    kubernetesUserVmResponse.setExternalNode(vmMapVO.isExternalNode());
                    kubernetesUserVmResponse.setEtcdNode(vmMapVO.isEtcdNode());
                    kubernetesUserVmResponse.setNodeVersion(vmMapVO.getNodeVersion());
                    if (vmMapVO.getNodeGroupId() != null) {
                        KubernetesClusterNodeGroupVO nodeGroup = nodeGroupById.get(vmMapVO.getNodeGroupId());
                        if (nodeGroup != null) {
                            kubernetesUserVmResponse.setNodeGroupId(nodeGroup.getUuid());
                            kubernetesUserVmResponse.setNodeGroupName(nodeGroup.getName());
                        }
                    }
                    vmResponses.add(kubernetesUserVmResponse);
                }
            }
            List<Long> etcdNodeIds = vmList.stream().filter(KubernetesClusterVmMapVO::isEtcdNode).map(KubernetesClusterVmMapVO::getVmId).collect(Collectors.toList());
            List<Long> etcdIpIds = new ArrayList<>();
            Map<String, String> etcdIps = new HashMap<>();
            int etcdNodeSshPort = KubernetesClusterService.KubernetesEtcdNodeStartPort.value();
            etcdNodeIds.forEach(id -> {
               etcdIpIds.addAll(pfRuleDao.listByVm(id).stream().filter(rule -> rule.getSourcePortStart() == etcdNodeSshPort)
                       .map(PortForwardingRuleVO::getSourceIpAddressId).collect(Collectors.toList()));
            });
            etcdIpIds.forEach(id -> {
                IPAddressVO ipAddress = ipAddressDao.findById(id);
                etcdIps.put(ipAddress.getUuid(), ipAddress.getAddress().addr());
            });
            response.setEtcdIps(etcdIps);
        }
        response.setHasAnnotation(annotationDao.hasAnnotations(kubernetesCluster.getUuid(),
                AnnotationService.EntityType.KUBERNETES_CLUSTER.name(), accountService.isRootAdmin(caller.getId())));
        response.setVirtualMachines(vmResponses);
        response.setAutoscalingEnabled(kubernetesCluster.getAutoscalingEnabled());
        response.setMinSize(kubernetesCluster.getMinSize());
        response.setMaxSize(kubernetesCluster.getMaxSize());
        response.setClusterType(kubernetesCluster.getClusterType());
        response.setCsiEnabled(kubernetesCluster.isCsiEnabled());
        response.setCreated(kubernetesCluster.getCreated());
        setNodeTypeAffinityGroupResponse(response, kubernetesCluster.getId());

        return response;
    }

    protected void setNodeTypeAffinityGroupResponse(KubernetesClusterResponse response, long clusterId) {
        setAffinityGroupResponseForNodeType(response, clusterId, CONTROL.name());
        setAffinityGroupResponseForNodeType(response, clusterId, WORKER.name());
        setAffinityGroupResponseForNodeType(response, clusterId, ETCD.name());
    }

    protected void setAffinityGroupResponseForNodeType(KubernetesClusterResponse response, long clusterId, String nodeType) {
        List<Long> affinityGroupIds = kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(clusterId, nodeType);
        if (CollectionUtils.isEmpty(affinityGroupIds)) {
            return;
        }
        List<String> affinityGroupUuids = new ArrayList<>();
        List<String> affinityGroupNames = new ArrayList<>();
        for (Long affinityGroupId : affinityGroupIds) {
            AffinityGroupVO affinityGroup = affinityGroupDao.findById(affinityGroupId);
            if (affinityGroup != null) {
                affinityGroupUuids.add(affinityGroup.getUuid());
                affinityGroupNames.add(affinityGroup.getName());
            }
        }
        String affinityGroupUuidsCsv = String.join(",", affinityGroupUuids);
        String affinityGroupNamesCsv = String.join(",", affinityGroupNames);
        if (CONTROL.name().equals(nodeType)) {
            response.setControlAffinityGroupIds(affinityGroupUuidsCsv);
            response.setControlAffinityGroupNames(affinityGroupNamesCsv);
        } else if (WORKER.name().equals(nodeType)) {
            response.setWorkerAffinityGroupIds(affinityGroupUuidsCsv);
            response.setWorkerAffinityGroupNames(affinityGroupNamesCsv);
        } else if (ETCD.name().equals(nodeType)) {
            response.setEtcdAffinityGroupIds(affinityGroupUuidsCsv);
            response.setEtcdAffinityGroupNames(affinityGroupNamesCsv);
        }
    }

    private DataCenter validateAndGetZoneForKubernetesCreateParameters(Long zoneId, Long networkId) {
        DataCenter zone = dataCenterDao.findById(zoneId);
        if (zone == null) {
            throw new InvalidParameterValueException("Unable to find zone by ID: " + zoneId);
        }
        if (zone.getAllocationState() == Grouping.AllocationState.Disabled) {
            throw new PermissionDeniedException(String.format("Cannot perform this operation, zone ID: %s is currently disabled", zone.getUuid()));
        }
        if (DataCenter.Type.Edge.equals(zone.getType()) && networkId == null) {
            throw new PermissionDeniedException("Kubernetes clusters cannot be created on an edge zone without an existing network");
        }
        return zone;
    }

    private void validateSshKeyPairForKubernetesCreateParameters(String sshKeyPair, Account owner) {
        if (!StringUtils.isBlank(sshKeyPair)) {
            SSHKeyPairVO sshKeyPairVO = sshKeyPairDao.findByName(owner.getAccountId(), owner.getDomainId(), sshKeyPair);
            if (sshKeyPairVO == null) {
                throw new InvalidParameterValueException(String.format("Given SSH key pair with name: %s was not found for the account %s", sshKeyPair, owner.getAccountName()));
            }
        }
    }

    private Network validateAndGetNetworkForKubernetesCreateParameters(Long networkId) {
        Network network = null;
        if (networkId != null) {
            network = networkService.getNetwork(networkId);
            if (network == null) {
                throw new InvalidParameterValueException("Unable to find network with given ID");
            }
        }
        return network;
    }

    private void validateUnmanagedKubernetesClusterCreateParameters(final CreateKubernetesClusterCmd cmd) throws CloudRuntimeException {
        final String name = cmd.getName();
        final Long zoneId = cmd.getZoneId();
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        final Long networkId = cmd.getNetworkId();
        final String sshKeyPair = cmd.getSSHKeyPairName();
        final String dockerRegistryUserName = cmd.getDockerRegistryUserName();
        final String dockerRegistryPassword = cmd.getDockerRegistryPassword();
        final String dockerRegistryUrl = cmd.getDockerRegistryUrl();
        final Long nodeRootDiskSize = cmd.getNodeRootDiskSize();
        final String externalLoadBalancerIpAddress = cmd.getExternalLoadBalancerIpAddress();

        if (name == null || name.isEmpty()) {
            throw new InvalidParameterValueException("Invalid name for the Kubernetes cluster name: " + name);
        }

        validateAndGetZoneForKubernetesCreateParameters(zoneId, networkId);
        validateSshKeyPairForKubernetesCreateParameters(sshKeyPair, owner);

        if (nodeRootDiskSize != null && nodeRootDiskSize <= 0) {
            throw new InvalidParameterValueException(String.format("Invalid value for %s", ApiConstants.NODE_ROOT_DISK_SIZE));
        }

        validateDockerRegistryParams(dockerRegistryUserName, dockerRegistryPassword, dockerRegistryUrl);

        validateAndGetNetworkForKubernetesCreateParameters(networkId);

        if (StringUtils.isNotEmpty(externalLoadBalancerIpAddress) && (!NetUtils.isValidIp4(externalLoadBalancerIpAddress) && !NetUtils.isValidIp6(externalLoadBalancerIpAddress))) {
            throw new InvalidParameterValueException("Invalid external load balancer IP address");
        }
    }

    public boolean isCommandSupported(KubernetesCluster cluster, String cmdName) {
        switch (cluster.getClusterType()) {
            case CloudManaged:
                return Arrays.asList(
                        BaseCmd.getCommandNameByClass(CreateKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(ListKubernetesClustersCmd.class),
                        BaseCmd.getCommandNameByClass(DeleteKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(ScaleKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(StartKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(StopKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(UpgradeKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(AddNodesToKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(RemoveNodesFromKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(CreateKubernetesClusterNodeGroupCmd.class),
                        BaseCmd.getCommandNameByClass(ListKubernetesClusterNodeGroupsCmd.class),
                        BaseCmd.getCommandNameByClass(UpdateKubernetesClusterNodeGroupCmd.class),
                        BaseCmd.getCommandNameByClass(ScaleKubernetesClusterNodeGroupCmd.class),
                        BaseCmd.getCommandNameByClass(DeleteKubernetesClusterNodeGroupCmd.class),
                        BaseCmd.getCommandNameByClass(UpdateKubernetesClusterNodeCmd.class)
                ).contains(cmdName);
            case ExternalManaged:
                return Arrays.asList(
                        BaseCmd.getCommandNameByClass(CreateKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(ListKubernetesClustersCmd.class),
                        BaseCmd.getCommandNameByClass(DeleteKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(AddVirtualMachinesToKubernetesClusterCmd.class),
                        BaseCmd.getCommandNameByClass(RemoveVirtualMachinesFromKubernetesClusterCmd.class)
                ).contains(cmdName);
            default:
                return false;
        }
    }

    private void validateManagedKubernetesClusterCreateParameters(final CreateKubernetesClusterCmd cmd) throws CloudRuntimeException {
        ApiServiceConfiguration.validateEndpointUrl();
        final String name = cmd.getName();
        final Long zoneId = cmd.getZoneId();
        final Long kubernetesVersionId = cmd.getKubernetesVersionId();
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        final Long networkId = cmd.getNetworkId();
        final String sshKeyPair = cmd.getSSHKeyPairName();
        final Long controlNodeCount = cmd.getControlNodes();
        final Long clusterSize = cmd.getClusterSize();
        final String dockerRegistryUserName = cmd.getDockerRegistryUserName();
        final String dockerRegistryPassword = cmd.getDockerRegistryPassword();
        final String dockerRegistryUrl = cmd.getDockerRegistryUrl();
        final Long nodeRootDiskSize = cmd.getNodeRootDiskSize();
        final String externalLoadBalancerIpAddress = cmd.getExternalLoadBalancerIpAddress();
        final Map<String, Long> serviceOfferingNodeTypeMap = cmd.getServiceOfferingNodeTypeMap();
        final Long defaultServiceOfferingId = cmd.getServiceOfferingId();

        if (name == null || name.isEmpty()) {
            throw new InvalidParameterValueException("Invalid name for the Kubernetes cluster name: " + name);
        }

        if (controlNodeCount < 1) {
            throw new InvalidParameterValueException("Invalid cluster control nodes count: " + controlNodeCount);
        }
        if (clusterSize == null || clusterSize < 1) {
            throw new InvalidParameterValueException("Invalid cluster size: " + clusterSize);
        }

        int maxClusterSize = KubernetesMaxClusterSize.valueIn(owner.getId());
        final long totalNodeCount = controlNodeCount + clusterSize;
        if (totalNodeCount > maxClusterSize) {
            throw new InvalidParameterValueException(
                String.format("Maximum cluster size can not exceed %d. Please contact your administrator", maxClusterSize));
        }

        DataCenter zone = validateAndGetZoneForKubernetesCreateParameters(zoneId, networkId);

        if (!isKubernetesServiceConfigured(zone, networkId)) {
            throw new CloudRuntimeException("Kubernetes service has not been configured properly to provision Kubernetes clusters");
        }

        final KubernetesSupportedVersion clusterKubernetesVersion = kubernetesSupportedVersionDao.findById(kubernetesVersionId);
        if (clusterKubernetesVersion == null) {
            throw new InvalidParameterValueException("Unable to find given Kubernetes version in supported versions");
        }
        if (!KubernetesSupportedVersion.State.Enabled.equals(clusterKubernetesVersion.getState())) {
            throw new InvalidParameterValueException(String.format("Kubernetes version ID: %s is in %s state", clusterKubernetesVersion.getUuid(), clusterKubernetesVersion.getState()));
        }
        if (clusterKubernetesVersion.getZoneId() != null && !clusterKubernetesVersion.getZoneId().equals(zone.getId())) {
            throw new InvalidParameterValueException(String.format("Kubernetes version ID: %s is not available for zone ID: %s", clusterKubernetesVersion.getUuid(), zone.getUuid()));
        }
        if (controlNodeCount > 1 ) {
            try {
                if (KubernetesVersionManagerImpl.compareSemanticVersions(clusterKubernetesVersion.getSemanticVersion(), MIN_KUBERNETES_VERSION_HA_SUPPORT) < 0) {
                    throw new InvalidParameterValueException(String.format("HA support is available only for Kubernetes version %s and above. Given version ID: %s is %s", MIN_KUBERNETES_VERSION_HA_SUPPORT, clusterKubernetesVersion.getUuid(), clusterKubernetesVersion.getSemanticVersion()));
                }
            } catch (IllegalArgumentException e) {
                logAndThrow(Level.WARN, String.format("Unable to compare Kubernetes version for given version ID: %s with %s", clusterKubernetesVersion.getUuid(), MIN_KUBERNETES_VERSION_HA_SUPPORT), e);
            }
        }

        if (clusterKubernetesVersion.getZoneId() != null && clusterKubernetesVersion.getZoneId() != zone.getId()) {
            throw new InvalidParameterValueException(String.format("Kubernetes version ID: %s is not available for zone ID: %s", clusterKubernetesVersion.getUuid(), zone.getUuid()));
        }

        VMTemplateVO iso = templateDao.findById(clusterKubernetesVersion.getIsoId());
        if (iso == null) {
            throw new InvalidParameterValueException(String.format("Invalid ISO associated with version ID: %s",  clusterKubernetesVersion.getUuid()));
        }
        if (CollectionUtils.isEmpty(templateJoinDao.newTemplateView(iso, zone.getId(), true))) {
            throw new InvalidParameterValueException(String.format("ISO associated with version ID: %s is not in Ready state for datacenter ID: %s",  clusterKubernetesVersion.getUuid(), zone.getUuid()));
        }

        validateServiceOfferingsForNodeTypes(serviceOfferingNodeTypeMap, defaultServiceOfferingId, cmd.getEtcdNodes(), clusterKubernetesVersion);

        validateSshKeyPairForKubernetesCreateParameters(sshKeyPair, owner);

        if (nodeRootDiskSize != null && nodeRootDiskSize <= 0) {
            throw new InvalidParameterValueException(String.format("Invalid value for %s", ApiConstants.NODE_ROOT_DISK_SIZE));
        }

        validateDockerRegistryParams(dockerRegistryUserName, dockerRegistryPassword, dockerRegistryUrl);

        Network network = validateAndGetNetworkForKubernetesCreateParameters(networkId);

        if (StringUtils.isNotEmpty(externalLoadBalancerIpAddress)) {
            NsxProviderVO nsxProviderVO = nsxProviderDao.findByZoneId(zone.getId());
            if (Objects.nonNull(nsxProviderVO)) {
                throw new InvalidParameterValueException("External load balancer IP address is not supported on NSX-enabled zones");
            }
            if (!NetUtils.isValidIp4(externalLoadBalancerIpAddress) && !NetUtils.isValidIp6(externalLoadBalancerIpAddress)) {
                throw new InvalidParameterValueException("Invalid external load balancer IP address");
            }
            if (network == null) {
                throw new InvalidParameterValueException(String.format("%s parameter must be specified along with %s parameter", ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS, ApiConstants.NETWORK_ID));
            }
            if (!Network.GuestType.Shared.equals(network.getGuestType()) || routedIpv4Manager.isRoutedNetwork(network)) {
                throw new InvalidParameterValueException(String.format("%s parameter must be specified when network type is not %s or is %s network", ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS, Network.GuestType.Shared, NetworkOffering.NetworkMode.ROUTED));
            }
        }

        if (!KubernetesClusterExperimentalFeaturesEnabled.value() && !StringUtils.isAllEmpty(dockerRegistryUrl, dockerRegistryUserName, dockerRegistryPassword)) {
            throw new CloudRuntimeException(String.format("Private registry for the Kubernetes cluster is an experimental feature. Use %s configuration for enabling experimental features", KubernetesClusterExperimentalFeaturesEnabled.key()));
        }
    }

    protected void validateServiceOfferingsForNodeTypes(Map<String, Long> map,
                                                        Long defaultServiceOfferingId,
                                                        Long etcdNodes,
                                                        KubernetesSupportedVersion clusterKubernetesVersion) {
        for (String key : CLUSTER_NODES_TYPES_LIST) {
            validateServiceOfferingForNode(map, defaultServiceOfferingId, key, etcdNodes, clusterKubernetesVersion);
        }
    }

    protected void validateServiceOfferingForNode(Map<String, Long> map,
                                                  Long defaultServiceOfferingId,
                                                  String key, Long etcdNodes,
                                                  KubernetesSupportedVersion clusterKubernetesVersion) {
        if (ETCD.name().equalsIgnoreCase(key) && (etcdNodes == null || etcdNodes == 0)) {
            return;
        }
        Long serviceOfferingId = map.getOrDefault(key, defaultServiceOfferingId);
        ServiceOffering serviceOffering = serviceOfferingId != null ? serviceOfferingDao.findById(serviceOfferingId) : null;
        if (serviceOffering == null) {
            throw new InvalidParameterValueException("When serviceofferingid is not specified, " +
                    "service offerings for each node type must be specified in the nodeofferings parameter.");
        }
        try {
            validateServiceOffering(serviceOffering, clusterKubernetesVersion);
        } catch (InvalidParameterValueException e) {
            String msg = String.format("Given service offering ID: %s for %s nodes is not suitable for the Kubernetes cluster version %s - %s",
                    serviceOffering, key, clusterKubernetesVersion, e.getMessage());
            logger.error(msg);
            throw new InvalidParameterValueException(msg);
        }
    }

    private Network getKubernetesClusterNetworkIfMissing(final String clusterName, final DataCenter zone,  final Account owner, final int controlNodesCount,
                         final int nodesCount, final String externalLoadBalancerIpAddress, final Long networkId, final Long asNumber) throws CloudRuntimeException {
        Network network = null;
        if (networkId != null) {
            network = networkDao.findById(networkId);
            if (isNetrisNetwork(network)) {
                validateNetrisNetwork(network);
            }
            if (Network.GuestType.Isolated.equals(network.getGuestType())) {
                if (kubernetesClusterDao.listByNetworkId(network.getId()).isEmpty()) {
                    validateNetwork(network, controlNodesCount + nodesCount);
                    networkModel.checkNetworkPermissions(owner, network);
                } else {
                    throw new InvalidParameterValueException(String.format("Network ID: %s is already under use by another Kubernetes cluster", network.getUuid()));
                }
            }
            if (isDirectAccess(network)) {
                if (controlNodesCount > 1 && StringUtils.isEmpty(externalLoadBalancerIpAddress)) {
                    throw new InvalidParameterValueException(String.format("Multi-control nodes, HA Kubernetes cluster with %s network ID: %s needs an external load balancer IP address. %s parameter can be used",
                            network.getGuestType().toString(), network.getUuid(), ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS));
                }
            }
        } else { // user has not specified network in which cluster VM's to be provisioned, so create a network for Kubernetes cluster
            NetworkOfferingVO networkOffering = networkOfferingDao.findByUniqueName(KubernetesClusterNetworkOffering.value());

            long physicalNetworkId = networkModel.findPhysicalNetworkId(zone.getId(), networkOffering.getTags(), networkOffering.getTrafficType());
            PhysicalNetwork physicalNetwork = physicalNetworkDao.findById(physicalNetworkId);

            if (logger.isInfoEnabled()) {
                logger.info("Creating network for account: {} from the network offering: {} as part of Kubernetes cluster: {} deployment process", owner, networkOffering, clusterName);
            }

            CallContext networkContext = CallContext.register(CallContext.current(), ApiCommandResourceType.Network);
            try {
                Long zoneId = zone.getId();
                Integer publicMTU = NetworkService.VRPublicInterfaceMtu.valueIn(zoneId);
                Integer privateMTU = NetworkService.VRPrivateInterfaceMtu.valueIn(zoneId);
                network = networkService.createGuestNetwork(networkOffering.getId(), clusterName + "-network",
                        owner.getAccountName() + "-network", owner, physicalNetwork, zoneId,
                        ControlledEntity.ACLType.Account, new Pair<>(publicMTU, privateMTU));
                if (!networkOffering.isForVpc() && NetworkOffering.RoutingMode.Dynamic == networkOffering.getRoutingMode()) {
                    bgpService.allocateASNumber(zone.getId(), asNumber, network.getId(), null);
                }
            } catch (ConcurrentOperationException | InsufficientCapacityException | ResourceAllocationException e) {
                logAndThrow(Level.ERROR, String.format("Unable to create network for the Kubernetes cluster: %s", clusterName));
            } finally {
                CallContext.unregister();
            }
        }
        return network;
    }

    private void persistAffinityGroupMappings(long clusterId, Map<String, List<Long>> affinityGroupNodeTypeMap) {
        if (MapUtils.isEmpty(affinityGroupNodeTypeMap)) {
            return;
        }
        for (Map.Entry<String, List<Long>> nodeTypeAffinityGroupEntry : affinityGroupNodeTypeMap.entrySet()) {
            String nodeType = nodeTypeAffinityGroupEntry.getKey();
            List<Long> affinityGroupIds = nodeTypeAffinityGroupEntry.getValue();
            for (Long affinityGroupId : affinityGroupIds) {
                kubernetesClusterAffinityGroupMapDao.persist(
                    new KubernetesClusterAffinityGroupMapVO(clusterId, nodeType, affinityGroupId));
            }
        }
    }

    protected String getDefaultAntiAffinityGroupName(KubernetesCluster kubernetesCluster, String nodeType) {
        return String.format("cks-%s-%s", kubernetesCluster.getUuid(), nodeType.toLowerCase());
    }

    protected Map<String, List<Long>> addDefaultAntiAffinityGroups(KubernetesClusterVO kubernetesCluster, Account owner,
            Map<String, Long> nodeTypeCount, Map<String, List<Long>> affinityGroupNodeTypeMap) {
        Map<String, List<Long>> result = MapUtils.isEmpty(affinityGroupNodeTypeMap) ? new HashMap<>() : new HashMap<>(affinityGroupNodeTypeMap);
        if (!KubernetesClusterDefaultAntiAffinityEnabled.valueIn(owner.getId())) {
            return result;
        }
        if (!affinityGroupService.isAffinityGroupProcessorAvailable(AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI)) {
            logger.warn("Not adding default anti-affinity groups for Kubernetes cluster {}: affinity group type '{}' is not available",
                    kubernetesCluster, AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI);
            return result;
        }
        for (String nodeType : CLUSTER_NODES_TYPES_LIST) {
            if (nodeTypeCount.getOrDefault(nodeType, 0L) < getMinNodesForDefaultAntiAffinityGroup(nodeType)
                    || CollectionUtils.isNotEmpty(result.get(nodeType))) {
                continue;
            }
            AffinityGroupVO group = affinityGroupDao.persist(new AffinityGroupVO(getDefaultAntiAffinityGroupName(kubernetesCluster, nodeType),
                    AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI,
                    String.format("Spreads %s nodes of Kubernetes cluster %s across hosts", nodeType.toLowerCase(), kubernetesCluster.getName()),
                    owner.getDomainId(), owner.getId(), ControlledEntity.ACLType.Account));
            result.put(nodeType, List.of(group.getId()));
        }
        return result;
    }

    /**
     * The node count from which a node type gets a default anti-affinity group: one for workers, two for the other
     * types. Only worker nodes can be scaled later, so a single control or etcd node has nothing to spread from.
     */
    private long getMinNodesForDefaultAntiAffinityGroup(String nodeType) {
        return WORKER.name().equals(nodeType) ? 1 : 2;
    }

    private boolean isVmLive(long vmId) {
        VMInstanceVO vm = vmInstanceDao.findById(vmId);
        return vm != null && !GONE_VM_STATES.contains(vm.getState());
    }

    public void deleteDefaultAntiAffinityGroups(KubernetesCluster kubernetesCluster) {
        String[] names = CLUSTER_NODES_TYPES_LIST.stream()
                .map(nodeType -> getDefaultAntiAffinityGroupName(kubernetesCluster, nodeType)).toArray(String[]::new);
        List<AffinityGroupVO> groups;
        try {
            groups = affinityGroupDao.findByAccountAndNames(kubernetesCluster.getAccountId(), names);
        } catch (Exception e) {
            logger.warn("Failed to look up the default affinity groups of Kubernetes cluster {}", kubernetesCluster, e);
            return;
        }
        for (AffinityGroupVO group : groups) {
            try {
                if (!AffinityProcessorBase.AFFINITY_TYPE_NON_STRICT_HOST_ANTI.equals(group.getType())) {
                    continue;
                }
                if (CollectionUtils.isNotEmpty(kubernetesClusterAffinityGroupMapDao.listByAffinityGroupId(group.getId())) ||
                        affinityGroupVMMapDao.listVmIdsByAffinityGroup(group.getId()).stream().anyMatch(this::isVmLive)) {
                    logger.info("Keeping affinity group {} of Kubernetes cluster {}: it is still in use", group, kubernetesCluster);
                    continue;
                }
                affinityGroupService.deleteAffinityGroup(group.getId(), null, null, null, null);
            } catch (Exception e) {
                logger.warn("Failed to delete affinity group {} of Kubernetes cluster {}", group, kubernetesCluster, e);
            }
        }
    }

    private void addKubernetesClusterDetails(final KubernetesCluster kubernetesCluster, final Network network, final CreateKubernetesClusterCmd cmd) {
        final String externalLoadBalancerIpAddress = cmd.getExternalLoadBalancerIpAddress();
        final String dockerRegistryUserName = cmd.getDockerRegistryUserName();
        final String dockerRegistryPassword = cmd.getDockerRegistryPassword();
        final String dockerRegistryUrl = cmd.getDockerRegistryUrl();
        final boolean networkCleanup = cmd.getNetworkId() == null;
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                List<KubernetesClusterDetailsVO> details = new ArrayList<>();
                long kubernetesClusterId = kubernetesCluster.getId();

                if ((network != null && isDirectAccess(network)) || kubernetesCluster.getClusterType() == KubernetesCluster.ClusterType.ExternalManaged) {
                    addKubernetesClusterDetailIfIsNotEmpty(details, kubernetesClusterId, ApiConstants.EXTERNAL_LOAD_BALANCER_IP_ADDRESS, externalLoadBalancerIpAddress, true);
                }

                addKubernetesClusterDetailIfIsNotEmpty(details, kubernetesClusterId, ApiConstants.DOCKER_REGISTRY_USER_NAME, dockerRegistryUserName, true);
                addKubernetesClusterDetailIfIsNotEmpty(details, kubernetesClusterId, ApiConstants.DOCKER_REGISTRY_PASSWORD, dockerRegistryPassword, false);
                addKubernetesClusterDetailIfIsNotEmpty(details, kubernetesClusterId, ApiConstants.DOCKER_REGISTRY_URL, dockerRegistryUrl, true);
                if (kubernetesCluster.getClusterType() == KubernetesCluster.ClusterType.CloudManaged) {
                    details.add(new KubernetesClusterDetailsVO(kubernetesClusterId, "networkCleanup", String.valueOf(networkCleanup), true));
                }
                kubernetesClusterDetailsDao.saveDetails(details);
            }
        });
    }

    protected void addKubernetesClusterDetailIfIsNotEmpty(List<KubernetesClusterDetailsVO> details, long id, String name, String value, boolean display) {
        if (StringUtils.isNotEmpty(value)) {
            details.add(new KubernetesClusterDetailsVO(id, name, value, display));
        }
    }

    protected void validateKubernetesClusterScaleSize(final KubernetesClusterVO kubernetesCluster, final Long clusterSize, final int maxClusterSize, final DataCenter zone) {
        if (clusterSize == null) {
            return;
        }
        if (clusterSize == kubernetesCluster.getNodeCount()) {
            return;
        }
        if (kubernetesCluster.getState().equals(KubernetesCluster.State.Stopped)) { // Cannot scale stopped cluster currently for cluster size
            throw new PermissionDeniedException(String.format("Kubernetes cluster : %s is in %s state", kubernetesCluster.getName(), kubernetesCluster.getState().toString()));
        }
        if (clusterSize < 1) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be scaled for size, %d", kubernetesCluster.getName(), clusterSize));
        }
        if (clusterSize + kubernetesCluster.getControlNodeCount() + kubernetesCluster.getNodeGroupNodeCount() > maxClusterSize) {
            throw new InvalidParameterValueException(
                    String.format("Maximum cluster size can not exceed %d. Please contact your administrator", maxClusterSize));
        }
        if (clusterSize > kubernetesCluster.getNodeCount()) { // Upscale
            KubernetesClusterNodeGroupVO defaultNodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(kubernetesCluster.getId());
            if (defaultNodeGroup != null) {
                validateNodeGroupClusterSize(kubernetesCluster, defaultNodeGroup, clusterSize - getExternalNodeCount(kubernetesCluster.getId()));
            }
            VMTemplateVO template = templateDao.findById(kubernetesCluster.getTemplateId());
            if (template == null) {
                throw new InvalidParameterValueException(String.format("Invalid Template associated with Kubernetes cluster : %s",  kubernetesCluster.getName()));
            }
            if (CollectionUtils.isEmpty(templateJoinDao.newTemplateView(template, zone.getId(), true))) {
                throw new InvalidParameterValueException(String.format("Template : %s associated with Kubernetes cluster : %s is not in Ready state for datacenter : %s", template.getName(), kubernetesCluster.getName(), zone.getName()));
            }
        }
    }

    protected void validateKubernetesClusterScaleParameters(ScaleKubernetesClusterCmd cmd) {
        final Long kubernetesClusterId = cmd.getId();
        final Long clusterSize = cmd.getClusterSize();
        final List<Long> nodeIds = cmd.getNodeIds();
        final Boolean isAutoscalingEnabled = cmd.isAutoscalingEnabled();
        final Long minSize = cmd.getMinSize();
        final Long maxSize = cmd.getMaxSize();
        final Long defaultServiceOfferingId = cmd.getServiceOfferingId();
        final Map<String, Long> serviceOfferingNodeTypeMap = cmd.getServiceOfferingNodeTypeMap();

        if (kubernetesClusterId == null || kubernetesClusterId < 1L) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }

        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (kubernetesCluster == null || kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }

        final DataCenter zone = dataCenterDao.findById(kubernetesCluster.getZoneId());
        if (zone == null) {
            logAndThrow(Level.WARN, String.format("Unable to find zone for Kubernetes cluster : %s", kubernetesCluster.getName()));
        }

        if (defaultServiceOfferingId == null && isAnyNodeOfferingEmpty(serviceOfferingNodeTypeMap)
                && clusterSize == null && nodeIds == null && isAutoscalingEnabled == null) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster %s cannot be scaled, either service offering or cluster size or nodeids to be removed or autoscaling must be passed", kubernetesCluster.getName()));
        }

        Account caller = CallContext.current().getCallingAccount();
        accountManager.checkAccess(caller, SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException(String.format("Scale kubernetes cluster is not supported for an externally managed cluster (%s)", kubernetesCluster.getName()));
        }

        final KubernetesSupportedVersion clusterVersion = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (clusterVersion == null) {
            throw new CloudRuntimeException(String.format("Invalid Kubernetes version associated with Kubernetes cluster : %s", kubernetesCluster.getName()));
        }
        List<KubernetesCluster.State> validClusterStates = Arrays.asList(KubernetesCluster.State.Created, KubernetesCluster.State.Running, KubernetesCluster.State.Stopped);
        if (!(validClusterStates.contains(kubernetesCluster.getState()))) {
            throw new PermissionDeniedException(String.format("Kubernetes cluster %s is in %s state and can not be scaled", kubernetesCluster.getName(), kubernetesCluster.getState().toString()));
        }

        int maxClusterSize = KubernetesMaxClusterSize.valueIn(kubernetesCluster.getAccountId());
        if (isAutoscalingEnabled != null && isAutoscalingEnabled) {
            if (clusterSize != null || nodeIds != null) {
                throw new InvalidParameterValueException("Autoscaling can not be passed along with nodeids or clustersize");
            }

            if (!KubernetesVersionManagerImpl.versionSupportsAutoscaling(clusterVersion)) {
                throw new InvalidParameterValueException(String.format("Autoscaling requires Kubernetes Version %s or above",
                    KubernetesVersionManagerImpl.MINIMUN_AUTOSCALER_SUPPORTED_VERSION ));
            }

            ApiServiceConfiguration.validateEndpointUrl();

            if (minSize == null || maxSize == null) {
                throw new InvalidParameterValueException("Autoscaling requires minsize and maxsize to be passed");
            }
            if (minSize < 1) {
                throw new InvalidParameterValueException("Minsize must be at least than 1");
            }
            if (maxSize <= minSize) {
                throw new InvalidParameterValueException("Maxsize must be greater than minsize");
            }
            if (maxSize + kubernetesCluster.getControlNodeCount() + kubernetesCluster.getNodeGroupNodeCount() > maxClusterSize) {
                throw new InvalidParameterValueException(
                    String.format("Maximum cluster size can not exceed %d. Please contact your administrator", maxClusterSize));
            }
            KubernetesClusterNodeGroupVO defaultNodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(kubernetesCluster.getId());
            if (defaultNodeGroup != null) {
                validateNodeGroupAutoscaling(kubernetesCluster, defaultNodeGroup, true, minSize, maxSize);
            }
        }

        Long workerOfferingId = serviceOfferingNodeTypeMap != null ? serviceOfferingNodeTypeMap.getOrDefault(WORKER.name(), null) : null;
        if (nodeIds != null) {
            if (clusterSize != null || defaultServiceOfferingId != null || workerOfferingId != null) {
                throw new InvalidParameterValueException("nodeids can not be passed along with clustersize or service offering");
            }
            List<KubernetesClusterVmMapVO> nodes = kubernetesClusterVmMapDao.listByClusterIdAndVmIdsIn(kubernetesCluster.getId(), nodeIds);
            // Do all the nodes exist ?
            if (nodes == null || nodes.size() != nodeIds.size()) {
                throw new InvalidParameterValueException("Invalid node ids");
            }
            KubernetesClusterNodeGroupVO defaultNodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(kubernetesCluster.getId());
            Long defaultNodeGroupId = defaultNodeGroup != null ? defaultNodeGroup.getId() : null;
            if (nodes.stream().anyMatch(node -> node.isInNodeGroupOtherThan(defaultNodeGroupId))) {
                throw new InvalidParameterValueException(String.format("Some of the nodes belong to a node group, use %s to remove them",
                        BaseCmd.getCommandNameByClass(ScaleKubernetesClusterNodeGroupCmd.class)));
            }
            // Ensure there's always a control node
            long controleNodesToRemove = nodes.stream().filter(x -> x.isControlNode()).count();
            if (controleNodesToRemove >= kubernetesCluster.getControlNodeCount()) {
                throw new InvalidParameterValueException("Can not remove all control nodes from a cluster");
            }
            // Ensure there's always a node
            long nodesToRemove = nodes.stream().filter(x -> !x.isControlNode()).count();
            if (nodesToRemove >= kubernetesCluster.getNodeCount()) {
                throw new InvalidParameterValueException("Can not remove all nodes from a cluster");
            }
        }

        validateServiceOfferingsForNodeTypesScale(serviceOfferingNodeTypeMap, defaultServiceOfferingId, kubernetesCluster, clusterVersion);

        validateKubernetesClusterScaleSize(kubernetesCluster, clusterSize, maxClusterSize, zone);

        ensureResourceLimitsForScale(kubernetesCluster, serviceOfferingNodeTypeMap,
                clusterSize != null ? clusterSize : null,
                kubernetesCluster.getAccountId());
    }

    protected void ensureResourceLimitsForScale(final KubernetesClusterVO cluster,
                                                final Map<String, Long> requestedServiceOfferingIds,
                                                final Long targetNodeCounts,
                                                final Long accountId) {

        long totalAdditionalVms = 0L;
        long totalAdditionalCpuUnits = 0L;
        long totalAdditionalRamMb = 0L;


        List<KubernetesClusterVmMapVO> clusterVmMapVOS = kubernetesClusterVmMapDao.listByClusterIdAndVmType(cluster.getId(), WORKER);
        long currentCount = clusterVmMapVOS != null ? clusterVmMapVOS.size() : 0L;
        long desiredCount = targetNodeCounts != null ? targetNodeCounts : currentCount;
        long additional = Math.max(0L, desiredCount - currentCount);
        if (additional == 0L) {
            return;
        }

        Long offeringId = (requestedServiceOfferingIds != null && requestedServiceOfferingIds.containsKey(WORKER.name())) ?
                requestedServiceOfferingIds.get(WORKER.name()) :
                getExistingServiceOfferingIdForNodeType(WORKER.name(), cluster);

        if (offeringId == null) {
            offeringId = cluster.getServiceOfferingId();
        }

        ServiceOffering so = serviceOfferingDao.findById(offeringId);
        if (so == null) {
            throw new InvalidParameterValueException(String.format("Invalid service offering for node type %s", WORKER.name()));
        }

        totalAdditionalVms += additional;
        totalAdditionalCpuUnits += so.getCpu() * additional;
        totalAdditionalRamMb += so.getRamSize() * additional;

        try {
            resourceLimitService.checkResourceLimit(accountDao.findById(accountId), Resource.ResourceType.user_vm, totalAdditionalVms);
            resourceLimitService.checkResourceLimit(accountDao.findById(accountId), Resource.ResourceType.cpu, totalAdditionalCpuUnits);
            resourceLimitService.checkResourceLimit(accountDao.findById(accountId), Resource.ResourceType.memory, totalAdditionalRamMb);
        } catch (Exception e) {
            throw new CloudRuntimeException("Resource limits prevent scaling the cluster: " + e.getMessage(), e);
        }
    }

    public static long getNodeCountForType(KubernetesClusterNodeType nodeType, KubernetesCluster kubernetesCluster) {
        if (WORKER == nodeType) {
            return kubernetesCluster.getNodeCount();
        } else if (CONTROL == nodeType) {
            return kubernetesCluster.getControlNodeCount();
        } else if (ETCD == nodeType) {
            return kubernetesCluster.getEtcdNodeCount();
        }
        return kubernetesCluster.getTotalNodeCount();
    }

    protected void validateServiceOfferingsForNodeTypesScale(Map<String, Long> map, Long defaultServiceOfferingId, KubernetesClusterVO kubernetesCluster, KubernetesSupportedVersion clusterVersion) {
        for (String key : CLUSTER_NODES_TYPES_LIST) {
            Long serviceOfferingId = map.getOrDefault(key, defaultServiceOfferingId);
            if (serviceOfferingId != null) {
                ServiceOffering serviceOffering = serviceOfferingDao.findById(serviceOfferingId);
                if (serviceOffering == null) {
                    throw new InvalidParameterValueException("Failed to find service offering ID: " + serviceOfferingId);
                }
                checkServiceOfferingForNodesScale(serviceOffering, kubernetesCluster, clusterVersion);
                final ServiceOffering existingServiceOffering = getEffectiveServiceOfferingForNodeType(key, kubernetesCluster);
                if (existingServiceOffering == null) {
                    continue;
                }
                if (KubernetesCluster.State.Running.equals(kubernetesCluster.getState()) && (serviceOffering.getRamSize() < existingServiceOffering.getRamSize() ||
                        serviceOffering.getCpu() * serviceOffering.getSpeed() < existingServiceOffering.getCpu() * existingServiceOffering.getSpeed())) {
                    logAndThrow(Level.WARN, String.format("Kubernetes cluster cannot be scaled down for service offering. Service offering : %s offers lesser resources as compared to service offering : %s of Kubernetes cluster : %s",
                            serviceOffering.getName(), existingServiceOffering.getName(), kubernetesCluster.getName()));
                }
            }
        }
    }

    private Long getExistingServiceOfferingIdForNodeType(String key, KubernetesClusterVO kubernetesCluster) {
        if (key.equalsIgnoreCase(WORKER.name())) {
            return kubernetesCluster.getWorkerNodeServiceOfferingId();
        } else if (key.equalsIgnoreCase(CONTROL.name())) {
            return kubernetesCluster.getControlNodeServiceOfferingId();
        } else if (key.equalsIgnoreCase(ETCD.name())) {
            return kubernetesCluster.getEtcdNodeServiceOfferingId();
        }
        return kubernetesCluster.getServiceOfferingId();
    }

    // Resolves the offering backing a node type, falling back to the legacy cluster-wide offering; null if the cluster has no nodes of this type.
    protected ServiceOffering getEffectiveServiceOfferingForNodeType(String key, KubernetesClusterVO kubernetesCluster) {
        if (getNodeCountForType(KubernetesClusterNodeType.valueOf(key), kubernetesCluster) <= 0) {
            return null;
        }
        Long offeringId = getExistingServiceOfferingIdForNodeType(key, kubernetesCluster);
        if (offeringId == null) {
            offeringId = kubernetesCluster.getServiceOfferingId();
        }
        if (offeringId == null) {
            return null;
        }
        return serviceOfferingDao.findByIdIncludingRemoved(offeringId);
    }

    // Effective offerings for every node type actually present on the cluster.
    protected List<ServiceOffering> getEffectiveServiceOfferingsForCluster(KubernetesClusterVO kubernetesCluster) {
        List<ServiceOffering> offerings = new ArrayList<>();
        for (String key : CLUSTER_NODES_TYPES_LIST) {
            ServiceOffering offering = getEffectiveServiceOfferingForNodeType(key, kubernetesCluster);
            if (offering != null) {
                offerings.add(offering);
            }
        }
        return offerings;
    }

    /**
     * @return the service offerings of the node groups of the cluster other than the default one
     */
    protected List<ServiceOffering> getNodeGroupServiceOfferings(KubernetesClusterVO kubernetesCluster) {
        return kubernetesClusterNodeGroupDao.listByClusterId(kubernetesCluster.getId()).stream()
                .filter(nodeGroup -> !nodeGroup.isDefault())
                .map(nodeGroup -> serviceOfferingDao.findByIdIncludingRemoved(nodeGroup.getServiceOfferingId()))
                .filter(Objects::nonNull).collect(Collectors.toList());
    }

    protected void checkServiceOfferingForNodesScale(ServiceOffering serviceOffering, KubernetesClusterVO kubernetesCluster, KubernetesSupportedVersion clusterVersion) {
        if (serviceOffering.isDynamic()) {
            throw new InvalidParameterValueException(String.format("Custom service offerings are not supported for Kubernetes clusters. Kubernetes cluster : %s, service offering : %s", kubernetesCluster.getName(), serviceOffering.getName()));
        }
        if (serviceOffering.getCpu() < MIN_KUBERNETES_CLUSTER_NODE_CPU || serviceOffering.getRamSize() < MIN_KUBERNETES_CLUSTER_NODE_RAM_SIZE) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be scaled with service offering : %s, Kubernetes cluster template(CoreOS) needs minimum %d vCPUs and %d MB RAM",
                    kubernetesCluster.getName(), serviceOffering.getName(), MIN_KUBERNETES_CLUSTER_NODE_CPU, MIN_KUBERNETES_CLUSTER_NODE_RAM_SIZE));
        }
        if (serviceOffering.getCpu() < clusterVersion.getMinimumCpu()) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be scaled with service offering : %s, associated Kubernetes version : %s needs minimum %d vCPUs",
                    kubernetesCluster.getName(), serviceOffering.getName(), clusterVersion.getName(), clusterVersion.getMinimumCpu()));
        }
        if (serviceOffering.getRamSize() < clusterVersion.getMinimumRamSize()) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be scaled with service offering : %s, associated Kubernetes version : %s needs minimum %d MB RAM",
                    kubernetesCluster.getName(), serviceOffering.getName(), clusterVersion.getName(), clusterVersion.getMinimumRamSize()));
        }
    }

    protected boolean isAnyNodeOfferingEmpty(Map<String, Long> map) {
        if (MapUtils.isEmpty(map)) {
            return true;
        }
        return map.values().stream().anyMatch(Objects::isNull);
    }

    protected void validateKubernetesClusterUpgradeParameters(UpgradeKubernetesClusterCmd cmd) {
        // Validate parameters
        ApiServiceConfiguration.validateEndpointUrl();

        final Long kubernetesClusterId = cmd.getId();
        final Long upgradeVersionId = cmd.getKubernetesVersionId();
        if (kubernetesClusterId == null || kubernetesClusterId < 1L) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }
        if (upgradeVersionId == null || upgradeVersionId < 1L) {
            throw new InvalidParameterValueException("Invalid Kubernetes version ID");
        }
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (kubernetesCluster == null || kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException(String.format("Upgrade kubernetes cluster is not supported for an externally managed cluster (%s)", kubernetesCluster.getName()));
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        if (!KubernetesCluster.State.Running.equals(kubernetesCluster.getState())) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s is not in running state", kubernetesCluster.getName()));
        }
        final DataCenter zone = dataCenterDao.findById(kubernetesCluster.getZoneId());
        if (zone == null) {
            logAndThrow(Level.WARN, String.format("Unable to find zone for Kubernetes cluster : %s", kubernetesCluster.getName()));
        }
        KubernetesSupportedVersionVO upgradeVersion = kubernetesSupportedVersionDao.findById(upgradeVersionId);
        if (upgradeVersion == null || upgradeVersion.getRemoved() != null) {
            throw new InvalidParameterValueException("Invalid Kubernetes version ID");
        }
        if (!KubernetesSupportedVersion.State.Enabled.equals(upgradeVersion.getState())) {
            throw new InvalidParameterValueException(String.format("Kubernetes version ID: %s for upgrade is in %s state", upgradeVersion.getUuid(), upgradeVersion.getState()));
        }
        KubernetesSupportedVersionVO clusterVersion = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (clusterVersion == null || clusterVersion.getRemoved() != null) {
            throw new InvalidParameterValueException(String.format("Invalid Kubernetes version associated with cluster : %s",
                    kubernetesCluster.getName()));
        }
        final List<ServiceOffering> effectiveServiceOfferings = new ArrayList<>(getEffectiveServiceOfferingsForCluster(kubernetesCluster));
        if (CollectionUtils.isEmpty(effectiveServiceOfferings)) {
            throw new CloudRuntimeException(String.format("Invalid service offering associated with Kubernetes cluster : %s", kubernetesCluster.getName()));
        }
        effectiveServiceOfferings.addAll(getNodeGroupServiceOfferings(kubernetesCluster));
        for (ServiceOffering serviceOffering : effectiveServiceOfferings) {
            if (serviceOffering.getCpu() < upgradeVersion.getMinimumCpu()) {
                throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be upgraded with Kubernetes version : %s which needs minimum %d vCPUs while associated service offering : %s offers only %d vCPUs",
                        kubernetesCluster.getName(), upgradeVersion.getName(), upgradeVersion.getMinimumCpu(), serviceOffering.getName(), serviceOffering.getCpu()));
            }
            if (serviceOffering.getRamSize() < upgradeVersion.getMinimumRamSize()) {
                throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s cannot be upgraded with Kubernetes version : %s which needs minimum %d MB RAM while associated service offering : %s offers only %d MB RAM",
                        kubernetesCluster.getName(), upgradeVersion.getName(), upgradeVersion.getMinimumRamSize(), serviceOffering.getName(), serviceOffering.getRamSize()));
            }
        }
        // Check upgradeVersion is either patch upgrade or immediate minor upgrade
        try {
            KubernetesVersionManagerImpl.canUpgradeKubernetesVersion(clusterVersion.getSemanticVersion(), upgradeVersion.getSemanticVersion());
        } catch (IllegalArgumentException e) {
            throw new InvalidParameterValueException(e.getMessage());
        }

        VMTemplateVO iso = templateDao.findById(upgradeVersion.getIsoId());
        if (iso == null) {
            throw new InvalidParameterValueException(String.format("Invalid ISO associated with version : %s",  upgradeVersion.getName()));
        }
        if (CollectionUtils.isEmpty(templateJoinDao.newTemplateView(iso, zone.getId(), true))) {
            throw new InvalidParameterValueException(String.format("ISO associated with version : %s is not in Ready state for datacenter : %s",  upgradeVersion.getName(), zone.getName()));
        }
    }

    protected boolean stateTransitTo(long kubernetesClusterId, KubernetesCluster.Event e) {
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        try {
            return _stateMachine.transitTo(kubernetesCluster, e, null, kubernetesClusterDao);
        } catch (NoTransitionException nte) {
            logger.warn("Failed to transition state of the Kubernetes cluster: {} in state {} on event {}", kubernetesCluster, kubernetesCluster.getState().toString(), e.toString(), nte);
            return false;
        }
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_CREATE,
            eventDescription = "creating Kubernetes cluster", create = true)
    public KubernetesCluster createUnmanagedKubernetesCluster(CreateKubernetesClusterCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }

        validateUnmanagedKubernetesClusterCreateParameters(cmd);

        final DataCenter zone = dataCenterDao.findById(cmd.getZoneId());
        final long controlNodeCount = cmd.getControlNodes();
        final long clusterSize = Objects.requireNonNullElse(cmd.getClusterSize(), 0L);
        final ServiceOffering serviceOffering = serviceOfferingDao.findById(cmd.getServiceOfferingId());
        Map<String, Long> nodeTypeOfferingMap = cmd.getServiceOfferingNodeTypeMap();
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        final KubernetesSupportedVersion clusterKubernetesVersion = kubernetesSupportedVersionDao.findById(cmd.getKubernetesVersionId());

        final Network network = networkDao.findById(cmd.getNetworkId());
        long cores = 0;
        long memory = 0;
        Long serviceOfferingId = null;
        if (serviceOffering != null) {
            serviceOfferingId = serviceOffering.getId();
            cores = serviceOffering.getCpu() * (controlNodeCount + clusterSize);
            memory = serviceOffering.getRamSize() * (controlNodeCount + clusterSize);
        }

        final Long finalServiceOfferingId = serviceOfferingId;
        final Long defaultNetworkId = network == null ? null : network.getId();
        final Long clusterKubernetesVersionId = clusterKubernetesVersion == null ? null : clusterKubernetesVersion.getId();
        final long finalCores = cores;
        final long finalMemory = memory;
        final KubernetesClusterVO cluster = Transaction.execute(new TransactionCallback<KubernetesClusterVO>() {
            @Override
            public KubernetesClusterVO doInTransaction(TransactionStatus status) {
                KubernetesClusterVO newCluster = new KubernetesClusterVO(cmd.getName(), cmd.getDisplayName(), zone.getId(), clusterKubernetesVersionId,
                        finalServiceOfferingId, null, defaultNetworkId, owner.getDomainId(),
                        owner.getAccountId(), controlNodeCount, clusterSize, KubernetesCluster.State.Running, cmd.getSSHKeyPairName(), finalCores, finalMemory,
                        cmd.getNodeRootDiskSize(), "", KubernetesCluster.ClusterType.ExternalManaged);
                kubernetesClusterDao.persist(newCluster);
                return newCluster;
            }
        });

        addKubernetesClusterDetails(cluster, network, cmd);

        if (logger.isInfoEnabled()) {
            logger.info(String.format("Kubernetes cluster with name: %s and ID: %s has been created", cluster.getName(), cluster.getUuid()));
        }
        CallContext.current().putContextParameter(KubernetesCluster.class, cluster.getUuid());
        return cluster;
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_CREATE,
            eventDescription = "creating Kubernetes cluster", create = true)
    public KubernetesCluster createManagedKubernetesCluster(CreateKubernetesClusterCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }

        validateManagedKubernetesClusterCreateParameters(cmd);

        final DataCenter zone = dataCenterDao.findById(cmd.getZoneId());
        final long controlNodeCount = cmd.getControlNodes();
        final long clusterSize = cmd.getClusterSize();
        final long etcdNodes = cmd.getEtcdNodes();
        final Map<String, Long> nodeTypeCount = Map.of(WORKER.name(), clusterSize,
                CONTROL.name(), controlNodeCount, ETCD.name(), etcdNodes);
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        final KubernetesSupportedVersion clusterKubernetesVersion = kubernetesSupportedVersionDao.findById(cmd.getKubernetesVersionId());
        final Hypervisor.HypervisorType hypervisor = cmd.getHypervisorType();
        final Long asNumber = cmd.getAsNumber();

        Map<String, Long> serviceOfferingNodeTypeMap = cmd.getServiceOfferingNodeTypeMap();
        Long defaultServiceOfferingId = cmd.getServiceOfferingId();
        String accountName = cmd.getAccountName();
        Long domainId = cmd.getDomainId();
        Long accountId = null;
        if (Objects.nonNull(accountName) && Objects.nonNull(domainId)) {
            Account account = accountDao.findActiveAccount(accountName, domainId);
            if (Objects.nonNull(account)) {
                accountId = account.getId();
            }
        }
        Hypervisor.HypervisorType hypervisorType = getHypervisorTypeAndValidateNodeDeployments(serviceOfferingNodeTypeMap, defaultServiceOfferingId, nodeTypeCount, zone, domainId, accountId, hypervisor);

        SecurityGroup securityGroup = null;
        if (zone.isSecurityGroupEnabled()) {
            securityGroup = getOrCreateSecurityGroupForAccount(owner);
        }

        Map<String, Long> templateNodeTypeMap = cmd.getTemplateNodeTypeMap();
        Map<String, List<Long>> affinityGroupNodeTypeMap = cmd.getAffinityGroupNodeTypeMap();
        final VMTemplateVO finalTemplate = getKubernetesServiceTemplate(zone, hypervisorType, templateNodeTypeMap, DEFAULT, clusterKubernetesVersion);
        final VMTemplateVO controlNodeTemplate = getKubernetesServiceTemplate(zone, hypervisorType, templateNodeTypeMap, CONTROL, clusterKubernetesVersion);
        final VMTemplateVO workerNodeTemplate = getKubernetesServiceTemplate(zone, hypervisorType, templateNodeTypeMap, WORKER, clusterKubernetesVersion);
        final VMTemplateVO etcdNodeTemplate = getKubernetesServiceTemplate(zone, hypervisorType, templateNodeTypeMap, ETCD, clusterKubernetesVersion);
        final Network defaultNetwork = getKubernetesClusterNetworkIfMissing(cmd.getName(), zone, owner, (int)controlNodeCount, (int)clusterSize, cmd.getExternalLoadBalancerIpAddress(), cmd.getNetworkId(), asNumber);

        final String defaultNodeGroupLabels = KubernetesClusterNodeGroupUtil.labelsToString(
                KubernetesClusterNodeGroupUtil.getLabelsFromApiMap(cmd.getNodeLabels()));
        final List<KubernetesClusterNodeGroupUtil.Taint> defaultNodeGroupTaintList = KubernetesClusterNodeGroupUtil.getTaintsFromApiMap(cmd.getNodeTaints());
        validateNodeGroupTaints(true, defaultNodeGroupTaintList);
        final String defaultNodeGroupTaints = KubernetesClusterNodeGroupUtil.taintsToString(defaultNodeGroupTaintList);

        final SecurityGroup finalSecurityGroup = securityGroup;
        final KubernetesClusterVO cluster = Transaction.execute(new TransactionCallback<KubernetesClusterVO>() {
            @Override
            public KubernetesClusterVO doInTransaction(TransactionStatus status) {
                Pair<Long, Long> capacityPair = calculateClusterCapacity(serviceOfferingNodeTypeMap, nodeTypeCount, defaultServiceOfferingId);
                final long cores = capacityPair.first();
                final long memory = capacityPair.second();

                KubernetesClusterVO newCluster = new KubernetesClusterVO(cmd.getName(), cmd.getDisplayName(), zone.getId(), clusterKubernetesVersion.getId(),
                        defaultServiceOfferingId, Objects.nonNull(finalTemplate) ? finalTemplate.getId() : null,
                        defaultNetwork.getId(), owner.getDomainId(), owner.getAccountId(), controlNodeCount, clusterSize,
                        KubernetesCluster.State.Created, cmd.getSSHKeyPairName(), cores, memory,
                        cmd.getNodeRootDiskSize(), "", KubernetesCluster.ClusterType.CloudManaged);
                newCluster.setCniConfigId(cmd.getCniConfigId());
                String cniConfigDetails = null;
                if (MapUtils.isNotEmpty(cmd.getCniConfigDetails())) {
                    cniConfigDetails = cmd.getCniConfigDetails().toString();
                }
                newCluster.setCniConfigDetails(cniConfigDetails);
                if (serviceOfferingNodeTypeMap.containsKey(WORKER.name())) {
                    newCluster.setWorkerNodeServiceOfferingId(serviceOfferingNodeTypeMap.get(WORKER.name()));
                }
                if (serviceOfferingNodeTypeMap.containsKey(CONTROL.name())) {
                    newCluster.setControlNodeServiceOfferingId(serviceOfferingNodeTypeMap.get(CONTROL.name()));
                }
                if (etcdNodes > 0) {
                    newCluster.setEtcdNodeTemplateId(etcdNodeTemplate.getId());
                    newCluster.setEtcdNodeCount(etcdNodes);
                    if (serviceOfferingNodeTypeMap.containsKey(ETCD.name())) {
                        newCluster.setEtcdNodeServiceOfferingId(serviceOfferingNodeTypeMap.get(ETCD.name()));
                    }
                }
                newCluster.setWorkerNodeTemplateId(workerNodeTemplate.getId());
                newCluster.setControlNodeTemplateId(controlNodeTemplate.getId());
                if (zone.isSecurityGroupEnabled()) {
                    newCluster.setSecurityGroupId(finalSecurityGroup.getId());
                }
                newCluster.setCsiEnabled(cmd.getEnableCsi());
                kubernetesClusterDao.persist(newCluster);
                createDefaultNodeGroup(newCluster, defaultNodeGroupLabels, defaultNodeGroupTaints, clusterSize);
                persistAffinityGroupMappings(newCluster.getId(),
                        addDefaultAntiAffinityGroups(newCluster, owner, nodeTypeCount, affinityGroupNodeTypeMap));
                addKubernetesClusterDetails(newCluster, defaultNetwork, cmd);
                return newCluster;
            }
        });

        if (logger.isInfoEnabled()) {
            logger.info("Kubernetes cluster {} has been created", cluster);
        }
        CallContext.current().putContextParameter(KubernetesCluster.class, cluster.getUuid());
        return cluster;
    }

    protected Pair<Long, Long> calculateClusterCapacity(Map<String, Long> map, Map<String, Long> nodeTypeCount, Long defaultServiceOfferingId) {
        long cores = 0L;
        long memory = 0L;
        for (String key : CLUSTER_NODES_TYPES_LIST) {
            if (nodeTypeCount.getOrDefault(key, 0L) == 0) {
                continue;
            }
            Long serviceOfferingId = map.getOrDefault(key, defaultServiceOfferingId);
            ServiceOffering serviceOffering = serviceOfferingDao.findById(serviceOfferingId);
            Long nodes = nodeTypeCount.get(key);
            cores = cores + (serviceOffering.getCpu() * nodes);
            memory = memory + (serviceOffering.getRamSize() * nodes);
        }
        return new Pair<>(cores, memory);
    }

    protected Hypervisor.HypervisorType getHypervisorTypeAndValidateNodeDeployments(Map<String, Long> serviceOfferingNodeTypeMap,
                                                                                    Long defaultServiceOfferingId,
                                                                                    Map<String, Long> nodeTypeCount,
                                                                                    DataCenter zone, Long domainId, Long accountId,
                                                                                    Hypervisor.HypervisorType hypervisorType) {
        Hypervisor.HypervisorType deploymentHypervisor = null;
        for (String nodeType : CLUSTER_NODES_TYPES_LIST) {
            if (!nodeTypeCount.containsKey(nodeType)) {
                continue;
            }
            Long serviceOfferingId = serviceOfferingNodeTypeMap.getOrDefault(nodeType, defaultServiceOfferingId);
            ServiceOffering serviceOffering = serviceOfferingDao.findById(serviceOfferingId);
            Long nodes = nodeTypeCount.getOrDefault(nodeType, defaultServiceOfferingId);
            try {
                if (nodeType.equalsIgnoreCase(ETCD.name()) &&
                        (!serviceOfferingNodeTypeMap.containsKey(ETCD.name()) || nodes == 0)) {
                    continue;
                }
                DeployDestination deployDestination = plan(nodes, zone, serviceOffering, domainId, accountId, hypervisorType);
                if (deployDestination.getCluster() == null) {
                    logAndThrow(Level.ERROR, String.format("Creating Kubernetes cluster failed due to error while finding suitable deployment plan for cluster in zone : %s", zone.getName()));
                }
                if (deploymentHypervisor == null) {
                    deploymentHypervisor = deployDestination.getCluster().getHypervisorType();
                    if (hypervisorType != deploymentHypervisor) {
                        String msg = String.format("The hypervisor type planned for the CKS cluster deployment %s is different " +
                                "from the selected hypervisor %s", deployDestination.getCluster().getHypervisorType(), hypervisorType);
                        logger.warn(msg);
                    }
                }
            } catch (InsufficientCapacityException e) {
                logAndThrow(Level.ERROR, String.format("Creating Kubernetes cluster failed due to insufficient capacity for %d nodes cluster in zone : %s with service offering : %s", nodes, zone.getName(), serviceOffering.getName()));
            }
        }
        return deploymentHypervisor;
    }

    private SecurityGroup getOrCreateSecurityGroupForAccount(Account owner) {
        String securityGroupName = String.format("%s-%s", KubernetesClusterActionWorker.CKS_CLUSTER_SECURITY_GROUP_NAME, owner.getUuid());
        String securityGroupDesc = String.format("%s and account %s", KubernetesClusterActionWorker.CKS_SECURITY_GROUP_DESCRIPTION, owner.getName());
        SecurityGroup securityGroup = securityGroupManager.getSecurityGroup(securityGroupName, owner.getId());
        if (securityGroup == null) {
            securityGroup = securityGroupManager.createSecurityGroup(securityGroupName, securityGroupDesc, owner.getDomainId(), owner.getId(), owner.getAccountName());
            if (securityGroup == null) {
                throw new CloudRuntimeException(String.format("Failed to create security group: %s", KubernetesClusterActionWorker.CKS_CLUSTER_SECURITY_GROUP_NAME));
            }
            List<String> cidrList = new ArrayList<>();
            cidrList.add(NetUtils.ALL_IP4_CIDRS);
            securityGroupService.authorizeSecurityGroupRule(securityGroup.getId(), NetUtils.TCP_PROTO,
                    KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_SSH_PORT_SG, KubernetesClusterActionWorker.CLUSTER_NODES_DEFAULT_SSH_PORT_SG,
                    null, null, cidrList, null, SecurityRule.SecurityRuleType.IngressRule);
            securityGroupService.authorizeSecurityGroupRule(securityGroup.getId(), NetUtils.TCP_PROTO,
                    KubernetesClusterActionWorker.CLUSTER_API_PORT, KubernetesClusterActionWorker.CLUSTER_API_PORT,
                    null, null, cidrList, null, SecurityRule.SecurityRuleType.IngressRule);
            securityGroupService.authorizeSecurityGroupRule(securityGroup.getId(), NetUtils.ALL_PROTO,
                    null, null, null, null, cidrList, null, SecurityRule.SecurityRuleType.EgressRule);
        }
        return securityGroup;
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_CREATE,
            eventDescription = "creating Kubernetes cluster", async = true)
    public void startKubernetesCluster(CreateKubernetesClusterCmd cmd) throws CloudRuntimeException, ManagementServerException, ResourceUnavailableException, InsufficientCapacityException {
        final Long id = cmd.getEntityId();
        if (KubernetesCluster.ClusterType.valueOf(cmd.getClusterType()) != KubernetesCluster.ClusterType.CloudManaged) {
            return;
        }
        final KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(id);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Failed to find Kubernetes cluster with given ID");
        }
        Account account = accountService.getAccount(kubernetesCluster.getAccountId());
        if (!startKubernetesCluster(kubernetesCluster.getId(), kubernetesCluster.getDomainId(), account.getAccountName(), cmd.getAsNumber(), true)) {
            throw new CloudRuntimeException(String.format("Failed to start created Kubernetes cluster: %s",
                    kubernetesCluster.getName()));
        }
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_START,
            eventDescription = "starting Kubernetes cluster", async = true)
    public void startKubernetesCluster(StartKubernetesClusterCmd cmd) throws CloudRuntimeException, ManagementServerException, ResourceUnavailableException, InsufficientCapacityException {
        final Long id = cmd.getId();
        if (id == null || id < 1L) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID provided");
        }
        final KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(id);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Given Kubernetes cluster was not found");
        }
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException(String.format("Start kubernetes cluster is not supported for " +
                    "an externally managed cluster (%s)", kubernetesCluster.getName()));
        }
        Account account = accountService.getAccount(kubernetesCluster.getAccountId());
        if (!startKubernetesCluster(kubernetesCluster.getId(), kubernetesCluster.getDomainId(), account.getAccountName(), null, false)) {
            throw new CloudRuntimeException(String.format("Failed to start Kubernetes cluster: %s",
                    kubernetesCluster.getName()));
        }
    }

    /**
     * Start operation can be performed at two different life stages of Kubernetes cluster. First when a freshly created cluster
     * in which case there are no resources provisioned for the Kubernetes cluster. So during start all the resources
     * are provisioned from scratch. Second kind of start, happens on  Stopped Kubernetes cluster, in which all resources
     * are provisioned (like volumes, nics, networks etc). It just that VM's are not in running state. So just
     * start the VM's (which can possibly implicitly start the network also).
     *
     * @param kubernetesClusterId
     * @param domainId
     * @param accountName
     * @param onCreate
     * @return
     * @throws CloudRuntimeException
     */
    @Override
    public boolean startKubernetesCluster(long kubernetesClusterId, Long domainId, String accountName, Long asNumber, boolean onCreate)
            throws CloudRuntimeException, ManagementServerException, ResourceUnavailableException, InsufficientCapacityException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        final KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Failed to find Kubernetes cluster with given ID");
        }
        if (kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s is already deleted",
                    kubernetesCluster.getName()));
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        if (kubernetesCluster.getState().equals(KubernetesCluster.State.Running)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Kubernetes cluster {} is in running state", kubernetesCluster);
            }
            return true;
        }
        if (kubernetesCluster.getState().equals(KubernetesCluster.State.Starting)) {
            if (logger.isDebugEnabled())
                logger.debug("Kubernetes cluster {} is already in starting state", kubernetesCluster);
            return true;
        }
        final DataCenter zone = dataCenterDao.findById(kubernetesCluster.getZoneId());
        if (zone == null) {
            logAndThrow(Level.WARN, String.format("Unable to find zone for Kubernetes cluster %s", kubernetesCluster));
        }
        Long accountId = null;
        if (Objects.nonNull(accountName) && Objects.nonNull(domainId)) {
            Account account = accountDao.findActiveAccount(accountName, domainId);
            if (Objects.nonNull(account)) {
                accountId = account.getId();
            }
        }
        KubernetesClusterStartWorker startWorker =
            new KubernetesClusterStartWorker(kubernetesCluster, this);
        startWorker = ComponentContext.inject(startWorker);
        if (onCreate) {
            // Start for Kubernetes cluster in 'Created' state
            String[] keys = getServiceUserKeys(kubernetesCluster);
            startWorker.setKeys(keys);
            try {
                return startWorker.startKubernetesClusterOnCreate(domainId, accountId, asNumber);
            } finally {
                revokeClusterTemplateLaunchPermission(kubernetesClusterId);
            }
        } else {
            // Start for Kubernetes cluster in 'Stopped' state. Resources are already provisioned, just need to be started
            return startWorker.startStoppedKubernetesCluster(domainId, accountId);
        }
    }

    protected String[] createUserApiKeyAndSecretKey(long userId) {
        CallContext.register(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM);
        try {
            return accountService.createApiKeyAndSecretKey(userId);
        } finally {
            CallContext.unregister();
        }
    }

    protected String[] getServiceUserKeys(Account owner) {
        String username = owner.getAccountName();
        if (!username.startsWith(KUBEADMIN_ACCOUNT_NAME + "-")) {
            username += "-" + KUBEADMIN_ACCOUNT_NAME;
        }
        UserAccount kubeadmin = accountService.getActiveUserAccount(username, owner.getDomainId());
        String[] keys;
        if (kubeadmin == null) {
            User kube = userDao.persist(new UserVO(owner.getAccountId(), username, UUID.randomUUID().toString(), owner.getAccountName(),
                    KUBEADMIN_ACCOUNT_NAME, "kubeadmin", null, UUID.randomUUID().toString(), User.Source.UNKNOWN));
            keys = createUserApiKeyAndSecretKey(kube.getId());
        } else {
            ApiKeyPairVO latestKeypair = ApiDBUtils.searchForLatestUserKeyPair(kubeadmin.getId());

            if (latestKeypair == null) {
                keys = createUserApiKeyAndSecretKey(kubeadmin.getId());
            } else {
                keys = new String[]{latestKeypair.getApiKey(), latestKeypair.getSecretKey()};
            }
        }
        return keys;
    }

    protected Role createProjectKubernetesAccountRole() {
        Role role = roleService.createRole(PROJECT_KUBEADMIN_ACCOUNT_ROLE_NAME, RoleType.User,
                PROJECT_KUBEADMIN_ACCOUNT_ROLE_NAME, false);
        for (Class<?> allowedApi : PROJECT_KUBERNETES_ACCOUNT_ROLE_ALLOWED_APIS) {
            final String apiName = BaseCmd.getCommandNameByClass(allowedApi);
            roleService.createRolePermission(role, new Rule(apiName), RolePermissionEntity.Permission.ALLOW,
                    String.format("Allow %s", apiName));
        }
        roleService.createRolePermission(role, new Rule("*"), RolePermissionEntity.Permission.DENY,
                "Deny all");
        logger.debug(String.format("Created default role for Kubernetes service account in projects: %s", role));
        return role;
    }

    public Role getProjectKubernetesAccountRole() {
        List<Role> roles = roleService.findRolesByName(PROJECT_KUBEADMIN_ACCOUNT_ROLE_NAME);
        if (CollectionUtils.isNotEmpty(roles)) {
            Role role = roles.get(0);
            logger.debug(String.format("Found default role for Kubernetes service account in projects: %s", role));
            return role;
        }
        return createProjectKubernetesAccountRole();
    }

    protected Account createProjectKubernetesAccount(final Project project, final String accountName) {
        CallContext.register(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM);
        try {
            Role role = getProjectKubernetesAccountRole();
            UserAccount userAccount = accountService.createUserAccount(accountName,
                    UUID.randomUUID().toString(), PROJECT_KUBERNETES_ACCOUNT_FIRST_NAME,
                    PROJECT_KUBERNETES_ACCOUNT_LAST_NAME, null, null, accountName, Account.Type.NORMAL, role.getId(),
                    project.getDomainId(), null, null, null, null, User.Source.NATIVE);
            projectManager.assignAccountToProject(project, userAccount.getAccountId(), ProjectAccount.Role.Regular,
                    userAccount.getId(), null);
            Account account = accountService.getAccount(userAccount.getAccountId());
            logger.debug(String.format("Created Kubernetes service account in project %s: %s", project, account));
            return account;
        } finally {
            CallContext.unregister();
        }
    }

    protected Account getProjectKubernetesAccount(final Account callerAccount, final boolean create) {
        Project project = ApiDBUtils.findProjectByProjectAccountId(callerAccount.getId());
        final String accountName = String.format("%s-%s", KUBEADMIN_ACCOUNT_NAME, UuidUtils.first(project.getUuid()));
        List<AccountVO> accounts = accountDao.findAccountsByName(accountName);
        for (AccountVO account : accounts) {
            if (projectManager.canAccessProjectAccount(account, project.getProjectAccountId())) {
                logger.debug(String.format("Created Kubernetes service account in project %s: %s", project, account));
                return account;
            }
        }
        return create ? createProjectKubernetesAccount(project, accountName) : null;
    }

    protected Account getProjectKubernetesAccount(final Account callerAccount) {
        return getProjectKubernetesAccount(callerAccount, true);
    }

    private String[] getServiceUserKeys(KubernetesClusterVO kubernetesCluster) {
        Account owner = accountService.getActiveAccountById(kubernetesCluster.getAccountId());
        if (owner == null) {
            owner = CallContext.current().getCallingAccount();
        }
        if (owner.getType() == Account.Type.PROJECT) {
            owner = getProjectKubernetesAccount(owner);
        }
        return getServiceUserKeys(owner);
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_STOP,
            eventDescription = "stopping Kubernetes cluster", async = true)
    public boolean stopKubernetesCluster(StopKubernetesClusterCmd cmd) throws CloudRuntimeException {
        long kubernetesClusterId = cmd.getId();
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        final KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Failed to find Kubernetes cluster with given ID");
        }
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException(String.format("Stop kubernetes cluster is not supported for an externally managed cluster (%s)", kubernetesCluster.getName()));
        }
        if (kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException(String.format("Kubernetes cluster : %s is already deleted", kubernetesCluster.getName()));
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        if (kubernetesCluster.getState().equals(KubernetesCluster.State.Stopped)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Kubernetes cluster: {} is already stopped", kubernetesCluster);
            }
            return true;
        }
        if (kubernetesCluster.getState().equals(KubernetesCluster.State.Stopping)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Kubernetes cluster: {} is getting stopped", kubernetesCluster);
            }
            return true;
        }
        checkNoNodeGroupOperationInProgress(kubernetesCluster);
        KubernetesClusterStopWorker stopWorker = new KubernetesClusterStopWorker(kubernetesCluster, this);
        stopWorker = ComponentContext.inject(stopWorker);
        return stopWorker.stop();
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_DELETE,
            eventDescription = "deleting Kubernetes cluster", async = true)
    public boolean deleteKubernetesCluster(DeleteKubernetesClusterCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        Long kubernetesClusterId = cmd.getId();
        final KubernetesClusterVO cluster = kubernetesClusterDao.findById(kubernetesClusterId);
        if (cluster == null) {
            throw new InvalidParameterValueException("Invalid cluster id specified");
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, cluster);
        if (cluster.getClusterType() == KubernetesCluster.ClusterType.CloudManaged) {
            return destroyKubernetesCluster(cluster);
        } else {
            boolean cleanup = cmd.getCleanup();
            boolean expunge = cmd.getExpunge();
            if (cleanup || expunge) {
                CallContext ctx = CallContext.current();

                if (expunge && !accountManager.isAdmin(ctx.getCallingAccount().getId()) && !AllowUserExpungeRecoverVm.valueIn(cmd.getEntityOwnerId())) {
                    throw new PermissionDeniedException("Parameter " + ApiConstants.EXPUNGE + " can be passed by Admin only. Or when the allow.user.expunge.recover.vm key is set.");
                }

                List<KubernetesClusterVmMapVO> vmMapList = kubernetesClusterVmMapDao.listByClusterId(kubernetesClusterId);
                List<VMInstanceVO> vms = vmMapList.stream().map(vmMap -> vmInstanceDao.findById(vmMap.getVmId())).collect(Collectors.toList());
                if (checkIfVmsAssociatedWithBackupOffering(vms)) {
                    throw new CloudRuntimeException("Unable to delete Kubernetes cluster, as node(s) are associated to a backup offering");
                }
                for (KubernetesClusterVmMapVO vmMap : vmMapList) {
                    try {
                        userVmService.destroyVm(vmMap.getVmId(), expunge);
                        if (expunge) {
                            userVmService.expungeVm(vmMap.getVmId());
                        }
                    } catch (Exception exception) {
                        logMessage(Level.WARN, String.format("Failed to destroy vm %d", vmMap.getVmId()), exception);
                    }
                }
            }
            return Transaction.execute((TransactionCallback<Boolean>) status -> {
                kubernetesClusterDetailsDao.removeDetails(kubernetesClusterId);
                kubernetesClusterVmMapDao.removeByClusterId(kubernetesClusterId);
                if (kubernetesClusterDao.remove(kubernetesClusterId)) {
                    deleteProjectKubernetesAccountIfNeeded(cluster);
                    return true;
                }
                return false;
            });
        }
    }

    public static boolean checkIfVmsAssociatedWithBackupOffering(List<VMInstanceVO> vms) {
        for(VMInstanceVO vm : vms) {
            if (vm != null && Objects.nonNull(vm.getBackupOfferingId())) {
               return true;
            }
        }
        return false;
    }

    @Override
    public ListResponse<KubernetesClusterResponse> listKubernetesClusters(ListKubernetesClustersCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        final CallContext ctx = CallContext.current();
        final Account caller = ctx.getCallingAccount();
        final Long clusterId = cmd.getId();
        final String state = cmd.getState();
        final String name = cmd.getName();
        final String keyword = cmd.getKeyword();
        final String cmdClusterType = cmd.getClusterType();
        List<KubernetesClusterResponse> responsesList = new ArrayList<KubernetesClusterResponse>();
        List<Long> permittedAccounts = new ArrayList<Long>();
        Ternary<Long, Boolean, Project.ListProjectResourcesCriteria> domainIdRecursiveListProject = new Ternary<Long, Boolean, Project.ListProjectResourcesCriteria>(cmd.getDomainId(), cmd.isRecursive(), null);
        accountManager.buildACLSearchParameters(caller, clusterId, cmd.getAccountName(), cmd.getProjectId(), permittedAccounts, domainIdRecursiveListProject, cmd.listAll(), false);
        Long domainId = domainIdRecursiveListProject.first();
        Boolean isRecursive = domainIdRecursiveListProject.second();
        Project.ListProjectResourcesCriteria listProjectResourcesCriteria = domainIdRecursiveListProject.third();

        KubernetesCluster.ClusterType clusterType = null;

        if (cmdClusterType != null) {
            try {
             clusterType = KubernetesCluster.ClusterType.valueOf(cmdClusterType);
            } catch (IllegalArgumentException exception) {
                throw new InvalidParameterValueException("Unable to resolve cluster type " + cmdClusterType + " to a supported value (CloudManaged, ExternalManaged)");
            }
        }

        Filter searchFilter = new Filter(KubernetesClusterVO.class, "id", true, cmd.getStartIndex(), cmd.getPageSizeVal());
        SearchBuilder<KubernetesClusterVO> sb = kubernetesClusterDao.createSearchBuilder();
        accountManager.buildACLSearchBuilder(sb, domainId, isRecursive, permittedAccounts, listProjectResourcesCriteria);
        sb.and("id", sb.entity().getId(), SearchCriteria.Op.EQ);
        sb.and("name", sb.entity().getName(), SearchCriteria.Op.EQ);
        sb.and("keyword", sb.entity().getName(), SearchCriteria.Op.LIKE);
        sb.and("state", sb.entity().getState(), SearchCriteria.Op.IN);
        sb.and("cluster_type", sb.entity().getClusterType(), SearchCriteria.Op.EQ);
        SearchCriteria<KubernetesClusterVO> sc = sb.create();
        accountManager.buildACLSearchCriteria(sc, domainId, isRecursive, permittedAccounts, listProjectResourcesCriteria);
        if (state != null) {
            sc.setParameters("state", state);
        }
        if(keyword != null){
            sc.setParameters("keyword", "%" + keyword + "%");
        }
        if (clusterId != null) {
            sc.setParameters("id", clusterId);
        }
        if (name != null) {
            sc.setParameters("name", name);
        }
        if (clusterType != null) {
            sc.setParameters("cluster_type", clusterType);
        }
        Pair<List<KubernetesClusterVO>, Integer> kubernetesClustersAndCount = kubernetesClusterDao.searchAndCount(sc, searchFilter);
        for (KubernetesClusterVO cluster : kubernetesClustersAndCount.first()) {
            KubernetesClusterResponse clusterResponse = createKubernetesClusterResponse(cluster.getId());
            responsesList.add(clusterResponse);
        }
        ListResponse<KubernetesClusterResponse> response = new ListResponse<>();
        response.setResponses(responsesList, kubernetesClustersAndCount.second());
        return response;
    }

    public KubernetesClusterConfigResponse getKubernetesClusterConfig(GetKubernetesClusterConfigCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        final Long clusterId = cmd.getId();
        KubernetesCluster kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID specified");
        }
        Account caller = CallContext.current().getCallingAccount();
        accountManager.checkAccess(caller, SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        KubernetesClusterConfigResponse response = new KubernetesClusterConfigResponse();
        response.setId(kubernetesCluster.getUuid());
        response.setName(kubernetesCluster.getName());
        String configData = "";
        KubernetesClusterDetailsVO clusterDetailsVO = kubernetesClusterDetailsDao.findDetail(kubernetesCluster.getId(), "kubeConfigData");
        if (clusterDetailsVO != null && StringUtils.isNotEmpty(clusterDetailsVO.getValue())) {
            configData = new String(Base64.decodeBase64(clusterDetailsVO.getValue()));
        } else {
            String exceptionMessage = KubernetesCluster.State.Starting.equals(kubernetesCluster.getState()) ?
                    String.format("Setup is in progress for Kubernetes cluster : %s, config not available at this moment", kubernetesCluster.getName()) :
                    String.format("Config not found for Kubernetes cluster : %s", kubernetesCluster.getName());
            throw new CloudRuntimeException(exceptionMessage);
        }
        response.setConfigData(configData);
        response.setObjectName("clusterconfig");
        return response;
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_SCALE,
            eventDescription = "scaling Kubernetes cluster", async = true)
    public boolean scaleKubernetesCluster(ScaleKubernetesClusterCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        final Pair<KubernetesClusterVO, Boolean> clusterAndRunning = startKubernetesClusterScale(cmd);
        final KubernetesClusterVO kubernetesCluster = clusterAndRunning.first();
        final boolean running = clusterAndRunning.second();
        boolean success = false;
        try {
            KubernetesClusterScaleWorker scaleWorker = createScaleWorker(cmd, kubernetesCluster);
            scaleWorker.setClusterStateManagedByCaller(running);
            success = scaleWorker.scaleCluster();
            return success;
        } finally {
            revokeClusterTemplateLaunchPermission(kubernetesCluster.getId());
            try {
                syncDefaultNodeGroupWithCluster(kubernetesCluster.getId());
            } finally {
                if (running) {
                    finishKubernetesClusterScale(kubernetesCluster.getId(), success);
                }
            }
        }
    }

    protected KubernetesClusterScaleWorker createScaleWorker(final ScaleKubernetesClusterCmd cmd, final KubernetesClusterVO kubernetesCluster) {
        Map<String, ServiceOffering> nodeToOfferingMap = createNodeTypeToServiceOfferingMap(cmd.getServiceOfferingNodeTypeMap(), cmd.getServiceOfferingId(), kubernetesCluster);
        KubernetesClusterScaleWorker scaleWorker =
            new KubernetesClusterScaleWorker(kubernetesCluster,
                nodeToOfferingMap,
                cmd.getClusterSize(),
                cmd.getNodeIds(),
                cmd.isAutoscalingEnabled(),
                cmd.getMinSize(),
                cmd.getMaxSize(),
                this);
        scaleWorker.setKeys(getServiceUserKeys(kubernetesCluster));
        return ComponentContext.inject(scaleWorker);
    }

    /**
     * Validates the scale operation and moves a Running cluster to the Scaling state under the node groups lock, so that
     * no operation on a node group can start in between, or until the cluster is scaled
     * @return the cluster, as it was before the operation, and whether it was Running
     */
    protected Pair<KubernetesClusterVO, Boolean> startKubernetesClusterScale(final ScaleKubernetesClusterCmd cmd) {
        return executeWithKubernetesClusterLock(cmd.getId(), NODE_GROUPS_LOCK, () -> {
            validateKubernetesClusterScaleParameters(cmd);
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(cmd.getId());
            boolean running = KubernetesCluster.State.Running.equals(kubernetesCluster.getState());
            checkNoNodeGroupOperationInProgress(kubernetesCluster);
            if (running && !stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.ScaleUpRequested)) {
                throw new CloudRuntimeException(String.format("Unable to start scaling Kubernetes cluster %s", kubernetesCluster.getName()));
            }
            return new Pair<>(kubernetesCluster, running);
        });
    }

    private void finishKubernetesClusterScale(final long clusterId, final boolean success) {
        executeWithKubernetesClusterLock(clusterId, NODE_GROUPS_LOCK, () ->
                stateTransitTo(clusterId, success ? KubernetesCluster.Event.OperationSucceeded : KubernetesCluster.Event.OperationFailed));
    }

    private void checkNoNodeGroupOperationInProgress(final KubernetesCluster kubernetesCluster) {
        if (isNodeGroupOperationInProgress(kubernetesCluster.getId())) {
            throw new PermissionDeniedException(String.format("Operations are in progress on the node groups of Kubernetes cluster %s, wait for them to complete",
                    kubernetesCluster.getName()));
        }
    }

    /**
     * Moves the cluster to the state of an operation on the cluster itself, which is refused while operations on its
     * node groups are in progress. The operations on the node groups can not start once the cluster left the Running state.
     * It is also refused when another operation on the cluster changed its state since this one was validated
     */
    public void startClusterOperation(final KubernetesCluster kubernetesCluster, final KubernetesCluster.Event event) {
        executeWithKubernetesClusterLock(kubernetesCluster.getId(), NODE_GROUPS_LOCK, () -> {
            checkNoNodeGroupOperationInProgress(kubernetesCluster);
            KubernetesCluster.State state = kubernetesClusterDao.findById(kubernetesCluster.getId()).getState();
            if (KubernetesCluster.Event.DestroyRequested.equals(event) && KubernetesCluster.State.Destroying.equals(state) &&
                    KubernetesCluster.State.Destroying.equals(kubernetesCluster.getState())) {
                // The deletion of the cluster failed before, it is attempted again. When the cluster was not in this state
                // yet when the deletion was requested, another deletion started in between and this one is refused
                return null;
            }
            if (!stateTransitTo(kubernetesCluster.getId(), event)) {
                throw new PermissionDeniedException(String.format(CLUSTER_OPERATION_STATES.contains(state) ?
                        "Kubernetes cluster %s is in %s state, wait for the operation in progress to complete" :
                        "The operation can not be performed on Kubernetes cluster %s in %s state", kubernetesCluster.getName(), state));
            }
            return null;
        });
    }

    /**
     * Creates a map for the requested node type service offering
     * For the node type DEFAULT: Every node is scaled to the same offering
     */
    protected Map<String, ServiceOffering> createNodeTypeToServiceOfferingMap(Map<String, Long> idsMapping,
                                                                              Long serviceOfferingId, KubernetesClusterVO kubernetesCluster) {
        Map<String, ServiceOffering> map = new HashMap<>();
        if (MapUtils.isNotEmpty(idsMapping)) {
            for (String key : CLUSTER_NODES_TYPES_LIST) {
                if (idsMapping.containsKey(key)) {
                    map.put(key, serviceOfferingDao.findById(idsMapping.get(key)));
                }
            }
            return map;
        }
        Long defaultOfferingId = serviceOfferingId != null ? serviceOfferingId : kubernetesCluster.getServiceOfferingId();
        if (defaultOfferingId != null) {
            ServiceOfferingVO offering = serviceOfferingDao.findById(defaultOfferingId);
            if (offering != null) {
                map.put(DEFAULT.name(), offering);
            }
        }
        return map;
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_UPGRADE,
            eventDescription = "upgrading Kubernetes cluster", async = true)
    public boolean upgradeKubernetesCluster(UpgradeKubernetesClusterCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }

        validateKubernetesClusterUpgradeParameters(cmd);
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(cmd.getId());
        String[] keys = getServiceUserKeys(kubernetesCluster);
        KubernetesClusterUpgradeWorker upgradeWorker =
            new KubernetesClusterUpgradeWorker(kubernetesClusterDao.findById(cmd.getId()),
                kubernetesSupportedVersionDao.findById(cmd.getKubernetesVersionId()), this, keys);
        upgradeWorker = ComponentContext.inject(upgradeWorker);
        return upgradeWorker.upgradeCluster();
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_AFFINITY_UPDATE,
            eventDescription = "updating Kubernetes cluster affinity groups")
    public boolean updateKubernetesClusterAffinityGroups(UpdateKubernetesClusterAffinityGroupCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterVO kubernetesCluster = validateClusterForAffinityGroupUpdate(cmd.getId());
        Map<String, List<Long>> affinityGroupNodeTypeMap = cmd.getAffinityGroupNodeTypeMap();
        validateNodeAffinityGroups(affinityGroupNodeTypeMap, kubernetesCluster.getAccountId());

        final Long clusterId = kubernetesCluster.getId();
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                kubernetesClusterAffinityGroupMapDao.removeByClusterId(clusterId);
                persistAffinityGroupMappings(clusterId, affinityGroupNodeTypeMap);
                syncVmAffinityGroups(clusterId, affinityGroupNodeTypeMap);
            }
        });
        logger.info("Updated affinity groups for Kubernetes cluster {}", kubernetesCluster.getName());
        return true;
    }

    private KubernetesClusterVO validateClusterForAffinityGroupUpdate(Long clusterId) {
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (Objects.isNull(kubernetesCluster) || Objects.nonNull(kubernetesCluster.getRemoved())) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }
        if (!KubernetesCluster.ClusterType.CloudManaged.equals(kubernetesCluster.getClusterType())) {
            throw new InvalidParameterValueException("Affinity groups can only be updated for CloudManaged Kubernetes clusters");
        }
        if (!KubernetesCluster.State.Stopped.equals(kubernetesCluster.getState())) {
            throw new InvalidParameterValueException(String.format(
                    "Kubernetes cluster %s must be stopped before updating affinity groups (current state: %s)",
                    kubernetesCluster.getName(), kubernetesCluster.getState()));
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(),
                SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        return kubernetesCluster;
    }

    private void validateNodeAffinityGroups(Map<String, List<Long>> affinityGroupNodeTypeMap, long ownerAccountId) {
        if (MapUtils.isEmpty(affinityGroupNodeTypeMap)) {
            return;
        }
        Account owner = accountDao.findById(ownerAccountId);
        for (List<Long> affinityGroupIds : affinityGroupNodeTypeMap.values()) {
            for (Long affinityGroupId : affinityGroupIds) {
                AffinityGroupVO affinityGroup = affinityGroupDao.findById(affinityGroupId);
                if (Objects.isNull(affinityGroup)) {
                    throw new InvalidParameterValueException("Unable to find affinity group with ID: " + affinityGroupId);
                }
                if (affinityGroup.getAccountId() != owner.getAccountId()) {
                    throw new InvalidParameterValueException(String.format(
                            "Affinity group %s does not belong to the cluster owner account %s",
                            affinityGroup.getName(), owner.getAccountName()));
                }
            }
        }
    }

    private void syncVmAffinityGroups(Long clusterId, Map<String, List<Long>> affinityGroupNodeTypeMap) {
        List<KubernetesClusterVmMapVO> clusterVmMappings = kubernetesClusterVmMapDao.listByClusterId(clusterId);
        if (CollectionUtils.isEmpty(clusterVmMappings)) {
            return;
        }
        Map<String, List<Long>> nodeTypeAffinityMap = MapUtils.isEmpty(affinityGroupNodeTypeMap)
                ? Collections.emptyMap() : affinityGroupNodeTypeMap;
        for (KubernetesClusterVmMapVO clusterVmMapping : clusterVmMappings) {
            if (clusterVmMapping.isExternalNode()) {
                continue;
            }
            String nodeType = getNodeType(clusterVmMapping);
            affinityGroupVMMapDao.updateMap(clusterVmMapping.getVmId(),
                    nodeTypeAffinityMap.getOrDefault(nodeType, Collections.emptyList()));
        }
    }

    private String getNodeType(KubernetesClusterVmMapVO clusterVmMapping) {
        if (clusterVmMapping.isControlNode()) {
            return CONTROL.name();
        } else if (clusterVmMapping.isEtcdNode()) {
            return ETCD.name();
        }
        return WORKER.name();
    }

    private void updateNodeCount(KubernetesClusterVO kubernetesCluster) {
        List<KubernetesClusterVmMapVO> nodeList = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());
        kubernetesCluster.setControlNodeCount(nodeList.stream().filter(KubernetesClusterVmMapVO::isControlNode).count());
        kubernetesCluster.setNodeCount(nodeList.size() - kubernetesCluster.getControlNodeCount());
        kubernetesClusterDao.persist(kubernetesCluster);
    }

    @Override
    public boolean addVmsToCluster(AddVirtualMachinesToKubernetesClusterCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        List<Long> vmIds = cmd.getVmIds();
        Long clusterId = cmd.getId();

        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID specified");
        }
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException("VM cannot be added to a CloudStack managed Kubernetes cluster");
        }

        // User should have access to both VM and Kubernetes cluster
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);

        for (Long vmId : vmIds) {
            VMInstanceVO vmInstance = vmInstanceDao.findById(vmId);
            if (vmInstance == null) {
                throw new InvalidParameterValueException("Invalid VM ID specified");
            }
            accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, vmInstance);
        }

        KubernetesClusterVmMapVO clusterVmMap = null;
        List<KubernetesClusterVmMapVO> clusterVmMapList = kubernetesClusterVmMapDao.listByClusterIdAndVmIdsIn(clusterId, vmIds);
        ArrayList<Long> alreadyExistingVmIds = new ArrayList<>();
        for (KubernetesClusterVmMapVO clusterVmMapVO : clusterVmMapList) {
            alreadyExistingVmIds.add(clusterVmMapVO.getVmId());
        }
        vmIds.removeAll(alreadyExistingVmIds);
        for (Long vmId : vmIds) {
            clusterVmMap = new KubernetesClusterVmMapVO(clusterId, vmId, cmd.isControlNode());
            kubernetesClusterVmMapDao.persist(clusterVmMap);
        }
        updateNodeCount(kubernetesCluster);
        return true;
    }

    @Override
    public boolean addNodesToKubernetesCluster(AddNodesToKubernetesClusterCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterVO kubernetesCluster = validateCluster(cmd.getClusterId());
        long networkId = kubernetesCluster.getNetworkId();
        NetworkVO networkVO = networkDao.findById(networkId);
        List<Long> validNodeIds = validateNodes(cmd.getNodeIds(), networkId, networkVO.getName(), false);
        if (validNodeIds.isEmpty()) {
            throw new CloudRuntimeException("No valid nodes found to be added to the Kubernetes cluster");
        }
        validateNodeAffinityGroups(validNodeIds, kubernetesCluster);
        KubernetesClusterAddWorker addWorker = new KubernetesClusterAddWorker(kubernetesCluster, KubernetesClusterManagerImpl.this);
        addWorker = ComponentContext.inject(addWorker);
        try {
            return addWorker.addNodesToCluster(validNodeIds, cmd.isMountCksIsoOnVr(), cmd.isManualUpgrade());
        } finally {
            syncDefaultNodeGroupWithCluster(kubernetesCluster.getId());
        }
    }

    @Override
    public boolean removeNodesFromKubernetesCluster(RemoveNodesFromKubernetesClusterCmd cmd) throws Exception {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterVO kubernetesCluster = validateCluster(cmd.getClusterId());
        List<Long> validNodeIds = validateNodes(cmd.getNodeIds(), null, null, true);
        if (validNodeIds.isEmpty()) {
            throw new CloudRuntimeException("No valid nodes found to be removed from the Kubernetes cluster");
        }
        KubernetesClusterRemoveWorker removeWorker = new KubernetesClusterRemoveWorker(kubernetesCluster, KubernetesClusterManagerImpl.this);
        removeWorker = ComponentContext.inject(removeWorker);
        try {
            return removeWorker.removeNodesFromCluster(validNodeIds);
        } finally {
            syncDefaultNodeGroupWithCluster(kubernetesCluster.getId());
        }
    }

    private KubernetesClusterVO validateCluster(long clusterId) {
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID specified");
        }
        Account caller = CallContext.current().getCallingAccount();
        accountManager.checkAccess(caller, SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        return kubernetesCluster;
    }

    protected List<Long> validateNodes(List<Long> nodeIds, Long networkId, String networkName, boolean removeNodes) {
        Account caller = CallContext.current().getCallingAccount();
        List<Long> validNodeIds = new ArrayList<>(new LinkedHashSet<>(nodeIds));
        for (Long id : new ArrayList<>(validNodeIds)) {
            VMInstanceVO node = vmInstanceDao.findById(id);
            if (Objects.isNull(node)) {
                logger.error(String.format("Failed to find node (physical or virtual machine) with ID: %s", id));
                validNodeIds.remove(id);
                continue;
            }
            accountManager.checkAccess(caller, SecurityChecker.AccessType.OperateEntry, false, node);
            if (!removeNodes) {
                VMTemplateVO template = templateDao.findById(node.getTemplateId());
                if (Objects.isNull(template)) {
                    logger.error((String.format("Failed to find template with ID: %s", id)));
                    validNodeIds.remove(id);
                } else if (!template.isForCks()) {
                    logger.error(String.format("Node: %s is deployed with a template that is not marked to be used for CKS", node.getId()));
                    validNodeIds.remove(id);
                }
                NicVO nicVO = nicDao.findDefaultNicForVM(id);
                if (networkId != nicVO.getNetworkId()) {
                    logger.error(String.format("Node: %s does not have its default NIC in the kubernetes cluster network: %s", node.getId(), networkName));
                    validNodeIds.remove(id);
                }
                for (KubernetesClusterVmMapVO clusterVmMapVO : kubernetesClusterVmMapDao.listByVmId(id)) {
                    KubernetesClusterVO mappedCluster = kubernetesClusterDao.findById(clusterVmMapVO.getClusterId());
                    if (Objects.nonNull(mappedCluster)) {
                        logger.warn(String.format("Node: %s is already part of the Kubernetes cluster %s", node.getId(), mappedCluster.getUuid()));
                        validNodeIds.remove(id);
                        break;
                    }
                }
            }
        }
        return validNodeIds;
    }

    protected void validateNodeAffinityGroups(List<Long> nodeIds, KubernetesCluster cluster) {
        List<Long> workerAffinityGroupIds = kubernetesClusterAffinityGroupMapDao.listAffinityGroupIdsByClusterIdAndNodeType(
                cluster.getId(), WORKER.name());
        if (CollectionUtils.isEmpty(workerAffinityGroupIds)) {
            return;
        }

        Set<Long> existingWorkerHostIds = getExistingWorkerHostIds(cluster);

        for (Long affinityGroupId : workerAffinityGroupIds) {
            AffinityGroupVO affinityGroup = affinityGroupDao.findById(affinityGroupId);
            if (affinityGroup == null) {
                continue;
            }

            validateNodesAgainstExistingWorkers(nodeIds, existingWorkerHostIds, affinityGroup, cluster);
            validateNewNodesAntiAffinity(nodeIds, affinityGroup, cluster);
        }
    }

    protected Set<Long> getExistingWorkerHostIds(KubernetesCluster cluster) {
        List<KubernetesClusterVmMapVO> existingWorkerVms = kubernetesClusterVmMapDao.listByClusterIdAndVmType(cluster.getId(), WORKER);
        Set<Long> existingWorkerHostIds = new HashSet<>();
        for (KubernetesClusterVmMapVO workerVmMap : existingWorkerVms) {
            VMInstanceVO workerVm = vmInstanceDao.findById(workerVmMap.getVmId());
            if (workerVm != null && workerVm.getHostId() != null) {
                existingWorkerHostIds.add(workerVm.getHostId());
            }
        }
        return existingWorkerHostIds;
    }

    protected void validateNodesAgainstExistingWorkers(List<Long> nodeIds, Set<Long> existingWorkerHostIds,
                                                       AffinityGroupVO affinityGroup, KubernetesCluster cluster) {
        for (Long nodeId : nodeIds) {
            VMInstanceVO node = vmInstanceDao.findById(nodeId);
            if (node == null || node.getHostId() == null) {
                continue;
            }
            Long nodeHostId = node.getHostId();
            String nodeHostName = getHostName(nodeHostId);

            if (AffinityProcessorBase.AFFINITY_TYPE_HOST_ANTI.equals(affinityGroup.getType())) {
                if (existingWorkerHostIds.contains(nodeHostId)) {
                    throw new InvalidParameterValueException(String.format(
                            "Cannot add VM %s to cluster %s. VM is running on host %s which violates the cluster's " +
                            "host anti-affinity rule (affinity group: %s). Existing worker VMs are already running on this host.",
                            node.getInstanceName(), cluster.getName(), nodeHostName, affinityGroup.getName()));
                }
            } else if (AffinityProcessorBase.AFFINITY_TYPE_HOST.equals(affinityGroup.getType())) {
                if (!existingWorkerHostIds.isEmpty() && !existingWorkerHostIds.contains(nodeHostId)) {
                    List<String> existingHostNames = existingWorkerHostIds.stream()
                            .map(this::getHostName)
                            .collect(Collectors.toList());
                    throw new InvalidParameterValueException(String.format(
                            "Cannot add VM %s to cluster %s. VM is running on host %s which violates the cluster's " +
                            "host affinity rule (affinity group: %s). All worker VMs must run on the same host. " +
                            "Existing workers are on host(s): %s.",
                            node.getInstanceName(), cluster.getName(), nodeHostName, affinityGroup.getName(),
                            String.join(", ", existingHostNames)));
                }
            }
        }
    }

    protected void validateNewNodesAntiAffinity(List<Long> nodeIds, AffinityGroupVO affinityGroup, KubernetesCluster cluster) {
        if (!AffinityProcessorBase.AFFINITY_TYPE_HOST_ANTI.equals(affinityGroup.getType())) {
            return;
        }

        Set<Long> newNodeHostIds = new HashSet<>();
        for (Long nodeId : nodeIds) {
            VMInstanceVO node = vmInstanceDao.findById(nodeId);
            if (node != null && node.getHostId() != null) {
                Long nodeHostId = node.getHostId();
                if (newNodeHostIds.contains(nodeHostId)) {
                    String nodeHostName = getHostName(nodeHostId);
                    throw new InvalidParameterValueException(String.format(
                            "Cannot add VM %s to cluster %s. Multiple VMs being added are running on the same host %s, " +
                            "which violates the cluster's host anti-affinity rule (affinity group: %s).",
                            node.getInstanceName(), cluster.getName(), nodeHostName, affinityGroup.getName()));
                }
                newNodeHostIds.add(nodeHostId);
            }
        }
    }

    protected String getHostName(Long hostId) {
        HostVO host = hostDao.findById(hostId);
        return host != null ? host.getName() : String.valueOf(hostId);
    }

    @Override
    public List<RemoveVirtualMachinesFromKubernetesClusterResponse> removeVmsFromCluster(RemoveVirtualMachinesFromKubernetesClusterCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        List<Long> vmIds = cmd.getVmIds();
        Long clusterId = cmd.getId();

        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID specified");
        }
        if (!isCommandSupported(kubernetesCluster, cmd.getActualCommandName())) {
            throw new InvalidParameterValueException("VM cannot be removed from a CloudStack Managed Kubernetes cluster");
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);

        List<KubernetesClusterVmMapVO> kubernetesClusterVmMap = kubernetesClusterVmMapDao.listByClusterIdAndVmIdsIn(clusterId, vmIds);
        List<RemoveVirtualMachinesFromKubernetesClusterResponse> responseList = new ArrayList<>();

        Set<Long> vmIdsRemoved = new HashSet<>();

        for (KubernetesClusterVmMapVO clusterVmMap : kubernetesClusterVmMap) {
            RemoveVirtualMachinesFromKubernetesClusterResponse response = new RemoveVirtualMachinesFromKubernetesClusterResponse();
            UserVm vm = userVmService.getUserVm(clusterVmMap.getVmId());
            response.setVmId(vm.getUuid());
            response.setSuccess(kubernetesClusterVmMapDao.remove(clusterVmMap.getId()));
            response.setObjectName(cmd.getCommandName());
            responseList.add(response);
            vmIdsRemoved.add(clusterVmMap.getVmId());
        }

        for (Long vmId : vmIds) {
            if (!vmIdsRemoved.contains(vmId)) {
                RemoveVirtualMachinesFromKubernetesClusterResponse response = new RemoveVirtualMachinesFromKubernetesClusterResponse();
                VMInstanceVO vm = vmInstanceDao.findByIdIncludingRemoved(vmId);
                if (vm == null) {
                    response.setVmId(vmId.toString());
                    response.setDisplayText("Not a valid vm id");
                    vmIdsRemoved.add(vmId);
                } else {
                    response.setVmId(vm.getUuid());
                    vmIdsRemoved.add(vmId);
                    if (vm.isRemoved()) {
                        response.setDisplayText("VM is already removed");
                    } else {
                        response.setDisplayText("VM is not part of the cluster");
                    }
                }
                response.setObjectName(cmd.getCommandName());
                response.setSuccess(false);
                responseList.add(response);
            }
        }
        updateNodeCount(kubernetesCluster);
        return responseList;
    }

    protected void deleteProjectKubernetesAccount(Account projectAccount) {
        CallContext.register(User.UID_SYSTEM, Account.ACCOUNT_ID_SYSTEM);
        try {
            Account serviceAccount = getProjectKubernetesAccount(projectAccount, false);
            if (serviceAccount != null) {
                accountManager.deleteAccount(accountDao.findById(serviceAccount.getId()), User.UID_SYSTEM,
                        accountService.getSystemAccount());
            }
        } finally {
            CallContext.unregister();
        }
    }

    protected void deleteProjectKubernetesAccountIfNeeded(final KubernetesCluster kubernetesCluster) {
        Account owner = accountService.getAccount(kubernetesCluster.getAccountId());
        if (owner == null) {
            return;
        }
        if (Account.Type.PROJECT.equals(owner.getType()) &&
                kubernetesClusterDao.countNotForGCByAccount(owner.getAccountId()) == 0) {
            deleteProjectKubernetesAccount(owner);
        }
    }

    protected boolean destroyKubernetesCluster(KubernetesCluster kubernetesCluster, boolean deleteProjectAccount) {
        KubernetesClusterDestroyWorker destroyWorker = new KubernetesClusterDestroyWorker(kubernetesCluster,
                KubernetesClusterManagerImpl.this);
        destroyWorker = ComponentContext.inject(destroyWorker);
        boolean result = destroyWorker.destroy();
        if (deleteProjectAccount) {
            deleteProjectKubernetesAccountIfNeeded(kubernetesCluster);
        }
        return result;
    }

    protected boolean destroyKubernetesCluster(KubernetesCluster kubernetesCluster) {
        return destroyKubernetesCluster(kubernetesCluster, true);
    }

    @Override
    public void cleanupForAccount(Account account) {
        List<KubernetesClusterVO> clusters = kubernetesClusterDao.listForCleanupByAccount(account.getId());
        if (CollectionUtils.isEmpty(clusters)) {
            return;
        }
        logger.debug(String.format("Cleaning up %d Kubernetes cluster for %s", clusters.size(), account));
        for (KubernetesClusterVO cluster : clusters) {
            try {
                destroyKubernetesCluster(cluster, false);
            } catch (CloudRuntimeException e) {
                logger.warn(String.format("Failed to destroy Kubernetes cluster: %s during cleanup for %s",
                        cluster.getName(), account), e);
            }
        }
        if (!Account.Type.PROJECT.equals(account.getType())) {
            return;
        }
        deleteProjectKubernetesAccount(account);
    }

    /**
     * Runs the action holding the given lock of the Kubernetes cluster, shared by all the management servers
     */
    public <T> T executeWithKubernetesClusterLock(final long clusterId, final String purpose, final Supplier<T> action) {
        return executeWithLock(String.format("KubernetesCluster.%s.%d", purpose, clusterId), action);
    }

    protected <T> T executeWithLock(final String name, final Supplier<T> action) {
        GlobalLock lock = GlobalLock.getInternLock(name);
        try {
            if (!lock.lock(KUBERNETES_CLUSTER_LOCK_TIMEOUT)) {
                throw new CloudRuntimeException(String.format("Unable to acquire the lock %s", name));
            }
            try {
                return action.get();
            } finally {
                lock.unlock();
            }
        } finally {
            lock.releaseRef();
        }
    }

    protected long getExternalNodeCount(final long clusterId) {
        return kubernetesClusterVmMapDao.listByClusterId(clusterId).stream().filter(KubernetesClusterVmMapVO::isExternalNode).count();
    }

    /**
     * Creates the default node group of a CloudManaged cluster, which holds the worker nodes of the cluster size
     * except the external nodes, with the worker service offering and template of the cluster
     */
    protected KubernetesClusterNodeGroupVO createDefaultNodeGroup(final KubernetesClusterVO kubernetesCluster, final String labels,
                                                                  final String taints, final long nodeCount) {
        Long serviceOfferingId = kubernetesCluster.getWorkerNodeServiceOfferingId() != null ?
                kubernetesCluster.getWorkerNodeServiceOfferingId() : kubernetesCluster.getServiceOfferingId();
        Long templateId = kubernetesCluster.getWorkerNodeTemplateId() != null ?
                kubernetesCluster.getWorkerNodeTemplateId() : kubernetesCluster.getTemplateId();
        if (serviceOfferingId == null || templateId == null) {
            throw new CloudRuntimeException(String.format("Unable to find the worker service offering and template of the Kubernetes cluster %s",
                    kubernetesCluster.getName()));
        }
        KubernetesClusterNodeGroupVO nodeGroup = new KubernetesClusterNodeGroupVO(kubernetesCluster.getId(),
                KubernetesClusterNodeGroup.DEFAULT_NODE_GROUP_NAME, serviceOfferingId, templateId, labels, taints);
        nodeGroup.setDefault(true);
        nodeGroup.setNodeCount(nodeCount);
        nodeGroup.setAutoscalingEnabled(kubernetesCluster.getAutoscalingEnabled());
        nodeGroup.setMinSize(kubernetesCluster.getMinSize());
        nodeGroup.setMaxSize(kubernetesCluster.getMaxSize());
        nodeGroup.setUpdated(new Date());
        return kubernetesClusterNodeGroupDao.persist(nodeGroup);
    }

    /**
     * Sets the node group label on the worker nodes of the clusters created before node groups existed, whose default
     * node group is created by the database upgrade. The clusters which can not be labelled yet, e.g. as they are not
     * running, are retried on the next run. The attempts which fail, e.g. as the cluster is not reachable, are retried less
     * and less often, up to once a day, as the cluster can not be scaled during each of them
     */
    protected void labelPendingDefaultNodeGroups() {
        for (KubernetesClusterDetailsVO detail : kubernetesClusterDetailsDao.findDetails(DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL)) {
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(detail.getResourceId());
            if (kubernetesCluster == null || !KubernetesCluster.State.Running.equals(kubernetesCluster.getState())) {
                continue;
            }
            final Pair<Integer, Long> failuresAndNextAttempt = parseLabelPendingDetail(detail.getValue());
            KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(kubernetesCluster.getId());
            if (nodeGroup == null || failuresAndNextAttempt.second() > System.currentTimeMillis()) {
                continue;
            }
            try {
                labelDefaultNodeGroup(kubernetesCluster, nodeGroup);
                kubernetesClusterDetailsDao.removeDetail(kubernetesCluster.getId(), DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL);
            } catch (PermissionDeniedException e) {
                logger.debug("Another operation is in progress on Kubernetes cluster {}, its default node group will be labelled later", kubernetesCluster, e);
            } catch (Exception e) {
                final int failures = failuresAndNextAttempt.first() + 1;
                final long delay = getLabelRetryDelay(failures);
                logger.warn("Failed to label the nodes of the default node group of Kubernetes cluster {} ({} failed attempts), it will be retried in {} minutes",
                        kubernetesCluster, failures, TimeUnit.SECONDS.toMinutes(delay), e);
                kubernetesClusterDetailsDao.addDetail(kubernetesCluster.getId(), DEFAULT_NODE_GROUP_LABEL_PENDING_DETAIL,
                        String.format("%d:%d", failures, System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(delay)), false);
            }
        }
    }

    /**
     * @return the delay in seconds before the next attempt, doubled by each failure
     */
    protected static long getLabelRetryDelay(final int failures) {
        return Math.min(DEFAULT_NODE_GROUP_LABEL_MAX_INTERVAL, DEFAULT_NODE_GROUP_LABEL_INTERVAL << Math.min(failures - 1, 10));
    }

    /**
     * @return the number of failed attempts and the time of the next one, set after the first failure
     */
    private static Pair<Integer, Long> parseLabelPendingDetail(final String value) {
        String[] parts = StringUtils.split(value, ':');
        if (parts == null || parts.length != 2) {
            return new Pair<>(0, 0L);
        }
        return new Pair<>(NumberUtils.toInt(parts[0]), NumberUtils.toLong(parts[1]));
    }

    /**
     * Labels the nodes as an operation on the node group, so that its labels can not be updated at the same time
     */
    private void labelDefaultNodeGroup(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO defaultNodeGroup) {
        final AtomicBoolean failedBefore = new AtomicBoolean();
        final KubernetesClusterNodeGroupVO nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), defaultNodeGroup,
                KubernetesClusterNodeGroup.State.Updating, false, (cluster, group) -> {
                    failedBefore.set(KubernetesClusterNodeGroup.State.Error.equals(group.getState()));
                    return null;
                });
        try {
            createNodeGroupWorker(kubernetesCluster, nodeGroup).updateNodeGroupLabelsAndTaints(nodeGroup.getLabels(), nodeGroup.getTaints());
        } finally {
            // This operation was not requested by the user, it does not change whether the last one they requested failed
            finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), !failedBefore.get());
        }
    }

    /**
     * Labels the nodes in the background, on a single management server, as the clusters may not be reachable yet
     */
    private void scheduleDefaultNodeGroupsLabelling() {
        _nodeGroupExecutor.scheduleWithFixedDelay(new ManagedContextRunnable() {
            @Override
            protected void runInContext() {
                GlobalLock lock = GlobalLock.getInternLock("KubernetesCluster.DefaultNodeGroupsLabelling");
                try {
                    if (lock.lock(3)) {
                        try {
                            labelPendingDefaultNodeGroups();
                        } finally {
                            lock.unlock();
                        }
                    }
                } catch (Exception e) {
                    logger.warn("Failed to label the nodes of the default node groups", e);
                } finally {
                    lock.releaseRef();
                }
            }
        }, 120, DEFAULT_NODE_GROUP_LABEL_INTERVAL, TimeUnit.SECONDS);
    }

    /**
     * Records that the operations on node groups run by this management server are still running, however long they
     * take, so that they are not considered as stale by {@link #failStaleNodeGroupOperations()}
     */
    protected void refreshRunningNodeGroupOperations() {
        for (Long nodeGroupId : runningNodeGroupOperations) {
            try {
                KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findById(nodeGroupId);
                if (nodeGroup != null && nodeGroup.getState().isBusy()) {
                    nodeGroup.setUpdated(new Date());
                    kubernetesClusterNodeGroupDao.update(nodeGroupId, nodeGroup);
                }
            } catch (Exception e) {
                logger.warn("Failed to refresh the operation in progress on the node group with ID {}", nodeGroupId, e);
            }
        }
    }

    private void scheduleRunningNodeGroupOperationsRefresh() {
        _nodeGroupExecutor.scheduleWithFixedDelay(new ManagedContextRunnable() {
            @Override
            protected void runInContext() {
                refreshRunningNodeGroupOperations();
            }
        }, 60, 60, TimeUnit.SECONDS);
    }

    /**
     * Updates the default node group of the cluster after an operation on the worker nodes of the cluster size,
     * such as scaling the cluster or adding and removing external nodes
     */
    protected void syncDefaultNodeGroupWithCluster(final long clusterId) {
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                // The cluster row is locked as in syncNodeGroupEntries, both update the default node group from it
                KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.lockRow(clusterId, true);
                KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(clusterId);
                if (kubernetesCluster != null && nodeGroup != null) {
                    updateDefaultNodeGroupFromCluster(kubernetesCluster, nodeGroup);
                }
            }
        });
    }

    private void updateDefaultNodeGroupFromCluster(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup) {
        nodeGroup.setNodeCount(Math.max(0, kubernetesCluster.getNodeCount() - getExternalNodeCount(kubernetesCluster.getId())));
        Long serviceOfferingId = kubernetesCluster.getWorkerNodeServiceOfferingId() != null ?
                kubernetesCluster.getWorkerNodeServiceOfferingId() : kubernetesCluster.getServiceOfferingId();
        if (serviceOfferingId != null) {
            nodeGroup.setServiceOfferingId(serviceOfferingId);
        }
        nodeGroup.setAutoscalingEnabled(kubernetesCluster.getAutoscalingEnabled());
        nodeGroup.setMinSize(kubernetesCluster.getMinSize());
        nodeGroup.setMaxSize(kubernetesCluster.getMaxSize());
        kubernetesClusterNodeGroupDao.update(nodeGroup.getId(), nodeGroup);
    }

    /**
     * @return the CPU cores and memory (MB) of all the nodes of the cluster, from the actual service offering of each node
     */
    protected Pair<Long, Long> calculateClusterNodesCapacity(final long clusterId) {
        long cores = 0;
        long memory = 0;
        for (KubernetesClusterVmMapVO vmMap : kubernetesClusterVmMapDao.listByClusterId(clusterId)) {
            VMInstanceVO vm = vmInstanceDao.findById(vmMap.getVmId());
            if (vm == null) {
                continue;
            }
            ServiceOfferingVO offering = serviceOfferingDao.findByIdIncludingRemoved(vm.getId(), vm.getServiceOfferingId());
            cores += offering.getCpu();
            memory += offering.getRamSize();
        }
        return new Pair<>(cores, memory);
    }

    /**
     * Updates the node count and service offering of the node group from its nodes, and the node count, cores and
     * memory of the cluster accordingly. The cluster row is locked as several node groups can be scaled at the same time
     * @param newServiceOfferingId the new service offering of the node group, null to keep the existing one
     */
    public KubernetesClusterNodeGroupVO syncNodeGroupEntries(final long clusterId, final long nodeGroupId, final Long newServiceOfferingId) {
        return Transaction.execute((TransactionCallback<KubernetesClusterNodeGroupVO>) status -> {
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.lockRow(clusterId, true);
            KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findByIdIncludingRemoved(nodeGroupId);
            long oldCount = nodeGroup.getNodeCount();
            long newCount = kubernetesClusterVmMapDao.listByNodeGroupId(nodeGroupId).size();

            nodeGroup.setNodeCount(newCount);
            if (newServiceOfferingId != null) {
                nodeGroup.setServiceOfferingId(newServiceOfferingId);
            }
            kubernetesClusterNodeGroupDao.update(nodeGroupId, nodeGroup);

            Pair<Long, Long> capacity = calculateClusterNodesCapacity(clusterId);
            kubernetesCluster.setCores(capacity.first());
            kubernetesCluster.setMemory(capacity.second());
            if (nodeGroup.isDefault()) {
                kubernetesCluster.setNodeCount(Math.max(0, kubernetesCluster.getNodeCount() - oldCount + newCount));
                if (newServiceOfferingId != null) {
                    kubernetesCluster.setWorkerNodeServiceOfferingId(newServiceOfferingId);
                }
            } else {
                kubernetesCluster.setNodeGroupNodeCount(Math.max(0, kubernetesCluster.getNodeGroupNodeCount() - oldCount + newCount));
            }
            kubernetesClusterDao.update(clusterId, kubernetesCluster);
            return nodeGroup;
        });
    }

    private static String getTemplateLaunchPermissionLock(final long templateId, final long accountId) {
        return String.format("KubernetesCluster.TemplateLaunchPermission.%d.%d", templateId, accountId);
    }

    /**
     * @return whether another operation, on any cluster of the account or on their node groups, relies on the launch
     * permission granted to the account for the template
     * @param clusterId the cluster whose own operation is ignored, null for an operation on a node group
     * @param nodeGroupId the node group whose operation is ignored, null for an operation on a cluster
     */
    private boolean isTemplateLaunchPermissionHeldByOthers(final Long clusterId, final Long nodeGroupId, final long templateId, final long accountId) {
        boolean heldByNodeGroup = kubernetesClusterNodeGroupDao.listByStates(KubernetesClusterNodeGroup.State.Scaling).stream()
                .filter(group -> !Long.valueOf(group.getId()).equals(nodeGroupId) && group.isTemplatePermissionHeld() && group.getTemplateId() == templateId)
                .map(group -> kubernetesClusterDao.findById(group.getClusterId()))
                .anyMatch(cluster -> cluster != null && cluster.getAccountId() == accountId);
        // The state is checked as the detail is not removed when the management server is stopped during the operation
        return heldByNodeGroup || kubernetesClusterDetailsDao.findDetails(TEMPLATE_PERMISSION_HELD_DETAIL, String.valueOf(templateId), null).stream()
                .filter(detail -> !Long.valueOf(detail.getResourceId()).equals(clusterId))
                .map(detail -> kubernetesClusterDao.findById(detail.getResourceId()))
                .anyMatch(cluster -> cluster != null && cluster.getAccountId() == accountId && TEMPLATE_PERMISSION_CLUSTER_STATES.contains(cluster.getState()));
    }

    private void setTemplatePermissionHeld(final KubernetesClusterNodeGroupVO nodeGroup, final boolean held) {
        nodeGroup.setTemplatePermissionHeld(held);
        kubernetesClusterNodeGroupDao.update(nodeGroup.getId(), nodeGroup);
    }

    /**
     * Grants the owner of the cluster the permission to deploy nodes from the default CKS template, which is owned
     * by the system. The permission is shared by the operations on all the clusters of the owner and on their node groups,
     * and revoked by the last one of them. A permission which was not granted by these operations is never revoked
     */
    private void grantTemplateLaunchPermission(final Long clusterId, final Long nodeGroupId, final long templateId, final long accountId, final Runnable hold) {
        executeWithLock(getTemplateLaunchPermissionLock(templateId, accountId), () -> {
            boolean granted = launchPermissionDao.findByTemplateAndAccount(templateId, accountId) != null;
            if (!granted) {
                launchPermissionDao.persist(new LaunchPermissionVO(templateId, accountId));
            }
            if (!granted || isTemplateLaunchPermissionHeldByOthers(clusterId, nodeGroupId, templateId, accountId)) {
                hold.run();
            }
            return null;
        });
    }

    public void grantNodeGroupTemplateLaunchPermission(final long nodeGroupId, final long templateId, final long accountId) {
        grantTemplateLaunchPermission(null, nodeGroupId, templateId, accountId,
                () -> setTemplatePermissionHeld(kubernetesClusterNodeGroupDao.findById(nodeGroupId), true));
    }

    /**
     * Grants the launch permission for an operation on the cluster itself, i.e. its creation or scaling
     */
    public void grantClusterTemplateLaunchPermission(final long clusterId, final long templateId, final long accountId) {
        grantTemplateLaunchPermission(clusterId, null, templateId, accountId,
                () -> kubernetesClusterDetailsDao.addDetail(clusterId, TEMPLATE_PERMISSION_HELD_DETAIL, String.valueOf(templateId), false));
    }

    /**
     * Releases the launch permission granted for the operation on the cluster itself, if any. A failure is only logged
     * as it does not change the result of the operation
     */
    public void revokeClusterTemplateLaunchPermission(final long clusterId) {
        try {
            KubernetesClusterDetailsVO detail = kubernetesClusterDetailsDao.findDetail(clusterId, TEMPLATE_PERMISSION_HELD_DETAIL);
            KubernetesClusterVO kubernetesCluster = detail != null ? kubernetesClusterDao.findById(clusterId) : null;
            if (kubernetesCluster == null) {
                return;
            }
            final long templateId = Long.parseLong(detail.getValue());
            final long accountId = kubernetesCluster.getAccountId();
            executeWithLock(getTemplateLaunchPermissionLock(templateId, accountId), () -> {
                if (!isTemplateLaunchPermissionHeldByOthers(clusterId, null, templateId, accountId)) {
                    launchPermissionDao.removePermissions(templateId, Collections.singletonList(accountId));
                }
                kubernetesClusterDetailsDao.removeDetail(clusterId, TEMPLATE_PERMISSION_HELD_DETAIL);
                return null;
            });
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to revoke the launch permission of the template of the Kubernetes cluster with ID {}", clusterId, e);
        }
    }

    public void revokeNodeGroupTemplateLaunchPermission(final long nodeGroupId, final long templateId, final long accountId) {
        executeWithLock(getTemplateLaunchPermissionLock(templateId, accountId), () -> {
            KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findById(nodeGroupId);
            if (nodeGroup == null || !nodeGroup.isTemplatePermissionHeld()) {
                return null;
            }
            if (!isTemplateLaunchPermissionHeldByOthers(null, nodeGroupId, templateId, accountId)) {
                launchPermissionDao.removePermissions(templateId, Collections.singletonList(accountId));
            }
            setTemplatePermissionHeld(nodeGroup, false);
            return null;
        });
    }

    protected boolean isNodeGroupOperationInProgress(final long clusterId) {
        return kubernetesClusterNodeGroupDao.listByClusterId(clusterId).stream().anyMatch(group -> group.getState().isBusy());
    }

    /**
     * Starts an operation on a node group: the node group must not have another operation in progress and the cluster
     * must be Running, or Scaling for operations on its other node groups. The cluster stays in the Scaling state
     * while operations on its node groups are in progress, which prevents the operations on the cluster itself
     * @param newNodeGroup whether the node group is a new one to be persisted
     * @param validation validates the operation against the current cluster and node group, while no other operation can
     * be started on the cluster, and returns the number of nodes the operation brings the node group to, null when the
     * operation does not change it. These nodes are taken into account by the validation of the next operations
     */
    protected KubernetesClusterNodeGroupVO startNodeGroupOperation(final long clusterId, final KubernetesClusterNodeGroupVO nodeGroup,
                                                                   final KubernetesClusterNodeGroup.State operationState, final boolean newNodeGroup,
                                                                   final BiFunction<KubernetesClusterVO, KubernetesClusterNodeGroupVO, Long> validation) {
        return startNodeGroupOperation(clusterId, nodeGroup, operationState, newNodeGroup, validation, null);
    }

    /**
     * @param settingsUpdate saves the settings the next operations are validated against, while no other operation can
     * be started on the cluster, null when the operation does not change them
     */
    protected KubernetesClusterNodeGroupVO startNodeGroupOperation(final long clusterId, final KubernetesClusterNodeGroupVO nodeGroup,
                                                                   final KubernetesClusterNodeGroup.State operationState, final boolean newNodeGroup,
                                                                   final BiFunction<KubernetesClusterVO, KubernetesClusterNodeGroupVO, Long> validation,
                                                                   final Consumer<KubernetesClusterNodeGroupVO> settingsUpdate) {
        return executeWithKubernetesClusterLock(clusterId, NODE_GROUPS_LOCK, () -> {
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
            KubernetesClusterNodeGroupVO operationNodeGroup = nodeGroup;
            if (!newNodeGroup) {
                operationNodeGroup = kubernetesClusterNodeGroupDao.findById(nodeGroup.getId());
                if (operationNodeGroup == null) {
                    throw new InvalidParameterValueException("Invalid Kubernetes cluster node group ID");
                }
                if (operationNodeGroup.getState().isBusy()) {
                    throw new PermissionDeniedException(String.format("Node group %s is in %s state, wait for the operation in progress to complete",
                            operationNodeGroup.getName(), operationNodeGroup.getState()));
                }
            }
            boolean clusterRunning = KubernetesCluster.State.Running.equals(kubernetesCluster.getState());
            if (!clusterRunning && (!KubernetesCluster.State.Scaling.equals(kubernetesCluster.getState()) || !isNodeGroupOperationInProgress(clusterId))) {
                throw new PermissionDeniedException(String.format("Kubernetes cluster %s is in %s state, node groups can only be managed for a Running cluster",
                        kubernetesCluster.getName(), kubernetesCluster.getState()));
            }
            Long targetNodeCount = validation.apply(kubernetesCluster, operationNodeGroup);
            if (clusterRunning && !stateTransitTo(clusterId, KubernetesCluster.Event.ScaleUpRequested)) {
                throw new CloudRuntimeException(String.format("Unable to start the operation on the node groups of Kubernetes cluster %s", kubernetesCluster.getName()));
            }
            operationNodeGroup.setState(operationState);
            operationNodeGroup.setTargetNodeCount(targetNodeCount);
            operationNodeGroup.setManagementServerId(ManagementServerNode.getManagementServerId());
            operationNodeGroup.setUpdated(new Date());
            if (newNodeGroup) {
                operationNodeGroup = kubernetesClusterNodeGroupDao.persist(operationNodeGroup);
            } else {
                kubernetesClusterNodeGroupDao.update(operationNodeGroup.getId(), operationNodeGroup);
            }
            if (settingsUpdate != null) {
                settingsUpdate.accept(operationNodeGroup);
            }
            runningNodeGroupOperations.add(operationNodeGroup.getId());
            return operationNodeGroup;
        });
    }

    /**
     * Completes an operation on a node group, and moves the cluster back to the Running state when no operation is
     * in progress on its node groups anymore
     */
    protected void finishNodeGroupOperation(final long clusterId, final long nodeGroupId, final boolean success) {
        runningNodeGroupOperations.remove(nodeGroupId);
        executeWithKubernetesClusterLock(clusterId, NODE_GROUPS_LOCK, () -> {
            KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findById(nodeGroupId);
            if (nodeGroup != null) {
                nodeGroup.setState(success ? KubernetesClusterNodeGroup.State.Ready : KubernetesClusterNodeGroup.State.Error);
                nodeGroup.setTargetNodeCount(null);
                nodeGroup.setManagementServerId(null);
                nodeGroup.setUpdated(new Date());
                kubernetesClusterNodeGroupDao.update(nodeGroupId, nodeGroup);
            }
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
            if (kubernetesCluster != null && KubernetesCluster.State.Scaling.equals(kubernetesCluster.getState()) &&
                    !isNodeGroupOperationInProgress(clusterId)) {
                stateTransitTo(clusterId, KubernetesCluster.Event.OperationSucceeded);
            }
            return null;
        });
    }

    private List<KubernetesClusterNodeGroupVO> listNodeGroupsWithOperationInProgress() {
        return kubernetesClusterNodeGroupDao.listByStates(KubernetesClusterNodeGroup.State.Scaling,
                KubernetesClusterNodeGroup.State.Updating, KubernetesClusterNodeGroup.State.Deleting);
    }

    /**
     * Marks an operation on a node group which is not running anymore as failed, so that the node group and its cluster
     * can be managed again
     */
    private void failNodeGroupOperation(final KubernetesClusterNodeGroupVO nodeGroup) {
        try {
            KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(nodeGroup.getClusterId());
            if (kubernetesCluster != null) {
                if (nodeGroup.isTemplatePermissionHeld()) {
                    revokeNodeGroupTemplateLaunchPermission(nodeGroup.getId(), nodeGroup.getTemplateId(), kubernetesCluster.getAccountId());
                }
                syncNodeGroupEntries(nodeGroup.getClusterId(), nodeGroup.getId(), null);
            }
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to clean up after the operation on node group {}", nodeGroup, e);
        }
        try {
            finishNodeGroupOperation(nodeGroup.getClusterId(), nodeGroup.getId(), false);
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to mark the operation on node group {} as failed", nodeGroup, e);
        }
    }

    /**
     * Marks the operations on node groups which are not running anymore as failed, when the management server running
     * them was stopped and did not start again. The running ones are regularly refreshed by their management server
     */
    protected void failStaleNodeGroupOperations() {
        long staleTime = System.currentTimeMillis() - (KubernetesClusterScaleTimeout.value() + 600) * 1000L;
        for (KubernetesClusterNodeGroupVO nodeGroup : listNodeGroupsWithOperationInProgress()) {
            if (nodeGroup.getUpdated() != null && nodeGroup.getUpdated().getTime() > staleTime) {
                continue;
            }
            logger.warn("Operation on node group {} in state {} is not running anymore, marking it as failed", nodeGroup, nodeGroup.getState());
            failNodeGroupOperation(nodeGroup);
        }
    }

    /**
     * Marks the operations on node groups interrupted by the restart of this management server as failed
     */
    protected void failInterruptedNodeGroupOperations() {
        final long managementServerId = ManagementServerNode.getManagementServerId();
        for (KubernetesClusterNodeGroupVO nodeGroup : listNodeGroupsWithOperationInProgress()) {
            if (nodeGroup.getManagementServerId() == null || nodeGroup.getManagementServerId() != managementServerId) {
                continue;
            }
            logger.warn("Operation on node group {} in state {} was interrupted by the restart of the management server, marking it as failed",
                    nodeGroup, nodeGroup.getState());
            failNodeGroupOperation(nodeGroup);
        }
    }

    protected KubernetesClusterVO validateClusterForNodeGroupOperation(final Long clusterId, final String cmdName) {
        KubernetesClusterVO kubernetesCluster = clusterId == null ? null : kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null || kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), SecurityChecker.AccessType.OperateEntry, false, kubernetesCluster);
        if (!isCommandSupported(kubernetesCluster, cmdName)) {
            throw new InvalidParameterValueException(String.format("Node groups are not supported for an externally managed Kubernetes cluster (%s)", kubernetesCluster.getName()));
        }
        if (!Arrays.asList(KubernetesCluster.State.Running, KubernetesCluster.State.Scaling).contains(kubernetesCluster.getState())) {
            throw new PermissionDeniedException(String.format("Kubernetes cluster %s is in %s state, node groups can only be managed for a Running cluster",
                    kubernetesCluster.getName(), kubernetesCluster.getState().toString()));
        }
        return kubernetesCluster;
    }

    protected KubernetesClusterNodeGroupVO getNodeGroupOrThrow(final Long nodeGroupId) {
        KubernetesClusterNodeGroupVO nodeGroup = nodeGroupId == null ? null : kubernetesClusterNodeGroupDao.findById(nodeGroupId);
        if (nodeGroup == null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster node group ID");
        }
        return nodeGroup;
    }

    protected ServiceOfferingVO validateNodeGroupServiceOffering(final Long serviceOfferingId, final KubernetesClusterVO kubernetesCluster) {
        ServiceOfferingVO serviceOffering = serviceOfferingId == null ? null : serviceOfferingDao.findById(serviceOfferingId);
        if (serviceOffering == null) {
            throw new InvalidParameterValueException("Invalid service offering ID");
        }
        KubernetesSupportedVersion clusterVersion = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (clusterVersion == null) {
            throw new CloudRuntimeException(String.format("Invalid Kubernetes version associated with Kubernetes cluster : %s", kubernetesCluster.getName()));
        }
        checkServiceOfferingForNodesScale(serviceOffering, kubernetesCluster, clusterVersion);
        return serviceOffering;
    }

    /**
     * Validates the template of a node group, which defaults to the template of the worker nodes of the cluster.
     * Node group nodes must run on the same hypervisor and architecture as the rest of the cluster
     */
    protected VMTemplateVO validateNodeGroupTemplate(final Long templateId, final KubernetesClusterVO kubernetesCluster) {
        Long nodeGroupTemplateId = templateId;
        if (nodeGroupTemplateId == null) {
            nodeGroupTemplateId = kubernetesCluster.getWorkerNodeTemplateId() != null ? kubernetesCluster.getWorkerNodeTemplateId() : kubernetesCluster.getTemplateId();
        }
        VMTemplateVO template = templateDao.findById(nodeGroupTemplateId);
        if (template == null) {
            throw new InvalidParameterValueException("Invalid template ID");
        }
        if (template.getId() != kubernetesCluster.getTemplateId() && !template.isForCks()) {
            throw new InvalidParameterValueException(String.format("Template %s is not a CKS template", template.getName()));
        }
        VMTemplateVO clusterTemplate = templateDao.findById(kubernetesCluster.getTemplateId());
        if (clusterTemplate != null && (!clusterTemplate.getHypervisorType().equals(template.getHypervisorType()) ||
                !clusterTemplate.getArch().equals(template.getArch()))) {
            throw new InvalidParameterValueException(String.format("Template %s must have the same hypervisor (%s) and architecture (%s) as the Kubernetes cluster %s",
                    template.getName(), clusterTemplate.getHypervisorType(), clusterTemplate.getArch(), kubernetesCluster.getName()));
        }
        if (CollectionUtils.isEmpty(templateJoinDao.newTemplateView(template, kubernetesCluster.getZoneId(), true))) {
            throw new InvalidParameterValueException(String.format("Template %s is not in Ready state in the zone of the Kubernetes cluster %s",
                    template.getName(), kubernetesCluster.getName()));
        }
        return template;
    }

    /**
     * The default node group has to accept the system pods, which have no tolerations for the user defined taints
     */
    protected void validateNodeGroupTaints(final boolean isDefault, final List<KubernetesClusterNodeGroupUtil.Taint> taints) {
        if (isDefault && KubernetesClusterNodeGroupUtil.hasSchedulingTaints(taints)) {
            throw new InvalidParameterValueException("The default node group has to accept the system pods, only taints with the PreferNoSchedule effect are allowed for it");
        }
    }

    /**
     * @return the largest number of nodes the node group can have without another operation on it: its maximum size when
     * it is autoscaled, or the size the operation in progress brings it to
     */
    private long getLargestNodeCount(final KubernetesClusterNodeGroupVO nodeGroup) {
        return nodeGroup.isAutoscalingEnabled() && nodeGroup.getMaxSize() != null ?
                Math.max(nodeGroup.getMaxSize(), nodeGroup.getReservedNodeCount()) : nodeGroup.getReservedNodeCount();
    }

    /**
     * @return the largest number of nodes of the cluster, including the control and external nodes, without the ones of
     * the given node group
     * @param nodeGroup the node group to ignore, null for a new node group
     */
    private long getLargestNodeCountOfOthers(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup) {
        return kubernetesCluster.getControlNodeCount() + getExternalNodeCount(kubernetesCluster.getId()) +
                kubernetesClusterNodeGroupDao.listByClusterId(kubernetesCluster.getId()).stream()
                        .filter(group -> nodeGroup == null || group.getId() != nodeGroup.getId())
                        .mapToLong(this::getLargestNodeCount).sum();
    }

    /**
     * Validates that the cluster stays within the maximum cluster size when the node group is scaled up. The nodes the
     * cluster autoscaler may add to the other node groups are taken into account, unless the node group is autoscaled
     * too: its maximum size was validated against theirs when it was set, so only the existing nodes are counted then
     * @param nodeGroup the node group, null for a new one
     */
    protected void validateNodeGroupClusterSize(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup, final long newSize) {
        int maxClusterSize = KubernetesMaxClusterSize.valueIn(kubernetesCluster.getAccountId());
        if (nodeGroup == null || !nodeGroup.isAutoscalingEnabled()) {
            long otherNodes = getLargestNodeCountOfOthers(kubernetesCluster, nodeGroup);
            if (otherNodes + newSize > maxClusterSize) {
                throw new InvalidParameterValueException(String.format("Maximum cluster size can not exceed %d, the node group can have at most %d nodes, " +
                        "taking into account the maximum size of the autoscaled node groups. Please contact your administrator",
                        maxClusterSize, Math.max(0, maxClusterSize - otherNodes)));
            }
            return;
        }
        // Nodes being added by the operations in progress on the other node groups
        long reservedNodes = kubernetesClusterNodeGroupDao.listByClusterId(kubernetesCluster.getId()).stream()
                .filter(group -> KubernetesClusterNodeGroup.State.Scaling.equals(group.getState()))
                .mapToLong(group -> group.getReservedNodeCount() - group.getNodeCount()).sum();
        if (kubernetesCluster.getControlNodeCount() + kubernetesCluster.getNodeCount() + kubernetesCluster.getNodeGroupNodeCount() +
                reservedNodes + newSize - nodeGroup.getNodeCount() > maxClusterSize) {
            throw new InvalidParameterValueException(
                    String.format("Maximum cluster size can not exceed %d. Please contact your administrator", maxClusterSize));
        }
    }

    /**
     * Validates the size of a node group, which must contain at least one node for the default node group and stay
     * within the minimum and maximum size of the node group when its autoscaling is enabled
     */
    protected void validateNodeGroupSize(final boolean isDefault, final boolean autoscalingEnabled, final Long minSize,
                                         final Long maxSize, final long size) {
        if (size < (isDefault ? 1 : 0)) {
            throw new InvalidParameterValueException(isDefault ? "The default node group must have at least one node" : "Node group size can not be negative");
        }
        if (autoscalingEnabled && (size < minSize || size > maxSize)) {
            throw new InvalidParameterValueException(String.format("Node group size %d must be within its autoscaling minimum size %d and maximum size %d",
                    size, minSize, maxSize));
        }
    }

    protected void validateAutoscalerImage() {
        if (StringUtils.isNotBlank(KubernetesClusterAutoscalerImage.value())) {
            KubernetesClusterNodeGroupUtil.validateContainerImage(KubernetesClusterAutoscalerImage.value().trim(), KubernetesClusterAutoscalerImage.key());
        }
    }

    /**
     * The upstream cluster autoscaler considers all the nodes of the cluster as members of the only node group it supports,
     * the default one, and fails to remove the nodes of the other node groups. The autoscaling of the default node group
     * and the other node groups therefore exclude each other unless an autoscaler image supporting node groups is set
     */
    protected void validateNodeGroupsSupportedByAutoscaler(final KubernetesClusterVO kubernetesCluster) {
        if (StringUtils.isBlank(KubernetesClusterAutoscalerImage.value())) {
            throw new InvalidParameterValueException(String.format("The default node group of Kubernetes cluster %s can not be autoscaled along with other node groups, " +
                    "as the default cluster autoscaler considers all the nodes of the cluster as nodes of the default node group. It requires a cluster autoscaler image " +
                    "supporting node groups, set by the global setting %s", kubernetesCluster.getName(), KubernetesClusterAutoscalerImage.key()));
        }
    }

    /**
     * Validates the autoscaling settings of a node group: the maximum size of the node group, with the size of the
     * control nodes, external nodes and other node groups (their maximum size when autoscaled), can not exceed the
     * maximum cluster size. The autoscaling of node groups other than the default one requires an autoscaler image
     * supporting node groups
     * @param nodeGroup the node group, null for a new node group
     */
    protected void validateNodeGroupAutoscaling(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup,
                                                final boolean isDefault, final Long minSize, final Long maxSize) {
        KubernetesSupportedVersion clusterVersion = kubernetesSupportedVersionDao.findById(kubernetesCluster.getKubernetesVersionId());
        if (clusterVersion == null || !KubernetesVersionManagerImpl.versionSupportsAutoscaling(clusterVersion)) {
            throw new InvalidParameterValueException(String.format("Autoscaling requires Kubernetes Version %s or above",
                    KubernetesVersionManagerImpl.MINIMUN_AUTOSCALER_SUPPORTED_VERSION));
        }
        ApiServiceConfiguration.validateEndpointUrl();
        if (minSize == null || maxSize == null) {
            throw new InvalidParameterValueException("Autoscaling requires minsize and maxsize to be passed");
        }
        long lowestMinSize = isDefault ? 1 : 0;
        if (minSize < lowestMinSize) {
            throw new InvalidParameterValueException(String.format("Minsize must be at least %d", lowestMinSize));
        }
        if (maxSize < 1 || maxSize < minSize) {
            throw new InvalidParameterValueException("Maxsize must be at least 1 and not lower than minsize");
        }
        validateAutoscalerImage();
        if (isDefault && kubernetesClusterNodeGroupDao.listByClusterId(kubernetesCluster.getId()).stream().anyMatch(group -> !group.isDefault())) {
            validateNodeGroupsSupportedByAutoscaler(kubernetesCluster);
        }
        if (!isDefault && StringUtils.isBlank(KubernetesClusterAutoscalerImage.value())) {
            throw new InvalidParameterValueException(String.format("Autoscaling of node groups other than the default one requires a cluster autoscaler image " +
                    "supporting node groups, set by the global setting %s", KubernetesClusterAutoscalerImage.key()));
        }
        long otherNodes = getLargestNodeCountOfOthers(kubernetesCluster, nodeGroup);
        int maxClusterSize = KubernetesMaxClusterSize.valueIn(kubernetesCluster.getAccountId());
        if (otherNodes + maxSize > maxClusterSize) {
            throw new InvalidParameterValueException(String.format("Maximum cluster size can not exceed %d, the maximum size of the node group can be at most %d. " +
                    "Please contact your administrator", maxClusterSize, Math.max(0, maxClusterSize - otherNodes)));
        }
    }

    protected void ensureResourceLimitsForNodeGroup(final KubernetesClusterVO kubernetesCluster, final long additionalVms,
                                                    final long additionalCpu, final long additionalRamMb) {
        Account owner = accountDao.findById(kubernetesCluster.getAccountId());
        try {
            if (additionalVms > 0) {
                resourceLimitService.checkResourceLimit(owner, Resource.ResourceType.user_vm, additionalVms);
            }
            if (additionalCpu > 0) {
                resourceLimitService.checkResourceLimit(owner, Resource.ResourceType.cpu, additionalCpu);
            }
            if (additionalRamMb > 0) {
                resourceLimitService.checkResourceLimit(owner, Resource.ResourceType.memory, additionalRamMb);
            }
        } catch (ResourceAllocationException e) {
            throw new CloudRuntimeException("Resource limits prevent scaling the node group: " + e.getMessage(), e);
        }
    }

    protected KubernetesClusterNodeGroupWorker createNodeGroupWorker(final KubernetesClusterVO kubernetesCluster,
                                                                     final KubernetesClusterNodeGroupVO nodeGroup) {
        KubernetesClusterNodeGroupWorker worker = new KubernetesClusterNodeGroupWorker(kubernetesCluster, nodeGroup, this);
        return ComponentContext.inject(worker);
    }

    /**
     * @return a worker able to deploy the cluster autoscaler, which needs the API keys of the cluster owner
     */
    protected KubernetesClusterNodeGroupWorker createNodeGroupAutoscalerWorker(final KubernetesClusterVO kubernetesCluster,
                                                                               final KubernetesClusterNodeGroupVO nodeGroup) {
        KubernetesClusterNodeGroupWorker worker = createNodeGroupWorker(kubernetesCluster, nodeGroup);
        worker.setKeys(getServiceUserKeys(kubernetesCluster));
        return worker;
    }

    /**
     * The settings are saved when their update starts and restored if it fails, so the default node group may still be
     * autoscaled when they are being updated
     */
    private void validateDefaultNodeGroupAutoscalingNotUpdating(final KubernetesClusterVO kubernetesCluster) {
        KubernetesClusterNodeGroupVO defaultNodeGroup = kubernetesClusterNodeGroupDao.findDefaultByClusterId(kubernetesCluster.getId());
        if (StringUtils.isBlank(KubernetesClusterAutoscalerImage.value()) && defaultNodeGroup != null &&
                KubernetesClusterNodeGroup.State.Updating.equals(defaultNodeGroup.getState()) && defaultNodeGroup.getTargetNodeCount() != null) {
            throw new PermissionDeniedException(String.format("The autoscaling settings of the default node group of Kubernetes cluster %s are being updated, " +
                    "wait for the operation in progress to complete", kubernetesCluster.getName()));
        }
    }

    /**
     * Updates the autoscaling settings of the node group, and of the cluster for its default node group
     */
    protected void setNodeGroupAutoscaling(final KubernetesClusterNodeGroupVO nodeGroup, final boolean enabled, final Long minSize, final Long maxSize) {
        Transaction.execute(new TransactionCallbackNoReturn() {
            @Override
            public void doInTransactionWithoutResult(TransactionStatus status) {
                nodeGroup.setAutoscalingEnabled(enabled);
                nodeGroup.setMinSize(enabled ? minSize : null);
                nodeGroup.setMaxSize(enabled ? maxSize : null);
                kubernetesClusterNodeGroupDao.update(nodeGroup.getId(), nodeGroup);
                if (nodeGroup.isDefault()) {
                    KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.lockRow(nodeGroup.getClusterId(), true);
                    kubernetesCluster.setAutoscalingEnabled(enabled);
                    kubernetesCluster.setMinSize(enabled ? minSize : null);
                    kubernetesCluster.setMaxSize(enabled ? maxSize : null);
                    kubernetesClusterDao.update(kubernetesCluster.getId(), kubernetesCluster);
                }
            }
        });
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_NODE_GROUP_CREATE,
            eventDescription = "creating Kubernetes cluster node group", async = true)
    public KubernetesClusterNodeGroup createKubernetesClusterNodeGroup(CreateKubernetesClusterNodeGroupCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterVO kubernetesCluster = validateClusterForNodeGroupOperation(cmd.getClusterId(), cmd.getActualCommandName());
        final String name = StringUtils.trim(cmd.getName());
        KubernetesClusterNodeGroupUtil.validateNodeGroupName(name);
        final Long size = cmd.getSize();
        if (size == null) {
            throw new InvalidParameterValueException("Node group size must be passed");
        }
        final boolean autoscalingEnabled = Boolean.TRUE.equals(cmd.isAutoscalingEnabled());
        if (!autoscalingEnabled && (cmd.getMinSize() != null || cmd.getMaxSize() != null)) {
            throw new InvalidParameterValueException(String.format("%s and %s can only be passed along with %s=true",
                    ApiConstants.MIN_SIZE, ApiConstants.MAX_SIZE, ApiConstants.AUTOSCALING_ENABLED));
        }
        ServiceOfferingVO serviceOffering = validateNodeGroupServiceOffering(cmd.getServiceOfferingId(), kubernetesCluster);
        VMTemplateVO template = validateNodeGroupTemplate(cmd.getTemplateId(), kubernetesCluster);
        String labels = KubernetesClusterNodeGroupUtil.labelsToString(KubernetesClusterNodeGroupUtil.getLabelsFromApiMap(cmd.getLabels()));
        String taints = KubernetesClusterNodeGroupUtil.taintsToString(KubernetesClusterNodeGroupUtil.getTaintsFromApiMap(cmd.getTaints()));

        KubernetesClusterNodeGroupVO newNodeGroup = new KubernetesClusterNodeGroupVO(kubernetesCluster.getId(),
                name, serviceOffering.getId(), template.getId(), labels, taints);
        newNodeGroup.setAutoscalingEnabled(autoscalingEnabled);
        newNodeGroup.setMinSize(autoscalingEnabled ? cmd.getMinSize() : null);
        newNodeGroup.setMaxSize(autoscalingEnabled ? cmd.getMaxSize() : null);
        final KubernetesClusterNodeGroupVO nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), newNodeGroup,
                KubernetesClusterNodeGroup.State.Scaling, true, (cluster, group) -> {
                    if (kubernetesClusterNodeGroupDao.findByClusterIdAndName(cluster.getId(), name) != null) {
                        throw new InvalidParameterValueException(String.format("A node group with name %s already exists in the Kubernetes cluster %s", name, cluster.getName()));
                    }
                    if (cluster.getAutoscalingEnabled()) {
                        validateNodeGroupsSupportedByAutoscaler(cluster);
                    }
                    validateDefaultNodeGroupAutoscalingNotUpdating(cluster);
                    if (autoscalingEnabled) {
                        validateNodeGroupAutoscaling(cluster, null, false, cmd.getMinSize(), cmd.getMaxSize());
                    }
                    validateNodeGroupSize(false, autoscalingEnabled, cmd.getMinSize(), cmd.getMaxSize(), size);
                    validateNodeGroupClusterSize(cluster, null, size);
                    ensureResourceLimitsForNodeGroup(cluster, size, serviceOffering.getCpu() * size, serviceOffering.getRamSize() * size);
                    return size;
                });
        boolean success = false;
        try {
            KubernetesClusterNodeGroupWorker worker = autoscalingEnabled ? createNodeGroupAutoscalerWorker(kubernetesCluster, nodeGroup) :
                    createNodeGroupWorker(kubernetesCluster, nodeGroup);
            worker.scaleNodeGroup(size, null, null);
            if (autoscalingEnabled) {
                worker.updateClusterAutoscaler();
            }
            success = true;
        } catch (CloudRuntimeException e) {
            // Do not keep an empty node group when none of its nodes could be provisioned
            if (CollectionUtils.isEmpty(kubernetesClusterVmMapDao.listByNodeGroupId(nodeGroup.getId()))) {
                kubernetesClusterNodeGroupDao.remove(nodeGroup.getId());
            }
            throw e;
        } finally {
            finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), success);
        }
        return kubernetesClusterNodeGroupDao.findById(nodeGroup.getId());
    }

    @Override
    public ListResponse<KubernetesClusterNodeGroupResponse> listKubernetesClusterNodeGroups(ListKubernetesClusterNodeGroupsCmd cmd) {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        Long clusterId = cmd.getClusterId();
        KubernetesClusterNodeGroupVO nodeGroup = null;
        if (cmd.getId() != null) {
            nodeGroup = getNodeGroupOrThrow(cmd.getId());
            if (clusterId != null && clusterId != nodeGroup.getClusterId()) {
                throw new InvalidParameterValueException("The node group does not belong to the specified Kubernetes cluster");
            }
            clusterId = nodeGroup.getClusterId();
        }
        if (clusterId == null) {
            throw new InvalidParameterValueException(String.format("Either %s or %s must be specified", ApiConstants.ID, ApiConstants.CLUSTER_ID));
        }
        KubernetesClusterVO kubernetesCluster = kubernetesClusterDao.findById(clusterId);
        if (kubernetesCluster == null || kubernetesCluster.getRemoved() != null) {
            throw new InvalidParameterValueException("Invalid Kubernetes cluster ID");
        }
        accountManager.checkAccess(CallContext.current().getCallingAccount(), null, false, kubernetesCluster);

        List<KubernetesClusterNodeGroupVO> nodeGroups = nodeGroup != null ? List.of(nodeGroup) :
                kubernetesClusterNodeGroupDao.listByClusterId(clusterId);
        if (StringUtils.isNotBlank(cmd.getName())) {
            nodeGroups = nodeGroups.stream().filter(group -> group.getName().equals(cmd.getName())).collect(Collectors.toList());
        }
        int startIndex = cmd.getStartIndex() == null ? 0 : (int) Math.min(cmd.getStartIndex(), nodeGroups.size());
        int endIndex = cmd.getPageSizeVal() == null ? nodeGroups.size() : (int) Math.min(startIndex + cmd.getPageSizeVal(), nodeGroups.size());
        List<KubernetesClusterNodeGroupResponse> responses = nodeGroups.subList(startIndex, endIndex).stream()
                .map(group -> createKubernetesClusterNodeGroupResponse(group.getId())).collect(Collectors.toList());
        ListResponse<KubernetesClusterNodeGroupResponse> response = new ListResponse<>();
        response.setResponses(responses, nodeGroups.size());
        return response;
    }

    private void setNodeGroupLabelsAndTaints(final KubernetesClusterNodeGroupVO nodeGroup, final String labels, final String taints) {
        nodeGroup.setLabels(labels);
        nodeGroup.setTaints(taints);
        kubernetesClusterNodeGroupDao.update(nodeGroup.getId(), nodeGroup);
    }

    private boolean isAutoscalingEnabledAfterUpdate(final KubernetesClusterNodeGroupVO nodeGroup, final UpdateKubernetesClusterNodeGroupCmd cmd) {
        return cmd.isAutoscalingEnabled() != null ? cmd.isAutoscalingEnabled() : nodeGroup.isAutoscalingEnabled();
    }

    protected void validateNodeGroupAutoscalingUpdate(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup,
                                                      final UpdateKubernetesClusterNodeGroupCmd cmd) {
        if (!isAutoscalingEnabledAfterUpdate(nodeGroup, cmd)) {
            if (cmd.getMinSize() != null || cmd.getMaxSize() != null) {
                throw new InvalidParameterValueException(String.format("%s and %s can not be passed when autoscaling is disabled",
                        ApiConstants.MIN_SIZE, ApiConstants.MAX_SIZE));
            }
            return;
        }
        final Long minSize = ObjectUtils.defaultIfNull(cmd.getMinSize(), nodeGroup.getMinSize());
        final Long maxSize = ObjectUtils.defaultIfNull(cmd.getMaxSize(), nodeGroup.getMaxSize());
        validateNodeGroupAutoscaling(kubernetesCluster, nodeGroup, nodeGroup.isDefault(), minSize, maxSize);
        if (nodeGroup.getNodeCount() < minSize || nodeGroup.getNodeCount() > maxSize) {
            throw new InvalidParameterValueException(String.format("The size %d of node group %s must be within the minimum size %d and maximum size %d, " +
                    "scale the node group first", nodeGroup.getNodeCount(), nodeGroup.getName(), minSize, maxSize));
        }
    }

    /**
     * @return the largest size the autoscaler may bring the node group to while its settings are being updated, whether
     * the update succeeds or fails
     */
    private long getMaxSizeDuringAutoscalingUpdate(final KubernetesClusterNodeGroupVO nodeGroup, final UpdateKubernetesClusterNodeGroupCmd cmd) {
        long size = nodeGroup.getNodeCount();
        if (nodeGroup.isAutoscalingEnabled() && nodeGroup.getMaxSize() != null) {
            size = Math.max(size, nodeGroup.getMaxSize());
        }
        if (isAutoscalingEnabledAfterUpdate(nodeGroup, cmd)) {
            size = Math.max(size, ObjectUtils.defaultIfNull(cmd.getMaxSize(), nodeGroup.getMaxSize()));
        }
        return size;
    }

    /**
     * Restores the autoscaling settings after a failed update. The autoscaler may have been deployed with the new ones,
     * also by an operation on another node group, so it is deployed again
     */
    private void restoreNodeGroupAutoscaling(final KubernetesClusterNodeGroupVO nodeGroup, final KubernetesClusterNodeGroupVO oldSettings,
                                             final KubernetesClusterNodeGroupWorker worker) {
        setNodeGroupAutoscaling(nodeGroup, oldSettings.isAutoscalingEnabled(), oldSettings.getMinSize(), oldSettings.getMaxSize());
        if (worker == null) {
            return;
        }
        try {
            worker.updateClusterAutoscaler();
        } catch (CloudRuntimeException e) {
            logger.warn("Failed to deploy the cluster autoscaler with the previous settings of node group {}", nodeGroup, e);
        }
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_NODE_GROUP_UPDATE,
            eventDescription = "updating Kubernetes cluster node group", async = true)
    public KubernetesClusterNodeGroup updateKubernetesClusterNodeGroup(UpdateKubernetesClusterNodeGroupCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterNodeGroupVO nodeGroup = getNodeGroupOrThrow(cmd.getId());
        KubernetesClusterVO kubernetesCluster = validateClusterForNodeGroupOperation(nodeGroup.getClusterId(), cmd.getActualCommandName());
        boolean updateLabels = MapUtils.isNotEmpty(cmd.getLabels()) || cmd.isCleanupLabels();
        boolean updateTaints = MapUtils.isNotEmpty(cmd.getTaints()) || cmd.isCleanupTaints();
        boolean updateAutoscaling = cmd.isAutoscalingEnabled() != null || cmd.getMinSize() != null || cmd.getMaxSize() != null;
        if (MapUtils.isNotEmpty(cmd.getLabels()) && cmd.isCleanupLabels()) {
            throw new InvalidParameterValueException(String.format("%s can not be passed along with %s", ApiConstants.CLEANUP_NODE_LABELS, ApiConstants.NODE_LABELS));
        }
        if (MapUtils.isNotEmpty(cmd.getTaints()) && cmd.isCleanupTaints()) {
            throw new InvalidParameterValueException(String.format("%s can not be passed along with %s", ApiConstants.CLEANUP_NODE_TAINTS, ApiConstants.NODE_TAINTS));
        }
        if (!updateLabels && !updateTaints && !updateAutoscaling) {
            throw new InvalidParameterValueException("Nothing to update, labels, taints or autoscaling settings must be passed");
        }
        final String newLabels = updateLabels && !cmd.isCleanupLabels() ?
                KubernetesClusterNodeGroupUtil.labelsToString(KubernetesClusterNodeGroupUtil.getLabelsFromApiMap(cmd.getLabels())) : null;
        String newTaints = null;
        if (updateTaints && !cmd.isCleanupTaints()) {
            List<KubernetesClusterNodeGroupUtil.Taint> taintList = KubernetesClusterNodeGroupUtil.getTaintsFromApiMap(cmd.getTaints());
            validateNodeGroupTaints(nodeGroup.isDefault(), taintList);
            newTaints = KubernetesClusterNodeGroupUtil.taintsToString(taintList);
        }

        final KubernetesClusterNodeGroupVO oldAutoscaling = new KubernetesClusterNodeGroupVO();
        nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), nodeGroup, KubernetesClusterNodeGroup.State.Updating, false, (cluster, group) -> {
            if (!updateAutoscaling) {
                return null;
            }
            validateNodeGroupAutoscalingUpdate(cluster, group, cmd);
            oldAutoscaling.setAutoscalingEnabled(group.isAutoscalingEnabled());
            oldAutoscaling.setMinSize(group.getMinSize());
            oldAutoscaling.setMaxSize(group.getMaxSize());
            return getMaxSizeDuringAutoscalingUpdate(group, cmd);
        }, !updateAutoscaling ? null : group -> setNodeGroupAutoscaling(group, isAutoscalingEnabledAfterUpdate(group, cmd),
                ObjectUtils.defaultIfNull(cmd.getMinSize(), group.getMinSize()), ObjectUtils.defaultIfNull(cmd.getMaxSize(), group.getMaxSize())));
        final String oldLabels = nodeGroup.getLabels();
        final String oldTaints = nodeGroup.getTaints();
        KubernetesClusterNodeGroupWorker worker = null;
        boolean success = false;
        try {
            worker = updateAutoscaling ? createNodeGroupAutoscalerWorker(kubernetesCluster, nodeGroup) :
                    createNodeGroupWorker(kubernetesCluster, nodeGroup);
            if (updateLabels || updateTaints) {
                setNodeGroupLabelsAndTaints(nodeGroup, updateLabels ? newLabels : oldLabels, updateTaints ? newTaints : oldTaints);
                try {
                    // Nodes added later are registered with the new labels and taints, apply them to the existing nodes too
                    worker.updateNodeGroupLabelsAndTaints(oldLabels, oldTaints);
                } catch (CloudRuntimeException e) {
                    setNodeGroupLabelsAndTaints(nodeGroup, oldLabels, oldTaints);
                    throw e;
                }
            }
            if (updateAutoscaling) {
                worker.updateClusterAutoscaler();
            }
            success = true;
        } finally {
            try {
                if (updateAutoscaling && !success) {
                    restoreNodeGroupAutoscaling(nodeGroup, oldAutoscaling, worker);
                }
            } finally {
                finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), success);
            }
        }
        return kubernetesClusterNodeGroupDao.findById(nodeGroup.getId());
    }

    /**
     * @param serviceOffering the new service offering of the node group, null to keep the existing one
     * @return the number of nodes of the node group once scaled
     */
    protected long validateNodeGroupScale(final KubernetesClusterVO kubernetesCluster, final KubernetesClusterNodeGroupVO nodeGroup, final Long size,
                                          final List<Long> nodeIds, final ServiceOfferingVO serviceOffering) {
        List<KubernetesClusterVmMapVO> nodeGroupVms = kubernetesClusterVmMapDao.listByNodeGroupId(nodeGroup.getId());
        if (CollectionUtils.isNotEmpty(nodeIds)) {
            Set<Long> nodeGroupVmIds = nodeGroupVms.stream().map(KubernetesClusterVmMapVO::getVmId).collect(Collectors.toSet());
            if (!nodeGroupVmIds.containsAll(nodeIds)) {
                throw new InvalidParameterValueException(String.format("Some of the nodes do not belong to the node group %s", nodeGroup.getName()));
            }
        }
        ServiceOfferingVO existingOffering = serviceOfferingDao.findByIdIncludingRemoved(nodeGroup.getServiceOfferingId());
        if (serviceOffering != null && (serviceOffering.getRamSize() < existingOffering.getRamSize() ||
                serviceOffering.getCpu() * serviceOffering.getSpeed() < existingOffering.getCpu() * existingOffering.getSpeed())) {
            throw new InvalidParameterValueException(String.format("Node group %s cannot be scaled down for service offering. Service offering %s offers lesser resources as compared to service offering %s",
                    nodeGroup.getName(), serviceOffering.getName(), existingOffering.getName()));
        }
        ServiceOfferingVO newOffering = serviceOffering != null ? serviceOffering : existingOffering;
        long currentSize = nodeGroupVms.size();
        long newSize = CollectionUtils.isNotEmpty(nodeIds) ? currentSize - nodeIds.stream().distinct().count() : (size != null ? size : currentSize);
        if (size != null || CollectionUtils.isNotEmpty(nodeIds)) {
            validateNodeGroupSize(nodeGroup.isDefault(), nodeGroup.isAutoscalingEnabled(), nodeGroup.getMinSize(), nodeGroup.getMaxSize(), newSize);
        }
        if (newSize > currentSize) {
            validateNodeGroupClusterSize(kubernetesCluster, nodeGroup, newSize);
            validateNodeGroupTemplate(nodeGroup.getTemplateId(), kubernetesCluster);
        }
        long additionalCpu = (long) newOffering.getCpu() * newSize - (long) existingOffering.getCpu() * currentSize;
        long additionalRam = (long) newOffering.getRamSize() * newSize - (long) existingOffering.getRamSize() * currentSize;
        ensureResourceLimitsForNodeGroup(kubernetesCluster, newSize - currentSize, additionalCpu, additionalRam);
        return newSize;
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_NODE_GROUP_SCALE,
            eventDescription = "scaling Kubernetes cluster node group", async = true)
    public KubernetesClusterNodeGroup scaleKubernetesClusterNodeGroup(ScaleKubernetesClusterNodeGroupCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterNodeGroupVO nodeGroup = getNodeGroupOrThrow(cmd.getId());
        KubernetesClusterVO kubernetesCluster = validateClusterForNodeGroupOperation(nodeGroup.getClusterId(), cmd.getActualCommandName());
        final Long size = cmd.getSize();
        final List<Long> nodeIds = cmd.getNodeIds();
        if (size == null && CollectionUtils.isEmpty(nodeIds) && cmd.getServiceOfferingId() == null) {
            throw new InvalidParameterValueException("Either size, nodeids or serviceofferingid must be passed");
        }
        if (CollectionUtils.isNotEmpty(nodeIds) && (size != null || cmd.getServiceOfferingId() != null)) {
            throw new InvalidParameterValueException("nodeids can not be passed along with size or serviceofferingid");
        }
        final ServiceOfferingVO serviceOffering = cmd.getServiceOfferingId() != null && cmd.getServiceOfferingId() != nodeGroup.getServiceOfferingId() ?
                validateNodeGroupServiceOffering(cmd.getServiceOfferingId(), kubernetesCluster) : null;

        nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), nodeGroup, KubernetesClusterNodeGroup.State.Scaling, false,
                (cluster, group) -> validateNodeGroupScale(cluster, group, size, nodeIds, serviceOffering));
        boolean success = false;
        try {
            createNodeGroupWorker(kubernetesCluster, nodeGroup).scaleNodeGroup(size, nodeIds, serviceOffering);
            success = true;
        } finally {
            finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), success);
        }
        return kubernetesClusterNodeGroupDao.findById(nodeGroup.getId());
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_NODE_GROUP_DELETE,
            eventDescription = "deleting Kubernetes cluster node group", async = true)
    public boolean deleteKubernetesClusterNodeGroup(DeleteKubernetesClusterNodeGroupCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterNodeGroupVO nodeGroup = getNodeGroupOrThrow(cmd.getId());
        KubernetesClusterVO kubernetesCluster = validateClusterForNodeGroupOperation(nodeGroup.getClusterId(), cmd.getActualCommandName());
        if (nodeGroup.isDefault()) {
            throw new InvalidParameterValueException(String.format("Node group %s is the default node group of Kubernetes cluster %s and can not be deleted",
                    nodeGroup.getName(), kubernetesCluster.getName()));
        }
        nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), nodeGroup, KubernetesClusterNodeGroup.State.Deleting, false,
                (cluster, group) -> null);
        final boolean autoscalingEnabled = nodeGroup.isAutoscalingEnabled();
        final Long minSize = nodeGroup.getMinSize();
        final Long maxSize = nodeGroup.getMaxSize();
        boolean success = false;
        try {
            KubernetesClusterNodeGroupWorker worker = autoscalingEnabled ? createNodeGroupAutoscalerWorker(kubernetesCluster, nodeGroup) :
                    createNodeGroupWorker(kubernetesCluster, nodeGroup);
            if (autoscalingEnabled) {
                // Stop autoscaling the node group before removing its nodes
                setNodeGroupAutoscaling(nodeGroup, false, null, null);
                try {
                    worker.updateClusterAutoscaler();
                } catch (CloudRuntimeException e) {
                    // The node group is still autoscaled, the next attempt to delete it has to stop it too
                    setNodeGroupAutoscaling(nodeGroup, true, minSize, maxSize);
                    throw e;
                }
            }
            success = worker.deleteNodeGroup();
        } finally {
            finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), success);
        }
        return success;
    }

    protected KubernetesClusterNodeResponse createKubernetesClusterNodeResponse(final KubernetesClusterVmMapVO vmMap,
                                                                                final KubernetesClusterNodeGroupVO nodeGroup) {
        VMInstanceVO vm = vmInstanceDao.findByIdIncludingRemoved(vmMap.getVmId());
        if (vm == null) {
            return null;
        }
        KubernetesClusterNodeResponse response = new KubernetesClusterNodeResponse();
        response.setId(vm.getUuid());
        response.setName(vm.getHostName());
        response.setHostName(vm.getHostName() != null ? vm.getHostName().toLowerCase() : null);
        response.setState(vm.getState() != null ? vm.getState().toString() : null);
        NicVO nic = nicDao.findDefaultNicForVM(vm.getId());
        if (nic != null) {
            response.setIpAddress(nic.getIPv4Address());
        }
        if (nodeGroup != null) {
            response.setNodeGroupId(nodeGroup.getUuid());
            response.setNodeGroupName(nodeGroup.getName());
        }
        response.setLabels(KubernetesClusterNodeGroupUtil.labelsFromString(vmMap.getLabels()));
        response.setTaints(KubernetesClusterNodeGroupUtil.taintsFromString(vmMap.getTaints()).stream()
                .map(KubernetesClusterNodeGroupUtil.Taint::toString).collect(Collectors.toList()));
        return response;
    }

    private void setNodeLabelsAndTaints(final KubernetesClusterVmMapVO vmMap, final String labels, final String taints) {
        vmMap.setLabels(labels);
        vmMap.setTaints(taints);
        kubernetesClusterVmMapDao.update(vmMap.getId(), vmMap);
    }

    @Override
    @ActionEvent(eventType = KubernetesClusterEventTypes.EVENT_KUBERNETES_CLUSTER_NODE_UPDATE,
            eventDescription = "updating Kubernetes cluster node", async = true)
    public KubernetesClusterNodeResponse updateKubernetesClusterNode(UpdateKubernetesClusterNodeCmd cmd) throws CloudRuntimeException {
        if (!KubernetesServiceEnabled.value()) {
            logAndThrow(Level.ERROR, "Kubernetes Service plugin is disabled");
        }
        KubernetesClusterVmMapVO vmMap = cmd.getId() == null ? null : kubernetesClusterVmMapDao.findByVmId(cmd.getId());
        if (vmMap == null || vmMap.getNodeGroupId() == null) {
            throw new InvalidParameterValueException("The instance is not a node of a node group of a Kubernetes cluster");
        }
        KubernetesClusterNodeGroupVO nodeGroup = getNodeGroupOrThrow(vmMap.getNodeGroupId());
        KubernetesClusterVO kubernetesCluster = validateClusterForNodeGroupOperation(vmMap.getClusterId(), cmd.getActualCommandName());
        boolean updateLabels = MapUtils.isNotEmpty(cmd.getLabels()) || cmd.isCleanupLabels();
        boolean updateTaints = MapUtils.isNotEmpty(cmd.getTaints()) || cmd.isCleanupTaints();
        if (MapUtils.isNotEmpty(cmd.getLabels()) && cmd.isCleanupLabels()) {
            throw new InvalidParameterValueException(String.format("%s can not be passed along with %s", ApiConstants.CLEANUP_NODE_LABELS, ApiConstants.NODE_LABELS));
        }
        if (MapUtils.isNotEmpty(cmd.getTaints()) && cmd.isCleanupTaints()) {
            throw new InvalidParameterValueException(String.format("%s can not be passed along with %s", ApiConstants.CLEANUP_NODE_TAINTS, ApiConstants.NODE_TAINTS));
        }
        if (!updateLabels && !updateTaints) {
            throw new InvalidParameterValueException("Nothing to update, labels or taints must be passed");
        }
        final String newLabels = updateLabels && !cmd.isCleanupLabels() ?
                KubernetesClusterNodeGroupUtil.labelsToString(KubernetesClusterNodeGroupUtil.getLabelsFromApiMap(cmd.getLabels())) : null;
        String newTaints = null;
        if (updateTaints) {
            List<KubernetesClusterNodeGroupUtil.Taint> taintList = cmd.isCleanupTaints() ? Collections.emptyList() :
                    KubernetesClusterNodeGroupUtil.getTaintsFromApiMap(cmd.getTaints());
            validateNodeGroupTaints(nodeGroup.isDefault(), taintList);
            newTaints = KubernetesClusterNodeGroupUtil.taintsToString(taintList);
        }

        final long vmMapId = vmMap.getId();
        nodeGroup = startNodeGroupOperation(kubernetesCluster.getId(), nodeGroup, KubernetesClusterNodeGroup.State.Updating, false, (cluster, group) -> {
            if (kubernetesClusterVmMapDao.findById(vmMapId) == null) {
                throw new InvalidParameterValueException(String.format("The instance is not a node of node group %s anymore", group.getName()));
            }
            return null;
        });
        boolean success = false;
        try {
            // The labels and taints may have been changed by another operation before this one started
            vmMap = kubernetesClusterVmMapDao.findById(vmMapId);
            final String oldLabels = vmMap.getLabels();
            final String oldTaints = vmMap.getTaints();
            setNodeLabelsAndTaints(vmMap, updateLabels ? newLabels : oldLabels, updateTaints ? newTaints : oldTaints);
            try {
                createNodeGroupWorker(kubernetesCluster, nodeGroup).updateNodeLabelsAndTaints(vmMap, oldLabels, oldTaints);
            } catch (CloudRuntimeException e) {
                setNodeLabelsAndTaints(vmMap, oldLabels, oldTaints);
                throw e;
            }
            success = true;
        } finally {
            finishNodeGroupOperation(kubernetesCluster.getId(), nodeGroup.getId(), success);
        }
        return createKubernetesClusterNodeResponse(kubernetesClusterVmMapDao.findById(vmMapId), nodeGroup);
    }

    /**
     * @return the response of the node group without its nodes
     */
    protected KubernetesClusterNodeGroupResponse createNodeGroupSummaryResponse(final KubernetesClusterNodeGroupVO nodeGroup,
                                                                                final KubernetesClusterVO kubernetesCluster) {
        KubernetesClusterNodeGroupResponse response = new KubernetesClusterNodeGroupResponse();
        response.setId(nodeGroup.getUuid());
        response.setName(nodeGroup.getName());
        response.setDefault(nodeGroup.isDefault());
        response.setState(nodeGroup.getState() != null ? nodeGroup.getState().toString() : null);
        if (kubernetesCluster != null) {
            response.setClusterId(kubernetesCluster.getUuid());
            response.setClusterName(kubernetesCluster.getName());
        }
        ServiceOfferingVO offering = serviceOfferingDao.findByIdIncludingRemoved(nodeGroup.getServiceOfferingId());
        if (offering != null) {
            response.setServiceOfferingId(offering.getUuid());
            response.setServiceOfferingName(offering.getName());
            response.setCpuNumber(offering.getCpu());
            response.setMemory(offering.getRamSize());
        }
        VMTemplateVO template = ApiDBUtils.findTemplateById(nodeGroup.getTemplateId());
        if (template != null) {
            response.setTemplateId(template.getUuid());
            response.setTemplateName(template.getName());
        }
        response.setSize(nodeGroup.getNodeCount());
        response.setLabels(KubernetesClusterNodeGroupUtil.labelsFromString(nodeGroup.getLabels()));
        response.setTaints(KubernetesClusterNodeGroupUtil.taintsFromString(nodeGroup.getTaints()).stream()
                .map(KubernetesClusterNodeGroupUtil.Taint::toString).collect(Collectors.toList()));
        response.setAutoscalingEnabled(nodeGroup.isAutoscalingEnabled());
        response.setMinSize(nodeGroup.getMinSize());
        response.setMaxSize(nodeGroup.getMaxSize());
        response.setCreated(nodeGroup.getCreated());
        return response;
    }

    @Override
    public KubernetesClusterNodeGroupResponse createKubernetesClusterNodeGroupResponse(long nodeGroupId) {
        KubernetesClusterNodeGroupVO nodeGroup = kubernetesClusterNodeGroupDao.findByIdIncludingRemoved(nodeGroupId);
        KubernetesClusterNodeGroupResponse response = createNodeGroupSummaryResponse(nodeGroup,
                kubernetesClusterDao.findByIdIncludingRemoved(nodeGroup.getClusterId()));
        List<String> vmIds = new ArrayList<>();
        List<KubernetesClusterNodeResponse> nodes = new ArrayList<>();
        for (KubernetesClusterVmMapVO vmMap : kubernetesClusterVmMapDao.listByNodeGroupId(nodeGroupId)) {
            KubernetesClusterNodeResponse node = createKubernetesClusterNodeResponse(vmMap, nodeGroup);
            if (node != null) {
                vmIds.add(node.getId());
                nodes.add(node);
            }
        }
        response.setVirtualMachineIds(vmIds);
        response.setNodes(nodes);
        return response;
    }

    @Override
    public List<Class<?>> getCommands() {
        List<Class<?>> cmdList = new ArrayList<Class<?>>();
        if (!KubernetesServiceEnabled.value()) {
            return cmdList;
        }
        cmdList.add(CreateKubernetesClusterCmd.class);
        cmdList.add(StartKubernetesClusterCmd.class);
        cmdList.add(StopKubernetesClusterCmd.class);
        cmdList.add(DeleteKubernetesClusterCmd.class);
        cmdList.add(ListKubernetesClustersCmd.class);
        cmdList.add(GetKubernetesClusterConfigCmd.class);
        cmdList.add(ScaleKubernetesClusterCmd.class);
        cmdList.add(UpgradeKubernetesClusterCmd.class);
        cmdList.add(AddVirtualMachinesToKubernetesClusterCmd.class);
        cmdList.add(RemoveVirtualMachinesFromKubernetesClusterCmd.class);
        cmdList.add(AddNodesToKubernetesClusterCmd.class);
        cmdList.add(RemoveNodesFromKubernetesClusterCmd.class);
        cmdList.add(UpdateKubernetesClusterAffinityGroupCmd.class);
        cmdList.add(CreateKubernetesClusterNodeGroupCmd.class);
        cmdList.add(ListKubernetesClusterNodeGroupsCmd.class);
        cmdList.add(UpdateKubernetesClusterNodeGroupCmd.class);
        cmdList.add(ScaleKubernetesClusterNodeGroupCmd.class);
        cmdList.add(DeleteKubernetesClusterNodeGroupCmd.class);
        cmdList.add(UpdateKubernetesClusterNodeCmd.class);
        return cmdList;
    }

    @Override
    public KubernetesCluster findById(final Long id) {
        return kubernetesClusterDao.findById(id);
    }

    // Garbage collector periodically run through the Kubernetes clusters marked for GC. For each Kubernetes cluster
    // marked for GC, attempt is made to destroy cluster.
    public class KubernetesClusterGarbageCollector extends ManagedContextRunnable {
        @Override
        protected void runInContext() {
            GlobalLock gcLock = GlobalLock.getInternLock("KubernetesCluster.GC.Lock");
            try {
                if (gcLock.lock(3)) {
                    try {
                        reallyRun();
                    } finally {
                        gcLock.unlock();
                    }
                }
            } finally {
                gcLock.releaseRef();
            }
        }

        public void reallyRun() {
            try {
                List<KubernetesClusterVO> kubernetesClusters = kubernetesClusterDao.findKubernetesClustersToGarbageCollect();
                for (KubernetesCluster kubernetesCluster : kubernetesClusters) {
                    if (logger.isInfoEnabled()) {
                        logger.info("Running Kubernetes cluster garbage collector on Kubernetes cluster: {}", kubernetesCluster);
                    }
                    try {
                        if (destroyKubernetesCluster(kubernetesCluster)) {
                            logger.info("Garbage collection complete for Kubernetes cluster: {}", kubernetesCluster);
                        } else {
                            logger.warn("Garbage collection failed for Kubernetes cluster : {}, it will be attempted to garbage collected in next run", kubernetesCluster);
                        }
                    } catch (CloudRuntimeException e) {
                        logger.warn("Failed to destroy Kubernetes cluster : {} during GC", kubernetesCluster, e);
                        // proceed further with rest of the Kubernetes cluster garbage collection
                    }
                }
            } catch (Exception e) {
                logger.warn("Caught exception while running Kubernetes cluster gc: ", e);
            }
        }
    }

    /* Kubernetes cluster scanner checks if the Kubernetes cluster is in desired state. If it detects Kubernetes cluster
       is not in desired state, it will trigger an event and marks the Kubernetes cluster to be 'Alert' state. For e.g a
       Kubernetes cluster in 'Running' state should mean all the cluster of node VM's in the custer should be running and
       number of the node VM's should be of cluster size, and the control node VM's is running. It is possible due to
       out of band changes by user or hosts going down, we may end up one or more VM's in stopped state. in which case
       scanner detects these changes and marks the cluster in 'Alert' state. Similarly cluster in 'Stopped' state means
       all the cluster VM's are in stopped state any mismatch in states should get picked up by Kubernetes cluster and
       mark the Kubernetes cluster to be 'Alert' state. Through recovery API, or reconciliation clusters in 'Alert' will
       be brought back to known good state or desired state.
     */
    public class KubernetesClusterStatusScanner extends ManagedContextRunnable {
        private boolean firstRun = true;
        @Override
        protected void runInContext() {
            GlobalLock gcLock = GlobalLock.getInternLock("KubernetesCluster.State.Scanner.Lock");
            try {
                if (gcLock.lock(3)) {
                    try {
                        reallyRun();
                    } finally {
                        gcLock.unlock();
                    }
                }
            } finally {
                gcLock.releaseRef();
            }
        }

        public void reallyRun() {
            try {
                failStaleNodeGroupOperations();
            } catch (Exception e) {
                logger.warn("Failed to check the operations in progress on Kubernetes cluster node groups", e);
            }
            try {
                // run through Kubernetes clusters in 'Running' state and ensure all the VM's are Running in the cluster
                List<KubernetesClusterVO> runningKubernetesClusters = kubernetesClusterDao.findManagedKubernetesClustersInState(KubernetesCluster.State.Running);
                for (KubernetesCluster kubernetesCluster : runningKubernetesClusters) {
                    if (logger.isInfoEnabled()) {
                        logger.info("Running Kubernetes cluster state scanner on Kubernetes cluster: {}", kubernetesCluster);
                    }
                    try {
                        if (!isClusterVMsInDesiredState(kubernetesCluster, VirtualMachine.State.Running)) {
                            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.FaultsDetected);
                        }
                    } catch (Exception e) {
                        logger.warn("Failed to run Kubernetes cluster Running state scanner on Kubernetes cluster: {} status scanner", kubernetesCluster, e);
                    }
                }

                // run through Kubernetes clusters in 'Stopped' state and ensure all the VM's are Stopped in the cluster
                List<KubernetesClusterVO> stoppedKubernetesClusters = kubernetesClusterDao.findManagedKubernetesClustersInState(KubernetesCluster.State.Stopped);
                for (KubernetesCluster kubernetesCluster : stoppedKubernetesClusters) {
                    if (logger.isInfoEnabled()) {
                        logger.info("Running Kubernetes cluster state scanner on Kubernetes cluster: {} for state: {}", kubernetesCluster, KubernetesCluster.State.Stopped.toString());
                    }
                    try {
                        if (!isClusterVMsInDesiredState(kubernetesCluster, VirtualMachine.State.Stopped)) {
                            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.FaultsDetected);
                        }
                    } catch (Exception e) {
                        logger.warn("Failed to run Kubernetes cluster Stopped state scanner on Kubernetes cluster: {} status scanner", kubernetesCluster, e);
                    }
                }

                // run through Kubernetes clusters in 'Alert' state and reconcile state as 'Running' if the VM's are running or 'Stopped' if VM's are stopped
                List<KubernetesClusterVO> alertKubernetesClusters = kubernetesClusterDao.findManagedKubernetesClustersInState(KubernetesCluster.State.Alert);
                for (KubernetesClusterVO kubernetesCluster : alertKubernetesClusters) {
                    if (logger.isInfoEnabled()) {
                        logger.info("Running Kubernetes cluster state scanner on Kubernetes cluster: {} for state: {}", kubernetesCluster, KubernetesCluster.State.Alert.toString());
                    }
                    try {
                        if (isClusterVMsInDesiredState(kubernetesCluster, VirtualMachine.State.Running)) {
                            KubernetesClusterStartWorker startWorker =
                                    new KubernetesClusterStartWorker(kubernetesCluster, KubernetesClusterManagerImpl.this);
                            startWorker = ComponentContext.inject(startWorker);
                            startWorker.reconcileAlertCluster();
                        } else if (isClusterVMsInDesiredState(kubernetesCluster, VirtualMachine.State.Stopped)) {
                            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.StopRequested);
                            stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.OperationSucceeded);
                        }
                    } catch (Exception e) {
                        logger.warn("Failed to run Kubernetes cluster Alert state scanner on Kubernetes cluster: {} status scanner", kubernetesCluster, e);
                    }
                }


                if (firstRun) {
                    // run through Kubernetes clusters in 'Starting' state and reconcile state as 'Alert' or 'Error' if the VM's are running
                    List<KubernetesClusterVO> startingKubernetesClusters = kubernetesClusterDao.findManagedKubernetesClustersInState(KubernetesCluster.State.Starting);
                    for (KubernetesCluster kubernetesCluster : startingKubernetesClusters) {
                        if ((new Date()).getTime() - kubernetesCluster.getCreated().getTime() < 10*60*1000) {
                            continue;
                        }
                        if (logger.isInfoEnabled()) {
                            logger.info("Running Kubernetes cluster state scanner on Kubernetes cluster: {} for state: {}", kubernetesCluster, KubernetesCluster.State.Starting.toString());
                        }
                        try {
                            if (isClusterVMsInDesiredState(kubernetesCluster, VirtualMachine.State.Running)) {
                                stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.FaultsDetected);
                            } else {
                                stateTransitTo(kubernetesCluster.getId(), KubernetesCluster.Event.OperationFailed);
                            }
                        } catch (Exception e) {
                            logger.warn("Failed to run Kubernetes cluster Starting state scanner on Kubernetes cluster: {} status scanner", kubernetesCluster, e);
                        }
                    }
                    List<KubernetesClusterVO> destroyingKubernetesClusters = kubernetesClusterDao.findManagedKubernetesClustersInState(KubernetesCluster.State.Destroying);
                    for (KubernetesCluster kubernetesCluster : destroyingKubernetesClusters) {
                        if (logger.isInfoEnabled()) {
                            logger.info("Running Kubernetes cluster state scanner on Kubernetes cluster: {} for state: {}", kubernetesCluster, KubernetesCluster.State.Destroying.toString());
                        }
                        try {
                            destroyKubernetesCluster(kubernetesCluster);
                        } catch (Exception e) {
                            logger.warn("Failed to run Kubernetes cluster Destroying state scanner on Kubernetes cluster : {} status scanner", kubernetesCluster, e);
                        }
                    }
                }
            } catch (Exception e) {
                logger.warn("Caught exception while running Kubernetes cluster state scanner", e);
            }
            firstRun = false;
        }
    }

    // checks if Kubernetes cluster is in desired state
    private boolean isClusterVMsInDesiredState(KubernetesCluster kubernetesCluster, VirtualMachine.State state) {
        List<KubernetesClusterVmMapVO> clusterVMs = kubernetesClusterVmMapDao.listByClusterId(kubernetesCluster.getId());

        // check cluster is running at desired capacity include control nodes as well
        if (clusterVMs.size() < kubernetesCluster.getTotalNodeCount()) {
            if (logger.isDebugEnabled()) {
                logger.debug("Found only {} VMs in the Kubernetes cluster {} while expected {} VMs to be in state: {}",
                        clusterVMs.size(), kubernetesCluster, kubernetesCluster.getTotalNodeCount(), state.toString());
            }
            return false;
        }
        // check if all the VM's are in same state
        for (KubernetesClusterVmMapVO clusterVm : clusterVMs) {
            VMInstanceVO vm = vmInstanceDao.findByIdIncludingRemoved(clusterVm.getVmId());
            if (vm.getState() != state) {
                if (logger.isDebugEnabled()) {
                    logger.debug("Found VM: {} in the Kubernetes cluster {} in state: {} while " +
                            "expected to be in state: {}. So moving the cluster to Alert state for reconciliation",
                            vm, kubernetesCluster, vm.getState().toString(), state.toString());
                }
                return false;
            }
        }

        return true;
    }

    @Override
    public boolean start() {
        createNetworkOfferingForKubernetes(DEFAULT_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME,
                DEFAULT_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT, null, false);

        createNetworkOfferingForKubernetes(DEFAULT_NSX_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME,
                DEFAULT_NSX_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT, Network.Provider.Nsx, false);

        createNetworkOfferingForKubernetes(DEFAULT_NSX_VPC_TIER_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME,
                DEFAULT_NSX_VPC_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT , Network.Provider.Nsx, true);

        createNetworkOfferingForKubernetes(DEFAULT_NETRIS_VPC_TIER_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_NAME,
                DEFAULT_NETRIS_VPC_NETWORK_OFFERING_FOR_KUBERNETES_SERVICE_DISPLAY_TEXT , Network.Provider.Netris, true);

        getProjectKubernetesAccountRole();

        failInterruptedNodeGroupOperations();
        scheduleRunningNodeGroupOperationsRefresh();
        scheduleDefaultNodeGroupsLabelling();

        _gcExecutor.scheduleWithFixedDelay(new KubernetesClusterGarbageCollector(), 300, 300, TimeUnit.SECONDS);
        _stateScanner.scheduleWithFixedDelay(new KubernetesClusterStatusScanner(), 300, 30, TimeUnit.SECONDS);

        return true;
    }

    private void createNetworkOfferingForKubernetes(String offeringName, String offeringDesc, Network.Provider extNetProvider, boolean forVpc) {
        final Map<Network.Service, Network.Provider> defaultKubernetesServiceNetworkOfferingProviders = new HashMap<Service, Network.Provider>();
        Network.Provider provider = forVpc ? Network.Provider.VPCVirtualRouter : Network.Provider.VirtualRouter;
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.Dhcp, provider);
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.Dns, provider);
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.UserData, provider);
        if (forVpc) {
            defaultKubernetesServiceNetworkOfferingProviders.put(Service.NetworkACL, Objects.requireNonNullElse(extNetProvider, provider));
        } else {
            defaultKubernetesServiceNetworkOfferingProviders.put(Service.Firewall, Objects.requireNonNullElse(extNetProvider, provider));
        }
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.Lb, Objects.requireNonNullElse(extNetProvider, provider));
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.SourceNat, Objects.requireNonNullElse(extNetProvider, provider));
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.StaticNat, Objects.requireNonNullElse(extNetProvider, provider));
        defaultKubernetesServiceNetworkOfferingProviders.put(Service.PortForwarding, Objects.requireNonNullElse(extNetProvider, provider));

        if (Objects.isNull(extNetProvider)) {
            defaultKubernetesServiceNetworkOfferingProviders.put(Service.Gateway, Network.Provider.VirtualRouter);
            defaultKubernetesServiceNetworkOfferingProviders.put(Service.Vpn, Network.Provider.VirtualRouter);
        }

        NetworkOfferingVO defaultKubernetesServiceNetworkOffering =
                new NetworkOfferingVO(offeringName,
                        offeringDesc, Networks.TrafficType.Guest,
                        false, false, null, null, true,
                        NetworkOffering.Availability.Required, null, Network.GuestType.Isolated, true,
                        true, false, false, false, false,
                        false, false, false, true, true, false,
                        forVpc, true, false, false);
        if (Objects.nonNull(extNetProvider)) {
            defaultKubernetesServiceNetworkOffering.setNetworkMode(NetworkOffering.NetworkMode.NATTED);
        }
        defaultKubernetesServiceNetworkOffering.setSupportsVmAutoScaling(true);
        defaultKubernetesServiceNetworkOffering.setState(NetworkOffering.State.Enabled);
        defaultKubernetesServiceNetworkOffering = networkOfferingDao.persistDefaultNetworkOffering(defaultKubernetesServiceNetworkOffering);

        for (Service service : defaultKubernetesServiceNetworkOfferingProviders.keySet()) {
            NetworkOfferingServiceMapVO offService =
                    new NetworkOfferingServiceMapVO(defaultKubernetesServiceNetworkOffering.getId(), service,
                            defaultKubernetesServiceNetworkOfferingProviders.get(service));
            networkOfferingServiceMapDao.persist(offService);
            logger.trace("Added service for the network offering: {}", offService);
        }
    }

    @Override
    public boolean isDirectAccess(Network network) {
        return Network.GuestType.Shared.equals(network.getGuestType()) || routedIpv4Manager.isRoutedNetwork(network);
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        _name = name;
        _configParams = params;
        _gcExecutor = Executors.newScheduledThreadPool(1, new NamedThreadFactory("Kubernetes-Cluster-Scavenger"));
        _stateScanner = Executors.newScheduledThreadPool(1, new NamedThreadFactory("Kubernetes-Cluster-State-Scanner"));
        // One thread for the refresh of the running operations, which must not wait for the labelling of the nodes
        _nodeGroupExecutor = Executors.newScheduledThreadPool(2, new NamedThreadFactory("Kubernetes-Cluster-Node-Groups"));

        return true;
    }

    @Override
    public String getConfigComponentName() {
        return KubernetesClusterService.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {
            KubernetesServiceEnabled,
            KubernetesClusterNetworkOffering,
            KubernetesClusterStartTimeout,
            KubernetesClusterScaleTimeout,
            KubernetesClusterUpgradeTimeout,
            KubernetesClusterUpgradeRetries,
            KubernetesClusterAddNodeTimeout,
            KubernetesClusterRemoveNodeTimeout,
            KubernetesClusterExperimentalFeaturesEnabled,
            KubernetesMaxClusterSize,
            KubernetesControlNodeInstallAttemptWait,
            KubernetesControlNodeInstallReattempts,
            KubernetesWorkerNodeInstallAttemptWait,
            KubernetesWorkerNodeInstallReattempts,
            KubernetesEtcdNodeStartPort,
            KubernetesClusterAutoscalerImage,
            KubernetesClusterDefaultAntiAffinityEnabled
        };
    }
}
