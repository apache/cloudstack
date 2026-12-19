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
from cs import CsHelper
import merge


class TestCsHelper(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."
        self.tmpdir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmpdir)
        self.src = os.path.join(self.tmpdir, "src")
        self.dest = os.path.join(self.tmpdir, "dest")
        with open(self.src, "w") as f:
            f.write("new\n")
        os.chmod(self.src, 0o755)

    def write_dest(self):
        with open(self.dest, "w") as f:
            f.write("old\n")

    def read_dest(self):
        with open(self.dest) as f:
            return f.read()

    @mock.patch('cs.CsHelper.subprocess')
    def test_execute(self, mock_subprocess):
        result = CsHelper.execute("/bin/false")
        self.assertTrue(result is not None)

    def test_copy_replaces_destination(self):
        self.write_dest()
        CsHelper.copy(self.src, self.dest)
        self.assertEqual("new\n", self.read_dest())
        self.assertEqual(0o755, os.stat(self.dest).st_mode & 0o777)
        self.assertEqual(["dest", "src"], sorted(os.listdir(self.tmpdir)))

    @mock.patch("shutil.copy2", side_effect=OSError(errno.ENOSPC, "No space left on device"))
    def test_copy_raises_and_keeps_destination_when_write_fails(self, mock_copy):
        self.write_dest()
        with self.assertRaises(OSError) as ctx:
            CsHelper.copy(self.src, self.dest)
        self.assertEqual(errno.ENOSPC, ctx.exception.errno)
        self.assertEqual("old\n", self.read_dest())
        self.assertEqual(["dest", "src"], sorted(os.listdir(self.tmpdir)))

    @mock.patch("os.replace", side_effect=PermissionError(errno.EPERM, "Operation not permitted"))
    def test_copy_raises_and_keeps_destination_when_it_cannot_be_replaced(self, mock_replace):
        self.write_dest()
        with self.assertRaises(PermissionError):
            CsHelper.copy(self.src, self.dest)
        self.assertEqual("old\n", self.read_dest())
        self.assertEqual(["dest", "src"], sorted(os.listdir(self.tmpdir)))

    @mock.patch("os.remove", side_effect=PermissionError(errno.EPERM, "Operation not permitted"))
    @mock.patch("shutil.copy2", side_effect=OSError(errno.ENOSPC, "No space left on device"))
    def test_copy_raises_the_copy_error_when_the_temp_file_cannot_be_removed(self, mock_copy, mock_remove):
        with self.assertRaises(OSError) as ctx:
            CsHelper.copy(self.src, self.dest)
        self.assertEqual(errno.ENOSPC, ctx.exception.errno)
        mock_remove.assert_called_once()

    def test_copy_raises_when_destination_directory_is_missing(self):
        with self.assertRaises(FileNotFoundError):
            CsHelper.copy(self.src, os.path.join(self.tmpdir, "missing", "dest"))

    def test_copy_if_needed_keeps_existing_destination(self):
        self.write_dest()
        CsHelper.copy_if_needed(self.src, self.dest)
        self.assertEqual("old\n", self.read_dest())

    @mock.patch("shutil.copy2", side_effect=OSError(errno.ENOSPC, "No space left on device"))
    def test_copy_if_needed_raises_and_leaves_no_destination(self, mock_copy):
        with self.assertRaises(OSError):
            CsHelper.copy_if_needed(self.src, self.dest)
        self.assertEqual(["src"], os.listdir(self.tmpdir))


if __name__ == '__main__':
    unittest.main()
