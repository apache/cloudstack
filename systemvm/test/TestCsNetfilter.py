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
import mock
from cs import CsNetfilter as nf
from cs.CsNetfilter import CsNetfilter, apply_nft_tables, nft_ruleset
import merge


class FakeConfig:

    def __init__(self, ip4_fw=None, ip4_acl=None, ip6_acl=None, ip6_fw=None):
        self.ip4_fw = ip4_fw or []
        self.ip4_acl = ip4_acl or []
        self.ip6_acl = ip6_acl or []
        self.ip6_fw = ip6_fw or []

    def get_nft_ipv4_fw(self):
        return self.ip4_fw

    def get_nft_ipv4_acl(self):
        return self.ip4_acl

    def get_ipv6_acl(self):
        return self.ip6_acl

    def get_ipv6_fw(self):
        return self.ip6_fw


class TestCsNetfilter(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."

    def test_init(self):
        csnetfilter = CsNetfilter()
        self.assertTrue(csnetfilter is not None)

    def test_every_table_is_replaced_in_one_ruleset(self):
        lines = nft_ruleset(FakeConfig(ip6_acl=[{'type': "", 'chain': "acl_input", 'rule': "tcp dport 22 accept"}])).split("\n")
        for family, table in [("ip", "ip4_firewall"), ("ip", "ip4_acl"), ("ip6", "ip6_acl"), ("ip6", "ip6_firewall")]:
            # deleted and recreated in the same transaction, whether or not the table exists yet
            self.assertLess(lines.index("table %s %s {}" % (family, table)), lines.index("delete table %s %s" % (family, table)))
        self.assertGreater(lines.index("table ip6 ip6_acl {"), lines.index("delete table ip6 ip6_acl"))
        # a table without entries stays deleted
        self.assertNotIn("table ip6 ip6_firewall {", lines)
        self.assertNotIn("table ip ip4_firewall {", lines)

    def test_default_chains(self):
        ruleset = nft_ruleset(FakeConfig(
            ip4_fw=[{'type': "", 'chain': "INPUT", 'rule': "tcp dport 22 accept"}],
            ip6_fw=[{'type': "", 'chain': "fw_input", 'rule': "tcp dport 22 accept"}]))
        self.assertIn("\tchain INPUT {\n\t\ttype filter hook input priority 0; policy drop;\n"
                      "\t\ticmp type { echo-request, echo-reply } accept\n\t\ttcp dport 22 accept\n\t}", ruleset)
        self.assertIn("\tchain FORWARD {\n\t\ttype filter hook forward priority 0; policy accept;\n"
                      "\t\tct state established,related accept\n\t}", ruleset)
        self.assertIn("\tchain fw_input {\n\t\ttype filter hook input priority 0; policy drop;\n"
                      "\t\ticmpv6 type { echo-request, echo-reply, nd-neighbor-solicit, nd-router-advert, nd-neighbor-advert } accept\n"
                      "\t\tct state established,related accept\n\t\ttcp dport 22 accept\n\t}", ruleset)

    def test_entry_chains_and_order(self):
        ruleset = nft_ruleset(FakeConfig(ip6_acl=[
            {'type': "chain", 'chain': "eth2_egress_policy"},
            {'type': "", 'chain': "acl_forward", 'rule': "ip6 saddr fd00::/64 jump eth2_egress_policy"},
            {'type': "", 'chain': "eth2_egress_policy", 'rule': "tcp dport 80 accept"},
            {'type': "chain", 'chain': "acl_output", 'rule': "accept"},
            {'type': "", 'chain': "eth2_egress_policy", 'rule': "counter packets 0 bytes 0 drop"},
        ]))
        self.assertIn("\tchain eth2_egress_policy {\n\t\ttcp dport 80 accept\n\t\tcounter packets 0 bytes 0 drop\n\t}", ruleset)
        self.assertIn("\t\tip6 saddr fd00::/64 jump eth2_egress_policy\n", ruleset)
        # the hook comes from the chain name, the rule is its policy
        self.assertIn("\tchain acl_output {\n\t\ttype filter hook output priority 0; policy accept;\n\t\ticmpv6 type", ruleset)

    def test_rules_for_missing_chains_are_skipped(self):
        ruleset = nft_ruleset(FakeConfig(ip6_acl=[
            {'type': "", 'chain': "eth2_ingress_policy", 'rule': "tcp dport 80 accept"},
            {'type': "", 'chain': "acl_forward", 'rule': "ip6 daddr fd00::/64 jump eth2_ingress_policy"},
            {'type': "chain", 'chain': "eth2_ingress_policy"},
        ]))
        self.assertNotIn("tcp dport 80 accept", ruleset)
        self.assertNotIn("jump eth2_ingress_policy", ruleset)
        self.assertIn("\tchain eth2_ingress_policy {\n\t}", ruleset)

    @mock.patch.object(nf, "nft_load")
    def test_rejected_rule_is_left_out(self, load):
        ruleset = "table ip6 ip6_acl {\n\tchain acl_input {\n\t\tbad rule\n\t\ttcp dport 22 accept\n\t}\n}\n"
        load.side_effect = ["/dev/stdin:3:3-5: Error: syntax error\n", None]
        with mock.patch.object(nf, "nft_ruleset", return_value=ruleset):
            self.assertTrue(apply_nft_tables(FakeConfig()))
        self.assertEqual(load.call_args[0][0], "table ip6 ip6_acl {\n\tchain acl_input {\n\t\ttcp dport 22 accept\n\t}\n}\n")

    @mock.patch.object(nf, "nft_load", return_value="/dev/stdin:2:1-5: Error: Could not process rule\n")
    def test_other_errors_keep_the_previous_rules(self, load):
        with mock.patch.object(nf, "nft_ruleset", return_value="table ip6 ip6_acl {}\ndelete table ip6 ip6_acl\n"):
            self.assertFalse(apply_nft_tables(FakeConfig()))
        self.assertEqual(load.call_count, 1)


if __name__ == '__main__':
    unittest.main()
