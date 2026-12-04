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
""" Tests for a custom DHCP range on an isolated guest network
"""
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.lib.base import (Account,
                             NIC,
                             Network,
                             NetworkOffering,
                             ServiceOffering,
                             VirtualMachine,
                             VPC,
                             VpcOffering)
from marvin.lib.common import (get_domain,
                               get_zone,
                               get_template)
from marvin.lib.utils import cleanup_resources
from nose.plugins.attrib import attr


class TestIsolatedNetworkDhcpRange(cloudstackTestCase):

    @classmethod
    def setUpClass(cls):
        cls.testClient = super(TestIsolatedNetworkDhcpRange, cls).getClsTestClient()
        cls.apiclient = cls.testClient.getApiClient()
        cls.services = cls.testClient.getParsedTestDataConfig()
        cls.domain = get_domain(cls.apiclient)
        cls.zone = get_zone(cls.apiclient, cls.testClient.getZoneForTests())
        cls.template = get_template(cls.apiclient, cls.zone.id, cls.services["ostype"])
        cls.services["virtual_machine"]["zoneid"] = cls.zone.id
        cls.services["virtual_machine"]["template"] = cls.template.id

        cls._cleanup = []
        cls.account = Account.create(cls.apiclient, cls.services["account"], admin=True, domainid=cls.domain.id)
        cls._cleanup.append(cls.account)
        cls.service_offering = ServiceOffering.create(cls.apiclient, cls.services["service_offerings"]["tiny"])
        cls._cleanup.append(cls.service_offering)
        cls.network_offering = NetworkOffering.create(cls.apiclient, cls.services["isolated_network_offering"])
        cls.network_offering.update(cls.apiclient, state="Enabled")
        cls._cleanup.append(cls.network_offering)

    @classmethod
    def tearDownClass(cls):
        cleanup_resources(cls.apiclient, cls._cleanup)

    @attr(tags=["advanced"], required_hardware="false")
    def test_isolated_network_custom_dhcp_range(self):
        """A VM on an isolated network with a custom DHCP range gets an IP within it"""
        gateway = "10.99.99.1"
        start_ip = "10.99.99.10"
        end_ip = "10.99.99.20"
        network_services = dict(self.services["network"])
        network_services["gateway"] = gateway
        network_services["netmask"] = "255.255.255.0"
        network_services["startip"] = start_ip
        network_services["endip"] = end_ip

        network = Network.create(
            self.apiclient,
            network_services,
            accountid=self.account.name,
            domainid=self.account.domainid,
            networkofferingid=self.network_offering.id,
            zoneid=self.zone.id,
            gateway=gateway,
            netmask="255.255.255.0")
        self.cleanup.append(network)

        listed = Network.list(self.apiclient, id=network.id)[0]
        self.assertEqual(listed.startip, start_ip, "listNetworks should return the DHCP start IP")
        self.assertEqual(listed.endip, end_ip, "listNetworks should return the DHCP end IP")

        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=self.service_offering.id,
            networkids=[network.id])
        # delete the VM before the network, otherwise the network delete fails while the VM still exists
        self.cleanup.insert(0, vm)

        octet = int(vm.nic[0].ipaddress.split(".")[-1])
        self.assertTrue(
            10 <= octet <= 20 and vm.nic[0].ipaddress.startswith("10.99.99."),
            "VM IP %s is not within the custom DHCP range %s-%s" % (vm.nic[0].ipaddress, start_ip, end_ip))

    @attr(tags=["advanced"], required_hardware="false")
    def test_update_isolated_network_custom_dhcp_range(self):
        """Updating the DHCP range moves future allocations into the new range, and clearing it restores the full CIDR"""
        gateway = "10.98.98.1"
        network_services = dict(self.services["network"])
        network_services["gateway"] = gateway
        network_services["netmask"] = "255.255.255.0"
        network_services["startip"] = "10.98.98.10"
        network_services["endip"] = "10.98.98.20"

        network = Network.create(
            self.apiclient,
            network_services,
            accountid=self.account.name,
            domainid=self.account.domainid,
            networkofferingid=self.network_offering.id,
            zoneid=self.zone.id,
            gateway=gateway,
            netmask="255.255.255.0")
        self.cleanup.append(network)

        network.update(self.apiclient, startip="10.98.98.30", endip="10.98.98.40")
        listed = Network.list(self.apiclient, id=network.id)[0]
        self.assertEqual(listed.startip, "10.98.98.30", "listNetworks should return the updated DHCP start IP")
        self.assertEqual(listed.endip, "10.98.98.40", "listNetworks should return the updated DHCP end IP")

        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=self.service_offering.id,
            networkids=[network.id])
        # delete the VM before the network, otherwise the network delete fails while the VM still exists
        self.cleanup.insert(0, vm)

        octet = int(vm.nic[0].ipaddress.split(".")[-1])
        self.assertTrue(
            30 <= octet <= 40 and vm.nic[0].ipaddress.startswith("10.98.98."),
            "VM IP %s is not within the updated DHCP range 10.98.98.30-40" % vm.nic[0].ipaddress)

        network.update(self.apiclient, startip="", endip="")
        cleared = Network.list(self.apiclient, id=network.id)[0]
        self.assertTrue(
            not getattr(cleared, "startip", None) and not getattr(cleared, "endip", None),
            "Clearing the DHCP range should remove it from listNetworks")

    @attr(tags=["advanced"], required_hardware="false")
    def test_vpc_tier_custom_dhcp_range(self):
        """A VM on a source NAT VPC tier with a custom DHCP range gets an IP within it"""
        vpc_offering = VpcOffering.create(self.apiclient, self.services["vpc_offering"])
        vpc_offering.update(self.apiclient, state="Enabled")
        self.cleanup.append(vpc_offering)

        vpc_services = dict(self.services["vpc"])
        vpc_services["cidr"] = "10.1.0.0/16"
        vpc = VPC.create(
            self.apiclient,
            vpc_services,
            vpcofferingid=vpc_offering.id,
            zoneid=self.zone.id,
            account=self.account.name,
            domainid=self.account.domainid)
        self.cleanup.insert(0, vpc)

        tier_offering = NetworkOffering.list(self.apiclient, name="DefaultIsolatedNetworkOfferingForVpcNetworks")[0]

        tier_services = dict(self.services["network"])
        tier_services["gateway"] = "10.1.1.1"
        tier_services["netmask"] = "255.255.255.0"
        tier_services["startip"] = "10.1.1.10"
        tier_services["endip"] = "10.1.1.20"
        tier = Network.create(
            self.apiclient,
            tier_services,
            accountid=self.account.name,
            domainid=self.account.domainid,
            networkofferingid=tier_offering.id,
            zoneid=self.zone.id,
            gateway="10.1.1.1",
            netmask="255.255.255.0",
            vpcid=vpc.id)
        self.cleanup.insert(0, tier)

        listed = Network.list(self.apiclient, id=tier.id)[0]
        self.assertEqual(listed.startip, "10.1.1.10", "listNetworks should return the tier DHCP start IP")
        self.assertEqual(listed.endip, "10.1.1.20", "listNetworks should return the tier DHCP end IP")

        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=self.service_offering.id,
            networkids=[tier.id])
        # delete the VM before the tier, otherwise the network delete fails while the VM still exists
        self.cleanup.insert(0, vm)

        octet = int(vm.nic[0].ipaddress.split(".")[-1])
        self.assertTrue(
            10 <= octet <= 20 and vm.nic[0].ipaddress.startswith("10.1.1."),
            "VM IP %s is not within the VPC tier custom DHCP range 10.1.1.10-20" % vm.nic[0].ipaddress)

    @attr(tags=["advanced"], required_hardware="false")
    def test_requested_ips_honour_custom_dhcp_range(self):
        """Secondary IPs and a requested VM IP are only allocated within the custom DHCP range"""
        gateway = "10.97.97.1"
        network_services = dict(self.services["network"])
        network_services["gateway"] = gateway
        network_services["netmask"] = "255.255.255.0"
        network_services["startip"] = "10.97.97.10"
        network_services["endip"] = "10.97.97.20"

        network = Network.create(
            self.apiclient,
            network_services,
            accountid=self.account.name,
            domainid=self.account.domainid,
            networkofferingid=self.network_offering.id,
            zoneid=self.zone.id,
            gateway=gateway,
            netmask="255.255.255.0")
        self.cleanup.append(network)

        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=self.service_offering.id,
            networkids=[network.id])
        self.cleanup.insert(0, vm)
        nic = vm.nic[0]

        in_range_ip = next(ip for ip in ("10.97.97.15", "10.97.97.16") if ip != nic.ipaddress)
        secondary = NIC.addIp(self.apiclient, id=nic.id, ipaddress=in_range_ip)
        self.assertEqual(secondary.ipaddress, in_range_ip, "A requested secondary IP within the range should be assigned")

        with self.assertRaises(Exception):
            NIC.addIp(self.apiclient, id=nic.id, ipaddress="10.97.97.50")

        auto = NIC.addIp(self.apiclient, id=nic.id)
        octet = int(auto.ipaddress.split(".")[-1])
        self.assertTrue(
            10 <= octet <= 20 and auto.ipaddress.startswith("10.97.97."),
            "Secondary IP %s is not within the custom DHCP range 10.97.97.10-20" % auto.ipaddress)

        with self.assertRaises(Exception):
            outside_vm = VirtualMachine.create(
                self.apiclient,
                self.services["virtual_machine"],
                accountid=self.account.name,
                domainid=self.account.domainid,
                serviceofferingid=self.service_offering.id,
                networkids=[network.id],
                ipaddress="10.97.97.60")
            self.cleanup.insert(0, outside_vm)

    def setUp(self):
        self.cleanup = []

    def tearDown(self):
        cleanup_resources(self.apiclient, self.cleanup)
