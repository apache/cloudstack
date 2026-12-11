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

# The build toolchain (@vue/compiler-sfc 3.5, sass) needs a modern Node. On
# older versions it fails with misleading errors, e.g. vue-loader reporting
# that "vue (>=3.2.13) or @vue/compiler-sfc" is missing when the compiler
# merely failed to parse, so refuse to start instead.
MIN_NODE_MAJOR=18
NODE_MAJOR=$(node -p "process.versions.node.split('.')[0]" 2>/dev/null || echo 0)
if [ "$NODE_MAJOR" -lt "$MIN_NODE_MAJOR" ]; then
  echo "ERROR: building the CloudStack UI requires Node.js >= ${MIN_NODE_MAJOR}, found $(node -v 2>/dev/null || echo none)" >&2
  exit 1
fi

# Webpack 4 hashes with MD4, which OpenSSL 3 (Node 17+) no longer provides
# by default, causing ERR_OSSL_EVP_UNSUPPORTED. --openssl-legacy-provider
# restores it.
if [[ " ${NODE_OPTIONS} " != *" --openssl-legacy-provider "* ]]; then
  export NODE_OPTIONS="--openssl-legacy-provider${NODE_OPTIONS:+ ${NODE_OPTIONS}}"
fi
exec "$@"
