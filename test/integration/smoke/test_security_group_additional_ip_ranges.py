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

"""
Tests for the additional IP ranges of security groups
"""

from nose.plugins.attrib import attr
from marvin.cloudstackAPI import createSecurityGroup
from marvin.cloudstackException import CloudstackAPIException
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.codes import FAILED
from marvin.lib.base import (Account,
                             Domain,
                             SecurityGroup,
                             ServiceOffering,
                             VirtualMachine)
from marvin.lib.common import (get_domain,
                               get_suitable_test_template,
                               get_zone)
from marvin.lib.utils import (random_gen,
                              wait_until)


class TestSecurityGroupAdditionalIpRanges(cloudstackTestCase):

    @classmethod
    def setUpClass(cls):
        cls.testClient = super(TestSecurityGroupAdditionalIpRanges, cls).getClsTestClient()
        cls.apiclient = cls.testClient.getApiClient()
        cls.services = cls.testClient.getParsedTestDataConfig()
        cls._cleanup = []

        cls.zone = get_zone(cls.apiclient, cls.testClient.getZoneForTests())
        cls.skip = str(cls.zone.securitygroupsenabled) != "True"
        if cls.skip:
            return

        cls.domain = Domain.create(
            cls.apiclient,
            services=cls.services["acl"]["domain2"],
            parentdomainid=get_domain(cls.apiclient).id
        )
        cls._cleanup.append(cls.domain)

        cls.account = Account.create(
            cls.apiclient,
            cls.services["acl"]["accountD2"],
            domainid=cls.domain.id
        )
        cls._cleanup.append(cls.account)

    @classmethod
    def tearDownClass(cls):
        super(TestSecurityGroupAdditionalIpRanges, cls).tearDownClass()

    def setUp(self):
        if self.skip:
            self.skipTest("Test can be run only in a zone with security groups")
        self.cleanup = []

    def tearDown(self):
        super(TestSecurityGroupAdditionalIpRanges, self).tearDown()

    def create_security_group(self, apiclient=None, **kwargs):
        cmd = createSecurityGroup.createSecurityGroupCmd()
        cmd.name = random_gen(id="additional-ip-ranges")
        cmd.account = self.account.name
        cmd.domainid = self.account.domainid
        for key, value in kwargs.items():
            setattr(cmd, key, value)
        security_group = SecurityGroup((apiclient or self.apiclient).createSecurityGroup(cmd).__dict__)
        self.cleanup.append(security_group)
        return security_group

    def check_security_group(self, security_group, ip_ranges, arp):
        """Check the additional IP ranges and the ARP setting that the API returns"""
        security_groups = SecurityGroup.list(self.apiclient, id=security_group.id, listall=True)
        self.assertEqual(len(security_groups), 1, "The security group was not found")
        self.assertEqual(security_groups[0].additionalipranges, ip_ranges, "Wrong additional IP ranges")
        self.assertEqual(security_groups[0].additionaliprangesarp, arp, "Wrong ARP setting")

    @attr(tags=["advancedsg"], required_hardware="false")
    def test_01_create_with_additional_ip_ranges(self):
        # Validate the following
        #
        # 1. A new security group has no additional IP ranges by default
        # 2. A security group can be created with additional IP ranges
        # 3. Host bits are cut off and duplicates are removed

        security_group = self.create_security_group()
        self.check_security_group(security_group, None, False)

        security_group = self.create_security_group(
            additionalipranges=["192.0.2.5/24", "192.0.2.0/24", "2001:db8::5/64"],
            additionaliprangesarp=True
        )
        self.check_security_group(security_group, "192.0.2.0/24,2001:db8::/64", True)

    @attr(tags=["advancedsg"], required_hardware="false")
    def test_02_update_additional_ip_ranges(self):
        # Validate the following
        #
        # 1. A new list replaces the old one
        # 2. The list and the ARP setting stay unchanged when they are omitted
        # 3. An empty value removes all additional IP ranges

        security_group = self.create_security_group(additionalipranges=["192.0.2.0/24"])

        security_group.update(self.apiclient, additionalipranges=["198.51.100.0/24", "203.0.113.7/32"])
        self.check_security_group(security_group, "198.51.100.0/24,203.0.113.7/32", False)

        security_group.update(self.apiclient, additionaliprangesarp=True)
        self.check_security_group(security_group, "198.51.100.0/24,203.0.113.7/32", True)

        security_group.update(self.apiclient, name=random_gen(id="renamed"))
        self.check_security_group(security_group, "198.51.100.0/24,203.0.113.7/32", True)

        # Marvin does not send an empty list, so this must be an empty string
        security_group.update(self.apiclient, additionalipranges="")
        self.check_security_group(security_group, None, True)

    @attr(tags=["advancedsg"], required_hardware="false")
    def test_03_reject_invalid_ip_ranges(self):
        # Validate the following
        #
        # 1. Ranges that cover all addresses or are not in CIDR notation are rejected
        # 2. The old list stays unchanged

        security_group = self.create_security_group(additionalipranges=["192.0.2.0/24"])

        for ip_range, error in [("0.0.0.0/0", "covers all addresses"),
                                ("::/0", "covers all addresses"),
                                ("192.0.2.1", "must be in CIDR notation"),
                                ("192.0.2.0/33", "must be in CIDR notation")]:
            with self.assertRaises(CloudstackAPIException) as context:
                security_group.update(self.apiclient, additionalipranges=["198.51.100.0/24", ip_range])
            self.assertIn(error, str(context.exception))

        self.check_security_group(security_group, "192.0.2.0/24", False)

    @attr(tags=["advancedsg"], required_hardware="false")
    def test_04_only_admins_can_set_additional_ip_ranges(self):
        # Validate the following
        #
        # 1. A normal user can create a security group
        # 2. The additional IP ranges and the ARP setting of a normal user are ignored

        user_apiclient = self.testClient.getUserApiClient(
            UserName=self.account.name,
            DomainName=self.domain.name
        )
        self.assertNotEqual(user_apiclient, FAILED, "Could not get the API client of the user")

        security_group = self.create_security_group(
            user_apiclient,
            additionalipranges=["192.0.2.0/24"],
            additionaliprangesarp=True
        )
        self.check_security_group(security_group, None, False)

    def deploy_vm_with_additional_ip(self, security_group, template, service_offering, additional_ip):
        """Deploy a VM, add the IP to its NIC and return the VM and its SSH client"""
        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            templateid=template.id,
            zoneid=self.zone.id,
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=service_offering.id,
            securitygroupids=[security_group.id]
        )
        self.cleanup.append(vm)
        ssh_client = vm.get_ssh_client(ipaddress=vm.nic[0].ipaddress)
        result = ssh_client.execute("ip addr add %s/24 dev eth0 && echo added" % additional_ip)
        self.assertEqual(result, ["added"], "Could not add the IP %s to the VM: %s" % (additional_ip, result))
        return vm, ssh_client

    def can_ping(self, ssh_client, ip):
        result = ssh_client.execute("ping -c 3 -W 2 %s > /dev/null 2>&1 && echo yes || echo no" % ip)
        return result == ["yes"]

    def wait_for_ping_result(self, ssh_client, ip, expected, message):
        """The hosts apply changes of a security group in the background, so wait for the result"""
        def check_ping_result():
            return self.can_ping(ssh_client, ip) == expected, None

        self.assertTrue(wait_until(5, 24, check_ping_result)[0], message)

    @attr(tags=["advancedsg"], required_hardware="true")
    def test_05_use_additional_ip_ranges_in_vms(self):
        # Validate the following
        #
        # 1. Deploy two VMs and add an IP to each of them that CloudStack does not know
        # 2. The VMs reach each other through their assigned IPs but not through the added ones
        # 3. With the additional IP range and ARP they reach each other through the added IPs
        # 4. Without ARP they do not, and they do again after it is turned back on
        # 5. After the additional IP range is removed they do not reach each other anymore

        template = get_suitable_test_template(self.apiclient, self.zone.id)
        self.assertNotEqual(template, FAILED, "No template found")

        service_offering = ServiceOffering.create(
            self.apiclient,
            self.services["service_offerings"]["tiny"]
        )
        self.cleanup.append(service_offering)

        security_group = self.create_security_group()
        for rule in ["ingress_rule", "ingress_rule_ICMP"]:
            security_group.authorize(
                self.apiclient,
                self.services[rule],
                account=self.account.name,
                domainid=self.account.domainid
            )

        first_ip = "192.0.2.1"
        second_ip = "192.0.2.2"
        first_vm, first_vm_ssh = self.deploy_vm_with_additional_ip(
            security_group, template, service_offering, first_ip)
        second_vm, second_vm_ssh = self.deploy_vm_with_additional_ip(
            security_group, template, service_offering, second_ip)

        self.assertTrue(self.can_ping(first_vm_ssh, second_vm.nic[0].ipaddress),
                        "The VMs should reach each other through their assigned IPs")
        self.assertFalse(self.can_ping(first_vm_ssh, second_ip),
                         "The added IPs should not work without the additional IP range")

        security_group.update(self.apiclient, additionalipranges=["192.0.2.0/24"], additionaliprangesarp=True)
        self.wait_for_ping_result(first_vm_ssh, second_ip, True,
                                  "The added IPs should work with the additional IP range")
        self.assertTrue(self.can_ping(second_vm_ssh, first_ip),
                        "The added IPs should work in both directions")

        # It takes a moment until the VMs ask for the MAC address of the other VM again
        security_group.update(self.apiclient, additionaliprangesarp=False)
        self.wait_for_ping_result(first_vm_ssh, second_ip, False,
                                  "The added IPs should not work without ARP")

        security_group.update(self.apiclient, additionaliprangesarp=True)
        self.wait_for_ping_result(first_vm_ssh, second_ip, True,
                                  "The added IPs should work again with ARP")

        security_group.update(self.apiclient, additionalipranges="")
        self.wait_for_ping_result(first_vm_ssh, second_ip, False,
                                  "The added IPs should not work after the additional IP range is removed")
        self.assertTrue(self.can_ping(first_vm_ssh, second_vm.nic[0].ipaddress),
                        "The assigned IPs should still work")
