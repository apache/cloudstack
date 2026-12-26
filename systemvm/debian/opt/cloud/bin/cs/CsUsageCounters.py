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
""" Manage the nftables usage counters. vpc_func.sh reads and resets them. """
import logging
import subprocess

TABLE = "cloudstack_usage"


def apply(rules, what):
    """ Applies nft commands in one transaction. "what" names the counters in the error log. """
    result = subprocess.run(["nft", "-f", "-"], input=rules, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            universal_newlines=True)
    if result.returncode != 0:
        logging.error("Failed to apply the %s usage counters: %s", what, result.stderr.strip())


def counters(family):
    """ List the counter names in the family's table. """
    result = subprocess.run(["nft", "list", "counters", "table", family, TABLE], stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, universal_newlines=True)
    if result.returncode != 0:
        return []
    return [line.split()[1] for line in result.stdout.splitlines() if line.strip().startswith("counter ")]
