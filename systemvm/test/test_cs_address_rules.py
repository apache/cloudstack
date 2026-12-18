# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
"""Smoking-gun tests for the virtual router's static-NAT / private-gateway
rule generation.

The assertions pin the generated iptables rule stream for exactly the code
paths whose lack of coverage let these bugs through:

- GH #6144 (fixed by PR #6153): a static-NAT rule must RETURN traffic
  destined for private-gateway networks and static routes before DNAT,
  so inter-VPC traffic over private gateways keeps working while static
  NAT is enabled.
- GH #13942 (open, PR #13943): the VPC-wide source-NAT rule must not
  rewrite the source of traffic leaving a secondary public NIC.
- The conNMark mark/restore-mark path (processStaticNatRule MARK +
  save-mark / CsAddress restore-mark) that pins replies back to the
  ingress interface of the connection.

Each fix in this area since 2018 (#2680, #6153, #10064, #13942) shipped
with manual router verification only. These tests run the rule generator
offline: fixtures inject ips/cmdline/staticroutes databags, a fake
executor records shell-outs, and assertions target the emitted
(table, position, rule) triples.
"""

from cs.CsAddress import CsIP
import configure


def rules_for_public(config, dev):
    """Run CsIP.post_configure for one public device; return fw entries."""
    config.fw = []
    address = config.ips.dbag[dev][0]
    ip = CsIP(dev, config)
    ip.iplist = {address["cidr"]: dev}
    ip.setAddress(address)
    ip.post_configure(address)
    return list(config.fw)


def static_nat_rules(config, rule):
    """Run configure.CsForwardingRules.processStaticNatRule; return fw."""
    config.fw = []
    fwd = configure.CsForwardingRules.__new__(configure.CsForwardingRules)
    fwd.dbag = {"id": {"test": "unit"}}
    fwd.fw = config.fw
    fwd.cl = config.cmdline()
    fwd.config = config
    fwd.processStaticNatRule(rule)
    return list(config.fw)


def find_rules(rules, needle):
    return [r for r in rules if needle in r[2]]


STATIC_NAT_RULE = {
    "public_ip": "153.97.181.10",
    "internal_ip": "10.10.10.11",
    "type": "staticnat",
}


class TestStaticNatMarkChain:
    """The mangle PREROUTING chain that pins static-NAT connection replies."""

    def test_static_nat_chain_marks_ingress(self, vpc_config):
        """processStaticNatRule jumps NEW conns from the VM into the mark chain."""
        rules = static_nat_rules(vpc_config, STATIC_NAT_RULE)
        jump = find_rules(rules, "-A PREROUTING -s 10.10.10.11/32 -m state --state NEW "
                                 "-j PREROUTING-eth2-def")
        assert jump, "static-NAT mark chain jump missing for the VM source"

    def test_static_nat_chain_mark_and_save(self, vpc_config):
        """The mark chain MARKs the packet and saves the mark on the connection."""
        rules = static_nat_rules(vpc_config, STATIC_NAT_RULE)
        assert find_rules(rules, "-A PREROUTING-eth2-def -j MARK --set-xmark 0x66/0xffffffff"), (
            "static-NAT mark chain does not MARK with the interface fwmark"
        )
        assert find_rules(rules, "-A PREROUTING-eth2-def -j CONNMARK --save-mark"), (
            "static-NAT mark chain does not save the mark on the connection"
        )

    def test_static_nat_snat_scoped_to_device(self, vpc_config):
        """Static-NAT SNAT rule must carry the device (-o) property."""
        rules = static_nat_rules(vpc_config, STATIC_NAT_RULE)
        assert find_rules(rules, "-A POSTROUTING -o eth2 -s 10.10.10.11/32 "
                                 "-j SNAT --to-source 153.97.181.10"), (
            "static-NAT SNAT not scoped to the public interface of the IP"
        )

    def test_restore_mark_on_established_replies(self, vpc_config):
        """CsAddress guest path must restore the saved mark on established packets,
        routing replies back out the ingress interface (#13942/#14547 family)."""
        rules = rules_for_public(vpc_config, "eth3")
        restored = find_rules(rules, "CONNMARK --restore-mark")
        assert restored, (
            "no CONNMARK --restore-mark on the guest interface: replies to "
            "static-NAT connections are not forced back out the interface the "
            "connection arrived on"
        )


class TestStaticNatPrivateGatewayReturn:
    """GH #6144 / PR #6153: exceptions carved out of the static-NAT chain."""

    def test_private_gateway_networks_return(self, vpc_config_private_gateway):
        """Traffic to private-gateway networks must RETURN out of the static-NAT
        chain before DNAT is applied."""
        rules = static_nat_rules(vpc_config_private_gateway, STATIC_NAT_RULE)
        assert find_rules(rules, "-A PREROUTING-eth2-def -d 10.10.30.0/24 -j RETURN"), (
            "no RETURN for the private gateway network in the static-NAT chain: "
            "inter-VPC traffic is DNATed/marked instead of following the private "
            "gateway route (GH #6144)"
        )

    def test_static_routes_return(self, vpc_config_private_gateway, monkeypatch):
        """Static-route destinations reachable via the private gateway must also
        RETURN before DNAT (the #6153 second loop; rules not reapplied on
        static-route add/remove until #10064)."""
        monkeypatch.setattr(
            configure, "CsStaticRoutes",
            lambda key, config: type("Bag", (), {
                "get_bag": lambda self: {
                    "1": {"network": "10.10.20.0/24", "gateway": "10.10.30.2", "revoke": False},
                },
            })())
        rules = static_nat_rules(vpc_config_private_gateway, STATIC_NAT_RULE)
        assert find_rules(rules, "-A PREROUTING-eth2-def -d 10.10.20.0/24 -j RETURN"), (
            "no RETURN for static-route destinations in the static-NAT chain: "
            "peer-VPC traffic breaks while static NAT is on (GH #6144 via "
            "PR #6153, refinement in #10064)"
        )


class TestSecondaryPublicSnat:
    """GH #13942 (open): VR-originated traffic on secondary public NICs."""

    def test_secondary_public_snat_uses_own_ip(self, vpc_config):
        """The VPC-wide SNAT rule must not rewrite eth2 traffic to the source-NAT IP.

        This test REPRODUCES open GH #13942 against current main: it fails
        until the elif-SNAT rule gains a source scope (e.g. the
        ! --src-type LOCAL approach proposed in PR #13943). Keep it when
        contributing: it is the proof-of-harm for the fix PR, and the
        regression guard afterwards. Example run (main @ 2026-12):
            FAILED test_secondary_public_snat_uses_own_ip - unscoped SNAT
            rewrites eth2 traffic to the VPC source-NAT IP
        """
        rules = rules_for_public(vpc_config, "eth2")
        wrong = find_rules(rules, "-A POSTROUTING -j SNAT -o eth2 --to-source 153.97.180.10")
        assert not wrong, (
            "unscoped SNAT rewrites eth2 traffic to the VPC source-NAT IP "
            "(GH #13942): locally originated traffic leaves with a foreign "
            "source address and reverse-path-filtering gateways drop it"
        )
        # Asserting only the absence above would also pass if the rule were
        # dropped altogether, which would break NAT for forwarded tenant
        # traffic. Pin the replacement: the SNAT must still be emitted, now
        # scoped away from locally generated packets.
        scoped = find_rules(
            rules,
            "-A POSTROUTING -m addrtype ! --src-type LOCAL -j SNAT -o eth2 "
            "--to-source 153.97.180.10")
        assert scoped, (
            "eth2 loses its source-NAT rule entirely: forwarded tenant traffic "
            "on the secondary public interface would no longer be translated. "
            "The rule must be scoped with '-m addrtype ! --src-type LOCAL', "
            "not removed (GH #13942, PR #13943)"
        )

    def test_source_nat_rule_on_snat_interface(self, vpc_config, fake_executor):
        """In the VPC case, the SNAT interface still SNATs to its own IP."""
        rules = rules_for_public(vpc_config, "eth1")
        assert find_rules(rules, "-A POSTROUTING -j SNAT -o eth1 --to-source 153.97.180.10")

    def test_fwmark_policy_rule_installed(self, vpc_config, fake_executor):
        """A fwmark ip-rule for each public NIC table must be installed."""
        rules_for_public(vpc_config, "eth2")
        assert fake_executor.executed("ip rule add fwmark 102 table Table_eth2"), (
            "fwmark policy rule for eth2 missing: marked reply traffic is not "
            "routed through the per-interface routing table"
        )

    def test_primary_public_connmark_set(self, vpc_config):
        """Every public NIC's NEW inbound connections get CONNMARKed (set_mark)."""
        rules = rules_for_public(vpc_config, "eth2")
        assert find_rules(rules, "-A PREROUTING -i eth2 -m state --state NEW "
                                 "-j CONNMARK --set-xmark 0x66/0xffffffff"), (
            "public NIC eth2 raises no CONNMARK on NEW connections: reply "
            "routing for traffic arriving on secondary public interfaces is "
            "undefined"
        )
