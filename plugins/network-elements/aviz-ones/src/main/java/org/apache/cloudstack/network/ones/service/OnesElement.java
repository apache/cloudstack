//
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
//

package org.apache.cloudstack.network.ones.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import org.apache.cloudstack.network.ones.agent.api.AllocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.apache.cloudstack.network.ones.agent.api.RemoveOnesEdgeCommand;
import org.apache.cloudstack.network.ones.agent.api.StartupOnesCommand;
import org.apache.cloudstack.network.ones.api.command.AddOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.command.DeleteOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.command.ListOnesProvidersCmd;
import org.apache.cloudstack.network.ones.api.command.UpdateOnesProviderCmd;
import org.apache.cloudstack.network.ones.api.response.OnesProviderResponse;
import org.apache.cloudstack.network.ones.dao.OnesProviderDao;
import org.apache.cloudstack.network.ones.dao.OnesProviderVO;
import org.apache.cloudstack.network.ones.resource.OnesResource;
import org.springframework.stereotype.Component;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.to.LoadBalancerTO;
import com.cloud.api.ApiDBUtils;
import com.cloud.deploy.DeployDestination;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.network.Network.Capability;
import com.cloud.network.Network.Provider;
import com.cloud.network.Network.Service;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.PhysicalNetworkServiceProvider;
import com.cloud.network.PublicIpAddress;
import com.cloud.network.dao.FirewallRulesCidrsDao;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LBStickinessPolicyDao;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVMMapDao;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkDetailVO;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.network.dao.NetworkServiceMapDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.network.dao.PhysicalNetworkServiceProviderDao;
import com.cloud.network.dao.PhysicalNetworkServiceProviderVO;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.network.element.ConnectivityProvider;
import com.cloud.network.element.FirewallServiceProvider;
import com.cloud.network.element.IpDeployer;
import com.cloud.network.element.LoadBalancingServiceProvider;
import com.cloud.network.element.PortForwardingServiceProvider;
import com.cloud.network.element.SourceNatServiceProvider;
import com.cloud.network.lb.LoadBalancingRule;
import com.cloud.network.rules.FirewallRule;
import com.cloud.network.rules.LbStickinessMethod.StickinessMethodType;
import com.cloud.network.rules.LbStickinessMethod;
import com.cloud.network.rules.LoadBalancerContainer;
import com.cloud.network.rules.PortForwardingRule;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.offering.NetworkOffering;
import com.cloud.resource.ResourceManager;
import com.cloud.resource.ResourceState;
import com.cloud.resource.ResourceStateAdapter;
import com.cloud.resource.ServerResource;
import com.cloud.resource.UnableDeleteHostException;
import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.db.DB;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.Transaction;
import com.cloud.utils.db.TransactionCallback;
import com.cloud.utils.db.TransactionStatus;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.vm.NicProfile;
import com.cloud.vm.ReservationContext;
import com.cloud.vm.VirtualMachineProfile;
import com.google.gson.Gson;

/**
 * NetworkElement for the Aviz ONES Spectrum-X fabric: registers/manages the ONES controller as
 * a pseudo-agent host (see {@link OnesResource}), and drives per-host GPU-server tenant
 * membership as VMs are placed on/removed from hypervisor hosts within a ONES-backed guest
 * network. Tenant creation/CIDR assignment itself happens in {@link org.apache.cloudstack.network.ones.service.OnesGuestNetworkGuru},
 * since ONES computes the guest IP pool server-side as part of "Create Tenant".
 */
@Component
public class OnesElement extends AdapterBase implements ConnectivityProvider, OnesElementService, ResourceStateAdapter,
        SourceNatServiceProvider, FirewallServiceProvider, PortForwardingServiceProvider, LoadBalancingServiceProvider, IpDeployer {

    /**
     * The network service provider this plugin adds. CloudStack core has no "AvizOnes" constant;
     * creating a Provider registers it in Provider's list of supported providers, so
     * addNetworkServiceProvider name=AvizOnes works once this class is loaded.
     */
    public static final Provider AVIZ_ONES = new Provider("AvizOnes", false);

    public static final String DETAIL_TENANT_NAME = "onestenantname";
    public static final String DETAIL_ALLOCATED_HOSTS = "onesallocatedhosts";

    /** The resource may wait up to 180 s for ONES to put the tenant on the gateway, then applies. */
    static final int EDGE_WAIT_S = 600;
    static final int EDGE_LOCK_S = 600;

    private static final Map<Service, Map<Capability, String>> CAPABILITIES = setCapabilities();
    /** The services this provider puts on the Aviz Gateway. */
    static final List<Service> EDGE_SERVICES = List.of(Service.SourceNat, Service.PortForwarding, Service.Lb, Service.Firewall);

    @Inject
    protected ResourceManager resourceMgr;
    @Inject
    protected PhysicalNetworkDao physicalNetworkDao;
    @Inject
    protected PhysicalNetworkServiceProviderDao physicalNetworkServiceProviderDao;
    @Inject
    protected OnesProviderDao onesProviderDao;
    @Inject
    protected HostDetailsDao hostDetailsDao;
    @Inject
    protected HostDao hostDao;
    @Inject
    protected AgentManager agentMgr;
    @Inject
    protected NetworkDao networkDao;
    @Inject
    protected NetworkDetailsDao networkDetailsDao;
    @Inject
    protected NetworkModel networkModel;
    @Inject
    protected NetworkServiceMapDao ntwkSrvcDao;
    @Inject
    protected IPAddressDao ipAddressDao;
    @Inject
    protected PortForwardingRulesDao portForwardingRulesDao;
    @Inject
    protected LoadBalancerDao loadBalancerDao;
    @Inject
    protected LoadBalancerVMMapDao lbVmMapDao;
    @Inject
    protected LBStickinessPolicyDao lbStickinessPolicyDao;
    @Inject
    protected FirewallRulesDao firewallRulesDao;
    @Inject
    protected FirewallRulesCidrsDao firewallRulesCidrsDao;

    @Override
    public Map<Service, Map<Capability, String>> getCapabilities() {
        return CAPABILITIES;
    }

    @Override
    public Provider getProvider() {
        return AVIZ_ONES;
    }

    private static Map<Service, Map<Capability, String>> setCapabilities() {
        Map<Service, Map<Capability, String>> capabilities = new HashMap<>();
        // Connectivity: the ONES tenant. ONES picks its subnet and gateway when it is created.
        capabilities.put(Service.Connectivity, null);
        // The rest is the tenant's edge on the Aviz Gateway: outbound translation onto the
        // network's source NAT address, port forwards, load-balancer VIPs, ingress filtering.
        Map<Capability, String> sourceNat = new HashMap<>();
        sourceNat.put(Capability.SupportedSourceNatTypes, "peraccount");
        sourceNat.put(Capability.RedundantRouter, "false");
        capabilities.put(Service.SourceNat, sourceNat);
        Map<Capability, String> firewall = new HashMap<>();
        firewall.put(Capability.SupportedProtocols, "tcp,udp");
        firewall.put(Capability.MultipleIps, "true");
        firewall.put(Capability.SupportedTrafficDirection, "ingress");
        capabilities.put(Service.Firewall, firewall);
        // core checks a port forward's protocol against this; the gateway maps tcp and udp only
        Map<Capability, String> portForwarding = new HashMap<>();
        portForwarding.put(Capability.SupportedProtocols, "tcp,udp");
        capabilities.put(Service.PortForwarding, portForwarding);
        Map<Capability, String> lb = new HashMap<>();
        lb.put(Capability.SupportedLBAlgorithms, "roundrobin");
        lb.put(Capability.SupportedLBIsolation, "dedicated");
        lb.put(Capability.SupportedProtocols, "tcp, udp");
        lb.put(Capability.SupportedStickinessMethods, sourceStickinessOnly());
        lb.put(Capability.LbSchemes, LoadBalancerContainer.Scheme.Public.name());
        capabilities.put(Service.Lb, lb);
        return capabilities;
    }

    /** The gateway can keep a client on one server by its source address, nothing else. */
    private static String sourceStickinessOnly() {
        LbStickinessMethod method = new LbStickinessMethod(StickinessMethodType.SourceBased,
                "Keeps every connection from one client address on the same server.");
        return new Gson().toJson(Collections.singletonList(method));
    }

    protected boolean canHandle(final Network network, final Service service) {
        if (!networkModel.isProviderForNetwork(getProvider(), network.getId())) {
            return false;
        }
        return ntwkSrvcDao.canProviderSupportServiceInNetwork(network.getId(), service, AVIZ_ONES);
    }

    private OnesProviderVO findProviderOrThrow(final Network network) {
        List<OnesProviderVO> devices = onesProviderDao.listByPhysicalNetwork(network.getPhysicalNetworkId());
        if (devices.isEmpty()) {
            throw new CloudRuntimeException("No Aviz ONES provider configured on physical network " + network.getPhysicalNetworkId());
        }
        return devices.get(0);
    }

    private String getTenantName(final Network network) {
        NetworkDetailVO detail = networkDetailsDao.findDetail(network.getId(), DETAIL_TENANT_NAME);
        if (detail == null) {
            throw new CloudRuntimeException("No Aviz ONES tenant is on record for network " + network.getUuid()
                    + " - was it implemented through the Aviz ONES guest network guru?");
        }
        return detail.getValue();
    }

    private List<String> getAllocatedHosts(final long networkId) {
        NetworkDetailVO detail = networkDetailsDao.findDetail(networkId, DETAIL_ALLOCATED_HOSTS);
        if (detail == null || detail.getValue() == null || detail.getValue().isEmpty()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(Arrays.asList(detail.getValue().split(",")));
    }

    private void setAllocatedHosts(final long networkId, final List<String> hostNames) {
        networkDetailsDao.removeDetail(networkId, DETAIL_ALLOCATED_HOSTS);
        networkDetailsDao.addDetail(networkId, DETAIL_ALLOCATED_HOSTS, String.join(",", hostNames), false);
    }

    @Override
    public boolean configure(final String name, final Map<String, Object> params) throws ConfigurationException {
        super.configure(name, params);
        resourceMgr.registerResourceStateAdapter(name, this);
        // OnesResource instances are re-created reflectively on restart and get no injection.
        OnesResource.setProviderDao(onesProviderDao);
        return true;
    }

    @Override
    public boolean implement(final Network network, final NetworkOffering offering, final DeployDestination dest, final ReservationContext context)
            throws ConcurrentOperationException, ResourceUnavailableException, InsufficientCapacityException {
        // Tenant creation and CIDR/gateway assignment happens in OnesGuestNetworkGuru.implement(),
        // since ONES - not CloudStack - computes the guest IP pool.
        if (!canHandle(network, Service.Connectivity)) {
            return false;
        }
        // A restart (restartNetwork, or an updateNetwork that restarts, such as a new sourcenatip) took the edge
        // off in shutdown() and keeps the hosts: CloudStack then re-applies its rules but not its addresses
        // (applyIps is not called), so a source NAT alone would stay off. The whole edge goes back here; a
        // failure fails the restart. Before the first host joins, prepare() sends it.
        if (hasEdge(network) && !getAllocatedHosts(network.getId()).isEmpty()) {
            applyEdge(network);
        }
        return true;
    }

    @Override
    public boolean prepare(final Network network, final NicProfile nic, final VirtualMachineProfile vm, final DeployDestination dest,
            final ReservationContext context) throws ConcurrentOperationException, ResourceUnavailableException, InsufficientCapacityException {
        if (!canHandle(network, Service.Connectivity) || dest.getHost() == null) {
            return false;
        }

        OnesProviderVO device = findProviderOrThrow(network);
        HostVO onesHost = hostDao.findById(device.getHostId());
        String tenantName = getTenantName(network);
        String serverName = dest.getHost().getName();

        // Read, add on ONES and record under one per-network lock: two VMs starting at once on
        // different hosts would otherwise each write back a list without the other's host, and
        // that host would stay in the tenant unrecorded (never taken out again).
        boolean[] firstHost = {false};
        boolean locked = underLock(hostsLock(network.getId()), () -> {
            List<String> allocatedHosts = getAllocatedHosts(network.getId());
            if (allocatedHosts.contains(serverName)) {
                return true;
            }
            // shared: a hypervisor carries many guest networks, so ONES trunks the tenant's VLAN on
            // the host's leaf port instead of dedicating the port to this tenant.
            AllocateOnesServersCommand cmd = new AllocateOnesServersCommand(device.getFabricName(), tenantName, Arrays.asList(serverName), true);
            cmd.setWait(900);
            Answer answer = agentMgr.easySend(onesHost.getId(), cmd);
            if (answer == null || !answer.getResult()) {
                throw new CloudRuntimeException("Failed to add host " + serverName + " to Aviz ONES tenant " + tenantName + ": "
                        + (answer != null ? answer.getDetails() : "no answer from Aviz ONES resource"));
            }
            firstHost[0] = allocatedHosts.isEmpty();
            allocatedHosts.add(serverName);
            setAllocatedHosts(network.getId(), allocatedHosts);
            return true;
        });
        if (!locked) {
            throw new CloudRuntimeException("Could not lock the Aviz ONES hosts of network " + network.getUuid());
        }
        if (firstHost[0] && hasEdge(network)) {
            // ONES now puts the tenant on the gateway (FM tenant webhook): its edge can follow.
            // A failure here leaves the network east-west only; the VM deployment goes on.
            if (!syncEdge(network)) {
                logger.warn("Network {} is up without its Aviz Gateway edge (internet access, port forwards, VIPs); "
                        + "it is applied again with the next rule change or restartNetwork", network);
            }
        }
        return true;
    }

    @Override
    public boolean release(final Network network, final NicProfile nic, final VirtualMachineProfile vm, final ReservationContext context)
            throws ConcurrentOperationException, ResourceUnavailableException {
        if (!canHandle(network, Service.Connectivity)) {
            return false;
        }
        // Deallocation of a no-longer-used host from the tenant happens in destroy(), once we can
        // be sure no other NICs/VMs on this network are still active on that host; per-NIC release
        // is intentionally a no-op to avoid pulling a host out from under a sibling VM on the same
        // network and host.
        return true;
    }

    @Override
    public boolean shutdown(final Network network, final ReservationContext context, final boolean cleanup) throws ConcurrentOperationException, ResourceUnavailableException {
        if (!canHandle(network, Service.Connectivity)) {
            return false;
        }
        removeEdge(network);    // before the guru takes the hosts out of the tenant
        return true;
    }

    @Override
    public boolean destroy(final Network network, final ReservationContext context) throws ConcurrentOperationException, ResourceUnavailableException {
        // Tenant deletion happens in OnesGuestNetworkGuru.trash(), mirroring how
        // NiciraNvpElement/NiciraNvpGuestNetworkGuru split whole-network teardown to the guru.
        if (!canHandle(network, Service.Connectivity)) {
            return false;
        }
        removeEdge(network);
        return true;
    }

    @Override
    public boolean isReady(final PhysicalNetworkServiceProvider provider) {
        return true;
    }

    @Override
    public boolean shutdownProviderInstances(final PhysicalNetworkServiceProvider provider, final ReservationContext context)
            throws ConcurrentOperationException, ResourceUnavailableException {
        return true;
    }

    @Override
    public boolean canEnableIndividualServices() {
        return true;
    }

    @Override
    public boolean verifyServicesCombination(final Set<Service> services) {
        if (!services.contains(Service.Connectivity)) {
            logger.warn("Unable to provide services without Connectivity service enabled for the Aviz ONES element");
            return false;
        }
        if (services.contains(Service.Lb) && !services.contains(Service.SourceNat)) {
            // core gives an isolated network public addresses only with SourceNat, and a VIP needs one
            logger.warn("The Aviz ONES element provides Lb only together with SourceNat");
            return false;
        }
        if (services.contains(Service.PortForwarding) && !services.contains(Service.SourceNat)) {
            // the gateway keeps port forwards in the tenant's internet access, which SourceNat makes
            logger.warn("The Aviz ONES element provides PortForwarding only together with SourceNat");
            return false;
        }
        return true;
    }

    @Override
    public List<Class<?>> getCommands() {
        List<Class<?>> cmdList = new ArrayList<>();
        cmdList.add(AddOnesProviderCmd.class);
        cmdList.add(DeleteOnesProviderCmd.class);
        cmdList.add(ListOnesProvidersCmd.class);
        cmdList.add(UpdateOnesProviderCmd.class);
        return cmdList;
    }

    @Override
    @DB
    public OnesProviderVO addOnesProvider(final AddOnesProviderCmd cmd) {
        final Long physicalNetworkId = cmd.getPhysicalNetworkId();
        PhysicalNetworkVO physicalNetwork = physicalNetworkDao.findById(physicalNetworkId);
        if (physicalNetwork == null) {
            throw new InvalidParameterValueException("Could not find physical network with ID: " + physicalNetworkId);
        }
        long zoneId = physicalNetwork.getDataCenterId();

        final PhysicalNetworkServiceProviderVO ntwkSvcProvider =
                physicalNetworkServiceProviderDao.findByServiceProvider(physicalNetwork.getId(), AVIZ_ONES.getName());
        if (ntwkSvcProvider == null) {
            throw new CloudRuntimeException("Network Service Provider " + AVIZ_ONES.getName() + " is not enabled on physical network "
                    + physicalNetworkId + " - enable it first via addNetworkServiceProvider");
        } else if (ntwkSvcProvider.getState() == PhysicalNetworkServiceProvider.State.Shutdown) {
            throw new CloudRuntimeException("Network Service Provider " + ntwkSvcProvider.getProviderName() + " is in Shutdown state on physical network "
                    + physicalNetworkId);
        }

        // two calls at once would both pass the check below and each add a host: one at a time per physical network
        OnesProviderVO[] added = new OnesProviderVO[1];
        if (!underLock(providerLock(physicalNetworkId), () -> {
            added[0] = registerProvider(cmd, physicalNetworkId, zoneId, ntwkSvcProvider.getProviderName());
            return true;
        })) {
            throw new CloudRuntimeException("Could not lock physical network " + physicalNetworkId + " to add an Aviz ONES provider; try again");
        }
        return added[0];
    }

    private OnesProviderVO registerProvider(final AddOnesProviderCmd cmd, final long physicalNetworkId, final long zoneId,
            final String providerName) {
        if (!onesProviderDao.listByPhysicalNetwork(physicalNetworkId).isEmpty()) {
            throw new CloudRuntimeException("An Aviz ONES provider is already configured on this physical network");
        }

        requireHttps("url", cmd.getUrl());
        requireHttps("loginurl", cmd.getLoginUrl());

        final String deviceName = AVIZ_ONES.getName();
        final String name = cmd.getName();
        final String url = cmd.getUrl();
        final String fabricName = cmd.getFabricName();
        final String loginUrl = cmd.getLoginUrl();
        final String username = cmd.getUsername();
        final String password = cmd.getPassword();
        final String clientCertPath = cmd.getClientCertPath();
        final String clientKeyPath = cmd.getClientKeyPath();
        final String caCertPath = cmd.getCaCertPath();

        Map<String, String> params = new HashMap<>();
        params.put("guid", UUID.randomUUID().toString());
        params.put("zoneId", String.valueOf(zoneId));
        params.put("physicalNetworkId", String.valueOf(physicalNetworkId));
        params.put("name", name);
        params.put("url", url);
        params.put("loginUrl", loginUrl);
        params.put("username", username);
        // The password is deliberately NOT in `params`: that map is persisted in clear text in
        // the generic host_details table. It goes only to the in-memory configure() below and
        // into ones_providers (encrypted); after a restart OnesResource reads it from there.
        // The TLS client certificate is optional: only pass these through when supplied, since
        // CloudStack's host-details persistence does not tolerate null values in this map.
        if (clientCertPath != null) {
            params.put("clientCertPath", clientCertPath);
        }
        if (clientKeyPath != null) {
            params.put("clientKeyPath", clientKeyPath);
        }
        if (caCertPath != null) {
            params.put("caCertPath", caCertPath);
        }

        Map<String, Object> hostDetails = new HashMap<>(params);
        hostDetails.put("password", password);
        ServerResource resource = new OnesResource();

        try {
            resource.configure(name, hostDetails);
            final Host host = resourceMgr.addHost(zoneId, resource, resource.getType(), params);
            if (host == null) {
                throw new CloudRuntimeException("Failed to add Aviz ONES provider due to internal error.");
            }
            try {
                return Transaction.execute((TransactionCallback<OnesProviderVO>) (TransactionStatus status) -> {
                    OnesProviderVO onesProviderVO = new OnesProviderVO(host.getId(), physicalNetworkId, providerName, deviceName,
                            url, fabricName, loginUrl, username, password, clientCertPath, clientKeyPath, caCertPath);
                    onesProviderDao.persist(onesProviderVO);

                    DetailVO detail = new DetailVO(host.getId(), "onesproviderid", String.valueOf(onesProviderVO.getId()));
                    hostDetailsDao.persist(detail);

                    return onesProviderVO;
                });
            } catch (RuntimeException e) {
                // a host without its provider row could never load its credentials again
                HostVO added = hostDao.findById(host.getId());
                if (added != null) {
                    added.setResourceState(ResourceState.Maintenance);
                    hostDao.update(added.getId(), added);
                }
                if (!resourceMgr.deleteHost(host.getId(), false, false)) {
                    logger.error("Could not delete host {} of the Aviz ONES provider that was not stored; delete it by hand", host);
                }
                throw e;
            }
        } catch (ConfigurationException e) {
            throw new CloudRuntimeException(e.getMessage());
        }
    }

    @Override
    public OnesProviderResponse createOnesProviderResponse(final OnesProviderVO onesProviderVO) {
        OnesProviderResponse response = new OnesProviderResponse();
        response.setId(onesProviderVO.getUuid());
        PhysicalNetwork pnw = ApiDBUtils.findPhysicalNetworkById(onesProviderVO.getPhysicalNetworkId());
        if (pnw != null) {
            response.setPhysicalNetworkId(pnw.getUuid());
        }
        response.setProviderName(onesProviderVO.getProviderName());
        response.setDeviceName(onesProviderVO.getDeviceName());
        response.setUrl(onesProviderVO.getUrl());
        response.setFabricName(onesProviderVO.getFabricName());
        response.setGatewayUrl(onesProviderVO.getGatewayUrl());
        response.setGatewayTokenSet(onesProviderVO.getGatewayToken() != null);
        response.setObjectName("onesprovider");
        return response;
    }

    @Override
    public boolean deleteOnesProvider(final DeleteOnesProviderCmd cmd) {
        OnesProviderVO device = onesProviderDao.findById(cmd.getId());
        if (device == null) {
            throw new InvalidParameterValueException("Could not find an Aviz ONES provider with id " + cmd.getId());
        }
        // under the lock a network's design() re-checks the provider in once it has created its tenant:
        // a network being created either finds the provider gone (and fails) or is seen here
        if (!underLock(providerLock(device.getPhysicalNetworkId()), () -> removeProvider(device.getId()))) {
            throw new CloudRuntimeException("Could not lock the Aviz ONES provider of physical network " + device.getPhysicalNetworkId() + ", try again");
        }
        return true;
    }

    /** One lock per network for its host list: prepare() adds and records hosts under it, the guru removes them. */
    static String hostsLock(final long networkId) {
        return "ones.hosts." + networkId;
    }

    /** One lock per physical network for adding, deleting and using its provider while creating a network. */
    static String providerLock(final Long physicalNetworkId) {
        return "ones.provider." + physicalNetworkId;
    }

    private boolean removeProvider(final long id) {
        OnesProviderVO device = onesProviderDao.findById(id);
        if (device == null) {
            throw new InvalidParameterValueException("Could not find an Aviz ONES provider with id " + id);
        }
        Long physicalNetworkId = device.getPhysicalNetworkId();
        List<NetworkVO> networkList = networkDao.listByPhysicalNetwork(physicalNetworkId);
        if (networkList != null) {
            for (NetworkVO network : networkList) {
                // a Shutdown network still owns its ONES tenant, and needs this provider to delete it
                if (networkModel.isProviderForNetwork(AVIZ_ONES, network.getId())
                        && (network.getState() != Network.State.Destroy
                            || networkDetailsDao.findDetail(network.getId(), DETAIL_TENANT_NAME) != null)) {
                    throw new CloudRuntimeException("This Aviz ONES provider cannot be deleted: guest network " + network.getUuid()
                            + " still uses it (delete the network first)");
                }
            }
        }

        HostVO onesHost = hostDao.findById(device.getHostId());
        if (onesHost != null) {
            ResourceState was = onesHost.getResourceState();
            onesHost.setResourceState(ResourceState.Maintenance);
            hostDao.update(onesHost.getId(), onesHost);
            if (!resourceMgr.deleteHost(onesHost.getId(), false, false)) {
                // the provider row holds the credentials the host's resource loads: both stay, to try again
                HostVO host = hostDao.findById(onesHost.getId());
                if (host != null) {
                    host.setResourceState(was);
                    hostDao.update(host.getId(), host);
                }
                throw new CloudRuntimeException("Could not delete the host " + onesHost.getName() + " of this Aviz ONES provider; "
                        + "the provider is kept, try again");
            }
        }

        onesProviderDao.remove(device.getId());
        return true;
    }

    /** The ONES password, its session token and the gateway token travel on these: plain http is refused. */
    static void requireHttps(final String parameter, final String url) {
        if (url != null && !url.trim().toLowerCase(java.util.Locale.ROOT).startsWith("https://")) {
            throw new InvalidParameterValueException(parameter + " must be an https:// URL: credentials and tokens are sent on it");
        }
    }

    private static String orNull(final String v, final String current) {
        return v == null ? current : (v.trim().isEmpty() ? null : v.trim());
    }

    @Override
    public OnesProviderVO updateOnesProvider(final UpdateOnesProviderCmd cmd) {
        OnesProviderVO vo = onesProviderDao.findById(cmd.getId());
        if (vo == null) {
            throw new InvalidParameterValueException("Could not find an Aviz ONES provider with id " + cmd.getId());
        }
        // Checked and stored under the lock an edge send passes once its network is in use (edgeSync): a network
        // starting meanwhile is either seen here, or sends its edge to the gateway stored here.
        if (!underLock(gatewayLock(vo.getPhysicalNetworkId()), () -> {
            OnesProviderVO now = onesProviderDao.findById(vo.getId());
            String url = orNull(cmd.getGatewayUrl(), now.getGatewayUrl());
            requireHttps("gatewayurl", url);
            if (now.getGatewayUrl() != null && url != null && !now.getGatewayUrl().equals(url)) {
                // later edge updates and removals would go to the new gateway and leave the old one's in place;
                // clearing it stays allowed: that is how an operator gives up on a gateway that is gone
                List<String> withEdge = networksWithEdge(now.getPhysicalNetworkId());
                if (!withEdge.isEmpty()) {
                    throw new InvalidParameterValueException("The Aviz Gateway of this provider still carries the edge of network(s) "
                            + String.join(", ", withEdge) + ": remove their edge services or the networks before changing gatewayurl (or clear it if that gateway is gone for good)");
                }
            }
            now.setGatewayUrl(url);
            now.setGatewayToken(orNull(cmd.getGatewayToken(), now.getGatewayToken()));
            now.setGatewayCaCertPath(orNull(cmd.getGatewayCaCertPath(), now.getGatewayCaCertPath()));
            onesProviderDao.update(now.getId(), now);
            return true;
        })) {
            throw new CloudRuntimeException("Could not lock the Aviz Gateway settings of this Aviz ONES provider, try again");
        }
        return onesProviderDao.findById(vo.getId());
    }

    /** Networks on the physical network whose edge is on the provider's gateway: implemented with an AvizOnes edge service. */
    List<String> networksWithEdge(final long physicalNetworkId) {
        List<String> out = new ArrayList<>();
        for (NetworkVO n : networkDao.listByPhysicalNetwork(physicalNetworkId)) {
            if (n.getState() == Network.State.Allocated || n.getState() == Network.State.Destroy) {
                continue;
            }
            for (Service s : EDGE_SERVICES) {
                if (ntwkSrvcDao.canProviderSupportServiceInNetwork(n.getId(), s, AVIZ_ONES)) {
                    out.add(n.getName() + " (" + n.getUuid() + ")");
                    break;
                }
            }
        }
        return out;
    }

    @Override
    public List<OnesProviderVO> listOnesProviders(final ListOnesProvidersCmd cmd) {
        Long physicalNetworkId = cmd.getPhysicalNetworkId();
        Long id = cmd.getId();
        List<OnesProviderVO> responseList = new ArrayList<>();

        if (physicalNetworkId == null && id == null) {
            throw new InvalidParameterValueException("Either physical network Id or Aviz ONES provider Id must be specified");
        }

        if (id != null) {
            OnesProviderVO device = onesProviderDao.findById(id);
            if (device == null) {
                throw new InvalidParameterValueException("Could not find an Aviz ONES provider with id: " + id);
            }
            responseList.add(device);
        } else {
            PhysicalNetworkVO physicalNetwork = physicalNetworkDao.findById(physicalNetworkId);
            if (physicalNetwork == null) {
                throw new InvalidParameterValueException("Could not find a physical network with id: " + physicalNetworkId);
            }
            responseList = onesProviderDao.listByPhysicalNetwork(physicalNetworkId);
        }

        return responseList;
    }

    @Override
    public HostVO createHostVOForConnectedAgent(final HostVO host, final StartupCommand[] cmd) {
        return null;
    }

    @Override
    public HostVO createHostVOForDirectConnectAgent(final HostVO host, final StartupCommand[] startup, final ServerResource resource,
            final Map<String, String> details, final List<String> hostTags) {
        if (!(startup[0] instanceof StartupOnesCommand)) {
            return null;
        }
        host.setType(Host.Type.L2Networking);
        return host;
    }

    @Override
    public DeleteHostAnswer deleteHost(final HostVO host, final boolean isForced, final boolean isForceDeleteStorage) throws UnableDeleteHostException {
        if (host.getType() != Host.Type.L2Networking) {
            return null;
        }
        return new DeleteHostAnswer(true);
    }

    // ------------------------------------------------------------------ edge services on the Aviz Gateway

    protected OnesEdgeBuilder edgeBuilder() {
        return new OnesEdgeBuilder(ipAddressDao, portForwardingRulesDao, loadBalancerDao, lbVmMapDao, lbStickinessPolicyDao,
                firewallRulesDao, firewallRulesCidrsDao, networkModel);
    }

    private boolean hasEdge(final Network network) {
        return canHandle(network, Service.SourceNat) || canHandle(network, Service.PortForwarding) || canHandle(network, Service.Lb);
    }

    private static boolean gatewayConfigured(final OnesProviderVO device) {
        return device.getGatewayUrl() != null && device.getGatewayToken() != null;
    }

    /**
     * Puts the network's whole edge (from CloudStack's records) on the Aviz Gateway. Nothing to do
     * before the network's first host joined the tenant: until then the gateway does not have the
     * tenant, and prepare() calls this once it does.
     */
    protected boolean syncEdge(final Network network) {
        String error = edgeSync(network);
        if (error != null) {
            logger.error("Aviz Gateway edge of network {}: {}", network, error);
        }
        return error == null;
    }

    /** As syncEdge, for a rule change: CloudStack reads false as "not this provider's", so a failure throws. */
    protected boolean applyEdge(final Network network) throws ResourceUnavailableException {
        String error = edgeSync(network);
        if (error != null) {
            throw new ResourceUnavailableException("Aviz Gateway edge of network " + network.getUuid() + ": " + error, Network.class, network.getId());
        }
        return true;
    }

    private ConfigureOnesEdgeCommand buildEdge(final Network network) {
        return edgeBuilder().build(network, getTenantName(network), canHandle(network, Service.SourceNat),
                canHandle(network, Service.PortForwarding), canHandle(network, Service.Lb), canHandle(network, Service.Firewall));
    }

    /**
     * @return null when the gateway has the network's edge, or nothing needs sending yet (no host
     *         has joined the tenant; the rules are still checked), else what went wrong
     */
    private String edgeSync(final Network network) {
        if (getAllocatedHosts(network.getId()).isEmpty()) {
            try {
                buildEdge(network);     // refuse what the gateway could not take now, not at the first start
                return null;
            } catch (CloudRuntimeException e) {
                return e.getMessage();
            }
        }
        OnesProviderVO device = findProviderOrThrow(network);
        if (!gatewayConfigured(device)) {
            return "the network uses Aviz ONES edge services but its provider has no Aviz Gateway (updateOnesProvider gatewayurl, gatewaytoken)";
        }
        String[] error = new String[1];
        try {
            boolean locked = underLock(edgeLock(network), () -> {
                ConfigureOnesEdgeCommand cmd = buildEdge(network);
                if (!inUse(network)) {
                    // a shutdown took the edge off under this lock: an update that waited behind it must not
                    // put it back. Its rule is stored; the network's next start sends the whole edge again.
                    logger.info("Network {} is not in use: its Aviz Gateway edge is not sent", network);
                    return true;
                }
                if (!passGatewayChange(device)) {
                    error[0] = "could not lock the provider's Aviz Gateway settings";
                    return true;
                }
                cmd.setWait(EDGE_WAIT_S);
                Answer answer = agentMgr.easySend(device.getHostId(), cmd);
                if (answer == null || !answer.getResult()) {
                    error[0] = answer != null ? answer.getDetails() : "no answer from the Aviz ONES resource";
                }
                return true;
            });
            return locked ? error[0] : "could not lock the network's edge";
        } catch (CloudRuntimeException e) {
            return e.getMessage();
        }
    }

    private static String edgeLock(final Network network) {
        return "ones.edge." + network.getId();
    }

    private static String gatewayLock(final Long physicalNetworkId) {
        return "ones.gateway." + physicalNetworkId;
    }

    /**
     * Waits out a gatewayurl change in progress (updateOnesProvider checks and stores under this lock).
     * Called once the network is in use: a change after this sees the network and is refused, and one
     * before it is already stored, so the resource sends to the new gateway. Not held while sending,
     * so one network's slow gateway call does not hold up the others'.
     */
    private boolean passGatewayChange(final OnesProviderVO device) {
        return underLock(gatewayLock(device.getPhysicalNetworkId()), () -> true);
    }

    /** The network as stored now is starting or running (not Allocated, shutting down or gone). */
    private boolean inUse(final Network network) {
        NetworkVO now = networkDao.findById(network.getId());
        return now != null && (now.getState() == Network.State.Implementing || now.getState() == Network.State.Implemented);
    }

    /**
     * Runs work under a cluster-wide lock (one change per network at a time, across management
     * servers): "ones.hosts.&lt;id&gt;" for the network's host list, "ones.edge.&lt;id&gt;" for its edge,
     * "ones.gateway.&lt;physical network id&gt;" for the provider's gateway settings (taken inside an
     * edge lock, never the other way round), "ones.provider.&lt;physical network id&gt;" for adding or deleting a provider (a network's
     * design() re-checks its provider under it).
     * @return false when the lock could not be had
     */
    protected boolean underLock(final String name, final BooleanSupplier work) {
        GlobalLock lock = GlobalLock.getInternLock(name);
        try {
            if (!lock.lock(EDGE_LOCK_S)) {
                logger.warn("Could not get lock {}", name);
                return false;
            }
            try {
                return work.getAsBoolean();
            } finally {
                lock.unlock();
            }
        } finally {
            lock.releaseRef();
        }
    }

    /**
     * Takes the network's edge off the gateway, under the lock rule updates take. A failure throws,
     * so CloudStack keeps the network and its teardown can be retried; to give up on a gateway that
     * is gone for good, clear the provider's gatewayurl with updateOnesProvider (only that skips it).
     */
    protected void removeEdge(final Network network) throws ResourceUnavailableException {
        String tenant = networkDetailsDao.findDetail(network.getId(), DETAIL_TENANT_NAME) != null ? getTenantName(network) : null;
        if (tenant == null || !hasEdge(network)) {
            return;
        }
        OnesProviderVO device = findProviderOrThrow(network);
        if (device.getGatewayUrl() == null) {
            return;
        }
        if (device.getGatewayToken() == null) {
            throw new ResourceUnavailableException("Could not remove the Aviz Gateway edge of network " + network.getUuid()
                    + ": its provider has a gateway URL but no token (set gatewaytoken with updateOnesProvider, or clear gatewayurl "
                    + "to give up on that gateway's edges)", Network.class, network.getId());
        }
        Answer[] answer = new Answer[1];
        boolean locked = underLock(edgeLock(network), () -> {
            if (!passGatewayChange(device)) {
                return false;
            }
            RemoveOnesEdgeCommand cmd = new RemoveOnesEdgeCommand(tenant);
            cmd.setWait(EDGE_WAIT_S);
            answer[0] = agentMgr.easySend(device.getHostId(), cmd);
            return true;
        });
        if (!locked || answer[0] == null || !answer[0].getResult()) {
            throw new ResourceUnavailableException("Could not remove the Aviz Gateway edge of network " + network.getUuid() + ": "
                    + (!locked ? "could not lock the network's edge or its provider's Aviz Gateway settings" : answer[0] != null ? answer[0].getDetails() : "no answer from the Aviz ONES resource"),
                    Network.class, network.getId());
        }
    }

    @Override
    public IpDeployer getIpDeployer(final Network network) {
        return this;
    }

    /** A public address joining or leaving the network (the source NAT address among them). */
    @Override
    public boolean applyIps(final Network network, final List<? extends PublicIpAddress> ipAddress, final Set<Service> services)
            throws ResourceUnavailableException {
        if (!hasEdge(network)) {
            return false;
        }
        return applyEdge(network);
    }

    @Override
    public boolean applyFWRules(final Network network, final List<? extends FirewallRule> rules) throws ResourceUnavailableException {
        if (!canHandle(network, Service.Firewall)) {
            return false;
        }
        return applyEdge(network);
    }

    @Override
    public boolean applyPFRules(final Network network, final List<PortForwardingRule> rules) throws ResourceUnavailableException {
        if (!canHandle(network, Service.PortForwarding)) {
            return false;
        }
        return applyEdge(network);
    }

    @Override
    public boolean applyLBRules(final Network network, final List<LoadBalancingRule> rules) throws ResourceUnavailableException {
        if (!canHandle(network, Service.Lb)) {
            return false;
        }
        return applyEdge(network);
    }

    /**
     * What the gateway's VIPs can do: round robin, tcp or udp, one public port, and an address
     * of its own (the gateway refuses a VIP on the source NAT address). A VIP admits every source:
     * a rule's cidrlist (checked on create and on update) is refused rather than ignored.
     */
    @Override
    public boolean validateLBRule(final Network network, final LoadBalancingRule rule) {
        if (!canHandle(network, Service.Lb)) {
            return true;
        }
        if (rule.getAlgorithm() != null && !"roundrobin".equalsIgnoreCase(rule.getAlgorithm())) {
            throw new InvalidParameterValueException("The Aviz Gateway balances round robin only, not " + rule.getAlgorithm());
        }
        String protocol = rule.getLbProtocol();
        if (protocol != null && !protocol.isEmpty() && !"tcp".equalsIgnoreCase(protocol) && !"udp".equalsIgnoreCase(protocol)) {
            throw new InvalidParameterValueException("The Aviz Gateway balances tcp or udp, not " + protocol);
        }
        if (rule.getCidrList() != null && !rule.getCidrList().trim().isEmpty()) {
            throw new InvalidParameterValueException("An Aviz Gateway VIP does not limit its sources: leave cidrlist empty and allow sources "
                    + "with ingress firewall rules on the address instead");
        }
        if (rule.getSourcePortStart() != null && rule.getSourcePortEnd() != null && !rule.getSourcePortStart().equals(rule.getSourcePortEnd())) {
            throw new InvalidParameterValueException("An Aviz Gateway VIP has one public port");
        }
        Long ipId = rule.getLb() != null ? rule.getLb().getSourceIpAddressId() : null;
        IPAddressVO ip = ipId != null ? ipAddressDao.findById(ipId) : null;
        if (ip != null && ip.isSourceNat()) {
            throw new InvalidParameterValueException("The source NAT address " + ip.getAddress() + " cannot carry a load balancer on the Aviz Gateway; "
                    + "acquire another public IP for it");
        }
        return true;
    }

    /** The gateway checks backends itself (TCP, every 5 s); CloudStack health check policies are not offered. */
    @Override
    public List<LoadBalancerTO> updateHealthChecks(final Network network, final List<LoadBalancingRule> lbrules) {
        return null;
    }

    @Override
    public boolean handlesOnlyRulesInTransitionState() {
        return false;
    }
}
