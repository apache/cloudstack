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

import javax.inject.Inject;

import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantAnswer;
import org.apache.cloudstack.network.ones.agent.api.CreateOnesTenantCommand;
import org.apache.cloudstack.network.ones.agent.api.DeallocateOnesServersCommand;
import org.apache.cloudstack.network.ones.agent.api.DeleteOnesTenantCommand;
import org.apache.cloudstack.network.ones.dao.OnesProviderDao;
import org.apache.cloudstack.network.ones.dao.OnesProviderVO;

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
import com.cloud.network.PhysicalNetwork.IsolationMethod;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.dao.NetworkDetailVO;
import com.cloud.network.dao.NetworkDetailsDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkVO;
import com.cloud.network.guru.GuestNetworkGuru;
import com.cloud.offering.NetworkOffering;
import com.cloud.offerings.dao.NetworkOfferingServiceMapDao;
import com.cloud.user.Account;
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
 *   cidr        the tenant subnet (ONES vlanSubnetCPU, e.g. 192.1.0.0/16)
 *   gateway     the gateway ONES reports, or one given with createNetwork if it lies in that
 *               subnet. CloudStack makes createNetwork carry gateway/netmask for an isolated
 *               network without SourceNat, before ONES has chosen the subnet: a gateway outside
 *               the subnet ONES assigns is taken as a placeholder, and ONES's gateway is used.
 *   VM addresses  only from the tenant's compute pool (ONES tenantIpPool, e.g. 192.1.64.0/18);
 *               the rest of the subnet is ONES's (leaf SVIs and the like)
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
    /** Pool addresses at the bottom (.1 to .9) left to the operator, in pools big enough to spare them. */
    static final int OPERATOR_RESERVED = 9;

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
        OnesProviderVO device = findProviderOrThrow(physnet.getId());

        NetworkVO network = (NetworkVO) super.design(offering, plan, userSpecified, name, vpcId, owner);
        if (network == null) {
            return null;
        }

        String tenantName = newTenantName();
        CreateOnesTenantCommand cmd = new CreateOnesTenantCommand(device.getFabricName(), tenantName,
                "CloudStack network " + (name != null ? name : ""), -1);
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
        String subnet = t.getSubnet();
        network.setBroadcastDomainType(BroadcastDomainType.Vlan);
        network.setCidr(subnet);
        network.setNetworkCidr(null);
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
     * The first free address in the pool. The pool's bottom {@value #OPERATOR_RESERVED} addresses
     * (.1 to .9) are left to the operator, but only in a pool big enough to spare them (at least
     * twice as many usable addresses, i.e. a /27 or bigger); a smaller pool is used from .1.
     */
    String freeAddress(final Network network, final String pool) throws InsufficientAddressCapacityException {
        Set<String> used = new HashSet<>(_networkModel.getUsedIpsInNetwork(network));
        used.add(network.getGateway());
        String[] range = NetUtils.getIpRangeFromCidr(pool.split("/")[0], Integer.parseInt(pool.split("/")[1]));
        long first = NetUtils.ip2Long(range[0]);
        long last = NetUtils.ip2Long(range[1]);
        long usable = last - first + 1;
        long start = usable >= 2L * OPERATOR_RESERVED ? first + OPERATOR_RESERVED : first;
        for (long ip = start; ip <= last; ip++) {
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
     * Takes every host this network added out of the tenant.
     * @return false when hosts stay recorded (ONES refused, or a DPU VF could not be released)
     */
    private boolean removeHosts(final long networkId, final OnesProviderVO device, final String tenantName) {
        List<String> hosts = allocatedHosts(networkId);
        if (hosts.isEmpty()) {
            return true;
        }
        DeallocateOnesServersCommand cmd = new DeallocateOnesServersCommand(device.getFabricName(), tenantName, hosts);
        cmd.setWait(ONES_TIMEOUT_S);
        Answer a = agentMgr.easySend(device.getHostId(), cmd);
        if (a == null || !a.getResult()) {
            logger.warn("Could not remove hosts {} from ONES tenant {}: {}", hosts, tenantName, a != null ? a.getDetails() : "no answer");
            return false;
        }
        networkDetailsDao.removeDetail(networkId, OnesElement.DETAIL_ALLOCATED_HOSTS);
        return true;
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
