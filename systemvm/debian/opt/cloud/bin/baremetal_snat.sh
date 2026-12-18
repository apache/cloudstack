#!/bin/bash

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

set +u

mgmt_nic_ip=$1
internal_server_ip=$2
gateway_ip=$3

ip route | grep "$internal_server_ip" > /dev/null

if [ $? -ne 0 ]; then
    ip route add $internal_server_ip via $gateway_ip
fi

nft add table ip vr_nat
nft add chain ip vr_nat POSTROUTING '{ type nat hook postrouting priority 100; }'
nft list chain ip vr_nat POSTROUTING | grep -q "ip daddr $internal_server_ip snat to $mgmt_nic_ip" || \
    nft add rule ip vr_nat POSTROUTING ip daddr $internal_server_ip snat to $mgmt_nic_ip

nft list chain ip vr_filter INPUT | grep -q 'iifname "eth0" udp dport 69 accept' || \
    nft insert rule ip vr_filter INPUT iifname "eth0" udp dport 69 accept

nft list chain ip vr_filter FORWARD | grep -q 'iifname "eth1" oifname "eth0" accept' || \
    nft add rule ip vr_filter FORWARD iifname "eth1" oifname "eth0" accept

nft list chain ip vr_filter FORWARD | grep -q "iifname \"eth0\" oifname \"eth1\" ip daddr $internal_server_ip accept" || \
    nft insert rule ip vr_filter FORWARD iifname "eth0" oifname "eth1" ip daddr $internal_server_ip accept
