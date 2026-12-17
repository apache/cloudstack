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
import unittest
from cs.CsConfig import CsConfig
import merge


class TestCsConfig(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."

    def tearDown(self):
        os.environ.pop("TRACEPARENT", None)

    def test_ini(self):
        csconfig = CsConfig()
        self.assertTrue(csconfig is not None)

    def test_format_without_trace(self):
        self.assertEqual("%(asctime)s %(levelname)-8s %(message)s", CsConfig().get_format())

    def test_format_with_trace(self):
        os.environ["TRACEPARENT"] = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
        self.assertEqual("%(asctime)s %(levelname)-8s (traceid:0af7651916cd43dd8448eb211c80319c) %(message)s",
                         CsConfig().get_format())

    def test_format_ignores_malformed_trace(self):
        for value in ["00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331", "%(message)s", "00-%(x)s-b7ad6b7169203331-01",
                      "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\nX",
                      "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\n"]:
            os.environ["TRACEPARENT"] = value
            self.assertEqual("%(asctime)s %(levelname)-8s %(message)s", CsConfig().get_format())


if __name__ == '__main__':
    unittest.main()
