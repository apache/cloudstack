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
#
# CloudStack PR preview runner: generic image, PR build is mounted at /artifacts.
# NOT an Apache CloudStack release. For development testing only.

# Stage 1: Marvin's Python dependencies, built with compilers that stay out of the final image.
FROM ubuntu:24.04 AS marvin-deps
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get -y update && apt-get install -y --no-install-recommends \
        python3 python3-venv python3-dev gcc libffi-dev libssl-dev \
    && python3 -m venv /opt/marvin \
    && /opt/marvin/bin/pip install --no-cache-dir \
        "mysql-connector-python>=8.4.0" requests paramiko pynose ddt pyvmomi netaddr \
        dnspython ipmisim pytz retries pycryptodome kubernetes urllib3 setuptools

# Stage 2: the runner.
FROM ubuntu:24.04

LABEL org.opencontainers.image.title="Apache CloudStack PR preview runner" \
      org.opencontainers.image.description="Runs a CloudStack PR CI build with the simulator. Not an ASF release." \
      org.opencontainers.image.source="https://github.com/apache/cloudstack" \
      org.opencontainers.image.licenses="Apache-2.0"

ARG DEBIAN_FRONTEND=noninteractive

RUN apt-get -y update && apt-get install -y --no-install-recommends \
        openjdk-17-jre-headless \
        mysql-server \
        python3 \
        ipmitool genisoimage iproute2 netcat-openbsd curl ca-certificates openssh-client \
    && apt-get clean && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /var/run/mysqld && chown mysql:mysql /var/run/mysqld \
    && echo 'sql_mode = "STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION"' >> /etc/mysql/mysql.conf.d/mysqld.cnf

# The PR's own Marvin is installed at start with --no-deps.
COPY --from=marvin-deps /opt/marvin /opt/marvin
ENV PATH=/opt/marvin/bin:$PATH

COPY entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh

EXPOSE 8080 8096

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
