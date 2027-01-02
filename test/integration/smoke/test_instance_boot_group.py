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
""" BVT tests for Instance Boot Group and readiness rules lifecycle
"""
# Import Local Modules
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.lib.base import (Account,
                             ServiceOffering,
                             VirtualMachine,
                             InstanceGroup,
                             InstanceBootGroup,
                             InstanceBootGroupReadinessRule)
from marvin.lib.common import (get_domain,
                               get_zone,
                               get_suitable_test_template)
from marvin.lib.utils import (random_gen)
from marvin.lib.decoratorGenerators import skipTestIf
from marvin.cloudstackException import CloudstackAPIException
from marvin.codes import FAILED
from nose.plugins.attrib import attr
import logging
import threading
import time

_multiprocess_shared_ = True


class TestInstanceBootGroup(cloudstackTestCase):

    @classmethod
    def setUpClass(cls):
        testClient = super(TestInstanceBootGroup, cls).getClsTestClient()
        cls.apiclient = testClient.getApiClient()
        cls.services = testClient.getParsedTestDataConfig()
        cls.logger = logging.getLogger('TestInstanceBootGroup')
        cls.logger.setLevel(logging.DEBUG)

        cls.domain = get_domain(cls.apiclient)
        cls.zone = get_zone(cls.apiclient, testClient.getZoneForTests())
        cls.hypervisor = testClient.getHypervisorInfo()
        # Ping/PortCheck rules dispatch a script-execution command to the VR's host agent; the
        # simulator hypervisor has no handler for it and always answers "unsupported", which the
        # readiness checker correctly treats as NotReady rather than erroring out -- so these
        # rules can never become Ready on the simulator, not even when everything is healthy.
        cls.hypervisorIsSimulator = cls.hypervisor.lower() == 'simulator'

        cls.template = get_suitable_test_template(
            cls.apiclient,
            zoneid=cls.zone.id,
            hypervisor=cls.hypervisor
        )
        if cls.template == FAILED:
            assert False, "get_suitable_test_template() failed to return template"

        cls._cleanup = []
        cls.account = Account.create(
            cls.apiclient,
            cls.services["account"],
            domainid=cls.domain.id
        )
        cls._cleanup.append(cls.account)

        cls.service_offering = ServiceOffering.create(
            cls.apiclient,
            cls.services["service_offerings"]["tiny"]
        )
        cls._cleanup.append(cls.service_offering)

    @classmethod
    def tearDownClass(cls):
        super(TestInstanceBootGroup, cls).tearDownClass()

    def setUp(self):
        self.apiclient = self.testClient.getApiClient()
        self.cleanup = []

    def tearDown(self):
        super(TestInstanceBootGroup, self).tearDown()

    def deployTestVm(self, name_hint, group=None):
        """Deploys a small VM under the shared test account, tracked for cleanup"""
        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            templateid=self.template.id,
            zoneid=self.zone.id,
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=self.service_offering.id,
            group=group
        )
        self.cleanup.append(vm)
        return vm

    def createTestBootGroup(self, name_hint, **kwargs):
        boot_group = InstanceBootGroup.create(
            self.apiclient,
            name="-".join([name_hint, random_gen()]),
            description="smoke test boot group",
            account=self.account.name,
            domainid=self.account.domainid,
            **kwargs
        )
        self.cleanup.append(boot_group)
        return boot_group

    def waitForMemberReadinessStatus(self, boot_group, expected_status, timeout=180, interval=5, ignoreinstancestate=None):
        """Polls listInstanceBootGroupMembers (with readiness details requested) until every
        member reaches expected_status, or timeout"""
        members = []
        waited = 0
        while waited <= timeout:
            kwargs = {"details": ["readiness"]}
            if ignoreinstancestate is not None:
                kwargs["ignoreinstancestate"] = ignoreinstancestate
            members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, **kwargs)
            if members and all(m.readinessstatus == expected_status for m in members):
                return members
            time.sleep(interval)
            waited += interval
        return members

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_01_boot_group_and_member_lifecycle(self):
        """Create a boot group, add a VM member and an InstanceGroup member with
        distinct boot order tiers, verify listing, update a member's order, remove a
        member, then delete the boot group and confirm its members are cleaned up"""

        vm1 = self.deployTestVm("smoke-boot-db")

        group = InstanceGroup.create(
            self.apiclient,
            name="smoke-boot-web-grp",
            account=self.account.name,
            domainid=self.account.domainid
        )
        self.cleanup.append(group)
        vm2 = self.deployTestVm("smoke-boot-web", group=group.name)

        boot_group = self.createTestBootGroup("smoke-boot-group")
        self.assertEqual(boot_group.name.startswith("smoke-boot-group"), True, "Check boot group name")

        member_vm = boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        self.assertEqual(member_vm.membertype, "VirtualMachine", "Check VM member type")
        self.assertEqual(member_vm.memberid, vm1.id, "Check VM member id")
        self.assertEqual(member_vm.order, 0, "Check VM member boot order")

        member_group = boot_group.addMember(self.apiclient, order=1, instancegroupid=group.id)
        self.assertEqual(member_group.membertype, "InstanceGroup", "Check instance group member type")
        self.assertEqual(member_group.memberid, group.id, "Check instance group member id")
        self.assertEqual(member_group.order, 1, "Check instance group member boot order")

        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id)
        self.assertEqual(len(members), 2, "Check both members are listed")

        member_vm.update(self.apiclient, order=5)
        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id)
        updated_member_vm = next(m for m in members if m.id == member_vm.id)
        self.assertEqual(updated_member_vm.order, 5, "Check member boot order was updated")

        member_group.delete(self.apiclient)
        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id)
        self.assertEqual(len(members), 1, "Check member was removed")
        self.assertEqual(members[0].id, member_vm.id, "Check remaining member is the VM member")

        boot_group_id = boot_group.id
        boot_group.delete(self.apiclient)
        self.cleanup.remove(boot_group)
        boot_groups = InstanceBootGroup.list(self.apiclient, id=boot_group_id)
        self.assertTrue(
            boot_groups is None or len(boot_groups) == 0,
            "Check boot group no longer listed after delete"
        )
        # The parent boot group is gone, so listing its members is itself an invalid request
        # (bootgroupid must reference an existing group), not an empty-result query.
        with self.assertRaises(CloudstackAPIException):
            InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group_id)

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_02_readiness_rule_lifecycle(self):
        """Create, list, update and delete a readiness rule on a boot group member"""

        vm = self.deployTestVm("smoke-boot-rule-vm")
        boot_group = self.createTestBootGroup("smoke-boot-rule-group")
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm.id)

        rule = InstanceBootGroupReadinessRule.create(
            self.apiclient,
            bootgroupid=boot_group.id,
            ruletype="Ping",
            virtualmachineid=vm.id
        )
        self.assertEqual(rule.ruletype, "Ping", "Check readiness rule type")
        self.assertEqual(rule.enabled, True, "Check readiness rule is enabled by default")

        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id)
        self.assertEqual(len(rules), 1, "Check readiness rule is listed")

        rule.update(self.apiclient, enabled=False)
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id, id=rule.id)
        self.assertEqual(rules[0].enabled, False, "Check readiness rule was disabled")

        rule.delete(self.apiclient)
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id)
        self.assertTrue(
            rules is None or len(rules) == 0,
            "Check readiness rule no longer listed after delete"
        )

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_03_start_stop_reboot_orchestration(self):
        """Deploy a two-tier boot group with no readiness rules attached (pure boot-order
        semantics), then exercise startInstanceBootGroup / rebootInstanceBootGroup /
        stopInstanceBootGroup and confirm all members end each phase in the right state"""

        vm1 = self.deployTestVm("smoke-boot-tier0")
        vm2 = self.deployTestVm("smoke-boot-tier1")
        boot_group = self.createTestBootGroup("smoke-boot-orch-group")
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        boot_group.addMember(self.apiclient, order=1, virtualmachineid=vm2.id)

        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        boot_group.start(self.apiclient)
        vm1 = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm1.state, 'Running', "Check tier0 VM is Running after boot group start")
        self.assertEqual(vm2.state, 'Running', "Check tier1 VM is Running after boot group start")

        boot_group.reboot(self.apiclient, forced=True)
        vm1 = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm1.state, 'Running', "Check tier0 VM is Running after boot group reboot")
        self.assertEqual(vm2.state, 'Running', "Check tier1 VM is Running after boot group reboot")

        boot_group.stop(self.apiclient, forced=True)
        vm1 = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm1.state, 'Stopped', "Check tier0 VM is Stopped after boot group stop")
        self.assertEqual(vm2.state, 'Stopped', "Check tier1 VM is Stopped after boot group stop")

    @attr(tags=["advanced", "advancedns"], required_hardware="false")
    @skipTestIf("hypervisorIsSimulator")
    def test_04_readiness_cache_invalidated_on_out_of_band_restart(self):
        """Regression test for InstanceBootGroupVmStateListener: once a member is Ready,
        restarting its VM directly (outside boot group orchestration) must invalidate the
        cached rule result (internally Unknown, surfaced as a NotReady aggregate) rather
        than leaving a stale Ready behind"""

        if self.zone.networktype.lower() != 'advanced':
            self.skipTest("Ping readiness rule requires an advanced zone with a virtual router")

        vm = self.deployTestVm("smoke-boot-cache-vm")
        boot_group = self.createTestBootGroup("smoke-boot-cache-group")
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient,
            bootgroupid=boot_group.id,
            ruletype="Ping",
            virtualmachineid=vm.id
        )

        vm.stop(self.apiclient, forced=True)
        boot_group.start(self.apiclient)

        members = self.waitForMemberReadinessStatus(boot_group, "Ready")
        self.assertTrue(len(members) > 0, "Check member list is not empty")
        self.assertEqual(members[0].readinessstatus, "Ready", "Check member is Ready after boot group start")

        # Restart the VM directly, bypassing boot group orchestration entirely.
        vm.reboot(self.apiclient, forced=True)

        members = InstanceBootGroup.listMembers(
            self.apiclient,
            bootgroupid=boot_group.id,
            details=["readiness"],
            ignoreinstancestate=True
        )
        # The per-rule cache is invalidated to Unknown, but the member-level aggregate treats
        # any non-Ready rule status (Unknown included) as NotReady - Unknown never surfaces as
        # the aggregate readinessstatus itself. The listener's message is what distinguishes
        # this from a genuine failed check, so assert on that instead.
        self.assertEqual(
            members[0].readinessstatus,
            "NotReady",
            "Cached readiness must be invalidated (no longer a stale Ready) after an out-of-band VM restart"
        )
        self.assertTrue(
            "not yet re-verified" in members[0].readinessmessage,
            "Check the NotReady status is specifically due to cache invalidation on restart, not some other failure"
        )

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_05_membership_guard_rejects_duplicate_membership(self):
        """A VM already a member of one boot group cannot be added as a member of another"""

        vm = self.deployTestVm("smoke-boot-guard-vm")
        boot_group1 = self.createTestBootGroup("smoke-boot-guard-group1")
        boot_group2 = self.createTestBootGroup("smoke-boot-guard-group2")

        boot_group1.addMember(self.apiclient, order=0, virtualmachineid=vm.id)

        with self.assertRaises(CloudstackAPIException):
            boot_group2.addMember(self.apiclient, order=0, virtualmachineid=vm.id)

    @attr(tags=["advanced", "advancedns"], required_hardware="false")
    @skipTestIf("hypervisorIsSimulator")
    def test_06_boot_group_readiness_gates_the_next_tier(self):
        """A tier with a readiness rule attached must report Ready before the next tier is
        started; the later tier's VM is observed still Stopped at least once while the
        earlier tier is not yet Ready, then both end up Running"""

        if self.zone.networktype.lower() != 'advanced':
            self.skipTest("Ping readiness rule requires an advanced zone with a virtual router")

        vm1 = self.deployTestVm("smoke-boot-gate-tier0")
        vm2 = self.deployTestVm("smoke-boot-gate-tier1")
        # Bounded to fit this test's own ~240s observation window (180s poll + 60s join) --
        # otherwise a Ping that never succeeds (regression) leaves the non-daemon start thread
        # running for the ~25 minutes a default readiness budget allows, well past teardown.
        boot_group = self.createTestBootGroup(
            "smoke-boot-gate-group",
            readinessattempttimeoutseconds=60,
            readinessmaxretryattempts=2,
            readinessinitialdelayseconds=5
        )
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        boot_group.addMember(self.apiclient, order=1, virtualmachineid=vm2.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient,
            bootgroupid=boot_group.id,
            ruletype="Ping",
            virtualmachineid=vm1.id
        )

        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        # startInstanceBootGroup blocks its caller until the entire multi-tier sequence
        # finishes, so the only way to observe tier1 still held back mid-sequence is to poll
        # concurrently from another thread while it runs.
        start_result = {"error": None}

        def _start():
            try:
                boot_group.start(self.apiclient)
            except Exception as e:
                start_result["error"] = e

        start_thread = threading.Thread(target=_start)
        start_thread.start()

        observed_tier1_stopped_before_ready = False
        waited = 0
        timeout = 180
        interval = 3
        while start_thread.is_alive() and waited <= timeout:
            members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
            tier0_member = next((m for m in members if m.memberid == vm1.id), None)
            vm2_current = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
            if tier0_member is not None and tier0_member.readinessstatus != "Ready" and vm2_current.state == 'Stopped':
                observed_tier1_stopped_before_ready = True
            time.sleep(interval)
            waited += interval
        start_thread.join(timeout=60)

        self.assertFalse(start_thread.is_alive(), "Check the boot group start completed within the timeout")
        self.assertIsNone(start_result["error"], "Check the boot group start did not fail: %s" % start_result["error"])
        self.assertTrue(
            observed_tier1_stopped_before_ready,
            "Check tier1 VM was observed Stopped while tier0 was not yet Ready"
        )
        vm1 = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm1.state, 'Running', "Check tier0 VM is Running")
        self.assertEqual(vm2.state, 'Running', "Check tier1 VM eventually started once tier0 was Ready")

    @attr(tags=["advanced", "advancedns"], required_hardware="false")
    @skipTestIf("hypervisorIsSimulator")
    def test_07_failing_readiness_check_halts_tier_and_skips_later_tiers(self):
        """A readiness check that never passes must halt the group once its retry budget is
        exhausted (not instantly, not forever), and a later tier must never start"""

        if self.zone.networktype.lower() != 'advanced':
            self.skipTest("PortCheck readiness rule requires an advanced zone with a virtual router")

        vm1 = self.deployTestVm("smoke-boot-fail-tier0")
        vm2 = self.deployTestVm("smoke-boot-fail-tier1")
        boot_group = InstanceBootGroup.create(
            self.apiclient,
            name="-".join(["smoke-boot-fail-group", random_gen()]),
            description="smoke test boot group",
            account=self.account.name,
            domainid=self.account.domainid,
            readinessattempttimeoutseconds=60,
            readinessmaxretryattempts=1,
            readinessinitialdelayseconds=5
        )
        self.cleanup.append(boot_group)
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        boot_group.addMember(self.apiclient, order=1, virtualmachineid=vm2.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient,
            bootgroupid=boot_group.id,
            ruletype="PortCheck",
            virtualmachineid=vm1.id,
            details={"port": "1"}
        )

        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        # A direct VM member that exhausts its readiness retries halts the whole tier wait and
        # fails the startInstanceBootGroup job itself (it doesn't just leave the member sitting
        # in a queryable NotReady state forever) -- so the job is expected to fail here, not
        # merely "not become Ready". Marvin surfaces a failed async job as a plain Exception
        # whose message is "Job failed: <job result>" (see test_extension_custom_action_lifecycle.py
        # for the same pattern), not marvin.codes.FAILED and not CloudstackAPIException.
        try:
            boot_group.start(self.apiclient)
            self.fail("Check the boot group start job failed instead of completing normally")
        except Exception as e:
            msg = str(e)
            self.assertTrue(msg.startswith("Job failed"), "Check the failure was the async job itself, not something else: %s" % msg)
            # With maxRetryAttempts=1 the per-VM exhaustion check and the tier's own overall
            # maxWaitMs deadline land on the exact same instant (no spare retry leaves any slack
            # between them), so either message is a legitimate, race-dependent way for this to
            # surface -- both mean the same thing: the job failed once the retry/timeout budget
            # was exhausted, not instantly and not forever.
            self.assertTrue(
                "failed readiness after" in msg or "did not become ready within the maximum wait" in msg,
                "Check the job failed for the expected reason (exhausted readiness retries): %s" % msg
            )

        vm1 = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        self.assertEqual(vm1.state, 'Running', "Check tier0 VM did start; only its readiness check kept failing")

        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
        tier0_member = next((m for m in members if m.memberid == vm1.id), None)
        self.assertIsNotNone(tier0_member, "Check tier0 member is listed")
        self.assertNotEqual(tier0_member.readinessstatus, "Ready", "Check tier0 member's PortCheck rule is still failing")

        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm2.state, 'Stopped', "Check tier1 VM was never started since the tier0 wait halted")

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_08_quorum_threshold_pass_and_fail(self):
        """A MemberQuorum rule must let the group proceed once its threshold is met, and must
        report Error (not hang forever) once the threshold can no longer possibly be met"""

        vm1 = self.deployTestVm("smoke-boot-quorum-a")
        vm2 = self.deployTestVm("smoke-boot-quorum-b")
        group = InstanceGroup.create(
            self.apiclient,
            name="smoke-boot-quorum-grp",
            account=self.account.name,
            domainid=self.account.domainid
        )
        self.cleanup.append(group)
        vm1.update(self.apiclient, group=group.name)
        vm2.update(self.apiclient, group=group.name)

        boot_group = self.createTestBootGroup("smoke-boot-quorum-group")
        boot_group.addMember(self.apiclient, order=0, instancegroupid=group.id)
        rule = InstanceBootGroupReadinessRule.create(
            self.apiclient,
            bootgroupid=boot_group.id,
            ruletype="MemberQuorum",
            instancegroupid=group.id,
            details={"threshold_type": "COUNT", "threshold_value": "1"}
        )

        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)
        boot_group.start(self.apiclient)

        members = self.waitForMemberReadinessStatus(boot_group, "Ready", timeout=180, interval=5)
        group_member = next((m for m in members if m.memberid == group.id), None)
        self.assertIsNotNone(group_member, "Check instance group member is listed")
        self.assertEqual(group_member.readinessstatus, "Ready", "Check quorum (COUNT=1 of 2) was met")

        rule.update(self.apiclient, details={"threshold_type": "COUNT", "threshold_value": "3"})
        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        # An InstanceGroup member whose quorum is mathematically unreachable (COUNT=3 of only 2
        # members) halts the tier wait and fails the start job, the same as the direct-VM halt
        # case in test_07, instead of leaving it to hang in NotReady forever.
        try:
            boot_group.start(self.apiclient)
            self.fail("Check the boot group start job failed instead of completing normally")
        except Exception as e:
            msg = str(e)
            self.assertTrue(msg.startswith("Job failed"), "Check the failure was the async job itself, not something else: %s" % msg)
            self.assertIn("failed its own readiness rules", msg, "Check the job failed for the expected reason (unreachable quorum)")

        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
        group_member = next((m for m in members if m.memberid == group.id), None)
        self.assertIsNotNone(group_member, "Check instance group member is listed")
        self.assertEqual(
            group_member.readinessstatus, "Error",
            "Check an unreachable quorum (COUNT=3 of 2 members) is reported as Error, not an endless NotReady"
        )

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_09_member_and_rule_cleanup_cascades_on_delete(self):
        """Removing a member, and deleting the whole boot group, must also delete that
        member's readiness rule(s) -- no orphaned rules left behind"""

        vm = self.deployTestVm("smoke-boot-cleanup-vm")
        group = InstanceGroup.create(
            self.apiclient,
            name="smoke-boot-cleanup-grp",
            account=self.account.name,
            domainid=self.account.domainid
        )
        self.cleanup.append(group)

        boot_group = self.createTestBootGroup("smoke-boot-cleanup-group")
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm.id)
        group_member = boot_group.addMember(self.apiclient, order=1, instancegroupid=group.id)

        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="Ping", virtualmachineid=vm.id
        )
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="MemberQuorum", instancegroupid=group.id,
            details={"threshold_type": "COUNT", "threshold_value": "1"}
        )

        group_member.delete(self.apiclient)
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id, instancegroupid=group.id)
        self.assertTrue(
            rules is None or len(rules) == 0,
            "Check the instance group member's readiness rule was deleted along with the membership"
        )
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id, virtualmachineid=vm.id)
        self.assertEqual(len(rules), 1, "Check the VM member's readiness rule is untouched")

        boot_group_id = boot_group.id
        boot_group.delete(self.apiclient)
        self.cleanup.remove(boot_group)
        with self.assertRaises(CloudstackAPIException):
            InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group_id, virtualmachineid=vm.id)

    @attr(tags=["advanced", "advancedns", "smoke", "basic"], required_hardware="false")
    def test_10_boot_group_is_isolated_between_accounts(self):
        """Another account in the same domain cannot see, modify, start/stop, or attach
        readiness rules to a boot group (or its members) that it does not own"""

        vm = self.deployTestVm("smoke-boot-isolation-vm")
        boot_group = self.createTestBootGroup("smoke-boot-isolation-group")
        member = boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm.id)

        other_account = Account.create(
            self.apiclient,
            self.services["account"],
            domainid=self.domain.id
        )
        self.cleanup.append(other_account)
        other_apiclient = self.testClient.getUserApiClient(
            UserName=other_account.name,
            DomainName=self.domain.name
        )

        other_groups = InstanceBootGroup.list(other_apiclient, listall=True)
        other_group_ids = [g.id for g in other_groups] if other_groups else []
        self.assertNotIn(boot_group.id, other_group_ids, "Check the other account cannot list this boot group")

        with self.assertRaises(CloudstackAPIException):
            boot_group.addMember(other_apiclient, order=1, virtualmachineid=vm.id)
        with self.assertRaises(CloudstackAPIException):
            boot_group.start(other_apiclient)
        with self.assertRaises(CloudstackAPIException):
            boot_group.stop(other_apiclient)
        with self.assertRaises(CloudstackAPIException):
            boot_group.delete(other_apiclient)
        with self.assertRaises(CloudstackAPIException):
            InstanceBootGroupReadinessRule.create(
                other_apiclient,
                bootgroupid=boot_group.id,
                ruletype="Ping",
                virtualmachineid=member.memberid
            )
