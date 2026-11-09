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
from cs import CsVpcGuestNetwork as gnmod
import merge


class TestCsVpcGuestNetwork(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        self.tmpdir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmpdir)
        self.radvd_conf = os.path.join(self.tmpdir, "radvd.conf")
        patchers = [
            mock.patch.object(gnmod, "RADVD_CONF", self.radvd_conf),
            mock.patch.object(gnmod, "RADVD_CONF_NEW", self.radvd_conf + ".new"),
            mock.patch.object(gnmod.CsHelper, "execute", return_value=[]),
        ]
        for p in patchers:
            p.start()
            self.addCleanup(p.stop)

        # Skip CsDataBag.__init__, which loads the databag from disk
        self.gn = gnmod.CsVpcGuestNetwork.__new__(gnmod.CsVpcGuestNetwork)
        self.gn.cl = mock.Mock()
        self.gn.cl.is_redundant.return_value = False
        self.gn.dbag = {"id": "guestnetwork", "eth2": [{
            "add": True,
            "device": "eth2",
            "router_guest_ip6": "fd00:1::1",
            "router_guest_ip6_gateway": "fd00:1::1",
            "router_guest_ip6_cidr": "fd00:1::/64",
        }]}

    def read_radvd_conf(self):
        with open(self.radvd_conf) as f:
            return f.read()

    @mock.patch.object(gnmod.CsHelper, "service")
    def test_process_installs_radvd_conf_and_restarts_radvd(self, mock_service):
        self.gn.process()
        self.assertIn("interface eth2", self.read_radvd_conf())
        self.assertIn("prefix fd00:1::1/64", self.read_radvd_conf())
        mock_service.assert_called_once_with("radvd", "restart")

    @mock.patch.object(gnmod.CsHelper, "service")
    @mock.patch("os.replace", side_effect=PermissionError(1, "Operation not permitted"))
    def test_process_fails_when_radvd_conf_cannot_be_replaced(self, mock_replace, mock_service):
        with open(self.radvd_conf, "w") as f:
            f.write("old\n")
        with self.assertRaises(PermissionError):
            self.gn.process()
        mock_service.assert_not_called()
        self.assertEqual("old\n", self.read_radvd_conf())


if __name__ == '__main__':
    unittest.main()
