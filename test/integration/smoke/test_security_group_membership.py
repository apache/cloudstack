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

"""Security group membership updates with real KVM packet filtering."""

import time
import unittest
import uuid

from nose.plugins.attrib import attr

from marvin.cloudstackAPI import (
    authorizeSecurityGroupEgress,
    authorizeSecurityGroupIngress,
)
from marvin.cloudstackException import CloudstackAPIException
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.codes import SUCCESS
from marvin.lib.base import Account, SecurityGroup, ServiceOffering, VirtualMachine
from marvin.lib.common import get_domain, get_template, get_zone


@attr(hypervisor="kvm", tags=["basic", "advancedsg", "sg"],
      required_hardware="true")
class TestSecurityGroupMembership(cloudstackTestCase):
    @classmethod
    def setUpClass(cls):
        cls.testClient = cls.getClsTestClient()
        cls.apiclient = cls.testClient.getApiClient()
        cls.zone = get_zone(cls.apiclient, cls.testClient.getZoneForTests())
        if not cls.zone.securitygroupsenabled:
            raise unittest.SkipTest("A security group enabled zone is required")
        cls.testdata = cls.testClient.getParsedTestDataConfig()
        cls.domain = get_domain(cls.apiclient)
        cls.template = get_template(
            cls.apiclient, cls.zone.id, hypervisor="KVM",
            template_id=cls.testdata["small"].get("template"))
        if not getattr(cls.template, "isready", False):
            raise unittest.SkipTest("A ready Linux KVM template is required")
        cls.offering = ServiceOffering.create(
            cls.apiclient, cls.testdata["service_offering"])
        cls._cleanup = [cls.offering]

    @classmethod
    def tearDownClass(cls):
        cls.cleanup_resources(cls.apiclient, reversed(cls._cleanup))

    def setUp(self):
        self.cleanup = []
        self.account = Account.create(
            self.apiclient, self.testdata["account"], domainid=self.domain.id)
        self.cleanup.append(self.account)

    def tearDown(self):
        self.cleanup_resources(self.apiclient, reversed(self.cleanup))

    def _group(self, name):
        return SecurityGroup.create(
            self.apiclient, {"name": name}, account=self.account.name,
            domainid=self.account.domainid)

    def _rule(self, group, egress=False, allowed_group=None, protocol="icmp"):
        command = (authorizeSecurityGroupEgress.authorizeSecurityGroupEgressCmd()
                   if egress else
                   authorizeSecurityGroupIngress.authorizeSecurityGroupIngressCmd())
        command.securitygroupid = group.id
        command.protocol = protocol
        if protocol == "icmp":
            command.icmptype = -1
            command.icmpcode = -1
        else:
            command.startport = 1 if egress else 22
            command.endport = 65535 if egress else 22
        if allowed_group:
            command.usersecuritygrouplist = [{
                "account": self.account.name, "group": allowed_group.name}]
        else:
            command.cidrlist = "0.0.0.0/0"
        if egress:
            self.apiclient.authorizeSecurityGroupEgress(command)
        else:
            self.apiclient.authorizeSecurityGroupIngress(command)

    def _management_group(self):
        group = self._group("membership-ssh")
        self._rule(group, protocol="tcp")
        self._rule(group, egress=True, protocol="tcp")
        return group

    def _deploy(self, groups):
        vm = VirtualMachine.create(
            self.apiclient, self.testdata["small"],
            templateid=self.template.id, zoneid=self.zone.id,
            serviceofferingid=self.offering.id,
            accountid=self.account.name, domainid=self.account.domainid,
            securitygroupids=[group.id for group in groups], hypervisor="KVM")
        self.cleanup.append(vm)
        vm.ssh_ip = vm.nic[0].ipaddress
        return vm

    def _assert_membership(self, vm, groups, state="Running"):
        listed = VirtualMachine.list(self.apiclient, id=vm.id)[0]
        actual = [group.id for group in (getattr(listed, "securitygroup", None) or [])]
        expected = [group.id for group in groups]
        self.assertEqual(set(expected), set(actual))
        self.assertEqual(len(expected), len(actual), "Duplicate memberships returned")
        self.assertEqual(state, listed.state)

    def _boot_id(self, vm):
        output = vm.get_ssh_client().execute("cat /proc/sys/kernel/random/boot_id")
        self.assertEqual(1, len(output), "Could not read guest boot ID")
        return str(uuid.UUID(output[0]))

    def _wait_ping(self, source, destination, allowed):
        ssh = source.get_ssh_client()
        address = destination.nic[0].ipaddress
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            result = ssh.runCommand("ping -c 2 -W 2 %s" % address)
            self.assertIsNotNone(result["stdout"], "Ping command did not execute")
            self.assertFalse(result["stderr"], "Ping command error: %s" % result["stderr"])
            if (result["status"] == SUCCESS) == allowed:
                return
            time.sleep(1)
        self.fail("ICMP from %s to %s did not become %s" % (
            source.id, destination.id, "allowed" if allowed else "denied"))

    def test_running_replacement_refreshes_instance_and_referencing_peers(self):
        """Swap membership without rebooting; refresh ingress and egress peers."""
        management = self._management_group()
        old, new, peer_group, control_group = [
            self._group(name) for name in ["old", "new", "peer", "control"]]
        for group in [old, new, control_group]:
            self._rule(group, egress=True)
        self._rule(old)
        self._rule(new, allowed_group=peer_group)
        self._rule(peer_group, allowed_group=old)
        self._rule(peer_group, egress=True, allowed_group=new)

        source = self._deploy([management, old])
        peer = self._deploy([management, peer_group])
        control = self._deploy([management, control_group, new])
        boots = {vm.id: self._boot_id(vm) for vm in [source, peer, control]}
        self._wait_ping(control, source, True)
        self._wait_ping(source, peer, True)
        self._wait_ping(peer, source, False)

        source.update(self.apiclient, securitygroupids=[management.id, new.id])
        self._assert_membership(source, [management, new])
        self._wait_ping(control, source, False)
        self._wait_ping(source, peer, False)
        self._wait_ping(peer, source, True)

        source.update(self.apiclient,
                      securitygroupids=[management.id, new.id, new.id])
        self._assert_membership(source, [management, new])
        source.update(self.apiclient, securitygroupids=[management.id, new.id])
        self._assert_membership(source, [management, new])
        with self.assertRaises(CloudstackAPIException):
            source.update(self.apiclient, securitygroupids=[str(uuid.uuid4())])
        self._assert_membership(source, [management, new])

        # Marvin omits empty lists, so send the same empty string as the UI.
        source.update(self.apiclient, securitygroupids="")
        self._assert_membership(source, [])
        self._wait_ping(peer, source, False)
        source.update(self.apiclient, securitygroupids=[management.id, new.id])
        source.get_ssh_client(ipaddress=source.nic[0].ipaddress, reconnect=True)
        self._wait_ping(peer, source, True)
        for vm in [source, peer, control]:
            self.assertEqual(boots[vm.id], self._boot_id(vm),
                             "Membership update rebooted a guest")

    def test_stopped_membership_replacement_and_clear_survive_start(self):
        """Preserve stopped-VM updates and apply the final membership on start."""
        management = self._management_group()
        old, new = self._group("old"), self._group("new")
        vm = self._deploy([management, old])
        self._boot_id(vm)
        vm.stop(self.apiclient)
        vm.update(self.apiclient, securitygroupids=[management.id, new.id])
        self._assert_membership(vm, [management, new], state="Stopped")
        vm.update(self.apiclient, securitygroupids="")
        self._assert_membership(vm, [], state="Stopped")
        vm.update(self.apiclient, securitygroupids=[management.id, new.id])
        vm.start(self.apiclient)
        self._assert_membership(vm, [management, new])
        vm.get_ssh_client(ipaddress=vm.nic[0].ipaddress, reconnect=True)
        self._boot_id(vm)
