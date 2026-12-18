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

"""strongSwan configured through swanctl (vici).

A router on an older template has only the ipsec/stroke tools; there the
callers keep using /etc/ipsec.d and the "ipsec" service.
"""

import base64
import logging
import os

from . import CsHelper

CONF_DIR = "/etc/swanctl/conf.d"
SERVICE = "strongswan"

# ipsec.conf defaults the stroke configs relied on: margintime=9m with
# rekeyfuzz=100%, and reauth=yes for the IKE SA.
REKEY_MARGIN = 540

IKE_VERSIONS = {'ike': 0, 'ikev1': 1, 'ikev2': 2}


def available():
    return os.path.exists("/usr/sbin/swanctl") and os.path.exists("/usr/sbin/charon-systemd")


def service_name():
    return SERVICE if available() else "ipsec"


def s2s_name(peer_ip):
    # swanctl.conf section names cannot hold dots or colons
    return "vpn-" + peer_ip.replace('.', '_').replace(':', '_')


def load():
    CsHelper.execute("swanctl --load-all --noprompt")


def terminate(name):
    # Same 30 s wait as the stroke timeout the template sets; charon finishes
    # the delete in the background after that.
    CsHelper.execute("swanctl --terminate --ike %s --timeout 30" % name)


def write(path, lines):
    """Write the file if its content changed. Returns True if it did."""
    text = "\n".join(lines) + "\n"
    try:
        with open(path) as f:
            if f.read() == text:
                return False
    except IOError:
        pass
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(text)
    os.chmod(path, 0o600)
    logging.info("Wrote %s", path)
    return True


def _secret(name, psk, ids):
    lines = ["secrets {", "    ike-%s {" % name]
    for idx, ident in enumerate(ids):
        lines.append("        id-%d = %s" % (idx + 1, ident))
    # base64 keeps any character of the key out of the config syntax
    lines.append("        secret = 0s%s" % base64.b64encode(psk.encode()).decode())
    lines += ["    }", "}"]
    return lines


def _minutes(seconds):
    # The stroke configs wrote lifetimes in whole minutes.
    return int(seconds / 60) * 60


def site2site(local_ip, obj, peers):
    """Lines of a swanctl file for one site-to-site VPN.

    peers holds one remote subnet list per child: one entry, or one per
    subnet with split_connections.
    """
    leftpeer = obj['local_public_ip']
    rightpeer = obj['peer_gateway_ip']
    name = s2s_name(rightpeer)
    ike_life = _minutes(obj['ike_lifetime'])
    esp_life = _minutes(obj['esp_lifetime'])
    ikeversion = obj['ike_version'].lower() if 'ike_version' in obj and obj['ike_version'].lower() in IKE_VERSIONS else 'ike'

    lines = [
        "connections {",
        "    %s {" % name,
        "        version = %d" % IKE_VERSIONS[ikeversion],
        "        local_addrs = %s" % local_ip,
        "        remote_addrs = %s" % rightpeer,
        "        proposals = %s,default" % obj['ike_policy'].replace(';', '-'),
        "        encap = %s" % CsHelper.bool_to_yn(obj.get('encap', False)),
        "        keyingtries = 2",
        "        unique = replace",
        "        reauth_time = %ds" % max(ike_life - REKEY_MARGIN, 0),
        "        rekey_time = 0s",
        "        over_time = %ds" % REKEY_MARGIN,
        "        rand_time = %ds" % REKEY_MARGIN,
    ]
    if obj['dpd']:
        lines += ["        dpd_delay = 30s", "        dpd_timeout = 120s"]
    lines += [
        "        local {",
        "            auth = psk",
        "            id = %s" % leftpeer,
        "        }",
        "        remote {",
        "            auth = psk",
        "            id = %s" % rightpeer,
        "        }",
        "        children {",
    ]
    for idx, remote_ts in enumerate(peers):
        child = name if idx == 0 else "%s-%d" % (name, idx + 1)
        lines += [
            "            %s {" % child,
            "                local_ts = %s" % obj['local_guest_cidr'],
            "                remote_ts = %s" % remote_ts,
            "                esp_proposals = %s,default" % obj['esp_policy'].replace(';', '-'),
            "                rekey_time = %ds" % max(esp_life - REKEY_MARGIN, 0),
            "                life_time = %ds" % esp_life,
            "                rand_time = %ds" % REKEY_MARGIN,
            "                start_action = trap",
        ]
        if obj['dpd']:
            lines.append("                dpd_action = restart")
        lines.append("            }")
    lines += ["        }", "    }", "}"]
    return lines + _secret(name, obj['ipsec_psk'], [leftpeer, rightpeer])


def l2tp(name, left, server_ip, psk):
    """Lines of the swanctl file for the L2TP/IPsec remote access VPN."""
    return [
        "connections {",
        "    %s {" % name,
        "        local_addrs = %s" % left,
        "        keyingtries = 3",
        "        unique = replace",
        "        rekey_time = 0s",
        "        local {",
        "            auth = psk",
        "            id = %s" % server_ip,
        "        }",
        "        remote {",
        "            auth = psk",
        "        }",
        "        children {",
        "            %s {" % name,
        "                mode = transport",
        "                local_ts = dynamic[udp/1701]",
        "                remote_ts = 0.0.0.0/0[udp]",
        "                rekey_time = 0s",
        "                life_time = 0s",
        "                rand_time = 0s",
        "                updown = /usr/lib/ipsec/_updown iptables",
        "                start_action = trap",
        "            }",
        "        }",
        "    }",
        "}",
    ] + _secret(name, psk, [])
