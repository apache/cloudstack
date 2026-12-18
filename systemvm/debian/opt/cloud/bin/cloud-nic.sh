#!/usr/bin/env bash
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

plug_nic() {
  sudo echo "$tableNo $tableName" >> /etc/iproute2/rt_tables 2>/dev/null
  sudo ip rule add fwmark $tableNo table $tableName 2>/dev/null
  sudo ip route flush table $tableName
  sudo ip route flush cache
}


unplug_nic() {
  sudo ip rule del fwmark $tableNo 2>/dev/null
  sudo ip route flush table $tableName
  sudo sed -i /"$tableNo $tableName"/d /etc/iproute2/rt_tables 2>/dev/null
  sudo ip route flush cache
  # remove the firewall, NAT and usage rules on this dev, then its usage counters, in one transaction
  for table in vr_filter vr_nat vr_mangle vr_raw vr_stats
  do
    sudo nft -a list table ip $table 2>/dev/null | awk -v table=$table -v dev=$dev '
      $1 == "chain" { chain = $2; next }
      /^\t}/ { chain = "" }
      $1 == "counter" && index($2, "_" dev "__") { counters = counters "delete counter ip " table " " $2 "\n" }
      chain != "" && $0 ~ "(^|[^a-zA-Z0-9])" dev "([^0-9]|$)" && $(NF-1) == "handle" {
        print "delete rule ip " table " " chain " handle " $NF
      }
      END { printf "%s", counters }'
  done | sudo nft -f - 2>/dev/null
  # remove apache config for this eth
  rm -f /etc/apache2/conf.d/vhost$dev.conf
}

action=$1
dev=$2
tableNo=$((100+${dev:3}))
tableName="Table_$dev"

if [ $action == 'add' ]
then
  plug_nic
else
  unplug_nic
fi
