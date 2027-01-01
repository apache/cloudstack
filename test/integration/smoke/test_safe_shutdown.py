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

from nose.plugins.attrib import attr
from marvin.cloudstackTestCase import *
from marvin.cloudstackAPI import *
from marvin.lib.utils import *
from marvin.lib.base import *
from marvin.lib.common import *

DB_PROPERTIES = "/etc/cloudstack/management/db.properties"
DB_PROPERTIES_BACKUP = DB_PROPERTIES + ".marvin-backup"
CLUSTER_SERVLET_PORT = "cluster.servlet.port"
DEFAULT_CLUSTER_SERVLET_PORT = 9090
TEST_CLUSTER_SERVLET_PORT = 19090

class TestSafeShutdown(cloudstackTestCase):
    """
        Tests safely shutting down the Management Server
    """

    def setUp(self):
        self.apiclient = self.testClient.getApiClient()
        self.mgtSvrDetails = self.config.__dict__["mgtSvr"][0].__dict__
        self.cleanup = []

    def tearDown(self):
        self.startServer()
        super(TestSafeShutdown, self).tearDown()

    def isServerShutdown(self):
        sshClient = SshClient(
            self.mgtSvrDetails["mgtSvrIp"],
            22,
            self.mgtSvrDetails["user"],
            self.mgtSvrDetails["passwd"]
        )

        timeout = time.time() + 300
        while time.time() < timeout:
            command = "service cloudstack-management status | grep dead"
            results = sshClient.execute(command)

            if len(results) > 0 and "(dead)" in results[0] :
                return
            time.sleep(30)
        return self.fail("Management server did shut down, failing")

    def isManagementUp(self):
        try:
            self.apiclient.listInfrastructure(listInfrastructure.listInfrastructureCmd())
            return True
        except Exception:
            return False

    def startServer(self):
        """Start management server"""

        sshClient = SshClient(
                    self.mgtSvrDetails["mgtSvrIp"],
            22,
            self.mgtSvrDetails["user"],
            self.mgtSvrDetails["passwd"]
        )

        command = "service cloudstack-management start"
        sshClient.execute(command)

        #Waits for management to come up in 5 mins, when it's up it will continue
        timeout = time.time() + 300
        while time.time() < timeout:
            if self.isManagementUp() is True: return
            time.sleep(5)
        return self.fail("Management server did not come up, failing")

    def runOnServer(self, command):
        """Run a command on the management server and return its output lines"""

        sshClient = SshClient(
            self.mgtSvrDetails["mgtSvrIp"],
            22,
            self.mgtSvrDetails["user"],
            self.mgtSvrDetails["passwd"]
        )
        return sshClient.execute(command)

    def restartServer(self):
        """Stop the management server and start it again, so that it reads db.properties"""

        self.runOnServer("service cloudstack-management stop")
        self.startServer()

    def getDbProperty(self, name):
        """Return the value of a setting in db.properties, or None if it is not there"""

        lines = self.runOnServer("grep '^%s=' %s 2>/dev/null" % (name, DB_PROPERTIES))
        return lines[-1].split("=", 1)[1].strip() if lines else None

    def setClusterServletPort(self, port):
        """Set the cluster port in db.properties, adding the setting if it is not there"""

        setting = "%s=%s" % (CLUSTER_SERVLET_PORT, port)
        self.runOnServer(
            "grep -q '^%s=' %s && sed -i --follow-symlinks 's/^%s=.*/%s/' %s || printf '\\n%s\\n' >> %s" % (
                CLUSTER_SERVLET_PORT, DB_PROPERTIES,
                CLUSTER_SERVLET_PORT, setting, DB_PROPERTIES,
                setting, DB_PROPERTIES))
        self.assertEqual(self.getDbProperty(CLUSTER_SERVLET_PORT), str(port),
                         "Failed to set %s in db.properties" % CLUSTER_SERVLET_PORT)

    def getRegisteredClusterPort(self, nodeIp):
        """Return the cluster port that the running management server stored in the database"""

        rows = self.testClient.getDbConnection().execute(
            "SELECT service_port FROM mshost WHERE service_ip = %s AND state = 'Up' AND removed IS NULL "
            "ORDER BY last_update DESC LIMIT 1", (nodeIp,))
        self.assertTrue(rows, "No running management server found in mshost with IP %s" % nodeIp)
        return rows[0][0]

    def getJavaListeningPorts(self):
        """Return the TCP ports that Java processes on the management server listen on"""

        addresses = self.runOnServer("ss -ltnp | awk '/\"java\"/ {print $4}'")
        return [int(address.rsplit(":", 1)[1]) for address in addresses]

    def run_async_cmd(self) :
        return Project.create(
            self.apiclient,
            {"name": "test", "displaytext": "test"}
        )

    @attr(tags=["advanced", "smoke"])
    def test_01_prepare_and_cancel_shutdown(self):
        try :
            prepare_for_shutdown_cmd = prepareForShutdown.prepareForShutdownCmd()
            prepare_for_shutdown_cmd.managementserverid = 1
            self.apiclient.prepareForShutdown(prepare_for_shutdown_cmd)
            try :
                self.run_async_cmd()
            except Exception as e:
                self.debug("Prepare for shutdown check successful, API failure: %s" % e)
        finally :
            cancel_shutdown_cmd = cancelShutdown.cancelShutdownCmd()
            cancel_shutdown_cmd.managementserverid = 1
            response = self.apiclient.cancelShutdown(cancel_shutdown_cmd)
            self.assertEqual(
                response.shutdowntriggered,
                False,
                "Failed to cancel shutdown"
            )
            ## Just to be sure, run another async command
            project = self.run_async_cmd()
            self.cleanup.append(project)

    @attr(tags=["advanced", "smoke"])
    def test_02_trigger_shutdown(self):
        try :
            cmd = triggerShutdown.triggerShutdownCmd()
            cmd.managementserverid = 1
            self.apiclient.triggerShutdown(cmd)
            self.isServerShutdown()
        finally :
            self.startServer()

    @attr(tags=["advanced", "smoke"])
    def test_03_cluster_servlet_port(self):
        """
            Test that the management server uses cluster.servlet.port from db.properties

            1. Set a port other than the current one in db.properties and restart the management server
            2. Verify that the management server stored the new port in the mshost table
            3. Verify that it listens on the new port, and no longer on the original one
            4. Restore db.properties and restart the management server
        """
        nodeIp = self.getDbProperty("cluster.node.IP")
        if not nodeIp:
            self.skipTest("Skipping test case, cluster.node.IP was not found in %s" % DB_PROPERTIES)

        originalPort = int(self.getDbProperty(CLUSTER_SERVLET_PORT) or DEFAULT_CLUSTER_SERVLET_PORT)
        if originalPort == TEST_CLUSTER_SERVLET_PORT:
            self.skipTest("Skipping test case, %s is already %s" % (CLUSTER_SERVLET_PORT, originalPort))

        self.runOnServer("cp -p %s %s" % (DB_PROPERTIES, DB_PROPERTIES_BACKUP))
        try :
            self.setClusterServletPort(TEST_CLUSTER_SERVLET_PORT)
            self.restartServer()

            self.assertEqual(
                self.getRegisteredClusterPort(nodeIp),
                TEST_CLUSTER_SERVLET_PORT,
                "The management server did not register the configured cluster port"
            )
            listeningPorts = self.getJavaListeningPorts()
            self.assertIn(
                TEST_CLUSTER_SERVLET_PORT,
                listeningPorts,
                "The management server does not listen on the configured cluster port"
            )
            self.assertNotIn(
                originalPort,
                listeningPorts,
                "The management server still listens on the original cluster port"
            )
        finally :
            self.runOnServer("test -s %s && cat %s > %s && rm -f %s" % (
                DB_PROPERTIES_BACKUP, DB_PROPERTIES_BACKUP, DB_PROPERTIES, DB_PROPERTIES_BACKUP))
            self.restartServer()
