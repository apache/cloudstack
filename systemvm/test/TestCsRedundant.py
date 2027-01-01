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

import errno
import os
import shutil
import tempfile
import unittest
import mock
from cs import CsRedundant as redmod
from cs.CsRedundant import CsRedundant
from cs.CsConfig import CsConfig
from cs.CsDatabag import CsCmdLine
from cs.CsFile import CsFile
from cs import CsHelper
import merge

TEMPLATES_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "debian", "opt", "cloud", "templates")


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


class TestCsRedundantOn(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        self.tmpdir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmpdir)
        self.templates = os.path.join(self.tmpdir, "templates")
        shutil.copytree(TEMPLATES_DIR, self.templates)
        os.mkdir(os.path.join(self.tmpdir, "root"))
        self.conntrackd_conf = os.path.join(self.tmpdir, "conntrackd.conf")
        self.conntrackd_templ = os.path.join(self.templates, "conntrackd.conf.templ")
        with open(self.conntrackd_templ) as f:
            self.conntrackd_templ_content = f.read()

        real_copy_if_needed = CsHelper.copy_if_needed
        patchers = [
            mock.patch.object(CsRedundant, "CS_TEMPLATES_DIR", self.templates),
            mock.patch.object(CsRedundant, "CS_RAMDISK_DIR", self.tmpdir),
            mock.patch.object(CsRedundant, "CS_ROUTER_DIR", os.path.join(self.tmpdir, "rrouter")),
            mock.patch.object(CsRedundant, "KEEPALIVED_CONF", os.path.join(self.tmpdir, "keepalived.conf")),
            mock.patch.object(CsRedundant, "CONNTRACKD_CONF", self.conntrackd_conf),
            # Files at fixed paths outside the patched directories go to tmpdir/root
            mock.patch.object(redmod, "CsFile", side_effect=lambda f: CsFile(self.local(f))),
            mock.patch.object(redmod.CsHelper, "copy_if_needed",
                              side_effect=lambda src, dest: real_copy_if_needed(src, self.local(dest))),
            mock.patch.object(redmod.CsHelper, "execute", return_value=["state UP"]),
            mock.patch.object(redmod.CsHelper, "mount_tmpfs"),
            mock.patch.object(redmod, "CsDevice"),
            mock.patch.object(redmod, "CsProcess"),
        ]
        for p in patchers:
            p.start()
            self.addCleanup(p.stop)
        redmod.CsProcess.return_value.find.return_value = False

        guest = mock.Mock()
        guest.is_guest.return_value = True
        guest.needs_vrrp.return_value = False
        guest.get_device.return_value = "eth2"
        guest.get_ip.return_value = "10.1.1.1"
        # Skip __init__, which reads the router configuration from disk
        self.red = CsRedundant.__new__(CsRedundant)
        self.red.config = mock.Mock()
        self.red.cl = mock.Mock()
        self.red.cl.get_name.return_value = "r-1-VM"
        self.red.cl.get_advert_int.return_value = "1"
        self.red.cl.get_router_password.return_value = "password"
        self.red.cl.is_primary.return_value = False
        self.red.address = mock.Mock()
        self.red.address.get_guest_if.return_value = guest
        self.red.address.get_interfaces.return_value = [guest]
        self.red.address.get_control_if.return_value.get_ip.return_value = "169.254.0.10"

    def local(self, path):
        if path.startswith(self.tmpdir):
            return path
        return os.path.join(self.tmpdir, "root", os.path.basename(path))

    def assert_template_unchanged(self):
        with open(self.conntrackd_templ) as f:
            self.assertEqual(self.conntrackd_templ_content, f.read())
        self.assertEqual(sorted(os.listdir(TEMPLATES_DIR)), sorted(os.listdir(self.templates)))

    @mock.patch.object(redmod.CsHelper, "service")
    def test_writes_conntrackd_conf_and_keeps_template(self, mock_service):
        self.red._redundant_on()
        with open(self.conntrackd_conf) as f:
            conf = f.read()
        self.assertIn("IPv4_interface 10.1.1.1", conf)
        self.assertIn("Interface eth2", conf)
        self.assertIn("IPv4_address 169.254.0.10", conf)
        self.assert_template_unchanged()
        mock_service.assert_any_call("conntrackd", "restart")
        mock_service.assert_any_call("keepalived", "restart")

    @mock.patch.object(redmod.CsHelper, "service")
    def test_stops_when_conntrackd_conf_cannot_be_replaced(self, mock_service):
        with open(self.conntrackd_conf, "w") as f:
            f.write("old\n")
        real_replace = os.replace

        def replace(src, dest):
            if dest == self.conntrackd_conf:
                raise PermissionError(errno.EPERM, "Operation not permitted")
            real_replace(src, dest)

        with mock.patch("os.replace", side_effect=replace):
            with self.assertRaises(PermissionError):
                self.red._redundant_on()
        with open(self.conntrackd_conf) as f:
            self.assertEqual("old\n", f.read())
        self.assert_template_unchanged()
        mock_service.assert_not_called()
        with open(os.path.join(self.tmpdir, "keepalived.conf")) as f, \
                open(os.path.join(self.templates, "keepalived.conf.templ")) as t:
            self.assertEqual(t.read(), f.read())

    @mock.patch.object(redmod.CsHelper, "service")
    @mock.patch("shutil.copy2", side_effect=OSError(errno.ENOSPC, "No space left on device"))
    def test_stops_when_a_template_cannot_be_copied(self, mock_copy, mock_service):
        with self.assertRaises(OSError):
            self.red._redundant_on()
        self.assertEqual([], os.listdir(os.path.join(self.tmpdir, "rrouter")))
        self.assertFalse(os.path.exists(self.conntrackd_conf))
        self.assert_template_unchanged()
        mock_service.assert_not_called()


if __name__ == '__main__':
    unittest.main()
