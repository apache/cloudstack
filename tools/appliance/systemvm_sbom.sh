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

# Generates a CycloneDX SBOM of a published systemVM template. Every hypervisor format of a
# template is converted from the same disk, so the KVM image of each architecture is scanned:
# it is downloaded, checked against the published sha512sum.txt, and its root file system is
# mounted read-only for Syft to catalogue the Debian packages and the CloudStack jars in it.

set -euo pipefail

SPEC_VERSION=1.6
FIRST_VERSION=24
baseurl=${SYSTEMVM_BASE_URL:-https://download.cloudstack.org/systemvm}
syft=${SYFT:-syft}
version=
archs="x86_64 aarch64"
outputdir=.

usage() {
    cat <<END
usage: $0 -v template-version [-a architectures] [-o output-dir] [-h]
  -v the template version as the published file names carry it, for instance 24.0
  -a the architectures to scan (default: $archs)
  -o the directory to write systemvmtemplate-<version>-<arch>.cdx.json to (default: .)
  -h show this help

Runs on Linux and uses sudo to attach and mount the image read-only. Needs curl, bzip2,
qemu-img, losetup, lsblk, blkid, python3 and Syft (SYFT names the Syft command, default: syft).
SYSTEMVM_BASE_URL replaces $baseurl.
Templates are supported from version $FIRST_VERSION on.
END
}

while getopts v:a:o:h opt; do
    case "$opt" in
        v) version="$OPTARG" ;;
        a) archs="$OPTARG" ;;
        o) outputdir="$OPTARG" ;;
        h) usage; exit 0 ;;
        *) usage >&2; exit 1 ;;
    esac
done

if [ -z "$version" ]; then
    usage >&2
    exit 1
fi

major=${version%%.*}
if ! [[ "$major" =~ ^[0-9]+$ ]] || [ "$major" -lt "$FIRST_VERSION" ]; then
    echo "systemvm_sbom: version $version is not supported, SBOMs are made for templates from $FIRST_VERSION on" >&2
    exit 1
fi

for tool in curl bzip2 qemu-img losetup lsblk blkid python3 sudo "$syft"; do
    if ! command -v "$tool" > /dev/null; then
        echo "systemvm_sbom: $tool is required but not found" >&2
        exit 1
    fi
done

templateurl="$baseurl/$major"
outputdir=$(mkdir -p "$outputdir" && cd "$outputdir" && pwd)
workdir=$(mktemp -d)
mountpoint="$workdir/root"
loopdevice=

cleanup() {
    if mountpoint -q "$mountpoint" 2> /dev/null; then
        sudo umount "$mountpoint"
    fi
    if [ -n "$loopdevice" ]; then
        sudo losetup -d "$loopdevice"
    fi
    rm -rf "$workdir"
}
trap cleanup EXIT

fetch_template() {
    local file=$1
    curl -fsSL -o "$workdir/sha512sum.txt" "$templateurl/sha512sum.txt"
    curl -fsSL -o "$workdir/$file" "$templateurl/$file"
    if ! grep -E "^[0-9a-f]{128}  $file\$" "$workdir/sha512sum.txt" > "$workdir/$file.sha512"; then
        echo "systemvm_sbom: $file is not listed in $templateurl/sha512sum.txt" >&2
        exit 1
    fi
    (cd "$workdir" && sha512sum -c "$file.sha512")
}

# The root file system is the largest ext4 partition; /boot is ext2 and aarch64 adds an EFI partition.
# blkid reads the file system type from the partition itself, so this works without udev.
root_partition() {
    local name size type
    lsblk -nrbpo NAME,SIZE,TYPE "$1" | while read -r name size type; do
        if [ "$type" = part ] && [ "$(sudo blkid -o value -s TYPE "$name")" = ext4 ]; then
            echo "$size $name"
        fi
    done | sort -n | tail -n 1 | cut -d' ' -f2
}

mount_root() {
    local image=$1
    bzip2 -dc "$workdir/$image" > "$workdir/disk.qcow2"
    qemu-img convert -f qcow2 -O raw "$workdir/disk.qcow2" "$workdir/disk.raw"
    rm -f "$workdir/disk.qcow2"
    loopdevice=$(sudo losetup -r -P --find --show "$workdir/disk.raw")
    sudo udevadm settle 2> /dev/null || true
    local partition
    partition=$(root_partition "$loopdevice")
    if [ -z "$partition" ]; then
        echo "systemvm_sbom: no ext4 root file system found in $image" >&2
        exit 1
    fi
    mkdir -p "$mountpoint"
    sudo mount -o ro,noload "$partition" "$mountpoint"
}

unmount_root() {
    sudo umount "$mountpoint"
    sudo losetup -d "$loopdevice"
    loopdevice=
    rm -f "$workdir/disk.raw"
}

# Scans the mounted file system as Syft scans a container image: what is installed, from the
# package database and the archives on disk, and not the package manifests lying around.
# Individual files are left out, and so are the kernel modules: the kernel is listed by its
# Debian package, and listing its thousands of modules as packages only hides the packages.
scan_root() {
    local arch=$1 output=$2
    sudo env SYFT_FILE_METADATA_SELECTION=none "$(command -v "$syft")" scan "dir:$mountpoint" -q \
        --override-default-catalogers image --select-catalogers -linux-kernel-cataloger \
        --source-name systemvmtemplate --source-version "$version-$arch" \
        -o "cyclonedx-json@$SPEC_VERSION=$workdir/syft.cdx.json"
    sudo chown "$(id -u):$(id -g)" "$workdir/syft.cdx.json"
    describe_template "$workdir/syft.cdx.json" "$output" "$arch"
}

# Names the template as the SBOM's subject, with the image's download URL and checksum, so the
# SBOM can be tied to the exact image it was made from.
describe_template() {
    python3 - "$@" "$version" "$templateurl/$image" "$(cut -d' ' -f1 "$workdir/$image.sha512")" <<'END'
import json
import sys

source, output, arch, version, url, sha512 = sys.argv[1:7]
with open(source, encoding="utf-8") as f:
    bom = json.load(f)
supplier = {"name": "The Apache Software Foundation", "url": ["https://www.apache.org/"]}
ref = "pkg:generic/apache-cloudstack-systemvmtemplate@%s?arch=%s" % (version, arch)
subject = bom.setdefault("metadata", {}).get("component", {})
old_ref = subject.get("bom-ref")
subject.update({
    "type": "operating-system",
    "bom-ref": ref,
    "supplier": supplier,
    "name": "apache-cloudstack-systemvmtemplate",
    "version": version,
    "description": "CloudStack systemVM template %s for %s, all hypervisor formats" % (version, arch),
    "purl": ref,
    "hashes": [{"alg": "SHA-512", "content": sha512}],
    "externalReferences": [{"type": "distribution", "url": url}],
})
bom["metadata"]["component"] = subject
bom["metadata"]["supplier"] = supplier
dependencies = [d for d in bom.get("dependencies", []) if d.get("ref") not in (old_ref, ref)]
depended_on = {child for d in dependencies for child in d.get("dependsOn", [])}
top_level = [c["bom-ref"] for c in bom.get("components", []) if c.get("bom-ref") and c["bom-ref"] not in depended_on]
bom["dependencies"] = [{"ref": ref, "dependsOn": top_level}] + dependencies
with open(output, "w", encoding="utf-8") as f:
    json.dump(bom, f, indent=2)
    f.write("\n")
print("wrote %s: %d components" % (output, len(bom.get("components", []))))
END
}

for arch in $archs; do
    image="systemvmtemplate-$version-$arch-kvm.qcow2.bz2"
    echo "systemvm_sbom: $image"
    fetch_template "$image"
    mount_root "$image"
    scan_root "$arch" "$outputdir/systemvmtemplate-$version-$arch.cdx.json"
    unmount_root
    rm -f "$workdir/$image"
done
