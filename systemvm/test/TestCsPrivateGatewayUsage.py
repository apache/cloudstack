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
from cs.CsPrivateGatewayUsage import CsPrivateGatewayUsage


class FakeInterface(object):

    def __init__(self, dev, private_gateway=False, added=True):
        self.dev, self.private_gateway, self.added = dev, private_gateway, added

    def get_device(self):
        return self.dev

    def is_private_gateway(self):
        return self.private_gateway

    def is_added(self):
        return self.added


class FakeConfig(object):
    """ Just enough of CsConfig for CsPrivateGatewayUsage. """

    def __init__(self, vpc, interfaces):
        self.vpc, self.interfaces = vpc, interfaces

    def is_vpc(self):
        return self.vpc

    def address(self):
        return self

    def get_interfaces(self):
        return self.interfaces


VPC = [FakeInterface("eth1"), FakeInterface("eth2"), FakeInterface("eth3", private_gateway=True),
       FakeInterface("eth4", private_gateway=True, added=False)]


class TestCsPrivateGatewayUsage(unittest.TestCase):

    def test_counts_all_traffic_forwarded_through_each_private_gateway(self):
        # Check there are only forward rules. The router's own traffic isn't counted
        rules = CsPrivateGatewayUsage(FakeConfig(True, VPC)).build([]).splitlines()
        self.assertEqual(rules, [
            "add table ip cloudstack_usage",
            "add counter ip cloudstack_usage eth3_out",
            "add counter ip cloudstack_usage eth3_in",
            "add chain ip cloudstack_usage forward { type filter hook forward priority 10; policy accept; }",
            "flush chain ip cloudstack_usage forward",
            'add rule ip cloudstack_usage forward oifname "eth3" counter name eth3_out',
            'add rule ip cloudstack_usage forward iifname "eth3" counter name eth3_in'])

    def test_removed_private_gateway_has_no_rules(self):
        rules = CsPrivateGatewayUsage(FakeConfig(True, VPC)).build([])
        self.assertNotIn("eth4", rules)

    def test_vpc_without_private_gateways_flushes_old_rules(self):
        rules = CsPrivateGatewayUsage(FakeConfig(True, [FakeInterface("eth1")])).build([])
        self.assertIn("flush chain ip cloudstack_usage forward", rules)
        self.assertNotIn("add rule", rules)

    def test_device_that_is_no_longer_a_private_gateway_loses_its_counters(self):
        rules = CsPrivateGatewayUsage(FakeConfig(True, VPC)).build(["eth3_out", "eth3_in", "eth4_out", "eth4_in"])
        self.assertEqual(rules.splitlines()[-2:], [
            "delete counter ip cloudstack_usage eth4_out",
            "delete counter ip cloudstack_usage eth4_in"])

    def test_other_routers_are_left_alone(self):
        self.assertIsNone(CsPrivateGatewayUsage(FakeConfig(False, [FakeInterface("eth2")])).build([]))


if __name__ == '__main__':
    unittest.main()
