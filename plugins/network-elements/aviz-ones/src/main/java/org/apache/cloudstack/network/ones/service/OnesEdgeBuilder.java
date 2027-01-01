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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.FirewallRule;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.PortMapping;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand.Vip;
import org.apache.cloudstack.network.ones.agent.api.ConfigureOnesEdgeCommand;
import org.apache.cloudstack.network.ones.client.AvizGatewayClient;
import org.apache.commons.codec.digest.DigestUtils;

import com.cloud.network.IpAddress;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.dao.FirewallRulesCidrsDao;
import com.cloud.network.dao.FirewallRulesDao;
import com.cloud.network.dao.IPAddressDao;
import com.cloud.network.dao.IPAddressVO;
import com.cloud.network.dao.LBStickinessPolicyDao;
import com.cloud.network.dao.LBStickinessPolicyVO;
import com.cloud.network.dao.LoadBalancerDao;
import com.cloud.network.dao.LoadBalancerVMMapDao;
import com.cloud.network.dao.LoadBalancerVMMapVO;
import com.cloud.network.dao.LoadBalancerVO;
import com.cloud.network.rules.FirewallRule.Purpose;
import com.cloud.network.rules.FirewallRule.State;
import com.cloud.network.rules.FirewallRule.TrafficType;
import com.cloud.network.rules.FirewallRuleVO;
import com.cloud.network.rules.LbStickinessMethod.StickinessMethodType;
import com.cloud.network.rules.LoadBalancerContainer.Scheme;
import com.cloud.network.rules.PortForwardingRuleVO;
import com.cloud.network.rules.dao.PortForwardingRulesDao;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.Nic;

/**
 * What a ONES network's edge on the Aviz Gateway should be, read from CloudStack's own records:
 * the network's source NAT address, its live port forwards and public load-balancer rules, and
 * the ingress firewall rules on their public addresses.
 *
 * Firewall: the gateway filters inbound traffic after translation, so every mapped local
 * address:port gets a deny for any source, and a permit for each source CIDR an ingress rule
 * allows on the public address:port that leads there. The permit's narrower source puts it ahead
 * of the deny; a port open to any source gets just the permit. A mapping no ingress rule covers
 * stays closed, as on any CloudStack network.
 */
public class OnesEdgeBuilder {

    /** Port forwards are mapped port by port on the gateway: more than this in one rule is refused. */
    static final int MAX_PORTS_PER_FORWARD = 256;
    static final String ANY = "0.0.0.0/0";
    /** Gateway rule names: [a-z0-9-], at most 40 characters; tenant (12) + "-fw-" + this many hex digits. */
    static final int RULE_HASH_HEX = 16;

    private final IPAddressDao ipAddressDao;
    private final PortForwardingRulesDao portForwardingRulesDao;
    private final LoadBalancerDao loadBalancerDao;
    private final LoadBalancerVMMapDao lbVmMapDao;
    private final LBStickinessPolicyDao lbStickinessPolicyDao;
    private final FirewallRulesDao firewallRulesDao;
    private final FirewallRulesCidrsDao firewallRulesCidrsDao;
    private final NetworkModel networkModel;

    public OnesEdgeBuilder(final IPAddressDao ipAddressDao, final PortForwardingRulesDao portForwardingRulesDao, final LoadBalancerDao loadBalancerDao,
            final LoadBalancerVMMapDao lbVmMapDao, final LBStickinessPolicyDao lbStickinessPolicyDao, final FirewallRulesDao firewallRulesDao,
            final FirewallRulesCidrsDao firewallRulesCidrsDao, final NetworkModel networkModel) {
        this.ipAddressDao = ipAddressDao;
        this.portForwardingRulesDao = portForwardingRulesDao;
        this.loadBalancerDao = loadBalancerDao;
        this.lbVmMapDao = lbVmMapDao;
        this.lbStickinessPolicyDao = lbStickinessPolicyDao;
        this.firewallRulesDao = firewallRulesDao;
        this.firewallRulesCidrsDao = firewallRulesCidrsDao;
        this.networkModel = networkModel;
    }

    static boolean live(final State state) {
        return state == State.Add || state == State.Active;
    }

    /**
     * The gateway maps tcp and udp; a rule without a protocol (older load-balancer rules, or one
     * created with an empty lbprotocol, which validateLBRule accepts) is tcp.
     */
    static String protocolOf(final String p) {
        if (p == null || p.trim().isEmpty() || "tcp".equalsIgnoreCase(p.trim())) {
            return "tcp";
        }
        if ("udp".equalsIgnoreCase(p.trim())) {
            return "udp";
        }
        throw new CloudRuntimeException("The Aviz Gateway maps tcp and udp only, not " + p);
    }

    /** The address the network's outbound traffic is translated onto; null when it has none. */
    String sourceNatAddress(final long networkId) {
        for (IPAddressVO ip : ipAddressDao.listByAssociatedNetwork(networkId, true)) {
            if (ip.getState() == IpAddress.State.Allocated || ip.getState() == IpAddress.State.Allocating) {
                return ip.getAddress().addr();
            }
        }
        return null;
    }

    private String addressOf(final long ipId) {
        IPAddressVO ip = ipAddressDao.findById(ipId);
        if (ip == null) {
            throw new CloudRuntimeException("public IP " + ipId + " is gone");
        }
        return ip.getAddress().addr();
    }

    List<PortMapping> portMappings(final long networkId, final boolean withPortForwarding) {
        List<PortMapping> out = new ArrayList<>();
        if (!withPortForwarding) {
            return out;
        }
        for (PortForwardingRuleVO r : portForwardingRulesDao.listByNetwork(networkId)) {
            if (!live(r.getState())) {
                continue;
            }
            int ports = r.getSourcePortEnd() - r.getSourcePortStart() + 1;
            if (ports > MAX_PORTS_PER_FORWARD) {
                throw new CloudRuntimeException("Port forward " + r.getUuid() + " covers " + ports + " ports; the Aviz Gateway maps at most "
                        + MAX_PORTS_PER_FORWARD + " per rule");
            }
            String external = addressOf(r.getSourceIpAddressId());
            for (int i = 0; i < ports; i++) {
                out.add(new PortMapping(external, r.getDestinationIpAddress().addr(), protocolOf(r.getProtocol()),
                        r.getSourcePortStart() + i, r.getDestinationPortStart() + i));
            }
        }
        return out;
    }

    private String memberAddress(final LoadBalancerVMMapVO m, final long networkId) {
        if (m.getInstanceIp() != null) {
            return m.getInstanceIp();
        }
        Nic nic = networkModel.getNicInNetwork(m.getInstanceId(), networkId);
        return nic != null ? nic.getIPv4Address() : null;
    }

    List<Vip> vips(final long networkId, final boolean withLb) {
        List<Vip> out = new ArrayList<>();
        if (!withLb) {
            return out;
        }
        for (LoadBalancerVO lb : loadBalancerDao.listByNetworkIdAndScheme(networkId, Scheme.Public)) {
            if (!live(lb.getState())) {
                continue;
            }
            List<String> backends = new ArrayList<>();
            for (LoadBalancerVMMapVO m : lbVmMapDao.listByLoadBalancerId(lb.getId(), false)) {
                String member = memberAddress(m, networkId);
                if (member != null && !backends.contains(member)) {
                    backends.add(member);
                }
            }
            boolean sticky = false;
            for (LBStickinessPolicyVO p : lbStickinessPolicyDao.listByLoadBalancerId(lb.getId(), false)) {
                sticky |= StickinessMethodType.SourceBased.getName().equalsIgnoreCase(p.getMethodName());
            }
            out.add(new Vip(AvizGatewayClient.VIP_PREFIX + lb.getId(), addressOf(lb.getSourceIpAddressId()), lb.getSourcePortStart(),
                    protocolOf(lb.getLbProtocol()), lb.getDefaultPortStart(), backends, sticky));
        }
        return out;
    }

    /** One place a public address:port leads to inside the tenant. */
    private static final class Target {
        final String publicAddress;
        final String protocol;
        final int publicPort;
        final String local;
        final int localPort;
        /** The load-balancer rule behind a VIP target, null for a port forward. */
        final Long lbId;

        Target(final String publicAddress, final String protocol, final int publicPort, final String local, final int localPort, final Long lbId) {
            this.publicAddress = publicAddress;
            this.protocol = protocol;
            this.publicPort = publicPort;
            this.local = local;
            this.localPort = localPort;
            this.lbId = lbId;
        }
    }

    private static boolean covers(final FirewallRuleVO rule, final String ruleAddress, final Target t) {
        if (!ruleAddress.equals(t.publicAddress)) {
            return false;
        }
        String p = rule.getProtocol() == null ? "all" : rule.getProtocol().toLowerCase(Locale.ROOT);
        // the rule core opens with a VIP (openfirewall) is always created as tcp, even for a udp VIP:
        // that rule, and only that one, admits the VIP's own transport
        boolean openedWithTheVip = t.lbId != null && t.lbId.equals(rule.getRelated());
        if (!"all".equals(p) && !p.equals(t.protocol) && !openedWithTheVip) {
            return false;
        }
        if (rule.getSourcePortStart() == null) {
            return true;
        }
        int end = rule.getSourcePortEnd() != null ? rule.getSourcePortEnd() : rule.getSourcePortStart();
        return t.publicPort >= rule.getSourcePortStart() && t.publicPort <= end;
    }

    /** The load-balancer rule a VIP was made from: VIPs are named VIP_PREFIX + its id. */
    private static Long lbIdOf(final Vip v) {
        String name = v.getName();
        if (name == null || !name.startsWith(AvizGatewayClient.VIP_PREFIX)) {
            return null;
        }
        try {
            return Long.valueOf(name.substring(AvizGatewayClient.VIP_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    List<FirewallRule> firewallRules(final long networkId, final String tenant, final List<PortMapping> mappings, final List<Vip> vips) {
        List<Target> targets = new ArrayList<>();
        for (PortMapping m : mappings) {
            targets.add(new Target(m.getExternal(), m.getProtocol(), m.getExternalPort(), m.getLocal(), m.getLocalPort(), null));
        }
        for (Vip v : vips) {
            for (String b : v.getBackends()) {
                targets.add(new Target(v.getAddress(), v.getProtocol(), v.getPort(), b, v.getBackendPort(), lbIdOf(v)));
            }
        }
        List<FirewallRuleVO> ingress = new ArrayList<>();
        Map<Long, String> ruleAddress = new LinkedHashMap<>();
        Map<Long, List<String>> ruleSources = new LinkedHashMap<>();
        for (FirewallRuleVO r : firewallRulesDao.listByNetworkPurposeTrafficType(networkId, Purpose.Firewall, TrafficType.Ingress)) {
            if (!live(r.getState()) || r.getSourceIpAddressId() == null) {
                continue;
            }
            ingress.add(r);
            ruleAddress.put(r.getId(), addressOf(r.getSourceIpAddressId()));
            List<String> cidrs = firewallRulesCidrsDao.getSourceCidrs(r.getId());
            List<String> sources = new ArrayList<>();
            if (cidrs != null) {
                for (String c : cidrs) {
                    sources.add(canonical(c));
                }
            }
            ruleSources.put(r.getId(), sources.isEmpty() ? List.of(ANY) : sources);
        }

        // What each mapped local address:port admits, from every public endpoint that leads there.
        // The gateway filters after translation, where those endpoints are indistinguishable: two
        // that lead to one local port must admit the same sources, or each would admit the other's.
        Map<String, Set<String>> admitted = new LinkedHashMap<>();
        Map<String, String> admittedBy = new LinkedHashMap<>();
        Map<String, Target> local = new LinkedHashMap<>();
        for (Target t : targets) {
            Set<String> sources = new TreeSet<>();
            for (FirewallRuleVO r : ingress) {
                if (covers(r, ruleAddress.get(r.getId()), t)) {
                    sources.addAll(ruleSources.get(r.getId()));
                }
            }
            String key = t.local + ":" + t.localPort + "/" + t.protocol;
            String endpoint = t.publicAddress + ":" + t.publicPort;
            Set<String> other = admitted.putIfAbsent(key, sources);
            if (other != null && !coverage(other).equals(coverage(sources))) {
                throw new CloudRuntimeException(key + " is reached from " + admittedBy.get(key) + " (allowed sources " + describe(other)
                        + ") and from " + endpoint + " (allowed sources " + describe(sources) + "); on the Aviz Gateway the firewall sees "
                        + "only the VM port, so both must allow the same sources");
            }
            admittedBy.putIfAbsent(key, endpoint);
            local.putIfAbsent(key, t);
        }

        // A deny for any source closes the port; a permit per allowed CIDR opens it, ahead of the
        // deny because its source is longer. A port open to any source needs no deny: a permit and
        // a deny for 0.0.0.0/0 would tie, and the gateway would order them by name.
        List<FirewallRule> out = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : admitted.entrySet()) {
            Target t = local.get(e.getKey());
            String dst = t.local + "/32";
            if (!e.getValue().contains(ANY)) {
                out.add(rule(tenant, ANY, dst, t.protocol, t.localPort, false));
            }
            for (String cidr : e.getValue()) {
                out.add(rule(tenant, cidr, dst, t.protocol, t.localPort, true));
            }
        }
        return out;
    }

    /**
     * An IPv4 CIDR as network address and plain prefix length (0.0.0.0/00 is 0.0.0.0/0,
     * 198.51.100.7/24 is 198.51.100.0/24), so any-source and duplicate rules are recognised and
     * the gateway gets one spelling. Anything else (IPv6) is kept as written.
     */
    static String canonical(final String cidr) {
        String c = cidr.trim();
        if (!NetUtils.isValidIp4Cidr(c)) {
            return c;
        }
        String[] parts = c.split("/");
        int bits = Integer.parseInt(parts[1]);
        long size = 1L << (32 - bits);
        return NetUtils.long2Ip(NetUtils.ip2Long(parts[0]) & ~(size - 1) & 0xffffffffL) + "/" + bits;
    }

    /**
     * The addresses a set of source CIDRs admits, as sorted, merged IPv4 ranges, so that
     * 198.51.100.0/24 and 198.51.100.0/25,198.51.100.128/25 compare equal. Anything else (IPv6)
     * is kept as written.
     */
    static List<String> coverage(final Set<String> cidrs) {
        List<long[]> ranges = new ArrayList<>();
        Set<String> other = new TreeSet<>();
        for (String c : cidrs) {
            String cidr = c.trim();
            if (!NetUtils.isValidIp4Cidr(cidr)) {
                other.add(cidr);
                continue;
            }
            String[] parts = cidr.split("/");
            int bits = Integer.parseInt(parts[1]);
            long size = 1L << (32 - bits);
            long start = NetUtils.ip2Long(parts[0]) & ~(size - 1) & 0xffffffffL;
            ranges.add(new long[] {start, start + size - 1});
        }
        ranges.sort((a, b) -> Long.compare(a[0], b[0]));
        List<String> out = new ArrayList<>();
        long[] cur = null;
        for (long[] r : ranges) {
            if (cur != null && r[0] <= cur[1] + 1) {
                cur[1] = Math.max(cur[1], r[1]);
                continue;
            }
            if (cur != null) {
                out.add(cur[0] + "-" + cur[1]);
            }
            cur = r;
        }
        if (cur != null) {
            out.add(cur[0] + "-" + cur[1]);
        }
        out.addAll(other);
        return out;
    }

    private static String describe(final Set<String> sources) {
        return sources.isEmpty() ? "none" : String.join(",", sources);
    }

    /**
     * A gateway rule named after what it does (tenant, then a hash of action, source, destination,
     * protocol and port). An update never turns an existing rule into a different one: new rules are
     * added under new names and old ones deleted once nothing needs them.
     */
    static FirewallRule rule(final String tenant, final String src, final String dst, final String protocol, final int port, final boolean permit) {
        String what = (permit ? "permit" : "deny") + "|" + src + "|" + dst + "|" + protocol + "|" + port;
        String hash = DigestUtils.sha256Hex(what).substring(0, RULE_HASH_HEX);
        return new FirewallRule(tenant + AvizGatewayClient.FIREWALL_INFIX + hash, src, dst, protocol, port, permit);
    }

    /**
     * The gateway's load balancer maps replies back by backend address, port and protocol alone,
     * so one VM address:port can serve one VIP, and nothing else: a port forward or a second VIP
     * to it would have its replies taken for the first VIP's.
     */
    static void checkBackendPorts(final List<PortMapping> mappings, final List<Vip> vips) {
        Map<String, String> owner = new LinkedHashMap<>();
        for (Vip v : vips) {
            for (String b : v.getBackends()) {
                String key = b + ":" + v.getBackendPort() + "/" + v.getProtocol();
                String other = owner.putIfAbsent(key, "load balancer " + v.getAddress() + ":" + v.getPort());
                if (other != null) {
                    throw new CloudRuntimeException(key + " is behind " + other + " and load balancer " + v.getAddress() + ":" + v.getPort()
                            + "; on the Aviz Gateway a VM port serves one load balancer: give the second its own private port");
                }
            }
        }
        for (PortMapping m : mappings) {
            String key = m.getLocal() + ":" + m.getLocalPort() + "/" + m.getProtocol();
            if (owner.containsKey(key)) {
                throw new CloudRuntimeException(key + " is behind " + owner.get(key) + " and port forward " + m.getExternal() + ":"
                        + m.getExternalPort() + "; on the Aviz Gateway a VM port behind a load balancer cannot also be port forwarded");
            }
        }
    }

    /**
     * @param withFirewall whether the network has Firewall by this provider; without it nothing is
     *                     filtered (mapped ports are open), as on any network without a firewall
     */
    public ConfigureOnesEdgeCommand build(final Network network, final String tenant, final boolean withSourceNat,
            final boolean withPortForwarding, final boolean withLb, final boolean withFirewall) {
        long id = network.getId();
        String sourceNat = withSourceNat ? sourceNatAddress(id) : null;
        List<PortMapping> mappings = portMappings(id, withPortForwarding);
        List<Vip> vips = vips(id, withLb);
        if (!mappings.isEmpty() && sourceNat == null) {
            throw new CloudRuntimeException("Port forwards on the Aviz Gateway need the network's source NAT address by the AvizOnes provider, "
                    + "and network " + network.getUuid() + " has none");
        }
        for (Vip v : vips) {
            if (v.getAddress() != null && v.getAddress().equals(sourceNat)) {
                // e.g. after updateNetwork sourcenatip=<the VIP's address>
                throw new CloudRuntimeException("Load-balancer rule " + v.getName() + " is on " + sourceNat + ", the source NAT address of "
                        + "network " + network.getUuid() + "; on the Aviz Gateway a VIP cannot be the source NAT address");
            }
        }
        checkBackendPorts(mappings, vips);
        List<FirewallRule> rules = withFirewall ? firewallRules(id, tenant, mappings, vips) : new ArrayList<>();
        return new ConfigureOnesEdgeCommand(tenant, sourceNat, mappings, vips, rules);
    }
}
