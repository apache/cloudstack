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
import stat
import subprocess
import tempfile
import unittest

VR_CFG = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../debian/opt/cloud/bin/vr_cfg.sh")


class TestVrCfg(unittest.TestCase):
    """Runs vr_cfg.sh with its paths moved into a temporary directory and stub commands."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp)
        for d in ("processed", "etc", "stubs"):
            os.mkdir(os.path.join(self.tmp, d))
        with open(VR_CFG) as f:
            script = f.read()
        script = script.replace("/var/log/cloud.log", self.path("cloud.log"))
        script = script.replace("/var/cache/cloud/processed/", self.path("processed") + "/")
        script = script.replace("/etc/cloudstack/", self.path("etc") + "/")
        script = script.replace("/opt/cloud/bin/configure.py", self.path("stubs/configure.py"))
        for system_path in ("/var/log/", "/var/cache/", "/etc/cloudstack/", "/opt/cloud/"):
            self.assertNotIn(system_path, script)
        self.vr_cfg = self.path("vr_cfg.sh")
        self.write(self.vr_cfg, script)
        # configure.py stub: records its argument, fails when <tmp>/fail-<argument> exists
        self.stub("configure.py", 'echo "$1" >> %s; [ ! -e %s/fail-$1 ]' % (self.path("configured"), self.tmp))
        self.stub("logger", "true")
        self.stub("conntrackd", "true")

    def path(self, name):
        return os.path.join(self.tmp, name)

    def write(self, name, text):
        with open(name, "w") as f:
            f.write(text)
        os.chmod(name, os.stat(name).st_mode | stat.S_IEXEC)

    def stub(self, name, body):
        self.write(self.path("stubs/" + name), "#!/bin/bash\n%s\n" % body)

    def run_cfg(self, scripts):
        """Each script runs after a <file> section that creates <tmp>/file<n>"""
        cfg = self.path("VR-test.cfg")
        self.write(cfg, "#Apache CloudStack Virtual Router Config File\n<version>\n1.0\n</version>\n" +
                   "".join("<file>\n%s\n{}\n</file>\n<script>\n%s\n</script>\n" % (self.path("file%d" % n), s)
                           for n, s in enumerate(scripts)))
        env = dict(os.environ, PATH=self.path("stubs") + ":" + os.environ["PATH"])
        return subprocess.run(["bash", self.vr_cfg, "-c", cfg], env=env, capture_output=True, text=True)

    def read(self, name):
        if not os.path.exists(self.path(name)):
            return ""
        with open(self.path(name)) as f:
            return f.read()

    def test_success_exits_zero(self):
        result = self.run_cfg(["touch %s" % self.path("first"), "touch %s" % self.path("second")])
        self.assertEqual(0, result.returncode)
        self.assertTrue(os.path.exists(self.path("second")))
        self.assertEqual(["VR-test.cfg"], os.listdir(self.path("processed")))

    def test_failed_script_fails_the_batch_and_stops_it(self):
        open(self.path("etc/dhcpentry.json"), "w").close()
        result = self.run_cfg(["touch %s" % self.path("first"), "false", "touch %s" % self.path("third")])
        self.assertEqual(1, result.returncode)
        self.assertIn('VR config: execution failed: "false"', result.stderr)
        self.assertTrue(os.path.exists(self.path("first")))
        self.assertFalse(os.path.exists(self.path("third")))
        self.assertTrue(os.path.exists(self.path("file1")))
        self.assertFalse(os.path.exists(self.path("file2")))
        # The deferred entries are still applied, and the file is archived
        self.assertEqual("vm_dhcp_entry.json\n", self.read("configured"))
        self.assertEqual(["VR-test.cfg"], os.listdir(self.path("processed")))

    def test_failed_deferred_config_fails_the_batch(self):
        open(self.path("etc/dhcpentry.json"), "w").close()
        open(self.path("etc/vmdata.json"), "w").close()
        open(self.path("fail-vm_dhcp_entry.json"), "w").close()
        result = self.run_cfg(["true"])
        self.assertEqual(1, result.returncode)
        self.assertIn('VR config: execution failed: "configure.py vm_dhcp_entry.json"', result.stderr)
        # The end of the router's log follows the error
        self.assertIn("VR config: executing failed: configure.py vm_dhcp_entry.json", result.stderr)
        self.assertEqual("vm_dhcp_entry.json\nvm_metadata.json\n", self.read("configured"))


if __name__ == '__main__':
    unittest.main()
