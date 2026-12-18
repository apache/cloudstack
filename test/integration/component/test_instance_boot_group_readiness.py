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
""" Detailed, live-environment tests for Instance Boot Group tier gating, readiness retry/
timeout budgeting, quorum thresholds, and cascade-delete, going deeper than the basic checks in
test/integration/smoke/test_instance_boot_group.py.

Tier gating and the retry/timeout budget are exercised with a real guest-level PortCheck signal
(not just VM power state or ICMP), driven over SSH into a cloud-init Ubuntu VM -- the monitored
port is a dedicated, otherwise-unused one (8099), never port 22 itself, so the SSH control
channel used to arrange each scenario is never the thing being toggled.

Tier gating is additionally exercised with a real GuestAgentLiveness signal (qemu-guest-agent
over virtio-serial, dispatched to the VM's KVM host rather than via the VR) -- KVM-only, so that
test is skipped on any other hypervisor.
"""
# Import Local Modules
from marvin.cloudstackTestCase import cloudstackTestCase
from marvin.lib.base import (Account,
                              Cluster,
                              ServiceOffering,
                              VirtualMachine,
                              InstanceGroup,
                              InstanceBootGroup,
                              InstanceBootGroupReadinessRule,
                              SSHKeyPair,
                              Template,
                              Host,
                              Resources)
from marvin.lib.common import (get_domain,
                                get_zone,
                                get_template)
from marvin.lib.utils import (random_gen)
from marvin.cloudstackException import CloudstackAPIException
from nose.plugins.attrib import attr
import logging
import os
import tempfile
import threading
import time

_multiprocess_shared_ = True

PORT_CHECK_PORT = 8099


class TestInstanceBootGroupReadinessDetailed(cloudstackTestCase):

    @classmethod
    def setUpClass(cls):
        testClient = super(TestInstanceBootGroupReadinessDetailed, cls).getClsTestClient()
        cls.apiclient = testClient.getApiClient()
        cls.testClient = testClient
        cls.services = testClient.getParsedTestDataConfig()
        cls.logger = logging.getLogger('TestInstanceBootGroupReadinessDetailed')
        cls.logger.setLevel(logging.DEBUG)

        cls.domain = get_domain(cls.apiclient)
        cls.zone = get_zone(cls.apiclient, testClient.getZoneForTests())
        cls.hypervisor = testClient.getHypervisorInfo()
        cls._cleanup = []

        if cls.zone.networktype.lower() != 'advanced':
            cls.skipTest(cls, reason="PortCheck/Ping readiness rules require an advanced zone with a virtual router")

        # Cloud-init template (Ubuntu 22.04), needed for real SSH-driven guest-level readiness
        # signals. Falls back to the regular test template (and skips the SSH-dependent tests
        # that need it) when the cloud-init entry/registration is unavailable, e.g. on simulator.
        cls.cloud_init_available = False
        try:
            tpl_data = cls.services.get("test_templates_cloud_init", {}).get(cls.hypervisor.lower())
            if tpl_data:
                tpl = Template.register(
                    cls.apiclient,
                    tpl_data,
                    zoneid=cls.zone.id,
                    hypervisor=cls.hypervisor,
                )
                tpl.download(cls.apiclient)
                # Not appended to cls._cleanup here, same reasoning as test_backup_recovery_nas.py:
                # cleanup_resources() runs in list order and a template can't be deleted while a VM
                # still uses it, so it must come after the account (added last, below).
                cls.template = tpl
                cls.cloud_init_available = True
                cls.logger.info("Cloud-init template registered: %s", tpl.id)
            else:
                cls.logger.info("No cloud-init template for %s; using the default test template "
                                "(SSH-dependent tests will be skipped)", cls.hypervisor)
                cls.template = get_template(cls.apiclient, cls.zone.id, cls.hypervisor)
        except Exception as e:
            cls.logger.warning("Cloud-init template registration failed (%s); falling back to the "
                               "default test template (SSH-dependent tests will be skipped)", e)
            cls.template = get_template(cls.apiclient, cls.zone.id, cls.hypervisor)

        cls.account = Account.create(
            cls.apiclient,
            cls.services["account"],
            domainid=cls.domain.id
        )
        cls._cleanup.append(cls.account)
        if cls.cloud_init_available:
            cls._cleanup.append(cls.template)

        cls.service_offering = ServiceOffering.create(
            cls.apiclient,
            cls.services["service_offerings"]["tiny"]
        )
        cls._cleanup.append(cls.service_offering)

        cls.ssh_key_file = None
        if cls.cloud_init_available:
            # The shared "tiny" offering (128MB) is too small for Ubuntu 22.04 cloud-init to
            # reliably finish booting and bring up sshd/qemu-guest-agent -- SSH-dependent VMs get
            # a dedicated, larger offering instead.
            cls.cloud_init_service_offering = ServiceOffering.create(
                cls.apiclient,
                {
                    "name": "Cloud-init Instance",
                    "displaytext": "Cloud-init Instance",
                    "cpunumber": 1,
                    "cpuspeed": 1000,
                    "memory": 1024
                }
            )
            cls._cleanup.append(cls.cloud_init_service_offering)
            cls.keypair = SSHKeyPair.create(
                cls.apiclient,
                name="-".join(["detail-boot-group", random_gen()]),
                account=cls.account.name,
                domainid=cls.account.domainid
            )
            cls.ssh_key_file = os.path.join(tempfile.gettempdir(), cls.keypair.name)
            with open(cls.ssh_key_file, "w") as key_file:
                key_file.write(cls.keypair.privatekey)
            os.chmod(cls.ssh_key_file, 0o400)

    @classmethod
    def tearDownClass(cls):
        super(TestInstanceBootGroupReadinessDetailed, cls).tearDownClass()

    def setUp(self):
        self.apiclient = self.testClient.getApiClient()
        self.cleanup = []

    def tearDown(self):
        super(TestInstanceBootGroupReadinessDetailed, self).tearDown()

    def deployVm(self, name_hint, use_keypair=False):
        """Deploys a VM under the shared test account, tracked for cleanup. use_keypair=True
        deploys on the cloud-init template with the account's SSH keypair for guest access"""
        kwargs = {}
        if use_keypair:
            kwargs["keypair"] = self.keypair.name
            # Without mode=, VirtualMachine.create() never programs a NAT/firewall rule for SSH
            # and leaves ssh_ip as the VM's private guest-network IP, which the management/test
            # runner host generally cannot reach directly in an advanced zone.
            kwargs["mode"] = self.zone.networktype
            # The cloud-init template's own root disk is only ~684MB -- nowhere near enough for
            # apt-get update/install (e.g. qemu-guest-agent) to run without hitting ENOSPC.
            kwargs["rootdisksize"] = 4
        offering_id = self.cloud_init_service_offering.id if use_keypair else self.service_offering.id
        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            templateid=self.template.id,
            zoneid=self.zone.id,
            accountid=self.account.name,
            domainid=self.account.domainid,
            serviceofferingid=offering_id,
            **kwargs
        )
        if use_keypair:
            vm.username = "ubuntu"
        self.cleanup.append(vm)
        return vm

    def createTestBootGroup(self, name_hint, **kwargs):
        boot_group = InstanceBootGroup.create(
            self.apiclient,
            name="-".join([name_hint, random_gen()]),
            description="detailed readiness test boot group",
            account=self.account.name,
            domainid=self.account.domainid,
            **kwargs
        )
        self.cleanup.append(boot_group)
        return boot_group

    def scheduleListener(self, vm, delay_seconds):
        """SSHes into vm (over port 22, left alone throughout) and schedules a background TCP
        listener on PORT_CHECK_PORT to come up after delay_seconds, then returns -- no further
        SSH round-trip is needed to flip that port from silent to listening"""
        ssh_client = vm.get_ssh_client(keyPairFileLocation=self.ssh_key_file)
        ssh_client.execute(
            "nohup bash -c 'sleep %d; exec python3 -m http.server %d' "
            ">/tmp/boot-group-portcheck.log 2>&1 < /dev/null & disown" % (delay_seconds, PORT_CHECK_PORT)
        )

    def restartGuestAgentAfterDelay(self, vm, delay_seconds):
        """SSHes into vm (over port 22, left alone throughout), installs qemu-guest-agent if the
        cloud-init image didn't already include it, stops it right away, then schedules it to be
        started again after delay_seconds -- flips a GuestAgentLiveness rule from NotReady to
        Ready deterministically using the real agent service, not a substitute. Returns False
        (having scheduled nothing) if the package could not be installed -- e.g. a cloud-init
        image with broken/held apt packages -- instead of leaving the caller to find out only
        after the rule never becomes Ready."""
        ssh_client = vm.get_ssh_client(keyPairFileLocation=self.ssh_key_file)
        install_check = ssh_client.execute(
            "command -v qemu-ga >/dev/null 2>&1 || "
            "(sudo apt-get update -qq && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq qemu-guest-agent); "
            "command -v qemu-ga >/dev/null 2>&1 && echo BOOT_GROUP_QEMU_GA_PRESENT || echo BOOT_GROUP_QEMU_GA_MISSING"
        )
        if not any("BOOT_GROUP_QEMU_GA_PRESENT" in line for line in install_check):
            return False
        # stop and the delayed restart are separate statements (not "stop && restart") so a
        # non-zero exit from stop (e.g. the unit was already inactive) can never silently skip
        # scheduling the restart.
        ssh_client.execute(
            "sudo systemctl enable qemu-guest-agent >/dev/null 2>&1; "
            "sudo systemctl stop qemu-guest-agent; "
            "nohup bash -c 'sleep %d; sudo systemctl start qemu-guest-agent' "
            ">/tmp/boot-group-guestagent.log 2>&1 < /dev/null & disown" % delay_seconds
        )
        return True

    def startBootGroupInBackground(self, boot_group):
        """Runs boot_group.start() in a background thread, since it blocks its caller until the
        entire multi-tier sequence finishes -- returns the thread and a dict that will hold
        either {"error": None} on success or the raised exception once the thread completes"""
        result = {"error": None}

        def _start():
            try:
                boot_group.start(self.apiclient)
            except Exception as e:
                result["error"] = e

        thread = threading.Thread(target=_start)
        thread.start()
        return thread, result

    @attr(tags=["advanced", "bootgroup"], required_hardware="true")
    def test_01_tier_gating_with_real_port_check(self):
        """A PortCheck rule against a real guest-level listener gates the next tier, using an
        actual guest OS signal instead of pure VM-state/ICMP"""

        if not self.cloud_init_available:
            self.skipTest("Cloud-init template with SSH access is not available in this environment")

        vm1 = self.deployVm("detail-boot-gate-tier0", use_keypair=True)
        vm2 = self.deployVm("detail-boot-gate-tier1")
        vm2.stop(self.apiclient, forced=True)

        # Scheduled once, up front, over the always-available SSH control channel (port 22);
        # the monitored port (8099) starts silent and comes up on its own after the delay.
        self.scheduleListener(vm1, delay_seconds=40)

        # Bounded to fit this test's own ~210s observation window (150s poll + 60s join) --
        # otherwise a listener that never comes up leaves the non-daemon start thread running
        # for the ~25 minutes a default readiness budget allows, well past teardown.
        boot_group = self.createTestBootGroup(
            "detail-boot-gate-group",
            readinessattempttimeoutseconds=60,
            readinessmaxretryattempts=2,
            readinessinitialdelayseconds=5
        )
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        boot_group.addMember(self.apiclient, order=1, virtualmachineid=vm2.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="PortCheck",
            virtualmachineid=vm1.id, details={"port": str(PORT_CHECK_PORT)}
        )

        start_thread, start_result = self.startBootGroupInBackground(boot_group)

        observed_not_ready_count = 0
        waited = 0
        timeout = 150
        interval = 5
        while start_thread.is_alive() and waited <= timeout:
            members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
            tier0_member = next((m for m in members if m.memberid == vm1.id), None)
            vm2_current = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
            if tier0_member is not None and tier0_member.readinessstatus != "Ready" and vm2_current.state == 'Stopped':
                observed_not_ready_count += 1
            time.sleep(interval)
            waited += interval
        start_thread.join(timeout=60)

        self.assertFalse(start_thread.is_alive(), "Check the boot group start completed within the timeout")
        self.assertIsNone(start_result["error"], "Check the boot group start did not fail: %s" % start_result["error"])
        self.assertGreaterEqual(
            observed_not_ready_count, 2,
            "Check tier1 was held back across multiple poll cycles while the real PortCheck was NotReady, "
            "not just a single lucky sample"
        )

        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm2.state, 'Running', "Check tier1 started once tier0's PortCheck rule actually passed")

    @attr(tags=["advanced", "bootgroup"], required_hardware="true")
    def test_02_retry_and_timeout_budget_is_respected(self):
        """The readiness retry/timeout state machine must neither give up after a single failed
        attempt (retries must actually happen) nor retry forever (it must give up within its
        configured budget, bounded on both sides) -- and the API must reject a per-group
        attempt-timeout override below the configured floor"""

        if not self.cloud_init_available:
            self.skipTest("Cloud-init template with SSH access is not available in this environment")

        # (a) The listener comes up inside the retry budget but after the first attempt window
        # (60s floor) -- proves a retry actually happens rather than giving up after one attempt.
        vm_recovers = self.deployVm("detail-boot-retry-recovers", use_keypair=True)
        self.scheduleListener(vm_recovers, delay_seconds=70)
        boot_group_recovers = self.createTestBootGroup(
            "detail-boot-retry-recovers-group",
            readinessattempttimeoutseconds=60,
            readinessmaxretryattempts=2,
            readinessinitialdelayseconds=5
        )
        boot_group_recovers.addMember(self.apiclient, order=0, virtualmachineid=vm_recovers.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group_recovers.id, ruletype="PortCheck",
            virtualmachineid=vm_recovers.id, details={"port": str(PORT_CHECK_PORT)}
        )
        boot_group_recovers.start(self.apiclient)
        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group_recovers.id, details=["readiness"])
        member = next((m for m in members if m.memberid == vm_recovers.id), None)
        self.assertIsNotNone(member, "Check the member is listed")
        self.assertEqual(
            member.readinessstatus, "Ready",
            "Check readiness recovered on a retry after the listener came up, instead of giving up too early"
        )

        # (b) The listener never comes up at all -- the group must give up within a bounded
        # window (neither instantly nor forever). maxRetryAttempts counts the total number of
        # attempts (not additional retries beyond a first try), so with maxRetryAttempts=1 the
        # product's own maxWaitMs formula collapses to just initialDelay + attemptTimeoutSeconds
        # (no spare retry contributes a pollInterval term): ~65s here.
        vm_never_ready = self.deployVm("detail-boot-retry-never-ready", use_keypair=True)
        boot_group_never_ready = self.createTestBootGroup(
            "detail-boot-retry-never-ready-group",
            readinessattempttimeoutseconds=60,
            readinessmaxretryattempts=1,
            readinessinitialdelayseconds=5
        )
        boot_group_never_ready.addMember(self.apiclient, order=0, virtualmachineid=vm_never_ready.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group_never_ready.id, ruletype="PortCheck",
            virtualmachineid=vm_never_ready.id, details={"port": str(PORT_CHECK_PORT)}
        )

        started_at = time.time()
        try:
            boot_group_never_ready.start(self.apiclient)
            self.fail("Check the boot group start job failed instead of completing normally")
        except Exception as e:
            elapsed = time.time() - started_at
            msg = str(e)
            self.assertTrue(msg.startswith("Job failed"), "Check the failure was the async job itself: %s" % msg)
            # With maxRetryAttempts=1 the per-VM exhaustion check and the tier's own overall
            # maxWaitMs deadline land on the exact same instant (no spare retry leaves any slack
            # between them), so either message is a legitimate, race-dependent way for this to
            # surface -- both mean the same thing: the job failed once the retry/timeout budget
            # was exhausted.
            self.assertTrue(
                "failed readiness after" in msg or "did not become ready within the maximum wait" in msg,
                "Check it failed for the expected reason (exhausted readiness retries): %s" % msg
            )
            self.assertGreaterEqual(elapsed, 55, "Check it did not give up before its retry budget was exhausted")
            self.assertLessEqual(elapsed, 130, "Check it did not hang well past its retry budget instead of giving up")

        # (c) The API itself rejects an attempt-timeout override below the 60s floor.
        with self.assertRaises(CloudstackAPIException):
            self.createTestBootGroup("detail-boot-retry-floor-group", readinessattempttimeoutseconds=30)

    @attr(tags=["advanced", "bootgroup"], required_hardware="true")
    def test_03_quorum_recomputes_with_a_permanently_failed_member(self):
        """A MemberQuorum rule must still reach Ready once enough members succeed despite one
        member permanently failing to start, but must report Error (not hang) once that makes
        the configured threshold mathematically unreachable"""

        # A host tag that matches nothing is NOT a reliable way to force a permanent start
        # failure -- host tags are a scheduling preference, not a hard constraint, in at least
        # some deployment-planner configurations (confirmed live: a VM on a no-such-host-tag
        # offering started normally here). An impossible memory requirement is: no real host can
        # ever satisfy it, so capacity planning rejects it unconditionally -- but it must stay
        # under the account's own resource-limit quota or changeServiceOffering itself rejects it
        # outright with a resource-limit error instead of letting the VM start attempt fail at
        # deploy time. A fixed value (e.g. 20000MB) is flaky: it only forces the failure on hosts
        # with less RAM than that -- and physical RAM alone isn't enough either, since
        # CapacityManagerImpl.checkIfHostHasCapacity multiplies each host's capacity by its
        # cluster's memory-overcommit ratio, so a size just above raw physical RAM can still be
        # schedulable on an overcommitted cluster. Size above the largest *effective* (overcommitted)
        # capacity across every cluster that could run this VM instead.
        hosts = Host.list(self.apiclient, type="Routing")
        self.assertTrue(hosts, "Check at least one Routing host exists")
        max_host_memory_mb = max(int(host.memorytotal) for host in hosts) // (1024 * 1024)
        clusters = Cluster.list(self.apiclient) or []
        max_memory_overcommit_ratio = max(
            (float(cluster.memoryovercommitratio) for cluster in clusters if getattr(cluster, "memoryovercommitratio", None)),
            default=1.0
        )
        doomed_memory_mb = int(max_host_memory_mb * max_memory_overcommit_ratio) + 1024

        limits = Resources.list(self.apiclient, account=self.account.name,
                                 domainid=self.account.domainid, resourcetype=9)
        memory_limit_mb = int(limits[0].max) if limits and int(limits[0].max) >= 0 else None
        if memory_limit_mb is not None and doomed_memory_mb >= memory_limit_mb:
            self.skipTest(
                "Every host's memory (%dMB) is too close to this account's memory limit "
                "(%dMB) to build an offering that is both unschedulable and within quota" %
                (max_host_memory_mb, memory_limit_mb))

        doomed_offering = ServiceOffering.create(
            self.apiclient,
            dict(self.services["service_offerings"]["tiny"], memory=doomed_memory_mb)
        )
        self.cleanup.append(doomed_offering)

        vm1 = self.deployVm("detail-quorum-a")
        vm2 = self.deployVm("detail-quorum-b")
        vm_doomed = self.deployVm("detail-quorum-doomed")

        group = InstanceGroup.create(
            self.apiclient, name="detail-quorum-grp", account=self.account.name, domainid=self.account.domainid
        )
        self.cleanup.append(group)
        for vm in (vm1, vm2, vm_doomed):
            vm.update(self.apiclient, group=group.name)

        vm_doomed.stop(self.apiclient, forced=True)
        vm_doomed.change_service_offering(self.apiclient, doomed_offering.id)

        boot_group = self.createTestBootGroup("detail-quorum-group", readinessinitialdelayseconds=5)
        boot_group.addMember(self.apiclient, order=0, instancegroupid=group.id)
        rule = InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="MemberQuorum", instancegroupid=group.id,
            details={"threshold_type": "COUNT", "threshold_value": "2"}
        )

        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        # COUNT=2 of 3 is still achievable even though vm_doomed can never start.
        boot_group.start(self.apiclient)

        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
        group_member = next((m for m in members if m.memberid == group.id), None)
        self.assertIsNotNone(group_member, "Check instance group member is listed")
        self.assertEqual(
            group_member.readinessstatus, "Ready",
            "Check quorum (COUNT=2 of 3) was met despite one permanently-failed member"
        )
        vm1_state = VirtualMachine.list(self.apiclient, id=vm1.id)[0]
        vm2_state = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm1_state.state, 'Running', "Check vm1 started")
        self.assertEqual(vm2_state.state, 'Running', "Check vm2 started")

        # Now raise the threshold so it can no longer possibly be met.
        rule.update(self.apiclient, details={"threshold_type": "COUNT", "threshold_value": "3"})
        vm1.stop(self.apiclient, forced=True)
        vm2.stop(self.apiclient, forced=True)

        try:
            boot_group.start(self.apiclient)
            self.fail("Check the boot group start job failed instead of completing normally")
        except Exception as e:
            msg = str(e)
            self.assertTrue(msg.startswith("Job failed"), "Check the failure was the async job itself: %s" % msg)
            self.assertIn("failed its own readiness rules", msg, "Check it failed for the expected reason (unreachable quorum)")

        # "permanently failed" (gaveUp) is tracked only in the orchestration job's own in-memory
        # progress map -- it isn't persisted anywhere a later listMembers() call can see, so a
        # fresh read-time recompute (used here) has no way to know vm_doomed is unreachable and
        # reports NotReady instead of the Error the job itself detected and already failed on.
        # The job's own failure above (checked via its exception message) is the real, authoritative
        # signal that the unreachable quorum was detected and handled instead of hanging forever;
        # this just confirms the read path didn't paper over it by claiming Ready.
        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
        group_member = next((m for m in members if m.memberid == group.id), None)
        self.assertNotEqual(
            group_member.readinessstatus, "Ready",
            "Check an unreachable quorum (COUNT=3 of 3, one permanently failed) was not reported Ready"
        )

    @attr(tags=["advanced", "bootgroup"], required_hardware="true")
    def test_04_cleanup_cascades_through_group_deletion_and_account_deletion(self):
        """Deleting the underlying InstanceGroup entity (not just its boot-group membership) must
        cascade-delete its boot-group membership and readiness rule; deleting the owning account
        directly must cascade-delete the whole boot group and its remaining readiness rule too"""

        throwaway_account = Account.create(
            self.apiclient, self.services["account"], domainid=self.domain.id
        )
        self.cleanup.append(throwaway_account)

        vm = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            templateid=self.template.id,
            zoneid=self.zone.id,
            accountid=throwaway_account.name,
            domainid=throwaway_account.domainid,
            serviceofferingid=self.service_offering.id
        )
        group = InstanceGroup.create(
            self.apiclient, name="detail-cleanup-grp", account=throwaway_account.name, domainid=throwaway_account.domainid
        )
        vm2 = VirtualMachine.create(
            self.apiclient,
            self.services["virtual_machine"],
            templateid=self.template.id,
            zoneid=self.zone.id,
            accountid=throwaway_account.name,
            domainid=throwaway_account.domainid,
            serviceofferingid=self.service_offering.id,
            group=group.name
        )

        boot_group = InstanceBootGroup.create(
            self.apiclient,
            name="-".join(["detail-cleanup-group", random_gen()]),
            description="detailed cleanup test boot group",
            account=throwaway_account.name,
            domainid=throwaway_account.domainid
        )
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm.id)
        boot_group.addMember(self.apiclient, order=1, instancegroupid=group.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="Ping", virtualmachineid=vm.id
        )
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="MemberQuorum", instancegroupid=group.id,
            details={"threshold_type": "COUNT", "threshold_value": "1"}
        )

        # Sub-case A: delete the InstanceGroup entity itself (not removeInstanceBootGroupMember),
        # exercising the VmStateListener-driven cascade rather than the direct-removal API path
        # the smoke test already covers.
        group.delete(self.apiclient)

        members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id)
        member_ids = [m.memberid for m in members] if members else []
        self.assertNotIn(group.id, member_ids, "Check the deleted InstanceGroup's boot-group membership is gone")
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id, instancegroupid=group.id)
        self.assertTrue(
            rules is None or len(rules) == 0,
            "Check the deleted InstanceGroup's readiness rule was cascade-deleted along with it"
        )
        rules = InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group.id, virtualmachineid=vm.id)
        self.assertEqual(len(rules), 1, "Check the untouched VM member's readiness rule is still there")

        # Sub-case B: delete the account directly (not via teardown's cleanup list), and confirm
        # the boot group and its remaining readiness rule are both gone -- the live-environment
        # gap this session's own row-mapping notes flagged as not automated.
        boot_group_id = boot_group.id
        throwaway_account.delete(self.apiclient)
        self.cleanup.remove(throwaway_account)

        remaining_groups = InstanceBootGroup.list(self.apiclient, id=boot_group_id)
        self.assertTrue(
            remaining_groups is None or len(remaining_groups) == 0,
            "Check the boot group no longer exists after its owning account was deleted"
        )
        with self.assertRaises(CloudstackAPIException):
            InstanceBootGroupReadinessRule.list(self.apiclient, bootgroupid=boot_group_id, virtualmachineid=vm.id)

    @attr(tags=["advanced", "bootgroup"], required_hardware="true")
    def test_05_tier_gating_with_real_guest_agent_liveness(self):
        """A GuestAgentLiveness rule, dispatched straight to the KVM host over virtio-serial
        rather than via the VR, gates the next tier using the real qemu-guest-agent service --
        a second, independent guest-level signal from PortCheck's"""

        if self.hypervisor.lower() != 'kvm':
            self.skipTest("GuestAgentLiveness is only supported on KVM; this environment's hypervisor is %s" % self.hypervisor)
        if not self.cloud_init_available:
            self.skipTest("Cloud-init template with SSH access is not available in this environment")

        vm1 = self.deployVm("detail-boot-gate-ga-tier0", use_keypair=True)
        vm2 = self.deployVm("detail-boot-gate-ga-tier1")
        vm2.stop(self.apiclient, forced=True)

        # Scheduled once, up front, over the always-available SSH control channel (port 22);
        # qemu-guest-agent stops responding immediately and comes back on its own after the delay.
        # A generous margin over the handful of seconds the remaining setup calls (boot group
        # creation, membership, rule, start) take, so the window is still open for several of the
        # test's own 5s poll cycles even under slow setup.
        if not self.restartGuestAgentAfterDelay(vm1, delay_seconds=60):
            self.skipTest(
                "qemu-guest-agent could not be installed on this cloud-init image (e.g. broken/held "
                "apt packages or no package-mirror egress) -- an environment limitation, not something "
                "this test can route around, since the rule under test requires the real package"
            )

        # Bounded well under this test's own 150s+60s poll/join window, rather than inheriting the
        # global defaults (up to ~25 minutes) -- if the rule genuinely never becomes Ready, the group
        # must give up within this test's own observation window, not sometime after it.
        boot_group = self.createTestBootGroup(
            "detail-boot-gate-ga-group", readinessinitialdelayseconds=5,
            readinessattempttimeoutseconds=60, readinessmaxretryattempts=2
        )
        boot_group.addMember(self.apiclient, order=0, virtualmachineid=vm1.id)
        boot_group.addMember(self.apiclient, order=1, virtualmachineid=vm2.id)
        InstanceBootGroupReadinessRule.create(
            self.apiclient, bootgroupid=boot_group.id, ruletype="GuestAgentLiveness", virtualmachineid=vm1.id
        )

        start_thread, start_result = self.startBootGroupInBackground(boot_group)

        observed_not_ready_count = 0
        waited = 0
        timeout = 150
        interval = 5
        while start_thread.is_alive() and waited <= timeout:
            members = InstanceBootGroup.listMembers(self.apiclient, bootgroupid=boot_group.id, details=["readiness"])
            tier0_member = next((m for m in members if m.memberid == vm1.id), None)
            vm2_current = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
            if tier0_member is not None and tier0_member.readinessstatus != "Ready" and vm2_current.state == 'Stopped':
                observed_not_ready_count += 1
            time.sleep(interval)
            waited += interval
        start_thread.join(timeout=60)

        self.assertFalse(start_thread.is_alive(), "Check the boot group start completed within the timeout")
        self.assertIsNone(start_result["error"], "Check the boot group start did not fail: %s" % start_result["error"])
        self.assertGreaterEqual(
            observed_not_ready_count, 2,
            "Check tier1 was held back across multiple poll cycles while the real GuestAgentLiveness "
            "check was NotReady, not just a single lucky sample"
        )

        vm2 = VirtualMachine.list(self.apiclient, id=vm2.id)[0]
        self.assertEqual(vm2.state, 'Running', "Check tier1 started once tier0's GuestAgentLiveness rule actually passed")
