#!/usr/bin/python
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

from os import sys, path
from subprocess import *
from utility import getHealthChecksData, formatPort


def main():
    portForwards = getHealthChecksData("portForwarding")
    if portForwards is None or len(portForwards) == 0:
        print("No portforwarding rules provided to check, skipping")
        exit(0)

    fetchNatRulesCmd = "nft list table ip vr_nat"
    pout = Popen(fetchNatRulesCmd, shell=True, stdout=PIPE)
    stdout, _ = pout.communicate()
    if pout.returncode != 0:
        print("Unable to fetch the NAT rules with " + fetchNatRulesCmd)
        exit(1)

    # chain name -> its rules
    natRules = {}
    chain = None
    for line in stdout.decode().split('\n'):
        words = line.split()
        if len(words) > 1 and words[0] == "chain":
            chain = words[1]
            natRules[chain] = []
        elif chain is not None:
            natRules[chain].append(line)

    failedCheck = False
    failureMessage = "Missing port forwarding rules in nftables-\n "
    for portForward in portForwards:
        srcIpText = "ip daddr " + portForward["sourceIp"] + " "
        srcPortText = "dport " + formatPort(portForward["sourcePortStart"], portForward["sourcePortEnd"], "-") + " "
        dstText = "dnat to " + portForward["destIp"] + ":" + formatPort(portForward["destPortStart"], portForward["destPortEnd"], "-")
        for chain in ["PREROUTING", "OUTPUT"]:
            expected = [srcIpText, srcPortText, dstText]
            if not any(all(e in rule for e in expected) for rule in natRules.get(chain, [])):
                failedCheck = True
                failureMessage = failureMessage + str([chain] + expected) + "\n"

    if failedCheck:
        print(failureMessage)
        exit(1)
    else:
        print("Found all entries (count " + str(len(portForwards)) + ") in nftables")
        exit(0)


if __name__ == "__main__":
    if len(sys.argv) == 2 and sys.argv[1] == "advanced":
        main()
