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
package org.apache.cloudstack.engine.orchestration.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.cloud.dc.DataCenter;
import com.cloud.hypervisor.Hypervisor;
import org.apache.cloudstack.acl.ControlledEntity.ACLType;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.ConfigKey.Scope;

import com.cloud.deploy.DataCenterDeployment;
import com.cloud.deploy.DeployDestination;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InsufficientVirtualNetworkCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.network.Network;
import com.cloud.network.Network.Provider;
import com.cloud.network.Network.Service;
import com.cloud.network.NetworkProfile;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.element.DhcpServiceProvider;
import com.cloud.network.element.DnsServiceProvider;
import com.cloud.network.element.LoadBalancingServiceProvider;
import com.cloud.network.element.StaticNatServiceProvider;
import com.cloud.network.element.UserDataServiceProvider;
import com.cloud.network.guru.NetworkGuru;
import com.cloud.network.router.VirtualRouter;
import com.cloud.network.rules.LoadBalancerContainer.Scheme;
import com.cloud.offering.NetworkOffering;
import com.cloud.user.Account;
import com.cloud.user.User;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.Pair;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.Nic;
import com.cloud.vm.NicProfile;
import com.cloud.vm.ReservationContext;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.Type;
import com.cloud.vm.VirtualMachineProfile;
import com.googlecode.ipv6.IPv6Network;

/**
 * NetworkManager manages the network for the different end users.
 *
 */
public interface NetworkOrchestrationService {
    String NetworkLockTimeoutCK = "network.lock.timeout";
    String GuestDomainSuffixCK = "guest.domain.suffix";
    String NetworkThrottlingRateCK = "network.throttling.rate";
    String MinVRVersionCK = "minreq.sysvmtemplate.version";
    String NIC_DETAIL_RELEASED_BROADCAST_URI = "releasedBroadcastUri";

    /**
     * The redundant router handover time which is defined by VRRP2 spec as:
     * (3 * advertisement interval + skew_seconds) or 10s with CloudStack default
     */
    Long RVRHandoverTime = 10000L;

    ConfigKey<String> MinVRVersion = new ConfigKey<>(String.class, MinVRVersionCK, "Advanced", "4.10.0",
            "What version should the Virtual Routers report", true, ConfigKey.Scope.Zone, null);

    ConfigKey<Integer> NetworkLockTimeout = new ConfigKey<>(Integer.class, NetworkLockTimeoutCK, "Network", "600",
            "Lock wait timeout (seconds) while implementing Network", true, Scope.Global, null);

    ConfigKey<String> DeniedRoutes = new ConfigKey<>(String.class, "denied.routes", "Network", "",
            "Routes that are denied, can not be used for Static Routes creation for the VPC Private Gateway", true, ConfigKey.Scope.Zone, null);

    ConfigKey<String> GuestDomainSuffix = new ConfigKey<>(String.class, GuestDomainSuffixCK, "Network", "cloud.internal",
            "Default domain name for vms inside virtualized networks fronted by router", true, ConfigKey.Scope.Zone, null);

    ConfigKey<Integer> NetworkThrottlingRate = new ConfigKey<>("Network", Integer.class, NetworkThrottlingRateCK, "200",
            "Default data transfer rate in megabits per second allowed in network.", true, ConfigKey.Scope.Zone);

    ConfigKey<Integer> DhcpLeaseTimeout = new ConfigKey<>("Network", Integer.class, "dhcp.lease.timeout", "0",
            "DHCP lease time in seconds for VMs. Use 0 for infinite lease time (default). A non-zero value sets the lease duration in seconds.",
            true, ConfigKey.Scope.Zone);

    ConfigKey<Boolean> PromiscuousMode = new ConfigKey<>("Advanced", Boolean.class, "network.promiscuous.mode", "false",
            "Whether to allow or deny promiscuous mode on NICs for applicable network elements such as for vswitch/dvswitch portgroups.", true);

    ConfigKey<Boolean> MultiNetworkNicEnabled = new ConfigKey<>("Advanced", Boolean.class, "multi.network.nic.enabled", "false",
            "Allow a NIC to be associated with more than one network (multi-VLAN trunk NICs)", true, ConfigKey.Scope.Zone);

    ConfigKey<Boolean> MacAddressChanges = new ConfigKey<>("Advanced", Boolean.class, "network.mac.address.changes", "true",
            "Whether to allow or deny mac address changes on NICs for applicable network elements such as for vswitch/dvswitch porgroups.", true);

    ConfigKey<Boolean> ForgedTransmits = new ConfigKey<>("Advanced", Boolean.class, "network.forged.transmits", "true",
            "Whether to allow or deny forged transmits on NICs for applicable network elements such as for vswitch/dvswitch portgroups.", true);

    ConfigKey<Boolean> MacLearning = new ConfigKey<>("Advanced", Boolean.class, "network.mac.learning", "false",
            "Whether to allow or deny MAC learning on nics for applicable network elements such as for dvswitch portgroups.", true);

    ConfigKey<Boolean> RollingRestartEnabled = new ConfigKey<>("Advanced", Boolean.class, "network.rolling.restart", "true",
            "Whether to allow or deny rolling restart of network routers.", true);

    ConfigKey<Boolean> TUNGSTEN_ENABLED = new ConfigKey<>(Boolean.class, "tungsten.plugin.enable", "Advanced", "false",
            "Indicates whether to enable the Tungsten plugin", false, ConfigKey.Scope.Zone, null);

    ConfigKey<Boolean> NSX_ENABLED = new ConfigKey<>(Boolean.class, "nsx.plugin.enable", "Advanced", "false",
            "Indicates whether to enable the NSX plugin", false, ConfigKey.Scope.Zone, null);

    ConfigKey<Boolean> NETRIS_ENABLED = new ConfigKey<>(Boolean.class, "netris.plugin.enable", "Advanced", "false",
            "Indicates whether to enable the Netris plugin", false, ConfigKey.Scope.Zone, null);
    ConfigKey<Integer> NETWORK_LB_HAPROXY_MAX_CONN = new ConfigKey<>(
                    "Network",
                    Integer.class,
                    "network.loadbalancer.haproxy.max.conn",
                    "4096",
                    "Load Balancer(haproxy) maximum number of concurrent connections(global max)",
                    true,
                    Scope.Global);
    ConfigKey<Long> NETWORK_LB_HAPROXY_IDLE_TIMEOUT = new ConfigKey<>(
                    "Network",
                    Long.class,
                    "network.loadbalancer.haproxy.idle.timeout",
                    "50000",
                    "Load Balancer(haproxy) idle timeout in milliseconds. Use 0 for infinite.",
                    true,
                    Scope.Global);

    ConfigKey<Integer> VmNetworkThrottlingRate = new ConfigKey<Integer>("Network", Integer.class, "vm.network.throttling.rate", "200",
            "Default data transfer rate in megabits per second allowed in User vm's networks, used when the compute offering does not specify a rate.", true, ConfigKey.Scope.Zone);

    ConfigKey<Integer> VpcPublicNetworkThrottlingRate = new ConfigKey<>("Network", Integer.class, "vpc.public.network.throttling.rate", "-1",
            "Default data transfer rate in megabits per second allowed for a VPC's public/internet-facing network, used when the VPC offering does not specify a rate. -1 means unlimited.", true, ConfigKey.Scope.Zone);

    int MAX_MULTIQUEUE_NUMBER = 256;

    ConfigKey<Integer> RouterNicMultiqueueNumber = new ConfigKey<>(
            "Network",
            Integer.class,
            "router.nic.multiqueue.number",
            "1",
            "Default number of queues for the NICs of virtual routers (KVM only), used when the corresponding " +
            "multiqueue parameter of the network or VPC offering is not set. Accepted values are -1 (one queue per " +
            "VR vCPU) or an integer from 1 to " + MAX_MULTIQUEUE_NUMBER + ". When unset, multiqueue is defined as 1.",
            true,
            Scope.Global);

    /**
     * Returns the multiqueue number to be used for a VR NIC: the value defined in the network/VPC offering, if any;
     * otherwise, the value of {@link #RouterNicMultiqueueNumber}.
     */
    static Integer getRouterNicMultiqueueNumber(Integer offeringMultiqueueNumber) {
        return offeringMultiqueueNumber != null ? offeringMultiqueueNumber : RouterNicMultiqueueNumber.value();
    }

    /**
     * Validates a multiqueue number informed through an API parameter. Null values are ignored.
     * @throws InvalidParameterValueException if the value is neither -1 nor an integer from 1 to {@link #MAX_MULTIQUEUE_NUMBER}.
     */
    static void validateMultiqueueNumberParameter(Integer value, String parameterName) {
        validateMultiqueueNumber(value, "parameter", parameterName);
    }

    /**
     * Validates a multiqueue number informed through a configuration. Null values are ignored.
     * @throws InvalidParameterValueException if the value is neither -1 nor an integer from 1 to {@link #MAX_MULTIQUEUE_NUMBER}.
     */
    static void validateMultiqueueNumberConfiguration(Integer value, String configurationName) {
        validateMultiqueueNumber(value, "configuration", configurationName);
    }

    private static void validateMultiqueueNumber(Integer value, String type, String name) {
        if (value == null) {
            return;
        }

        if (value <= 0 && value != -1) {
            throw new InvalidParameterValueException(String.format("The only non-positive value accepted by the %s [%s] is [-1].", type, name));
        }

        if (value > MAX_MULTIQUEUE_NUMBER) {
            throw new InvalidParameterValueException(String.format("[%s] %s cannot be greater than %d.", name, type, MAX_MULTIQUEUE_NUMBER));
        }
    }

    ConfigKey<String> NetworkUsageExemptCidrs = new ConfigKey<>(String.class, "network.usage.exempt.cidrs", "Usage", "",
            "Comma-separated IPv4 or IPv6 addresses or CIDRs. Traffic between guest VMs and these addresses doesn't count " +
            "towards network usage. Virtual routers only count IPv4 traffic, so they ignore IPv6 entries, and pick up a change " +
            "the next time they start or restart. On shared networks, KVM hosts exempt both IPv4 and IPv6 and pick up a change " +
            "straight away.",
            true, ConfigKey.Scope.Zone, null, null, null, null, null, ConfigKey.Kind.CSV, null);

    /**
     * Tidies one entry of {@link #NetworkUsageExemptCidrs} into a CIDR, or returns null if it isn't a valid address or CIDR.
     * For example, 192.0.2.5 becomes 192.0.2.5/32, 198.51.100.70/24 becomes 198.51.100.0/24 and 2001:db8::5 becomes
     * 2001:db8::5/128. Callers refuse a /0 result, as it would exempt all traffic.
     */
    static String normaliseUsageExemptCidr(String entry) {
        if (NetUtils.isValidIp4(entry)) {
            entry = entry + "/32";
        } else if (NetUtils.isValidIp6(entry)) {
            entry = entry + "/128";
        }
        if (NetUtils.isValidIp4Cidr(entry)) {
            return NetUtils.getCidrSubNet(entry) + "/" + NetUtils.getCidr(entry).second();
        }
        if (entry.contains(":") && NetUtils.isValidIp6Cidr(entry)) {
            return IPv6Network.fromString(entry).toString();
        }
        return null;
    }

    /**
     * Turns a {@link #NetworkUsageExemptCidrs} value into a tidy list with no repeats, using {@link #normaliseUsageExemptCidr}.
     * Entries that aren't valid, and /0, are left out. Saving the setting already refuses them.
     */
    static List<String> parseUsageExemptCidrs(String value) {
        final List<String> cidrs = new ArrayList<>();
        if (value == null) {
            return cidrs;
        }
        for (String entry : value.split(",")) {
            entry = entry.trim();
            if (entry.isEmpty()) {
                continue;
            }
            final String cidr = normaliseUsageExemptCidr(entry);
            if (cidr != null && !cidr.endsWith("/0") && !cidrs.contains(cidr)) {
                cidrs.add(cidr);
            }
        }
        return cidrs;
    }

    List<? extends Network> setupNetwork(Account owner, NetworkOffering offering, DeploymentPlan plan, String name, String displayText, boolean isDefault)
        throws ConcurrentOperationException;

    List<? extends Network> setupNetwork(Account owner, NetworkOffering offering, Network predefined, DeploymentPlan plan, String name, String displayText,
        boolean errorIfAlreadySetup, Long domainId, ACLType aclType, Boolean subdomainAccess, Long vpcId, Boolean isDisplayNetworkEnabled)
        throws ConcurrentOperationException;

    boolean isIsolationMethodNetworkExtension(Long networkOfferingId);

    void allocate(VirtualMachineProfile vm, LinkedHashMap<? extends Network, List<? extends NicProfile>> networks, Map<String, Map<Integer, String>> extraDhcpOptions) throws InsufficientCapacityException,
        ConcurrentOperationException;

    /**
     * configures the provided dhcp options on the given nic.
     * @param network of the nic
     * @param nicId
     * @param extraDhcpOptions a map of rank:value pairs
     */
    void configureExtraDhcpOptions(Network network, long nicId, Map<Integer, String> extraDhcpOptions);

    /**
     * configures dhcp options on the given nic.
     * @param network of the nic
     * @param nicId
     */
    void configureExtraDhcpOptions(Network network, long nicId);

    void prepare(VirtualMachineProfile profile, DeployDestination dest, ReservationContext context) throws InsufficientCapacityException, ConcurrentOperationException,
        ResourceUnavailableException;

    void release(VirtualMachineProfile vmProfile, boolean forced) throws ConcurrentOperationException, ResourceUnavailableException;

    void cleanupNics(VirtualMachineProfile vm);

    void removeNics(VirtualMachineProfile vm);

    List<NicProfile> getNicProfiles(VirtualMachine vm);

    List<NicProfile> getNicProfiles(Long vmId, Hypervisor.HypervisorType hypervisorType);

    Map<String, String> getSystemVMAccessDetails(VirtualMachine vm);

    Pair<? extends NetworkGuru, ? extends Network> implementNetwork(long networkId, DeployDestination dest, ReservationContext context)
        throws ConcurrentOperationException, ResourceUnavailableException, InsufficientCapacityException;

    // forces a network's state to Implemented; call only once implementNetwork() has reported success for it,
    // to re-assert against a background cleanup task that can otherwise race it back to an earlier state
    void markNetworkImplemented(long networkId);

    /**
     * Returns all extra dhcp options which are set on the provided nic
     * @param nicId
     * @return map which maps the dhcp value on it's option code
     */
    Map<Integer, String> getExtraDhcpOptions(long nicId);

    /**
     * prepares vm nic change for migration
     * This method will be called in migration transaction before the vm migration.
     * @param vm
     * @param dest
     */
    void prepareNicForMigration(VirtualMachineProfile vm, DeployDestination dest);

    /**
     * commit vm nic change for migration
     * This method will be called in migration transaction after the successful
     * vm migration.
     * @param src
     * @param dst
     */
    void commitNicForMigration(VirtualMachineProfile src, VirtualMachineProfile dst);

    /**
     * rollback vm nic change for migration
     * This method will be called in migaration transaction after vm migration
     * failure.
     * @param src
     * @param dst
     */
    void rollbackNicForMigration(VirtualMachineProfile src, VirtualMachineProfile dst);

    boolean isSharedNetworkWithoutSpecifyVlan(NetworkOffering offering);

    boolean shutdownNetwork(long networkId, ReservationContext context, boolean cleanupElements);

    boolean destroyNetwork(long networkId, ReservationContext context, boolean forced);

    Network createPrivateNetwork(long networkOfferingId, String name, String displayText, String gateway, String cidr, String vlanId, boolean bypassVlanOverlapCheck, Account owner, PhysicalNetwork pNtwk, Long vpcId) throws ConcurrentOperationException, InsufficientCapacityException, ResourceAllocationException;

    Network createGuestNetwork(long networkOfferingId, String name, String displayText, String gateway, String cidr, String vlanId, boolean bypassVlanOverlapCheck, String networkDomain, Account owner,
                               Long domainId, PhysicalNetwork physicalNetwork, long zoneId, ACLType aclType, Boolean subdomainAccess, Long vpcId, String ip6Gateway, String ip6Cidr,
                               Boolean displayNetworkEnabled, String isolatedPvlan, Network.PVlanType isolatedPvlanType, String externalId, String routerIp, String routerIpv6,
                               String ip4Dns1, String ip4Dns2, String ip6Dns1, String ip6Dns2, Pair<Integer, Integer> vrIfaceMTUs, Integer networkCidrSize) throws ConcurrentOperationException, InsufficientCapacityException, ResourceAllocationException;

    Network createGuestNetwork(long networkOfferingId, String name, String displayText, String gateway, String cidr, String vlanId, boolean bypassVlanOverlapCheck, String networkDomain, Account owner,
                               Long domainId, PhysicalNetwork physicalNetwork, long zoneId, ACLType aclType, Boolean subdomainAccess, Long vpcId, String ip6Gateway, String ip6Cidr,
                               Boolean displayNetworkEnabled, String isolatedPvlan, Network.PVlanType isolatedPvlanType, String externalId, String routerIp, String routerIpv6,
                               String ip4Dns1, String ip4Dns2, String ip6Dns1, String ip6Dns2, Pair<Integer, Integer> vrIfaceMTUs, Integer networkCidrSize, boolean keepMacAddressOnPublicNic) throws ConcurrentOperationException, InsufficientCapacityException, ResourceAllocationException;

    UserDataServiceProvider getPasswordResetProvider(Network network);

    UserDataServiceProvider getSSHKeyResetProvider(Network network);

    boolean startNetwork(long networkId, DeployDestination dest, ReservationContext context) throws ConcurrentOperationException, ResourceUnavailableException,
        InsufficientCapacityException;

    boolean reallocate(VirtualMachineProfile vm, DataCenterDeployment dest) throws InsufficientCapacityException, ConcurrentOperationException;

    void saveExtraDhcpOptions(String networkUuid, Long nicId, Map<String, Map<Integer, String>> extraDhcpOptionMap);

    /**
     * @param requested
     * @param network
     * @param isDefaultNic
     * @param deviceId
     * @param vm
     * @return
     * @throws InsufficientVirtualNetworkCapacityException
     * @throws InsufficientAddressCapacityException
     * @throws ConcurrentOperationException
     */
    Pair<NicProfile, Integer> allocateNic(NicProfile requested, Network network, Boolean isDefaultNic, int deviceId, VirtualMachineProfile vm)
        throws InsufficientVirtualNetworkCapacityException, InsufficientAddressCapacityException, ConcurrentOperationException;

    /**
     * @param vmProfile
     * @param dest
     * @param context
     * @param nicId
     * @param network
     * @return
     * @throws InsufficientVirtualNetworkCapacityException
     * @throws InsufficientAddressCapacityException
     * @throws ConcurrentOperationException
     * @throws InsufficientCapacityException
     * @throws ResourceUnavailableException
     */
    NicProfile prepareNic(VirtualMachineProfile vmProfile, DeployDestination dest, ReservationContext context, long nicId, Network network)
        throws InsufficientVirtualNetworkCapacityException, InsufficientAddressCapacityException, ConcurrentOperationException, InsufficientCapacityException,
        ResourceUnavailableException;

    /**
     * Re-reserves the Allocated nics of a VM that is Running, e.g. after its nics were released on a power report
     * that was later reverted, and restores the active nics count of their networks.
     */
    void reconcileNicsForRunningVm(VirtualMachineProfile vmProfile, DeployDestination dest, ReservationContext context);

    /**
     * Removes the provided nic from the given vm
     * @param vm
     * @param nic
     */
    void removeNic(VirtualMachineProfile vm, Nic nic);

    /**
     * @param network
     * @param provider
     * @return
     */
    boolean setupDns(Network network, Provider provider);

    void releaseNic(VirtualMachineProfile vmProfile, Nic nic) throws ConcurrentOperationException, ResourceUnavailableException;

    NicProfile createNicForVm(Network network, NicProfile requested, ReservationContext context, VirtualMachineProfile vmProfile, boolean prepare)
        throws ConcurrentOperationException, InsufficientCapacityException,
        ResourceUnavailableException;

    NetworkProfile convertNetworkToNetworkProfile(long networkId);

    boolean restartNetwork(Long networkId, Account callerAccount, User callerUser, boolean cleanup, boolean livePatch) throws ConcurrentOperationException, ResourceUnavailableException,
        InsufficientCapacityException;

    boolean shutdownNetworkElementsAndResources(ReservationContext context, boolean b, Network network);

    void implementNetworkElementsAndResources(DeployDestination dest, ReservationContext context, Network network, NetworkOffering findById)
        throws ConcurrentOperationException, ResourceUnavailableException, InsufficientCapacityException;

    // Deploys a lazily-implemented network's router on demand, for a trunk association that would otherwise never get one.
    void ensureRouterForLazilyImplementedAssociation(Network network, DeployDestination dest, ReservationContext context)
        throws ConcurrentOperationException, ResourceUnavailableException, InsufficientCapacityException;

    Map<String, String> finalizeServicesAndProvidersForNetwork(NetworkOffering offering, Long physicalNetworkId);

    boolean stateTransitTo(Network network, Network.Event e) throws NoTransitionException;

    List<Provider> getProvidersForServiceInNetwork(Network network, Service service);

    StaticNatServiceProvider getStaticNatProviderForNetwork(Network network);

    boolean isNetworkInlineMode(Network network);

    LoadBalancingServiceProvider getLoadBalancingProviderForNetwork(Network network, Scheme lbScheme);

    boolean isSecondaryIpSetForNic(long nicId);

    List<? extends Nic> listVmNics(long vmId, Long nicId, Long networkId, String keyword);

    Nic savePlaceholderNic(Network network, String ip4Address, String ip6Address, Type vmType);

    Nic savePlaceholderNic(Network network, String ip4Address, String ip6Address, String ip6Cidr, String ip6Gateway, String reserver, Type vmType);

    DhcpServiceProvider getDhcpServiceProvider(Network network);

    DnsServiceProvider getDnsServiceProvider(Network network);

    void removeDhcpServiceInSubnet(Nic nic);

    boolean isResourceCountUpdateNeeded(NetworkOffering networkOffering);

    void prepareAllNicsForMigration(VirtualMachineProfile vm, DeployDestination dest);

    boolean canUpdateInSequence(Network network, boolean forced);

    List<String> getServicesNotSupportedInNewOffering(Network network, long newNetworkOfferingId);

    void cleanupConfigForServicesInNetwork(List<String> services, Network network);

    void configureUpdateInSequence(Network network);

    int getResourceCount(Network network);

    void finalizeUpdateInSequence(Network network, boolean success);

    /**
     * Adds hypervisor hostname to a file - hypervisor-host-name if the userdata
     * service provider is ConfigDrive or VirtualRouter
     * @param vm holds the details of the Virtual Machine
     * @param dest holds information of the destination
     * @param migrationSuccessful
     * @throws ResourceUnavailableException in case Datastore or agent to which a command is to be sent is unavailable
     */
    void setHypervisorHostname(VirtualMachineProfile vm, DeployDestination dest, boolean migrationSuccessful) throws ResourceUnavailableException;

    List<NetworkGuru> getNetworkGurus();

    /**
     * destroyExpendableRouters will find and destroy safely destroyable routers
     * that are in bad states or are backup routers
     * @param routers list of routers
     * @param context reservation context
     * @throws ResourceUnavailableException
     */
    void destroyExpendableRouters(final List<? extends VirtualRouter> routers, final ReservationContext context) throws ResourceUnavailableException;

    /**
     * A rolling restart deploys the new router before it stops the old ones, so refuse it up front when an old router
     * cannot be stopped safely: it is migrating, or its host is neither Up nor gone (Down or Removed) and may still be
     * running it with the network's addresses.
     * @param routers the routers the rolling restart would replace
     * @throws ResourceUnavailableException if one of them cannot be stopped safely
     */
    void checkRoutersCanBeReplaced(List<? extends VirtualRouter> routers) throws ResourceUnavailableException;

    /**
     * Stop and destroy the routers a rolling restart has replaced. The stop is forced, but a router is only released
     * without its host confirming the stop if the host is gone.
     * @param routers the replaced routers
     * @param context reservation context
     */
    void destroyReplacedRouters(List<? extends VirtualRouter> routers, ReservationContext context) throws ResourceUnavailableException, ConcurrentOperationException;

    /**
     * areRoutersRunning check if the given list of routers are running
     * @param routers list of routers
     * @return returns true is all routers are running
     */
    boolean areRoutersRunning(final List<? extends VirtualRouter> routers);

    /**
     * Remove entry from /etc/dhcphosts and /etc/hosts on virtual routers
     */
    void cleanupNicDhcpDnsEntry(Network network, VirtualMachineProfile vmProfile, NicProfile nicProfile);

    Pair<NicProfile, Integer> importNic(final String macAddress, int deviceId, final Network network, final Boolean isDefaultNic, final VirtualMachine vm, final Network.IpAddresses ipAddresses, final DataCenter datacenter, boolean forced) throws InsufficientVirtualNetworkCapacityException, InsufficientAddressCapacityException;

    void unmanageNics(VirtualMachineProfile vm);

    void expungeLbVmRefs(List<Long> vmIds, Long batchSize);
}
