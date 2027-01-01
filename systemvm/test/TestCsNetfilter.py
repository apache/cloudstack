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

import unittest
from unittest import mock
from cs.CsNetfilter import CsNetfilter, CsNetfilters
import merge


class TestCsNetfilter(unittest.TestCase):

    def setUp(self):
        merge.DataBag.DPATH = "."

    def test_init(self):
        csnetfilter = CsNetfilter()
        self.assertTrue(csnetfilter is not None)

    def assert_delete_command(self, rule):
        csnetfilter = CsNetfilter()
        csnetfilter.parse(rule)
        self.assertEqual(rule, csnetfilter.to_str())
        self.assertEqual(rule.replace("-A", "-D", 1), csnetfilter.to_str(True))

    def test_to_str_keeps_all_the_options(self):
        for rule in [
            "-A PREROUTING-eth3-def -j MARK --set-xmark 0x67/0xffffffff",
            "-A PREROUTING-eth3-def -j CONNMARK --save-mark --nfmask 0xffffffff --ctmask 0xffffffff",
            "-A PREROUTING -m state --state RELATED,ESTABLISHED -j CONNMARK --restore-mark --nfmask 0xffffffff --ctmask 0xffffffff",
            "-A PREROUTING -d 203.0.113.14/32 -p tcp -m tcp --dport 21 -j CT --helper ftp",
            "-A POSTROUTING -p udp -m udp --dport 68 -j CHECKSUM --checksum-fill",
        ]:
            with self.subTest(rule=rule):
                self.assert_delete_command(rule)

    def test_save_mark_and_restore_mark_are_different_rules(self):
        save, restore = CsNetfilter(), CsNetfilter()
        save.parse("-A PREROUTING -j CONNMARK --save-mark --nfmask 0xffffffff --ctmask 0xffffffff")
        restore.parse("-A PREROUTING -j CONNMARK --restore-mark --nfmask 0xffffffff --ctmask 0xffffffff")
        self.assertFalse(save == restore)

    @mock.patch("cs.CsNetfilter.CsHelper")
    def test_disabling_static_nat_deletes_the_mark_rules(self, helper):
        helper.execute.return_value = [
            "*mangle",
            ":PREROUTING-eth3-def - [0:0]",
            "-A PREROUTING-eth3-def -j MARK --set-xmark 0x67/0xffffffff",
            "-A PREROUTING-eth3-def -j CONNMARK --save-mark --nfmask 0xffffffff --ctmask 0xffffffff",
        ]
        netfilters = CsNetfilters()
        helper.execute.reset_mock()

        netfilters.get_unseen()

        self.assertEqual([
            mock.call("iptables -t mangle -D PREROUTING-eth3-def -j MARK --set-xmark 0x67/0xffffffff"),
            mock.call("iptables -t mangle -D PREROUTING-eth3-def -j CONNMARK --save-mark --nfmask 0xffffffff --ctmask 0xffffffff"),
        ], helper.execute.call_args_list)


if __name__ == '__main__':
    unittest.main()
