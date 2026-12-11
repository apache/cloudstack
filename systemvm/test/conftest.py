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
"""Shared fixtures for unit-testing the systemvm cs/ rule engine.

The cs package normally reads JSON databags from /var/cache/cloud and shells
out to ip/iptables on a live virtual router. These fixtures replace both
against in-memory fakes so the generated rule stream can be asserted without
a router:

- FakeExecutor records every command executed via CsHelper.execute/execute2.
- FakeFilesystem redirects the few config-file touches to a tmp_path.
- Databag fixtures build CsCmdLine/CsGuestNetwork/CsAddress inputs directly.
"""

import logging
import sys
import os.path

import pytest

SYSTEMVM_BIN = os.path.join(
    os.path.dirname(__file__), "..", "..", "..",
    "systemvm", "debian", "opt", "cloud", "bin")

if SYSTEMVM_BIN not in sys.path:
    sys.path.insert(0, os.path.abspath(SYSTEMVM_BIN))

# Release branches before 4.17 (e.g. the 4.16 tree at the time GH #6144 was
# filed) import cs-package modules with absolute names (from CsDatabag
# import ...), newer releases use relative ones (from .CsDatabag import ...).
# Keeping both directories importable lets the same test file run against a
# pre-fix tree to demonstrate the missing rules (the smoking gun) and against
# a fixed tree to guard the regression.
SYSTEMVM_CS = os.path.join(SYSTEMVM_BIN, "cs")
if os.path.isdir(SYSTEMVM_CS) and SYSTEMVM_CS not in sys.path:
    sys.path.append(os.path.abspath(SYSTEMVM_CS))


class FakeExecutor:
    """Records commands executed through CsHelper without touching the host."""

    def __init__(self):
        self.commands = []

    def execute(self, command):
        logging.debug("fake execute: %s", command)
        self.commands.append(command)
        return list()

    def execute2(self, command, wait=True):
        logging.debug("fake execute2: %s", command)
        self.commands.append(command)

        class _P:
            returncode = 0

            def communicate(self):
                return (b"", b"")

        return _P()

    def executed(self, needle):
        """True when a recorded command contains needle."""
        return any(needle in c for c in self.commands)


@pytest.fixture(autouse=True)
def fake_executor(monkeypatch):
    """Autouse: the rule engine shells out constantly (ip, iptables, sudo);
    every unit test runs against the recording fake, never the host."""
    from cs import CsHelper

    executor = FakeExecutor()
    monkeypatch.setattr(CsHelper, "execute", executor.execute)
    monkeypatch.setattr(CsHelper, "execute2", executor.execute2)
    return executor


@pytest.fixture(autouse=True)
def no_databag_disk_load(monkeypatch):
    """Autouse: merge.DataBag.load() reads/creates /etc/cloudstack.

    Rule generation constructs CsStaticRoutes("staticroutes", config)
    internally, which would hit the disk. All databags in these unit tests
    are injected in memory, so loading yields an empty bag; tests that
    need static routes inject them into CsStaticRoutes.dbag directly.
    """
    import merge

    def _load(self):
        self.dbag = {}

    monkeypatch.setattr(merge.DataBag, "load", _load)


@pytest.fixture
def fake_host_files(monkeypatch, tmp_path):
    """Redirect /etc and /var file accesses the rule engine performs."""
    from cs import CsHelper

    def definedinfile(filename, val):
        return False

    def updatefile(filename, val, mode):
        path = tmp_path / os.path.basename(filename)
        with open(path, "a") as handle:
            handle.write(val)

    def addifmissing(filename, val):
        path = tmp_path / os.path.basename(filename)
        if not os.path.isfile(path):
            open(path, "w").close()
        if not definedinfile(filename, val):
            updatefile(filename, val + "\n", "a")
            return True
        return False

    monkeypatch.setattr(CsHelper, "definedinfile", definedinfile)
    monkeypatch.setattr(CsHelper, "updatefile", updatefile)
    monkeypatch.setattr(CsHelper, "addifmissing", addifmissing)
    return tmp_path


def make_cmdline(dbag):
    """Build a CsCmdLine from a dict without reading /var/cache/cloud.

    dbag is the databag dict as it would load from cmdline.json: a mapping
    containing the 'config' key (and optionally 'id').
    """
    from cs.CsDatabag import CsCmdLine

    cmdline = CsCmdLine.__new__(CsCmdLine)
    cmdline.dbag = dbag
    cmdline.data = {}
    cmdline.fw = []
    cmdline.cl = None
    cmdline.config = None
    return cmdline


def make_guestnetwork(dbag=None):
    """Build a CsGuestNetwork from a dict without reading /var/cache/cloud."""
    from cs.CsDatabag import CsGuestNetwork

    guestnetwork = CsGuestNetwork.__new__(CsGuestNetwork)
    guestnetwork.dbag = dbag if dbag is not None else {"id": {"test": "unit"}}
    guestnetwork.data = {}
    guestnetwork.fw = []
    guestnetwork.cl = None
    guestnetwork.config = None
    return guestnetwork


class FakeConfig:
    """A CsConfig stand-in: rule lists plus injected cmdline/databags."""

    def __init__(self, cmdline_dbag, guestnetwork_dbag=None):
        self.fw = []
        self.nft_ipv4_acl = []
        self.nft_ipv4_fw = []
        self.nft_ipv6_acl = []
        self.nft_ipv6_fw = []
        self.cmdline_dbag = cmdline_dbag
        self.guestnetwork_dbag = guestnetwork_dbag if guestnetwork_dbag is not None else {}
        self.ips = None

    def set_address(self, dbag):
        from cs.CsAddress import CsAddress

        address = CsAddress.__new__(CsAddress)
        address.data = {}
        address.dbag = dbag
        address.fw = self.fw
        address.cl = self.cmdline()
        address.config = self
        self.ips = address
        return address

    def cmdline(self):
        return make_cmdline(self.cmdline_dbag)

    def guestnetwork(self):
        return make_guestnetwork(self.guestnetwork_dbag)

    def address(self):
        return self.ips

    def get_fw(self):
        return self.fw

    def get_nft_ipv4_acl(self):
        return self.nft_ipv4_acl

    def get_nft_ipv4_fw(self):
        return self.nft_ipv4_fw

    def is_vpc(self):
        return self.cmdline().get_type() == "vpcrouter"

    def is_router(self):
        return self.cmdline().get_type() == "router"

    def is_dhcp(self):
        return self.cmdline().get_type() == "dhcpsrvr"

    def is_routed(self):
        return self.cmdline().idata().get("is_routed", "false") == "true"

    def has_public_network(self):
        return self.cmdline().idata().get("has_public_network", "true") == "true"

    def has_dns(self):
        return True

    def has_metadata(self):
        # False keeps guest-device rule generation from dragging in the
        # apache/passwd-server machinery (CsApache.setup etc.), which is
        # outside what these rule-generation tests assert.
        return False

    def expose_dns(self):
        return False

    def use_extdns(self):
        return False

    def get_ingress_chain(self, device, ip):
        if self.is_vpc():
            return "ACL_INBOUND_%s" % device
        return "FIREWALL_%s" % ip

    def get_egress_chain(self, device, ip):
        if self.is_vpc():
            return "ACL_OUTBOUND_%s" % device
        return "FW_EGRESS_RULES"

    def get_egress_table(self):
        if self.is_vpc():
            return "mangle"
        return ""


class RuleAssert:
    """Helpers over Config.fw entries ((table, position, rule) tuples)."""

    def __init__(self, rules):
        self.rules = rules

    def find(self, needle):
        return [r for r in self.rules if needle in r[2]]


@pytest.fixture
def vpc_config(fake_host_files):
    """A VPC router: source NAT on eth1 (:180.), static NAT on eth2 (:181.).

    Mirrors the FhG 'Sammlung der Testszenarien' Scenario 1 layout: the
    source-NAT IP and the static-NAT IP live in different public subnets
    (eth2/eth3 on the router; renumbered eth1/eth2 for the VR default
    public interface numbering used by CsHelper.PUBLIC_INTERFACES).
    """
    cmdline_dbag = {
        "config": {
            "type": "vpcrouter",
            "vpccidr": "10.10.10.0/24",
            "source_nat_ip": "153.97.180.10",
            "eth0ip": "169.254.2.1",
            "redundant_router": "false",
            "domain": "unit.test",
        }
    }
    guestnetwork_dbag = {}

    ips_dbag = {
        "id": {"test": "unit"},
        "eth1": [
            {
                "device": "eth1",
                "public_ip": "153.97.180.10",
                "network": "153.97.180.0/24",
                "netmask": "255.255.255.0",
                "gateway": "153.97.180.1",
                "cidr": "153.97.180.10/24",
                "broadcast": "153.97.180.255",
                "size": "24",
                "add": True,
                "source_nat": True,
                "one_to_one_nat": False,
                "first_i_p": False,
                "nw_type": "public",
                "vif_mac_address": "06:00:00:00:00:01",
            }
        ],
        "eth2": [
            {
                "device": "eth2",
                "public_ip": "153.97.181.10",
                "network": "153.97.181.0/24",
                "netmask": "255.255.255.0",
                "gateway": "153.97.181.1",
                "cidr": "153.97.181.10/24",
                "broadcast": "153.97.181.255",
                "size": "24",
                "add": True,
                "source_nat": False,
                "one_to_one_nat": False,
                "first_i_p": False,
                "nw_type": "public",
                "vif_mac_address": "06:00:00:00:00:02",
            }
        ],
        "eth3": [
            {
                "device": "eth3",
                "public_ip": "10.10.10.1",
                "network": "10.10.10.0/24",
                "netmask": "255.255.255.0",
                "gateway": "10.10.10.1",
                "cidr": "10.10.10.1/24",
                "broadcast": "10.10.10.255",
                "size": "24",
                "add": True,
                "source_nat": False,
                "one_to_one_nat": False,
                "first_i_p": True,
                "nw_type": "guest",
                "vif_mac_address": "06:00:00:00:00:03",
            }
        ],
    }

    config = FakeConfig(cmdline_dbag, guestnetwork_dbag)
    config.set_address(ips_dbag)
    return config


@pytest.fixture
def vpc_config_private_gateway(vpc_config):
    """Extends vpc_config with a VPC private gateway on eth4.

    Two VPCs connected over private gateways, per GH #6144: guest instance in
    this VPC must reach the peer VPC subnet 10.10.20.0/24 (static route) even
    while static NAT is enabled on eth2 — the rule set must not send that
    traffic out the public interfaces.
    """
    vpc_config.ips.dbag["eth4"] = [
        {
            "device": "eth4",
            "public_ip": "10.10.30.1",
            "network": "10.10.30.0/24",
            "netmask": "255.255.255.0",
            "gateway": "10.10.30.2",
            "cidr": "10.10.30.1/24",
            "broadcast": "10.10.30.255",
            "size": "24",
            "add": True,
            "source_nat": False,
            "one_to_one_nat": False,
            "first_i_p": False,
            "nw_type": "public",
            "is_private_gateway": True,
            "vif_mac_address": "06:00:00:00:00:04",
        }
    ]
    return vpc_config


@pytest.fixture
def static_routes_bag():
    """A staticroutes databag: peer VPC subnet reachable via eth4."""
    return {
        "1": {
            "network": "10.10.20.0/24",
            "gateway": "10.10.30.2",
            "revoke": False,
        }
    }
