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

# Live-reloads the VNC TLS certificate of running VMs whose VNC auth is vencrypt+x509*.
# VMs without VNC TLS are skipped. Exits non-zero if any reload failed.

domains=$(virsh -c qemu:///system list --name --state-running) || exit 1

rc=0
while read -r vm; do
    [ -z "$vm" ] && continue

    vnc_auth=$(virsh -c qemu:///system qemu-monitor-command "$vm" '{"execute":"query-vnc"}' 2>/dev/null | grep -o '"auth":"[^"]*' | cut -d'"' -f4)
    if [[ "$vnc_auth" != vencrypt+x509* ]]; then
        echo "Skipping VNC TLS reload for VM $vm: VNC TLS is disabled (auth=$vnc_auth)"
        continue
    fi

    echo "Reloading VNC TLS certificate for VM $vm (auth=$vnc_auth)"
    if virsh -c qemu:///system qemu-monitor-command "$vm" '{"execute":"display-reload","arguments":{"type":"vnc","tls-certs":true}}' >/dev/null 2>&1; then
        echo "Successfully reloaded VNC TLS certificate for VM $vm"
    else
        echo "Failed to reload VNC TLS certificate for VM $vm" >&2
        rc=1
    fi
done <<< "$domains"

exit $rc
