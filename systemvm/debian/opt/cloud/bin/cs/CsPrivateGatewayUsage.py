# -- coding: utf-8 --
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
from .CsUsageCounters import TABLE, apply, counters


class CsPrivateGatewayUsage(object):
    """ Count the traffic a VPC router forwards through each private gateway. Dropped packets and the router's own
    traffic are left out. Counts are kept when the rules are rebuilt. """

    def __init__(self, config):
        self.config = config

    def process(self):
        rules = self.build(counters("ip"))
        if rules is not None:
            apply(rules, "private gateway")

    def build(self, existing):
        """ Build the nft commands. Counters in "existing" that are no longer needed are deleted. """
        if not self.config.is_vpc():
            return None

        devices = self.private_gateway_devices()
        lines = ["add table ip %s" % TABLE]
        for dev in devices:
            lines.append("add counter ip %s %s_out" % (TABLE, dev))
            lines.append("add counter ip %s %s_in" % (TABLE, dev))
        lines.append("add chain ip %s forward { type filter hook forward priority 10; policy accept; }" % TABLE)
        lines.append("flush chain ip %s forward" % TABLE)
        for dev in devices:
            lines.append('add rule ip %s forward oifname "%s" counter name %s_out' % (TABLE, dev, dev))
            lines.append('add rule ip %s forward iifname "%s" counter name %s_in' % (TABLE, dev, dev))
        wanted = ["%s_%s" % (dev, direction) for dev in devices for direction in ["out", "in"]]
        for name in existing:
            if name not in wanted:
                lines.append("delete counter ip %s %s" % (TABLE, name))
        return "\n".join(lines) + "\n"

    def private_gateway_devices(self):
        devices = []
        for interface in self.config.address().get_interfaces():
            if interface.is_private_gateway() and interface.is_added() and interface.get_device() not in devices:
                devices.append(interface.get_device())
        return sorted(devices)
