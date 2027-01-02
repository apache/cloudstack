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
import tempfile
import unittest
try:
    import mock
except ImportError:
    from unittest import mock
from cs import CsSwanctl


class TestCsSwanctl(unittest.TestCase):

    def _vpn(self, **kwargs):
        vpn = {
            'local_public_ip': '172.16.1.1',
            'local_guest_cidr': '10.1.1.0/24',
            'peer_gateway_ip': '192.0.2.1',
            'peer_guest_cidr_list': '10.2.1.0/24,10.2.2.0/24',
            'ike_policy': 'aes128-sha1;modp1536',
            'esp_policy': 'aes128-sha1;modp1536',
            'ipsec_psk': 'secret',
            'ike_lifetime': 86400,
            'esp_lifetime': 3600,
            'dpd': False,
            'encap': False,
            'ike_version': 'ike',
        }
        vpn.update(kwargs)
        return vpn

    def _values(self, lines, key):
        return [line.split(' = ', 1)[1] for line in lines if line.strip().startswith(key + ' = ')]

    @mock.patch('os.path.exists')
    def test_service_name(self, exists):
        exists.return_value = True
        self.assertEqual(CsSwanctl.service_name(), 'strongswan')
        exists.return_value = False
        self.assertEqual(CsSwanctl.service_name(), 'ipsec')

    def test_s2s_name(self):
        self.assertEqual(CsSwanctl.s2s_name('192.0.2.1'), 'vpn-192_0_2_1')
        self.assertEqual(CsSwanctl.s2s_name('2001:db8::1'), 'vpn-2001_db8__1')

    def test_site2site(self):
        lines = CsSwanctl.site2site('172.16.1.1', self._vpn(), ['10.2.1.0/24,10.2.2.0/24'])
        self.assertIn('    vpn-192_0_2_1 {', lines)
        self.assertEqual(self._values(lines, 'unique'), ['replace'])
        self.assertEqual(self._values(lines, 'version'), ['0'])
        self.assertEqual(self._values(lines, 'local_addrs'), ['172.16.1.1'])
        self.assertEqual(self._values(lines, 'remote_addrs'), ['192.0.2.1'])
        self.assertEqual(self._values(lines, 'proposals'), ['aes128-sha1-modp1536,default'])
        self.assertEqual(self._values(lines, 'esp_proposals'), ['aes128-sha1-modp1536,default'])
        self.assertEqual(self._values(lines, 'reauth_time'), ['85860s'])
        self.assertEqual(self._values(lines, 'rekey_time'), ['0s', '3060s'])
        self.assertEqual(self._values(lines, 'life_time'), ['3600s'])
        self.assertEqual(self._values(lines, 'id'), ['172.16.1.1', '192.0.2.1'])
        self.assertEqual(self._values(lines, 'id-1'), ['172.16.1.1'])
        self.assertEqual(self._values(lines, 'id-2'), ['192.0.2.1'])
        self.assertEqual(self._values(lines, 'secret'), ['0sc2VjcmV0'])
        self.assertEqual(self._values(lines, 'remote_ts'), ['10.2.1.0/24,10.2.2.0/24'])
        self.assertEqual(self._values(lines, 'start_action'), ['trap'])
        self.assertEqual(self._values(lines, 'dpd_delay'), [])
        self.assertEqual(self._values(lines, 'dpd_action'), [])

    def test_site2site_split_dpd(self):
        vpn = self._vpn(dpd=True, encap=True, ike_version='IKEv1')
        lines = CsSwanctl.site2site('172.16.1.1', vpn, ['10.2.1.0/24', '10.2.2.0/24'])
        self.assertIn('            vpn-192_0_2_1 {', lines)
        self.assertIn('            vpn-192_0_2_1-2 {', lines)
        self.assertEqual(self._values(lines, 'remote_ts'), ['10.2.1.0/24', '10.2.2.0/24'])
        self.assertEqual(self._values(lines, 'version'), ['1'])
        self.assertEqual(self._values(lines, 'encap'), ['yes'])
        self.assertEqual(self._values(lines, 'dpd_delay'), ['30s'])
        self.assertEqual(self._values(lines, 'dpd_timeout'), ['120s'])
        self.assertEqual(self._values(lines, 'dpd_action'), ['restart', 'restart'])

    def test_site2site_short_lifetime(self):
        # ipsec.conf counted lifetimes in minutes and never rekeyed inside the margin
        vpn = self._vpn(ike_lifetime=499, esp_lifetime=601)
        lines = CsSwanctl.site2site('172.16.1.1', vpn, ['10.2.1.0/24'])
        self.assertEqual(self._values(lines, 'reauth_time'), ['0s'])
        self.assertEqual(self._values(lines, 'rekey_time'), ['0s', '60s'])
        self.assertEqual(self._values(lines, 'life_time'), ['600s'])

    def test_l2tp(self):
        lines = CsSwanctl.l2tp('L2TP-PSK', '172.16.1.1', '172.16.1.1', 'a"b\\c')
        self.assertEqual(self._values(lines, 'mode'), ['transport'])
        self.assertEqual(self._values(lines, 'local_ts'), ['dynamic[udp/1701]'])
        self.assertEqual(self._values(lines, 'remote_ts'), ['0.0.0.0/0[udp]'])
        self.assertEqual(self._values(lines, 'updown'), ['/usr/lib/ipsec/_updown iptables'])
        self.assertEqual(self._values(lines, 'start_action'), ['trap'])
        self.assertEqual(self._values(lines, 'secret'), ['0sYSJiXGM='])
        self.assertEqual([line for line in lines if 'id-' in line], [])

    def test_write(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        path = os.path.join(tmp, 'test.conf')
        self.assertTrue(CsSwanctl.write(path, ['a', 'b']))
        self.assertFalse(CsSwanctl.write(path, ['a', 'b']))
        self.assertTrue(CsSwanctl.write(path, ['b', 'a']))
        self.assertEqual(stat.S_IMODE(os.stat(path).st_mode), 0o600)
        with open(path) as f:
            self.assertEqual(f.read(), 'b\na\n')


if __name__ == '__main__':
    unittest.main()
