<!--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements.  See the NOTICE file
distributed with this work for additional information
regarding copyright ownership.  The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License.  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied.  See the License for the
specific language governing permissions and limitations
under the License.
-->

# Apache CloudStack LXD / Incus Hypervisor Plugin

This plugin integrates **LXD / Incus** (`HypervisorType.LXD`) into Apache CloudStack over mutual-TLS (mTLS) REST (`https://<host>:8443`) with local CLI fallback.

## Requirements & Configuration

- **mTLS Credentials:** Configure `lxd.keystore.path`, `lxd.keystore.password`, and `lxd.truststore.path` as JVM system properties or per-host `host_details` (`keystore.path`, `keystore.password`, `truststore.path`), and trust the client certificate on each LXD/Incus host.
- **Multi-Architecture Zones:** `LxdClient` and `LxdResource` automatically detect `x86_64` (`amd64`) and `aarch64` (`arm64`) from the remote LXD/Incus `/1.0` endpoint and report `StartupRoutingCommand.setCpuArch(...)` for architecture-aware scheduling.
- **SystemVM Template Builder:** Use `tools/appliance/systemvmtemplate-lxd/build-lxd-systemvm.sh` (`ARCH=amd64` or `ARCH=arm64`) to build and import the LXD/Incus SystemVM image (`systemvm-lxd-24.0.0.0`).
- **Template & Storage Model (`CopyCommand`):** Templates are referenced by LXD/Incus image alias on the target host/cluster (`template_store_ref.install_path`). `CopyCommand` maps the template alias onto primary storage metadata without copying raw disk tarballs over NFS. Storage pools are normalized (`zfs`, `dir`, `btrfs`) and existing pools on the host are reused.
- **Interactive WebSocket Console:** Controlled by global setting `lxd.direct.console.enabled` (default `true`). When enabled, `createConsoleEndpoint` issues a `console_session` token consumed by `LxdConsoleWebSocketServlet` (`/lxd-console`), which validates session state, VM running status, and `Origin` before bridging to `/1.0/instances/{name}/exec` over mTLS.

