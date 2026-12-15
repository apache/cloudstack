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
import tempfile
import unittest
from unittest import mock
from cs.CsRedundant import CsRedundant
from cs.CsConfig import CsConfig
from cs.CsDatabag import CsCmdLine
import merge


class TestCsRedundant(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        self.cmdline = CsCmdLine("cmdline", {})

    def test_init(self):
        csconfig = CsConfig()
        csconfig.cl = self.cmdline
        csconfig.set_address()

        csredundant = CsRedundant(csconfig)
        self.assertTrue(csredundant is not None)

    def reset_bgp_commands(self, frr_conf):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "frr.conf")
            if frr_conf is not None:
                with open(path, "w") as f:
                    f.write(frr_conf)
            with mock.patch("cs.CsRedundant.FRR_CONFIG", path), mock.patch("cs.CsRedundant.CsHelper.execute") as execute:
                CsRedundant._reset_bgp_sessions(None)
        return [c.args[0] for c in execute.call_args_list]

    def test_reset_bgp_sessions_clears_when_bgp_is_configured(self):
        self.assertEqual(self.reset_bgp_commands("router bgp 64600\n"), ['timeout 5 vtysh -c "clear bgp *"'])

    def test_reset_bgp_sessions_does_nothing_without_bgp(self):
        self.assertEqual(self.reset_bgp_commands("hostname r-1-VM\n"), [])
        self.assertEqual(self.reset_bgp_commands(None), [])

    def calls_on_leaving_primary(self, transition):
        router = mock.MagicMock()
        public = mock.MagicMock()
        public.is_public.return_value = True
        public.get_device.return_value = "eth1"
        router.address.get_interfaces.return_value = [public]
        with mock.patch("cs.CsRedundant.CsHelper") as helper, mock.patch("cs.CsRedundant.CsPasswdSvc"):
            calls = mock.MagicMock()
            calls.attach_mock(router._reset_bgp_sessions, "reset_bgp")
            calls.attach_mock(helper.execute, "execute")
            transition(router)
        return [c[0] for c in calls.mock_calls]

    def test_bgp_is_cleared_before_the_public_interface_goes_down(self):
        # the peer keeps a session that is not closed until the hold time and refuses the new primary's
        for transition in (CsRedundant.set_backup, CsRedundant.set_fault):
            calls = self.calls_on_leaving_primary(transition)
            self.assertEqual(calls[:2], ["reset_bgp", "execute"])


if __name__ == '__main__':
    unittest.main()
