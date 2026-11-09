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
from cs import CsApp as appmod
from cs.CsApp import CsApp, CsApache
from cs.CsAddress import CsIP
from cs.CsConfig import CsConfig
import merge


class TestCsApp(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."

    def test_init(self):
        csconfig = CsConfig()
        csconfig.cmdline()
        csip = CsIP("eth0", csconfig)
        csapp = CsApp(csip)
        self.assertTrue(csapp is not None)

    @mock.patch.object(appmod.CsHelper, "execute2")
    @mock.patch.object(appmod, "CsFile")
    @mock.patch("os.path.isfile", return_value=False)
    @mock.patch("shutil.copy2", side_effect=OSError(errno.ENOSPC, "No space left on device"))
    def test_apache_setup_fails_when_vhost_cannot_be_created(self, mock_copy, mock_isfile, mock_csfile, mock_execute2):
        tmpdir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmpdir)
        real_mkstemp = tempfile.mkstemp
        app = CsApache(mock.Mock())
        with mock.patch("tempfile.mkstemp", side_effect=lambda prefix, dir: real_mkstemp(prefix=prefix, dir=tmpdir)):
            with self.assertRaises(OSError) as ctx:
                app.setup()
        self.assertEqual(errno.ENOSPC, ctx.exception.errno)
        mock_copy.assert_called_once()
        self.assertEqual([], os.listdir(tmpdir))
        mock_csfile.assert_not_called()
        mock_execute2.assert_not_called()


if __name__ == '__main__':
    unittest.main()
