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

import os
import shutil
import tempfile
import unittest
import mock
from cs import CsLoadBalancer as lbmod
import configure
import merge


class TestCsLoadBalancer(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        self.tmpdir = tempfile.mkdtemp()
        self.conf_t = os.path.join(self.tmpdir, "haproxy.cfg.new")
        self.conf_p = os.path.join(self.tmpdir, "haproxy.cfg")
        with open(self.conf_p, "w") as f:
            f.write("global\n    old\n")
        patchers = [
            mock.patch.object(lbmod, "HAPROXY_CONF_T", self.conf_t),
            mock.patch.object(lbmod, "HAPROXY_CONF_P", self.conf_p),
            mock.patch.object(lbmod.CsLoadBalancer, "_verify_haproxy_config", return_value=""),
            mock.patch.object(lbmod, "CsProcess"),
        ]
        for p in patchers:
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(shutil.rmtree, self.tmpdir)

        # Skip CsDataBag.__init__, which loads the databag from disk
        self.lb = lbmod.CsLoadBalancer.__new__(lbmod.CsLoadBalancer)
        self.lb.config = mock.Mock()
        self.lb.config.get_fw.return_value = []
        self.lb.dbag = {"config": [{
            "configuration": ["global\n    new"],
            "add_rules": ["10.1.1.1:80"],
            "remove_rules": [],
            "stat_rules": [],
        }]}

    @mock.patch.object(lbmod.CsHelper, "service")
    def test_process_installs_new_config_and_reloads(self, mock_service):
        self.lb.process()
        with open(self.conf_p) as f:
            self.assertEqual("global\n    new\n", f.read())
        self.assertEqual(1, mock_service.call_count)
        self.assertEqual(1, len(self.lb.config.get_fw.return_value))

    @mock.patch.object(lbmod.CsHelper, "service")
    @mock.patch("os.replace", side_effect=PermissionError(1, "Operation not permitted"))
    def test_process_fails_when_config_cannot_be_installed(self, mock_replace, mock_service):
        with self.assertRaises(PermissionError):
            self.lb.process()
        mock_replace.assert_called_once()
        self.assertEqual(self.conf_p, mock_replace.call_args[0][1])
        mock_service.assert_not_called()
        self.assertEqual(1, len(self.lb.config.get_fw.return_value))
        with open(self.conf_p) as f:
            self.assertEqual("global\n    old\n", f.read())


class TestIpTablesExecutorLoadBalancerError(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        for name in ["CsAcl", "CsIpv6Firewall", "CsForwardingRules", "CsSite2SiteVpn", "CsRemoteAccessVpn", "CsNetfilters"]:
            p = mock.patch.object(configure, name)
            setattr(self, name, p.start())
            self.addCleanup(p.stop)
        p = mock.patch.object(configure.CsHelper, "save_iptables")
        self.save_iptables = p.start()
        self.addCleanup(p.stop)

    @mock.patch.object(configure, "CsLoadBalancer")
    def test_firewall_is_applied_before_a_load_balancer_error_is_raised(self, mock_lb):
        mock_lb.return_value.process.side_effect = PermissionError(1, "Operation not permitted")
        with self.assertRaises(PermissionError):
            configure.IpTablesExecutor(mock.Mock()).process()
        self.CsAcl.return_value.flushAllIpv6Rules.assert_called_once()
        self.CsNetfilters.return_value.compare.assert_called_once()
        self.assertEqual(2, self.CsNetfilters.return_value.apply_ip6_rules.call_count)
        self.assertEqual(3, self.save_iptables.call_count)


if __name__ == '__main__':
    unittest.main()
