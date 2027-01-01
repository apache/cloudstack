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

# Starts single-node Ceph RGW gateways in containers for test/integration/smoke/test_bucket_credentials_ceph.py.
#
#   setup/dev/ceph-rgw.sh start 18.2.7 19.2.3 20.2.4
#   setup/dev/ceph-rgw.sh stop
#
# Ceph release N listens on http://172.31.250.N:8000, which is where the Marvin test data looks for it.
# For testing only: one OSD, one copy of the data and a fixed admin key.

set -euo pipefail

NETWORK=cloudstack-ceph-rgw
SUBNET=172.31.250
PORT=8000
ACCESS_KEY=cloudstackadmin
SECRET_KEY=cloudstacksecret

start() {
    docker network inspect "$NETWORK" >/dev/null 2>&1 || docker network create --subnet "$SUBNET.0/24" "$NETWORK" >/dev/null
    local version
    for version in "$@"; do
        docker run -d --name "$NETWORK-${version%%.*}" --hostname ceph --network "$NETWORK" --ip "$SUBNET.${version%%.*}" \
            --entrypoint bash -v "$(readlink -f "$0"):/ceph-rgw.sh:ro" "quay.io/ceph/ceph:v$version" /ceph-rgw.sh run >/dev/null
    done
    for version in "$@"; do
        local container="$NETWORK-${version%%.*}" tries=0
        until docker exec "$container" test -f /ready 2>/dev/null; do
            tries=$((tries + 1))
            if [ "$tries" -gt 90 ] || [ "$(docker inspect -f '{{.State.Running}}' "$container")" != true ]; then
                echo "Ceph $version did not start"
                docker logs --tail 50 "$container"
                exit 1
            fi
            sleep 2
        done
        echo "Ceph $version is ready on http://$SUBNET.${version%%.*}:$PORT"
    done
}

stop() {
    docker ps -aq --filter "name=^$NETWORK-" | xargs -r docker rm -f -v >/dev/null
    docker network rm "$NETWORK" >/dev/null 2>&1 || true
}

# runs inside the container
run() {
    local ip mon_dir=/var/lib/ceph/mon/ceph-a mgr_dir=/var/lib/ceph/mgr/ceph-a osd_dir=/var/lib/ceph/osd/ceph-0
    local fsid osd_uuid
    ip=$(hostname -i | awk '{print $1}')
    fsid=$(cat /proc/sys/kernel/random/uuid)
    osd_uuid=$(cat /proc/sys/kernel/random/uuid)
    mkdir -p /etc/ceph /var/log/ceph /var/run/ceph "$mon_dir" "$mgr_dir" "$osd_dir"

    cat > /etc/ceph/ceph.conf <<CONF
[global]
fsid = $fsid
mon_initial_members = a
mon_host = $ip
osd_pool_default_size = 1
osd_pool_default_min_size = 1
osd_crush_chooseleaf_type = 0
mon_allow_pool_size_one = true
mon_data_avail_crit = 1
mon_data_avail_warn = 2
bluestore_block_size = 10737418240
osd_memory_target = 939524096

[client.rgw.a]
rgw_frontends = beast port=$PORT
keyring = /etc/ceph/ceph.client.rgw.a.keyring
CONF

    ceph-authtool --create-keyring /etc/ceph/ceph.mon.keyring --gen-key -n mon. --cap mon 'allow *'
    ceph-authtool --create-keyring /etc/ceph/ceph.client.admin.keyring --gen-key -n client.admin \
        --cap mon 'allow *' --cap osd 'allow *' --cap mgr 'allow *'
    ceph-authtool /etc/ceph/ceph.mon.keyring --import-keyring /etc/ceph/ceph.client.admin.keyring
    monmaptool --create --add a "$ip" --fsid "$fsid" /tmp/monmap
    ceph-mon --mkfs -i a --monmap /tmp/monmap --keyring /etc/ceph/ceph.mon.keyring
    ceph-mon -i a
    until ceph -s >/dev/null 2>&1; do sleep 1; done

    ceph auth get-or-create mgr.a mon 'allow profile mgr' osd 'allow *' > "$mgr_dir/keyring"
    ceph-mgr -i a

    ceph osd new "$osd_uuid" 0
    ceph auth get-or-create osd.0 mon 'allow profile osd' mgr 'allow profile osd' osd 'allow *' > "$osd_dir/keyring"
    ceph-osd -i 0 --mkfs --osd-uuid "$osd_uuid"
    ceph-osd -i 0
    until ceph osd stat | grep -q "1 up"; do sleep 1; done

    ceph auth get-or-create client.rgw.a osd 'allow rwx' mon 'allow rw' mgr 'allow rw' > /etc/ceph/ceph.client.rgw.a.keyring
    radosgw -n client.rgw.a
    until curl -s "http://$ip:$PORT/" | grep -q ListAllMyBuckets; do sleep 1; done

    # a release without RGW accounts does not know the accounts capability
    local caps="users=*;buckets=*;usage=*;metadata=*;info=read"
    radosgw-admin user create --uid=cloudstack-admin --display-name=CloudStack --access-key="$ACCESS_KEY" --secret-key="$SECRET_KEY" --caps="$caps;accounts=*" \
        || radosgw-admin user create --uid=cloudstack-admin --display-name=CloudStack --access-key="$ACCESS_KEY" --secret-key="$SECRET_KEY" --caps="$caps"
    touch /ready
    exec sleep infinity
}

case "${1:-}" in
    start|stop|run) "$@" ;;
    *) echo "Usage: $0 start <ceph version>... | stop"; exit 1 ;;
esac
