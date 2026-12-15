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
import sys
import tempfile
import unittest
import mock
import configure
import merge


class TestConverge(unittest.TestCase):

    def setUp(self):
        self.dpath = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dpath)
        patcher = mock.patch.object(merge.DataBag, "DPATH", self.dpath)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.argv = ["update_config.py", "load_balancer.json.d1b3"]
        self.write("loadbalancer.json", "old")
        self.bags_before = merge.DataBag.read_all()
        # The merge of the incoming file
        self.write("loadbalancer.json", "new")

    def write(self, name, data):
        with open(os.path.join(self.dpath, name), "w") as f:
            f.write(data)

    def read(self, name):
        with open(os.path.join(self.dpath, name)) as f:
            return f.read()

    @mock.patch("subprocess.call")
    @mock.patch.object(configure, "main", return_value=0)
    def test_success_keeps_new_bags(self, mock_main, mock_call):
        self.assertEqual(0, configure.converge(self.argv, self.bags_before))
        mock_call.assert_not_called()
        self.assertEqual("new", self.read("loadbalancer.json"))

    @mock.patch("subprocess.call", return_value=0)
    @mock.patch.object(configure, "main", side_effect=PermissionError(1, "Operation not permitted"))
    def test_failure_restores_bags_and_converges_again(self, mock_main, mock_call):
        with self.assertRaises(PermissionError):
            configure.converge(self.argv, self.bags_before)
        self.assertEqual("old", self.read("loadbalancer.json"))
        mock_call.assert_called_once_with([sys.executable, os.path.abspath(configure.__file__), "load_balancer.json.d1b3"])

    @mock.patch("subprocess.call", return_value=0)
    @mock.patch.object(configure, "main", side_effect=SystemExit(1))
    def test_exit_failure_restores_bags(self, mock_main, mock_call):
        with self.assertRaises(SystemExit):
            configure.converge(self.argv, self.bags_before)
        self.assertEqual("old", self.read("loadbalancer.json"))
        mock_call.assert_called_once()

    @mock.patch("logging.error")
    @mock.patch("subprocess.call", return_value=1)
    @mock.patch.object(configure, "main", side_effect=PermissionError(1, "Operation not permitted"))
    def test_failed_rollback_still_raises_apply_error(self, mock_main, mock_call, mock_log):
        with self.assertRaises(PermissionError):
            configure.converge(self.argv, self.bags_before)
        self.assertTrue(any("Rollback of load_balancer.json.d1b3 failed" in c[0][0] for c in mock_log.call_args_list))

    @mock.patch("logging.error")
    @mock.patch("subprocess.call")
    @mock.patch.object(configure, "main", side_effect=PermissionError(1, "Operation not permitted"))
    def test_failed_restore_still_raises_apply_error(self, mock_main, mock_call, mock_log):
        with mock.patch.object(merge.DataBag, "restore", side_effect=OSError(28, "No space left on device")):
            with self.assertRaises(PermissionError):
                configure.converge(self.argv, self.bags_before)
        mock_call.assert_not_called()
        self.assertTrue(any("No space left on device" in c[0][0] for c in mock_log.call_args_list))

    @mock.patch("subprocess.call")
    @mock.patch.object(configure, "main", side_effect=PermissionError(1, "Operation not permitted"))
    def test_failure_without_changed_bags_does_not_converge_again(self, mock_main, mock_call):
        with self.assertRaises(PermissionError):
            configure.converge(self.argv, merge.DataBag.read_all())
        mock_call.assert_not_called()

    @mock.patch("subprocess.call")
    @mock.patch.object(configure, "main", side_effect=PermissionError(1, "Operation not permitted"))
    def test_no_rollback_without_bags_before(self, mock_main, mock_call):
        with self.assertRaises(PermissionError):
            configure.converge(self.argv, None)
        self.assertEqual("new", self.read("loadbalancer.json"))
        mock_call.assert_not_called()


if __name__ == '__main__':
    unittest.main()
