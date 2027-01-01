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
package org.apache.cloudstack.network.ones.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import javax.inject.Inject;

import org.apache.cloudstack.api.command.user.network.UpdateNetworkCmd;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantAnswer;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantCommand;
import org.apache.cloudstack.network.ones.agent.api.DeallocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.DeleteOnesTenantCommand;
import org.apache.cloudstack.network.ones.dao.OnesProviderDao;
import org.apache.cloudstack.network.ones.dao.OnesProviderVO;
import org.apache.commons.lang3.StringUtils;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.dc.DataCenter.NetworkType;
import com.cloud.deploy.DeployDestination;
import com.cloud.deploy.DeploymentPlan;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InsufficientVirtualNetworkCapacityException;
import com.cloud.exception.InvalidParameterValueException;
import com.cloud.host.dao.HostDao;
import com.cloud.network.Network.GuestType;
import com.cloud.network.Network.State;
import com.cloud.network.Network;
import com.cloud.network.NetworkProfile;
import com.cloud.network.Networks.BroadcastDomainType;
import com.cloud.network.Networks.Mode;
import com.cloud.network.PhysicalNetwork.IsolationMethod;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVO;
import com.cloud.network.dao.NetworkDetailVO;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.network.guru.GuestNetworkGuru;
import com.cloud.network.rules.FirewallRule;
import com.cloud.offering.NetworkOffering;
import com.cloud.offerings.NetworkOfferingServiceMapVO;
import com.cloud.offerings.dao.NetworkOfferingServiceMapDao;
import com.cloud.user.Account;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.Nic.ReservationStrategy;
import com.cloud.vm.NicProfile;
import com.cloud.vm.ReservationContext;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;

/**
 * One CloudStack isolated guest network = one ONES tenant.
 *
 * ONES, not CloudStack, chooses everything about a tenant (VLAN, VNIs, subnet, compute IP pool),
 * so the tenant is created when the network is created (design), and the network takes ONES's
 * values from the start:
 *
 *   broadcast   vlan://&lt;tenant vlanId&gt;: the VLAN ONES trunks to the hypervisors' leaf ports.
 *               The hypervisor's guest bridge tags it like any CloudStack VLAN network; the leaf
 *               maps it into the tenant's VRF/VNIs.
 *   networkCidr the tenant subnet (ONES vlanSubnetCPU, e.g. 192.1.0.0/16): NIC netmasks
 *   cidr        the tenant's compute pool (ONES tenantIpPool, e.g. 192.1.64.0/18), the part of
 *               the subnet VM addresses come from; the rest is ONES's (leaf SVIs and the like).
 *               This is CloudStack's reserved-IP-range layout, so every address CloudStack
 *               allocates (NICs, secondary IPs, updateVmNicIp) stays inside the pool
 *   gateway     the gateway ONES reports, or one given with createNetwork if it lies in the
 *               subnet. CloudStack makes createNetwork carry gateway/netmask for an isolated
 *               network without SourceNat, before ONES has chosen the subnet: a gateway outside
 *               the subnet ONES assigns is taken as a placeholder, and ONES's gateway is used.
 *
 * The network's lifecycle maps onto the tenant like this:
 *   design     create the tenant (async; waits for ONES)
 *   setup      record tenant name, VLAN, pool in network_details
 *   implement  put the network on the tenant's VLAN
 *   allocate   pick NIC addresses from the tenant pool
 *   (element prepare adds a VM's host to the tenant, shared)
 *   shutdown   take the hosts out of the tenant (the network has no running VMs)
 *   trash      delete the tenant
 */
public class OnesGuestNetworkGuru extends GuestNetworkGuru {

    public static final String DETAIL_VLAN = "onesvlan";
    public static final String DETAIL_POOL = "onesippool";
    public static final String DETAIL_L3VNI = "onesl3vni";

    /** ONES: ^[A-Za-z][A-Za-z0-9_-]{0,11}$ */
    private static final int TENANT_NAME_HEX = 10;
    private static final int ONES_TIMEOUT_S = 900;
    private static final int LOCK_WAIT_S = 600;

    /** A tenant made in design(), waiting for setup() to know the network's id. */
    static final class PendingTenant {
        final String name;
        final CreateOnesTenantAnswer answer;

        PendingTenant(final String name, final CreateOnesTenantAnswer answer) {
            this.name = name;
            this.answer = answer;
        }
    }

    /**
     * Keyed by the very Network object design() returns: NetworkOrchestrator.setupNetwork() hands
     * that same object to setup(). Nothing else identifies the network yet (it has no id, and two
     * fabrics can give two new networks the same CIDR).
     */
    private static final Map<Network, PendingTenant> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());

    @Inject
    protected LoadBalancerDao loadBalancerDao;
    @Inject
    protected IPAddressDao ipAddressDao;
    @Inject
    protected OnesProviderDao onesProviderDao;
    @Inject
    protected HostDao hostDao;
    @Inject
    protected AgentManager agentMgr;
    @Inject
    protected NetworkDetailsDao networkDetailsDao;
    @Inject
    protected NetworkOfferingServiceMapDao ntwkOfferingSrvcDao;

    public OnesGuestNetworkGuru() {
        super();
        // Its own isolation-method tag: CloudStack picks a guru by the physical network's
        // isolation method, so a ONES physical network (isolationmethods=ONES) is never claimed
        // by the stock VLAN gurus, and ordinary VLAN physical networks are never claimed by this.
        _isolationMethods = new IsolationMethod[]{new IsolationMethod("ONES", OnesElement.AVIZ_ONES.getName())};
    }

    @Override
    protected boolean canHandle(final NetworkOffering offering, final NetworkType networkType, final PhysicalNetwork physicalNetwork) {
        return networkType == NetworkType.Advanced
                && isMyTrafficType(offering.getTrafficType())
                && offering.getGuestType() == GuestType.Isolated
                && isMyIsolationMethod(physicalNetwork)
                && ntwkOfferingSrvcDao.canProviderSupportServiceInNetworkOffering(offering.getId(), Network.Service.Connectivity,
                        OnesElement.AVIZ_ONES);
    }

    /**
     * Whether the provider still exists, read under the lock deleteOnesProvider holds: a deletion that
     * began meanwhile has finished by then, and one that begins later sees this network (CloudStack
     * stores it as soon as design() returns).
     */
    private boolean providerStillThere(final OnesProviderVO device) {
        boolean[] there = {false};
        if (!underLock(OnesElement.providerLock(device.getPhysicalNetworkId()), () -> {
            there[0] = onesProviderDao.findById(device.getId()) != null;
            return true;
        })) {
            throw new CloudRuntimeException("Could not lock the Aviz ONES provider of physical network " + device.getPhysicalNetworkId());
        }
        return there[0];
    }

    /** Runs work under a cluster-wide lock; false when the lock could not be had. */
    protected boolean underLock(final String name, final BooleanSupplier work) {
        GlobalLock lock = GlobalLock.getInternLock(name);
        try {
            if (!lock.lock(LOCK_WAIT_S)) {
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

    private OnesProviderVO findProviderOrThrow(final long physicalNetworkId) {
        List<OnesProviderVO> devices = onesProviderDao.listByPhysicalNetwork(physicalNetworkId);
        if (devices.isEmpty()) {
            throw new CloudRuntimeException("No Aviz ONES provider is configured on physical network " + physicalNetworkId);
        }
        return devices.get(0);
    }

    private String detail(final long networkId, final String key) {
        NetworkDetailVO d = networkDetailsDao.findDetail(networkId, key);
        return d != null ? d.getValue() : null;
    }

    /**
     * With specifyipranges core allocates NIC addresses from IP ranges configured on the network,
     * which the plugin never creates: the network takes its addresses from the ONES pool.
     */
    static void refuseSpecifiedIpRanges(final NetworkOffering offering) {
        if (offering.isSpecifyIpRanges()) {
            throw new InvalidParameterValueException("Network offering " + offering.getName() + " has specifyipranges=true, but an Aviz ONES "
                    + "network takes its addresses from the ONES compute pool: use an offering without specifyipranges");
        }
    }

    /** ONES takes a tenant description of at most 60 characters; a network name may be 255. */
    static String description(final String name) {
        return StringUtils.abbreviate("CloudStack network " + (name != null ? name : ""), 60);
    }

    /**
     * CloudStack's default egress policy "deny" would be a System egress rule on the Firewall
     * provider; the Aviz Gateway filters ingress only, so it would not be enforced: refused.
     */
    void refuseEgressDeny(final NetworkOffering offering) {
        if (offering.isEgressDefaultPolicy()) {
            return;
        }
        for (NetworkOfferingServiceMapVO m : ntwkOfferingSrvcDao.listByNetworkOfferingId(offering.getId())) {
            if (!Network.Service.Firewall.getName().equals(m.getService()) || !OnesElement.AVIZ_ONES.getName().equals(m.getProvider())) {
                continue;
            }
            throw new InvalidParameterValueException("Network offering " + offering.getName() + " denies egress by default, but the Aviz "
                    + "Gateway filters ingress only and could not enforce it: use an offering whose egress default policy is allow");
        }
    }

    /** The services another provider may give a network whose connectivity is an ONES tenant. */
    static final Set<String> ROUTER_SERVICES = Set.of(Network.Service.Dhcp.getName(), Network.Service.Dns.getName(),
            Network.Service.UserData.getName());

    /**
     * The tenant's gateway is the fabric's, and its edge (translation, mappings, VIPs, ingress
     * filtering) is on the Aviz Gateway. A virtual router giving any of that would take the fabric's
     * gateway address or filter traffic that never passes it, so every service of the offering
     * besides Dhcp, Dns and UserData must be by AvizOnes.
     */
    void refuseMixedProviders(final NetworkOffering offering) {
        for (NetworkOfferingServiceMapVO m : ntwkOfferingSrvcDao.listByNetworkOfferingId(offering.getId())) {
            if (!OnesElement.AVIZ_ONES.getName().equals(m.getProvider()) && !ROUTER_SERVICES.contains(m.getService())) {
                throw new InvalidParameterValueException("Network offering " + offering.getName() + " has " + m.getService() + " by "
                        + m.getProvider() + ", but its Connectivity is by " + OnesElement.AVIZ_ONES.getName() + ": only Dhcp, Dns and "
                        + "UserData may come from another provider, every other service must be by " + OnesElement.AVIZ_ONES.getName());
            }
        }
    }

    /**
     * The network before ONES has addressed it: what GuestNetworkGuru.design() builds, without its
     * fallback to the zone's guest CIDR (which an Advanced zone need not have, and which would be
     * replaced by ONES's subnet anyway).
     */
    static NetworkVO initialNetwork(final NetworkOffering offering, final DeploymentPlan plan, final Network userSpecified) {
        NetworkVO network = new NetworkVO(offering.getTrafficType(), Mode.Dhcp, BroadcastDomainType.Vlan, offering.getId(), State.Allocated,
                plan.getDataCenterId(), plan.getPhysicalNetworkId(), offering.isRedundantRouter());
        if (userSpecified == null) {
            return network;
        }
        if ((userSpecified.getCidr() == null) != (userSpecified.getGateway() == null)) {
            throw new InvalidParameterValueException("cidr and gateway must be specified together.");
        }
        network.setPublicMtu(userSpecified.getPublicMtu());
        network.setPrivateMtu(userSpecified.getPrivateMtu());
        if (StringUtils.isNotBlank(userSpecified.getDns1())) {
            network.setDns1(userSpecified.getDns1());
        }
        if (StringUtils.isNotBlank(userSpecified.getDns2())) {
            network.setDns2(userSpecified.getDns2());
        }
        if (StringUtils.isNotBlank(userSpecified.getIp6Dns1())) {
            network.setIp6Dns1(userSpecified.getIp6Dns1());
        }
        if (StringUtils.isNotBlank(userSpecified.getIp6Dns2())) {
            network.setIp6Dns2(userSpecified.getIp6Dns2());
        }
        return network;
    }

    /**
     * An ONES network keeps an offering it can run on, and its addressing as ONES gave it: the
     * network's CIDR is the tenant's compute pool and the rest of the subnet is the fabric's, so an
     * IP reservation could only hand out fabric addresses or leave the plugin's allocator behind.
     */
    @Override
    public void validateNetworkUpdate(final Network network, final NetworkOffering newOffering, final UpdateNetworkCmd cmd) {
        String guestVmCidr = cmd.getGuestVmCidr();
        if (Boolean.TRUE.equals(cmd.getChangeCidr())) {
            // core would replace the pool with the whole subnet before reimplementing the network
            throw new InvalidParameterValueException("Network " + network.getName() + " keeps the addressing Aviz ONES gave it (compute pool "
                    + network.getCidr() + " in subnet " + network.getNetworkCidr() + "): changecidr is not supported");
        }
        if (guestVmCidr != null && !guestVmCidr.trim().equals(network.getCidr())) {
            throw new InvalidParameterValueException("Network " + network.getName() + " takes its addresses from the Aviz ONES compute pool "
                    + network.getCidr() + " and its netmask from the tenant subnet " + network.getNetworkCidr()
                    + ": guestvmcidr cannot be changed");
        }
        if (newOffering != null) {
            if (!ntwkOfferingSrvcDao.canProviderSupportServiceInNetworkOffering(newOffering.getId(), Network.Service.Connectivity,
                    OnesElement.AVIZ_ONES)) {
                throw new InvalidParameterValueException("Network " + network.getName() + " is an Aviz ONES tenant: network offering "
                        + newOffering.getName() + " must have Connectivity by " + OnesElement.AVIZ_ONES.getName());
            }
            if (newOffering.isSpecifyVlan()) {
                throw new InvalidParameterValueException("Network offering " + newOffering.getName() + " has specifyvlan=true, but Aviz ONES "
                        + "chooses the tenant VLAN");
            }
            refuseSpecifiedIpRanges(newOffering);
            refuseMixedProviders(newOffering);
            refuseEgressDeny(newOffering);
        }
        refuseSourceNatOnAVip(network, cmd.getSourceNatIP());
    }

    /** The gateway cannot translate outbound traffic onto an address that is also a VIP. */
    void refuseSourceNatOnAVip(final Network network, final String sourceNatIp) {
        if (sourceNatIp == null) {
            return;
        }
        IPAddressVO ip = ipAddressDao.findByIp(sourceNatIp.trim());
        if (ip == null || ip.getAssociatedWithNetworkId() == null || ip.getAssociatedWithNetworkId() != network.getId() || ip.isSourceNat()) {
            return;         // core leaves the source NAT address as it is
        }
        for (LoadBalancerVO lb : loadBalancerDao.listByIpAddress(ip.getId())) {
            if (lb.getState() != FirewallRule.State.Revoke) {
                throw new InvalidParameterValueException("Public IP " + sourceNatIp + " carries load-balancer rule " + lb.getName()
                        + ", and on the Aviz Gateway a VIP cannot be the source NAT address: remove the rule first or pick another address");
            }
        }
    }

    static String newTenantName() {
        return "cs" + UUID.randomUUID().toString().replace("-", "").substring(0, TENANT_NAME_HEX);
    }

    @Override
    public Network design(final NetworkOffering offering, final DeploymentPlan plan, final Network userSpecified, final String name,
            final Long vpcId, final Account owner) {
        PhysicalNetworkVO physnet = _physicalNetworkDao.findById(plan.getPhysicalNetworkId());
        if (physnet == null || !canHandle(offering, _dcDao.findById(plan.getDataCenterId()).getNetworkType(), physnet)) {
            logger.debug("Aviz ONES guru is not designing network {}", name);
            return null;
        }
        if (offering.isSpecifyVlan()) {
            // ONES chooses the tenant VLAN; with specifyvlan core would keep the caller's VLAN and
            // skip implement(), so instances would sit on a VLAN the fabric does not carry
            throw new InvalidParameterValueException("Network offering " + offering.getName() + " has specifyvlan=true, but Aviz ONES chooses "
                    + "the tenant VLAN: use an offering without specifyvlan for physical network " + physnet.getName());
        }
        refuseSpecifiedIpRanges(offering);
        refuseMixedProviders(offering);
        refuseEgressDeny(offering);
        OnesProviderVO device = findProviderOrThrow(physnet.getId());

        NetworkVO network = initialNetwork(offering, plan, userSpecified);

        String tenantName = newTenantName();
        CreateOnesTenantCommand cmd = new CreateOnesTenantCommand(device.getFabricName(), tenantName,
                description(name), -1);
        cmd.setWait(ONES_TIMEOUT_S);
        Answer raw = agentMgr.easySend(device.getHostId(), cmd);
        if (!(raw instanceof CreateOnesTenantAnswer) || !raw.getResult()) {
            throw new CloudRuntimeException("Aviz ONES could not create tenant " + tenantName + " for network " + name + ": "
                    + (raw != null ? raw.getDetails() : "no answer from the Aviz ONES resource"));
        }
        CreateOnesTenantAnswer t = (CreateOnesTenantAnswer) raw;
        String gateway;
        try {
            gateway = chooseGateway(tenantName, t, userSpecified != null ? userSpecified.getGateway() : null);
        } catch (RuntimeException e) {
            deleteTenant(device, tenantName);     // never leave an orphan tenant in ONES
            throw e;
        }
        boolean there;
        try {
            there = providerStillThere(device);
        } catch (RuntimeException e) {
            deleteTenant(device, tenantName);     // no network will record it
            throw e;
        }
        if (!there) {
            // deleted while ONES made the tenant: its controller host may be gone too, so this may not reach ONES
            deleteTenant(device, tenantName);
            throw new CloudRuntimeException("The Aviz ONES provider of physical network " + physnet.getName() + " was deleted while network "
                    + name + " was being created; if ONES tenant " + tenantName + " is still there, delete it in ONES");
        }
        String subnet = t.getSubnet();
        String pool = t.getIpPool();
        network.setBroadcastDomainType(BroadcastDomainType.Vlan);
        network.setCidr(pool);
        network.setNetworkCidr(subnet);
        network.setGateway(gateway);
        PENDING.put(network, new PendingTenant(tenantName, t));
        logger.info("ONES tenant {} for network {}: vlan {}, subnet {}, pool {}, gateway {}, l3vni {}", tenantName, name,
                t.getVlanId(), subnet, t.getIpPool(), gateway, t.getL3Vni());
        return network;
    }

    /**
     * The network's gateway: one given with createNetwork if it lies in the subnet ONES assigned,
     * else the gateway ONES reports for the tenant. A requested gateway outside that subnet is the
     * placeholder createNetwork needs for an isolated network without SourceNat.
     */
    private String chooseGateway(final String tenantName, final CreateOnesTenantAnswer t, final String requested) {
        if (t.getVlanId() == null || t.getSubnet() == null || t.getIpPool() == null) {
            throw new CloudRuntimeException("Aviz ONES tenant " + tenantName + " has no VLAN, subnet or compute IP pool: " + t.getDetails());
        }
        String subnet = t.getSubnet();
        if (!NetUtils.isNetworkAWithinNetworkB(t.getIpPool(), subnet)) {
            throw new CloudRuntimeException("The compute IP pool " + t.getIpPool() + " of Aviz ONES tenant " + tenantName + " is not inside its subnet " + subnet);
        }
        if (requested != null && NetUtils.isIpWithInCidrRange(requested, subnet)) {
            return requested;
        }
        if (requested != null) {
            logger.info("Gateway {} is outside the subnet {} ONES assigned to tenant {}: taken as a placeholder, using ONES's gateway {}",
                    requested, subnet, tenantName, t.getGateway());
        }
        String gateway = t.getGateway();
        if (gateway == null || !NetUtils.isIpWithInCidrRange(gateway, subnet)) {
            throw new CloudRuntimeException("No usable gateway for ONES tenant " + tenantName + " (subnet " + subnet
                    + ", ONES gateway " + gateway + "); pass gateway= inside the subnet to createNetwork");
        }
        return gateway;
    }

    private void deleteTenant(final OnesProviderVO device, final String tenantName) {
        DeleteOnesTenantCommand cmd = new DeleteOnesTenantCommand(device.getFabricName(), tenantName);
        cmd.setWait(ONES_TIMEOUT_S);
        Answer a = agentMgr.easySend(device.getHostId(), cmd);
        if (a == null || !a.getResult()) {
            logger.error("Could not delete ONES tenant {}: {}", tenantName, a != null ? a.getDetails() : "no answer");
        }
    }

    @Override
    public void setup(final Network network, final long networkId) {
        super.setup(network, networkId);
        PendingTenant pending = PENDING.remove(network);
        if (pending == null) {
            return;
        }
        String tenantName = pending.name;
        CreateOnesTenantAnswer t = pending.answer;
        networkDetailsDao.addDetail(networkId, OnesElement.DETAIL_TENANT_NAME, tenantName, false);
        networkDetailsDao.addDetail(networkId, DETAIL_VLAN, String.valueOf(t.getVlanId()), false);
        networkDetailsDao.addDetail(networkId, DETAIL_POOL, t.getIpPool(), false);
        if (t.getL3Vni() != null) {
            networkDetailsDao.addDetail(networkId, DETAIL_L3VNI, String.valueOf(t.getL3Vni()), false);
        }
    }

    @Override
    public Network implement(final Network network, final NetworkOffering offering, final DeployDestination dest, final ReservationContext context)
            throws InsufficientVirtualNetworkCapacityException {
        assert network.getState() == State.Implementing : "Why are we implementing " + network;
        String vlan = detail(network.getId(), DETAIL_VLAN);
        if (vlan == null) {
            throw new CloudRuntimeException("No ONES VLAN is on record for network " + network.getUuid());
        }
        NetworkVO implemented = new NetworkVO(network.getTrafficType(), network.getMode(), BroadcastDomainType.Vlan, network.getNetworkOfferingId(),
                State.Allocated, network.getDataCenterId(), network.getPhysicalNetworkId(), offering.isRedundantRouter());
        implemented.setCidr(network.getCidr());
        implemented.setNetworkCidr(network.getNetworkCidr());
        implemented.setGateway(network.getGateway());
        implemented.setBroadcastUri(BroadcastDomainType.Vlan.toUri(vlan));
        return implemented;
    }

    /**
     * NIC addresses come from the tenant's compute pool, never from the rest of the subnet (ONES
     * keeps that for the fabric). An instance may ask for a pool address; the virtual router's
     * address is left to the superclass (the gateway, or the one it held before).
     */
    @Override
    public NicProfile allocate(final Network network, final NicProfile nic, final VirtualMachineProfile vm)
            throws InsufficientVirtualNetworkCapacityException, InsufficientAddressCapacityException {
        return super.allocate(network, inPool(network, nic, vm), vm);
    }

    /** The NIC to allocate, with a pool address requested for it unless it asks for one itself. */
    NicProfile inPool(final Network network, final NicProfile requested, final VirtualMachineProfile vm) throws InsufficientAddressCapacityException {
        String pool = detail(network.getId(), DETAIL_POOL);
        if (pool == null) {
            throw new CloudRuntimeException("No ONES compute IP pool is on record for network " + network.getUuid());
        }
        NicProfile nic = requested != null ? requested : new NicProfile(ReservationStrategy.Start, null, null, null, null);
        if (nic.getIPv4Address() == null) {
            String ip = nic.getRequestedIPv4();
            if (ip == null) {
                nic.setRequestedIPv4(freeAddress(network, pool));
            } else if (vm.getType() != VirtualMachine.Type.DomainRouter && !NetUtils.isIpWithInCidrRange(ip, pool)) {
                throw new InvalidParameterValueException("Address " + ip + " is outside the ONES compute IP pool " + pool + " of network "
                        + network.getName() + "; instances take addresses from that pool only");
            }
        }
        return nic;
    }

    /**
     * The first free address in the pool. Every pool address is CloudStack's (the network's CIDR is
     * the pool), so this agrees with CloudStack's own allocator, which serves secondary IPs.
     */
    String freeAddress(final Network network, final String pool) throws InsufficientAddressCapacityException {
        Set<String> used = new HashSet<>(_networkModel.getUsedIpsInNetwork(network));
        used.add(network.getGateway());
        String[] range = NetUtils.getIpRangeFromCidr(pool.split("/")[0], Integer.parseInt(pool.split("/")[1]));
        long first = NetUtils.ip2Long(range[0]);
        long last = NetUtils.ip2Long(range[1]);
        for (long ip = first; ip <= last; ip++) {
            String a = NetUtils.long2Ip(ip);
            if (!used.contains(a)) {
                return a;
            }
        }
        throw new InsufficientAddressCapacityException("ONES tenant pool " + pool + " is full", Network.class, network.getId());
    }

    private List<String> allocatedHosts(final long networkId) {
        String v = detail(networkId, OnesElement.DETAIL_ALLOCATED_HOSTS);
        return v == null || v.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(v.split(",")));
    }

    /**
     * Takes every host this network added out of the tenant, under the lock prepare() adds and
     * records hosts under: a host recorded meanwhile is either in the list read here, or recorded
     * after the list is cleared.
     * @return false when hosts stay recorded (ONES refused, a DPU VF could not be released, or the
     *         host list could not be locked)
     */
    private boolean removeHosts(final long networkId, final OnesProviderVO device, final String tenantName) {
        boolean[] removed = {false};
        boolean locked = underLock(OnesElement.hostsLock(networkId), () -> {
            List<String> hosts = allocatedHosts(networkId);
            if (hosts.isEmpty()) {
                removed[0] = true;
                return true;
            }
            DeallocateOnesServersCommand cmd = new DeallocateOnesServersCommand(device.getFabricName(), tenantName, hosts);
            cmd.setWait(ONES_TIMEOUT_S);
            Answer a = agentMgr.easySend(device.getHostId(), cmd);
            if (a == null || !a.getResult()) {
                logger.warn("Could not remove hosts {} from ONES tenant {}: {}", hosts, tenantName, a != null ? a.getDetails() : "no answer");
                return true;
            }
            networkDetailsDao.removeDetail(networkId, OnesElement.DETAIL_ALLOCATED_HOSTS);
            removed[0] = true;
            return true;
        });
        if (!locked) {
            logger.warn("Could not lock the host list of network {}: its hosts stay in ONES tenant {} for now", networkId, tenantName);
        }
        return removed[0];
    }

    @Override
    public void shutdown(final NetworkProfile profile, final NetworkOffering offering) {
        String tenantName = detail(profile.getId(), OnesElement.DETAIL_TENANT_NAME);
        if (tenantName != null) {
            OnesProviderVO device = findProviderOrThrow(profile.getPhysicalNetworkId());
            removeHosts(profile.getId(), device, tenantName);
        }
        super.shutdown(profile, offering);
    }

    @Override
    public boolean trash(final Network network, final NetworkOffering offering) {
        String tenantName = detail(network.getId(), OnesElement.DETAIL_TENANT_NAME);
        if (tenantName != null) {
            OnesProviderVO device = findProviderOrThrow(network.getPhysicalNetworkId());
            if (!removeHosts(network.getId(), device, tenantName)) {
                // deleting the tenant now would drop the record of what still needs releasing
                logger.error("ONES tenant {} is kept until its hosts are out of it; the network is cleaned up again later", tenantName);
                return false;
            }
            DeleteOnesTenantCommand cmd = new DeleteOnesTenantCommand(device.getFabricName(), tenantName);
            cmd.setWait(ONES_TIMEOUT_S);
            Answer a = agentMgr.easySend(device.getHostId(), cmd);
            if (a == null || !a.getResult()) {
                logger.error("Could not delete ONES tenant {}: {}", tenantName, a != null ? a.getDetails() : "no answer");
                return false;
            }
            networkDetailsDao.removeDetails(network.getId());
        }
        return super.trash(network, offering);
    }
}
