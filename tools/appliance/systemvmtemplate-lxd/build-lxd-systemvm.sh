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

set -euo pipefail

# Builds an LXD/Incus-compatible SystemVM image (metadata.yaml + rootfs.tar.xz)
# from a Debian 13 (trixie) debootstrap rootfs or an existing rootfs directory,
# pre-configured to read /var/cache/cloud/cmdline injected by LxdResource.

ARCH="${ARCH:-amd64}"
case "${ARCH}" in
  arm64|aarch64)
    LXD_ARCH="aarch64"
    DEB_ARCH="arm64"
    ;;
  *)
    LXD_ARCH="x86_64"
    DEB_ARCH="amd64"
    ;;
esac
DISTRO="${DISTRO:-trixie}"
MIRROR="${MIRROR:-http://deb.debian.org/debian}"
ACS_VERSION="${ACS_VERSION:-24.0.0.0}"
OUT_DIR="${OUT_DIR:-$(pwd)/dist-lxd-systemvm}"
IMAGE_ALIAS="${IMAGE_ALIAS:-systemvm-lxd-${ACS_VERSION}}"
ROOTFS_SRC="${ROOTFS_SRC:-}"

WORK_DIR="$(mktemp -d)"
ROOTFS_DIR="${WORK_DIR}/rootfs"
cleanup() {
  umount -lf "${ROOTFS_DIR}/dev/pts" 2>/dev/null || true
  umount -lf "${ROOTFS_DIR}/dev" 2>/dev/null || true
  umount -lf "${ROOTFS_DIR}/proc" 2>/dev/null || true
  umount -lf "${ROOTFS_DIR}/sys" 2>/dev/null || true
  rm -rf "${WORK_DIR}"
}
trap cleanup EXIT

mkdir -p "${ROOTFS_DIR}" "${OUT_DIR}"

if [[ -n "${ROOTFS_SRC}" ]]; then
  echo "[1/4] Copying existing rootfs from ${ROOTFS_SRC}..."
  rsync -aHAX "${ROOTFS_SRC}/" "${ROOTFS_DIR}/"
else
  echo "[1/4] Bootstrapping Debian ${DISTRO} (${ARCH})..."
  command -v debootstrap >/dev/null 2>&1 || {
    echo "ERROR: debootstrap is required when ROOTFS_SRC is not set." >&2
    exit 1
  }
  debootstrap --arch="${DEB_ARCH}" --include=systemd,systemd-sysv,iproute2,iptables,nftables,openssh-server,curl,ca-certificates,python3 \
    "${DISTRO}" "${ROOTFS_DIR}" "${MIRROR}"
  mount --bind /dev "${ROOTFS_DIR}/dev"
  mount --bind /dev/pts "${ROOTFS_DIR}/dev/pts"
  mount -t proc proc "${ROOTFS_DIR}/proc"
  mount -t sysfs sysfs "${ROOTFS_DIR}/sys"
  DEBIAN_FRONTEND=noninteractive chroot "${ROOTFS_DIR}" apt-get update
  DEBIAN_FRONTEND=noninteractive chroot "${ROOTFS_DIR}" apt-get install -y --no-install-recommends cloud-init dnsmasq
  chroot "${ROOTFS_DIR}" apt-get clean
  umount -lf "${ROOTFS_DIR}/dev/pts" "${ROOTFS_DIR}/dev" "${ROOTFS_DIR}/proc" "${ROOTFS_DIR}/sys"
fi

echo "[2/4] Configuring CloudStack cmdline (/var/cache/cloud/cmdline)..."
mkdir -p "${ROOTFS_DIR}/var/cache/cloud" "${ROOTFS_DIR}/etc/systemd/system"
cat > "${ROOTFS_DIR}/etc/systemd/system/cloudstack-lxd-cmdline.service" <<'EOF'
[Unit]
Description=CloudStack LXD SystemVM cmdline loader
Before=network-pre.target cloud-early-config.service
ConditionPathExists=/var/cache/cloud/cmdline

[Service]
Type=oneshot
ExecStart=/bin/sh -c 'chmod 0644 /var/cache/cloud/cmdline'
RemainAfterExit=yes

[Install]
WantedBy=multi-user.target
EOF

mkdir -p "${ROOTFS_DIR}/etc/systemd/system/multi-user.target.wants"
ln -sf ../cloudstack-lxd-cmdline.service \
  "${ROOTFS_DIR}/etc/systemd/system/multi-user.target.wants/cloudstack-lxd-cmdline.service"

echo "[3/4] Generating LXD/Incus metadata.yaml..."
CREATION_DATE="$(date +%s)"
cat > "${WORK_DIR}/metadata.yaml" <<EOF
architecture: "${LXD_ARCH}"
creation_date: ${CREATION_DATE}
properties:
  architecture: "${LXD_ARCH}"
  description: "Apache CloudStack SystemVM (${ACS_VERSION}) for LXD/Incus"
  os: "Debian"
  release: "${DISTRO}"
templates:
  /etc/hostname:
    when:
      - create
      - copy
    template: hostname.tpl
EOF

mkdir -p "${WORK_DIR}/templates"
cat > "${WORK_DIR}/templates/hostname.tpl" <<'EOF'
{{ container.name }}
EOF

echo "[4/4] Packaging unified LXD/Incus tarball..."
TARBALL="${OUT_DIR}/systemvmtemplate-${ACS_VERSION}-lxd-${ARCH}.tar.xz"
tar -C "${WORK_DIR}" -cJf "${TARBALL}" metadata.yaml templates rootfs

echo "Done: ${TARBALL}"
echo "Import with: lxc image import \"${TARBALL}\" --alias \"${IMAGE_ALIAS}\""

