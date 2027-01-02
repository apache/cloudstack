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

set -euo pipefail
elapsed() { printf '%dm%02ds since container start' $((SECONDS / 60)) $((SECONDS % 60)); }

A=/artifacts
LOGDIR=/var/log/cloudstack/management
ZONE_CFG=${ZONE_CFG:-$A/setup/dev/advdualzone.cfg}
DEPLOY_ZONE=${DEPLOY_ZONE:-true}

echo "################################################################"
echo "# Apache CloudStack PR preview: NOT an ASF release, dev testing only"
[ -f "$A/PR_INFO" ] && sed 's/^/# /' "$A/PR_INFO"
echo "################################################################"

JAR=$(ls "$A"/client/target/cloud-client-ui-*.jar 2>/dev/null | grep -v '/original-' | head -1 || true)
[ -n "$JAR" ] || { echo "No cloud-client-ui jar under $A/client/target"; exit 1; }

mkdir -p "$LOGDIR" /etc/cloudstack/management /usr/share/cloudstack-management/webapp \
         /usr/share/cloudstack-management/templates/systemvm
cp -n "$A"/client/target/conf/* /etc/cloudstack/management/ 2>/dev/null || true
# The DB upgrade checker needs the systemvm template metadata (packaged location).
cp "$A"/engine/schema/dist/systemvm-templates/* /usr/share/cloudstack-management/templates/systemvm/
sed -i "s#^access.log=.*#access.log=$LOGDIR/access.log#" /etc/cloudstack/management/server.properties
# The generated cluster cert names the container IP, not 127.0.0.1; use it for cluster calls.
NODE_IP=$(hostname -i | awk '{print $1}')
sed -i "s#^cluster.node.IP=.*#cluster.node.IP=$NODE_IP#" /etc/cloudstack/management/db.properties

# webapp.dir needs WEB-INF from the jar, as the packages do; a UI build goes on top later.
WEBAPP=/usr/share/cloudstack-management/webapp
if [ ! -f "$WEBAPP/WEB-INF/web.xml" ]; then
    python3 - "$JAR" "$WEBAPP" <<'EOF'
import sys, zipfile, os
jar, dest = sys.argv[1], sys.argv[2]
prefix = "META-INF/webapp/"
with zipfile.ZipFile(jar) as z:
    for n in z.namelist():
        if n.startswith(prefix) and not n.endswith("/"):
            out = os.path.join(dest, n[len(prefix):])
            os.makedirs(os.path.dirname(out), exist_ok=True)
            with z.open(n) as src, open(out, "wb") as dst:
                dst.write(src.read())
EOF
fi
[ -d "$A/ui/dist" ] && cp -r "$A"/ui/dist/. "$WEBAPP"/

echo "==> Starting MySQL"
chown -R mysql:mysql /var/lib/mysql /var/run/mysqld
mysqld_safe --user=mysql >/var/log/mysqld_safe.log 2>&1 &
until mysqladmin ping --silent 2>/dev/null; do sleep 1; done
mysql -uroot -e "ALTER USER 'root'@'localhost' IDENTIFIED WITH caching_sha2_password BY ''; FLUSH PRIVILEGES;" 2>/dev/null || true

DBC=(java --add-opens=java.base/java.lang=ALL-UNNAMED
     -Dcatalina.home="$A/utils" -Dpaths.script="$A/developer/target/db"
     -cp "$JAR:$A/client/target/lib/*" com.cloud.upgrade.DatabaseCreator
     "$A/utils/conf/db.properties" "$A/utils/conf/db.properties.override")

if [ ! -f /var/lib/mysql/.cs-deployed ]; then
    echo "==> Deploying cloud/usage schema (deploydb)"
    (cd "$A" && "${DBC[@]}" \
        "$A/developer/target/db/create-schema.sql" \
        "$A/developer/target/db/create-schema-premium.sql" \
        "$A/developer/target/db/templates.sql" \
        "$A/developer/developer-prefill.sql" \
        "$A/developer/developer-prefill.sql.override" \
        com.cloud.upgrade.DatabaseUpgradeChecker --database=cloud,usage --rootpassword=)
    echo "==> Deploying simulator schema (deploydb-simulator)"
    (cd "$A" && "${DBC[@]}" \
        "$A/developer/target/db/create-schema-simulator.sql" \
        "$A/developer/target/db/templates.simulator.sql" \
        "$A/developer/target/db/hypervisor_capabilities.simulator.sql" \
        com.cloud.upgrade.DatabaseUpgradeChecker --database=simulator --rootpassword=)
    touch /var/lib/mysql/.cs-deployed
fi

if ! python3 -c "import marvin" 2>/dev/null; then
    echo "==> Installing Marvin from the PR build"
    pip install --no-cache-dir --no-deps "$A"/tools/marvin/dist/[mM]arvin-*.tar.gz >/dev/null
fi

echo "==> Starting management server (log: $LOGDIR/management-server.out, prefixed [ms] below)"
cd "$LOGDIR"
: > "$LOGDIR/management-server.out"
tail -n +1 -F "$LOGDIR/management-server.out" 2>/dev/null | sed -u 's/^/[ms] /' &
# Without the log4j option, classes loaded early log only errors.
java -Dlog4j2.configurationFile=/etc/cloudstack/management/log4j-cloud.xml ${JAVA_OPTS:--Xmx2G} -Djava.awt.headless=true -Djava.security.egd=file:/dev/urandom \
     --add-opens=java.base/java.lang=ALL-UNNAMED --add-exports=java.base/sun.security.x509=ALL-UNNAMED \
     --add-opens=java.base/jdk.internal.reflect=ALL-UNNAMED \
     -cp "/etc/cloudstack/management:$JAR:$A/client/target/lib/*:$A/client/target/utilities" \
     org.apache.cloudstack.ServerDaemon >"$LOGDIR/management-server.out" 2>&1 &
MS_PID=$!

until nc -z localhost 8096; do
    kill -0 $MS_PID 2>/dev/null || { echo "Management server exited"; tail -50 "$LOGDIR/management-server.out"; exit 1; }
    sleep 5
done
echo "==> API up after $(elapsed) (host ports are printed by cs-pr-preview.sh up)"

if [ "$DEPLOY_ZONE" = "true" ] && [ ! -f /var/lib/mysql/.cs-zone ]; then
    if [ ! -f "$ZONE_CFG" ]; then
        echo "WARNING: zone config $ZONE_CFG not found, no zone deployed"
    else
        echo "==> Deploying simulator zone(s) from $(basename "$ZONE_CFG")"
        if python3 -m marvin.deployDataCenter -i "$ZONE_CFG"; then
            touch /var/lib/mysql/.cs-zone
        else
            echo "WARNING: zone deployment failed; the management server keeps running"
        fi
    fi
fi

echo "==> Ready after $(elapsed)"
wait $MS_PID
