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

import unittest
from collections import OrderedDict
import mock
from cs import CsNetfilter
from cs.CsNetfilter import CsNetfilters, base_rules, boot_ruleset, ipv4_tables


class FakeConfig:

    def __init__(self, fw=None, routed=False):
        self.fw = fw or []
        self.routed = routed
        self.sets = OrderedDict()

    def get_fw(self):
        return self.fw

    def get_nft_sets(self):
        return self.sets

    def get_nft_ipv4_fw(self):
        return []

    def get_nft_ipv4_acl(self):
        return []

    def get_ipv6_acl(self):
        return []

    def get_ipv6_fw(self):
        return []

    def is_routed(self):
        return self.routed


def rules(tables, table, chain):
    return tables[table].chains[chain].rules


class TestCsNetfilter(unittest.TestCase):

    def test_positions(self):
        tables = ipv4_tables([], [
            ["", "", "INPUT", "tcp dport 1 accept"],
            ["", "front", "INPUT", "tcp dport 2 accept"],
            ["", 2, "INPUT", "tcp dport 3 accept"],
            ["", "", "INPUT", "tcp dport 4 accept"],
            ["", "delete", "INPUT", "tcp dport 4 accept"],
            ["", "top", "INPUT", "tcp dport 1 accept"],
        ], {})
        self.assertEqual(rules(tables, "filter", "INPUT"),
                         ["tcp dport 1 accept", "tcp dport 2 accept", "tcp dport 3 accept"])

    def test_acl_rules_go_ahead_of_the_last_rule(self):
        tables = ipv4_tables([], [
            ["", "", "ACL_INBOUND_eth3", "drop"],
            ["", 3, "ACL_INBOUND_eth3", "ip saddr 10.0.0.1 accept"],
            ["", 4, "ACL_INBOUND_eth3", "ip saddr 10.0.0.2 accept"],
        ], {})
        self.assertEqual(rules(tables, "filter", "ACL_INBOUND_eth3"),
                         ["ip saddr 10.0.0.1 accept", "ip saddr 10.0.0.2 accept", "drop"])

    def test_base_rules_keep_their_place(self):
        base = [["filter", "", "INPUT", 'iifname "lo" accept']]
        tables = ipv4_tables(base, [
            ["", "front", "INPUT", "tcp dport 1 accept"],
            ["filter", "", "INPUT", 'iifname "lo" accept'],
            ["filter", "front", "INPUT", 'iifname "lo" accept'],
        ], {})
        self.assertEqual(rules(tables, "filter", "INPUT"), ["tcp dport 1 accept", 'iifname "lo" accept'])

    def test_policies_and_chains(self):
        tables = ipv4_tables([], [
            ["filter", "policy", "FORWARD", "accept"],
            ["mangle", "", "VPN_1.2.3.4", None],
            ["nat", "", "PREROUTING", "jump PF_X"],
        ], {})
        self.assertEqual(tables["filter"].chains["INPUT"].policy, "drop")
        self.assertEqual(tables["filter"].chains["FORWARD"].policy, "accept")
        self.assertIn("VPN_1.2.3.4", tables["mangle"].chains)
        self.assertIn("PF_X", tables["nat"].chains)

    @mock.patch.object(CsNetfilter, "CsCmdLine")
    def test_ruleset(self, cmdline):
        cmdline.return_value.get_type.return_value = "router"
        config = FakeConfig([
            ["", "front", "INPUT", "jump NETWORK_STATS"],
            ["", "front", "FORWARD", "jump NETWORK_STATS"],
            ["", "", "NETWORK_STATS", 'iifname "eth0" oifname "eth2"'],
            ["", "", "NETWORK_STATS", 'iifname "eth2" oifname "eth0"'],
            ["", "", "FW_EGRESS_RULES", "ip saddr @sourceCidrIpset-1 tcp dport 80 accept"],
            ["nat", "", "PREROUTING", 'iifname "eth2" ip daddr 10.0.0.2 tcp dport 2222 dnat to 10.1.1.10:22'],
            ["raw", "", "PREROUTING", 'ip daddr 10.0.0.2 tcp dport 21 ct helper set "ftp"'],
        ])
        config.sets["sourceCidrIpset-1"] = ["10.1.1.0/24"]
        lines = CsNetfilters(config).build().split("\n")

        # the tables of older scripts go in the same transaction
        self.assertIn("delete table ip filter", lines)
        self.assertIn("delete table ip6 nat", lines)
        self.assertIn("delete table ip vr_filter", lines)
        self.assertIn("flush table ip vr_stats", lines)
        self.assertNotIn("delete table ip vr_stats", lines)

        # the statistics chains become named counters, counted on every hook that jumped to them
        self.assertFalse([line for line in lines if "jump NETWORK_STATS" in line or "chain NETWORK_STATS" in line])
        self.assertIn('\t\tiifname "eth0" oifname "eth2" counter name "NETWORK_STATS__1"', lines)
        self.assertEqual(lines.count('\t\tiifname "eth2" oifname "eth0" counter name "NETWORK_STATS__2"'), 2)
        self.assertIn("\tcounter NETWORK_STATS__2 {}", lines)

        self.assertIn("\tset sourceCidrIpset-1 { type ipv4_addr; flags interval; auto-merge; elements = { 10.1.1.0/24 } }", lines)
        self.assertIn('\tct helper ftp { type "ftp" protocol tcp; }', lines)
        self.assertIn("\t\ttype filter hook prerouting priority -160;", lines)

    @mock.patch.object(CsNetfilter, "CsCmdLine")
    def test_routed_ruleset_keeps_only_raw(self, cmdline):
        cmdline.return_value.get_type.return_value = "router"
        config = FakeConfig([["raw", "", "PREROUTING", 'ip daddr 10.0.0.2 tcp dport 21 ct helper set "ftp"']], routed=True)
        ruleset = CsNetfilters(config).build()
        self.assertIn("table ip vr_raw {\n", ruleset)
        self.assertNotIn("table ip vr_filter {\n", ruleset)

    def test_boot_ruleset(self):
        ruleset = boot_ruleset("dhcpsrvr", "eth0")
        self.assertIn('\t\tiifname "eth0" tcp dport 3922 ct state new,established accept', ruleset.split("\n"))
        self.assertNotIn("tcp dport 80", ruleset)
        self.assertNotIn("ip4_firewall", ruleset)
        self.assertIn("delete table ip filter", ruleset)

    def test_base_rules_per_type(self):
        self.assertIn(["filter", "", "INPUT", 'iifname "eth0" tcp dport 3922 ct state new,established accept'], base_rules("vpcrouter"))
        self.assertIn(["filter", "", "INPUT", 'iifname "eth0" tcp dport 80 ct state new accept'], base_rules("router"))

    @mock.patch.object(CsNetfilters, "destroy_ipsets")
    @mock.patch.object(CsNetfilter, "checksum_fill")
    @mock.patch.object(CsNetfilter, "CsCmdLine")
    @mock.patch("cs.CsNetfilter.open", mock.mock_open())
    @mock.patch.object(CsNetfilters, "load")
    def test_rejected_rule_is_left_out(self, load, *_):
        ruleset = "table ip vr_filter {\n\tchain INPUT {\n\t\tbad rule\n\t}\n}\n"
        load.side_effect = ["/dev/stdin:3:3-5: Error: syntax error\n", None]
        with mock.patch.object(CsNetfilters, "build", return_value=ruleset):
            CsNetfilters(FakeConfig()).apply()
        self.assertEqual(load.call_args[0][0], "table ip vr_filter {\n\tchain INPUT {\n\t}\n}\n")

    @mock.patch.object(CsNetfilters, "load", return_value="/dev/stdin:1:1-5: Error: no such file\n")
    def test_other_errors_raise(self, _):
        with mock.patch.object(CsNetfilters, "build", return_value="table ip vr_filter {\n}\n"):
            self.assertRaises(Exception, CsNetfilters(FakeConfig()).apply)

    @mock.patch("subprocess.run")
    def test_checksum_fill_chains(self, run):
        run.return_value.returncode = 0
        CsNetfilter.checksum_fill("vpcrouter")
        self.assertEqual([c[0][0][4] for c in run.call_args_list], ["POSTROUTING", "OUTPUT"])
        run.reset_mock()
        CsNetfilter.checksum_fill("router")
        self.assertEqual([c[0][0][4] for c in run.call_args_list], ["POSTROUTING"])

    @mock.patch("subprocess.run", side_effect=FileNotFoundError("iptables"))
    def test_checksum_fill_without_iptables(self, _):
        CsNetfilter.checksum_fill("router")

    @mock.patch.object(CsNetfilters, "destroy_ipsets")
    @mock.patch.object(CsNetfilter, "checksum_fill")
    @mock.patch("cs.CsNetfilter.open", mock.mock_open())
    @mock.patch.object(CsNetfilters, "load", return_value=None)
    def test_no_checksum_rule_on_routed(self, _load, checksum_fill, _destroy):
        with mock.patch.object(CsNetfilters, "build", return_value="table ip vr_filter {\n}\n"):
            CsNetfilters(FakeConfig(routed=True)).apply()
        checksum_fill.assert_not_called()


if __name__ == '__main__':
    unittest.main()
