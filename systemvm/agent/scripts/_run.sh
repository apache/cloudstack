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

# run.sh runs the cloud service
#set -x

# make sure we delete the old files from the original template
rm -f console-proxy.jar
rm -f console-common.jar
rm -f conf/cloud.properties

CP="./:./conf:$(ls *.jar | tr '\n' ':' | sed s'/.$//')"

keyvalues=
LOGHOME=/var/log/cloud/

CMDLINE=$(cat /var/cache/cloud/cmdline)

#CMDLINE="graphical utf8 eth0ip=0.0.0.0 eth0mask=255.255.255.0 eth1ip=192.168.140.40 eth1mask=255.255.255.0 eth2ip=172.24.0.50 eth2mask=255.255.0.0 gateway=172.24.0.1 dns1=72.52.126.11 template=domP dns2=72.52.126.12 host=192.168.1.142 port=8250 mgmtcidr=192.168.1.0/24 localgw=192.168.140.1 zone=5 pod=5"
for i in $CMDLINE
  do
     KEY=$(echo $i | cut -s -d= -f1)
     VALUE=$(echo $i | cut -s -d= -f2)
     [ "$KEY" == "" ] && continue
     case $KEY in
        *)
          keyvalues="${keyvalues} $KEY=$VALUE"
     esac
  done

tot_mem_k=$(cat /proc/meminfo | grep MemTotal | awk '{print $2}')
let "tot_mem_m=tot_mem_k>>10"
let "eightypcnt=$tot_mem_m*8/10"
let "maxmem=$tot_mem_m-80"

if [ $maxmem -gt $eightypcnt ]
then
  maxmem=$eightypcnt
fi

if [ "$(uname -m | grep '64')" == "" ]; then
  let "maxmem32bit=2600"
  if [ $maxmem -gt $maxmem32bit ]; then
    maxmem=$maxmem32bit
  fi
fi

# Optional OpenTelemetry Java agent: only if agent.zip bundles it (-Dsystemvm.otel.javaagent) and the management server
# passes otelendpoint=<OTLP/HTTP URL>. It continues the management server's traces and starts none; only CloudStack's own
# spans are enabled, as library instrumentation would trace public servers and user-supplied URLs.
OTEL_OPTS=
OTEL_ENDPOINT=$(echo "$CMDLINE" | tr ' ' '\n' | sed -n 's/^otelendpoint=//p' | head -1)
if [ -n "$OTEL_ENDPOINT" ] && [ -f ./otel/opentelemetry-javaagent.jar ] && [[ "$OTEL_ENDPOINT" =~ ^https?://[]A-Za-z0-9.:_/[-]+$ ]]; then
  VM_TYPE=$(echo "$CMDLINE" | tr ' ' '\n' | sed -n 's/^type=//p' | head -1)
  VM_NAME=$(echo "$CMDLINE" | tr ' ' '\n' | sed -n 's/^name=//p' | head -1)
  case "$VM_TYPE" in
    secstorage) export OTEL_SERVICE_NAME=cloudstack-ssvm ;;
    consoleproxy) export OTEL_SERVICE_NAME=cloudstack-cpvm ;;
    *) export OTEL_SERVICE_NAME=cloudstack-systemvm ;;
  esac
  export OTEL_RESOURCE_ATTRIBUTES="service.instance.id=${VM_NAME}"
  export OTEL_EXPORTER_OTLP_ENDPOINT="$OTEL_ENDPOINT"
  export OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
  export OTEL_TRACES_SAMPLER=parentbased_always_off
  export OTEL_METRICS_EXPORTER=none
  export OTEL_LOGS_EXPORTER=none
  export OTEL_INSTRUMENTATION_COMMON_DEFAULT_ENABLED=false
  export OTEL_INSTRUMENTATION_OPENTELEMETRY_API_ENABLED=true
  export OTEL_INSTRUMENTATION_OPENTELEMETRY_INSTRUMENTATION_API_ENABLED=true
  export OTEL_INSTRUMENTATION_OPENTELEMETRY_INSTRUMENTATION_ANNOTATIONS_ENABLED=true
  OTEL_OPTS="-javaagent:./otel/opentelemetry-javaagent.jar"
fi

java $OTEL_OPTS -Djavax.net.ssl.trustStore=./certs/systemvm.keystore -Djdk.tls.ephemeralDHKeySize=2048 -Dlog.home=$LOGHOME -mx${maxmem}m -cp $CP com.cloud.agent.AgentShell $keyvalues $@
