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
from cs.CsDatabag import CsDataBag
import merge


class TestCsDatabag(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."

    def test_init(self):
        csdatabag = CsDataBag("koffie")
        self.assertTrue(csdatabag is not None)


class TestDataBagRestore(unittest.TestCase):

    def setUp(self):
        self.dpath = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dpath)
        patcher = mock.patch.object(merge.DataBag, "DPATH", self.dpath)
        patcher.start()
        self.addCleanup(patcher.stop)

    def write(self, name, data):
        with open(os.path.join(self.dpath, name), "w") as f:
            f.write(data)

    def read(self, name):
        with open(os.path.join(self.dpath, name)) as f:
            return f.read()

    def test_restore_puts_back_changed_bags_only(self):
        self.write("loadbalancer.json", "old lb")
        self.write("ips.json", "old ips")
        self.write("cmdline.json", "old cmdline")
        self.write("dhcpentry.json", "dhcp")
        bags = merge.DataBag.read_all()

        self.write("loadbalancer.json", "new lb")
        self.write("ips.json", "")
        self.write("cmdline.json", "new cmdline")
        self.write("guestnetwork.json", "new tier")

        self.assertEqual(["guestnetwork.json", "ips.json", "loadbalancer.json"], merge.DataBag.restore(bags))
        self.assertEqual("old lb", self.read("loadbalancer.json"))
        self.assertEqual("old ips", self.read("ips.json"))
        self.assertEqual("new cmdline", self.read("cmdline.json"))
        self.assertEqual("dhcp", self.read("dhcpentry.json"))
        self.assertFalse(os.path.exists(os.path.join(self.dpath, "guestnetwork.json")))
        self.assertEqual(["cmdline.json", "dhcpentry.json", "ips.json", "loadbalancer.json"], sorted(os.listdir(self.dpath)))

    def test_restore_failure_leaves_bag_and_no_temp_file(self):
        self.write("loadbalancer.json", "old lb")
        bags = merge.DataBag.read_all()
        self.write("loadbalancer.json", "new lb")

        with mock.patch("os.replace", side_effect=OSError(28, "No space left on device")):
            with self.assertRaises(OSError):
                merge.DataBag.restore(bags)
        self.assertEqual("new lb", self.read("loadbalancer.json"))
        self.assertEqual(["loadbalancer.json"], os.listdir(self.dpath))


if __name__ == '__main__':
    unittest.main()
