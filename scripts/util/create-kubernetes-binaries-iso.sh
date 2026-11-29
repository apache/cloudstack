#!/bin/bash -x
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

set -o errexit
set -o nounset
set -o pipefail

if [ $# -lt 6 ]; then
    echo "Invalid input. Valid usage: ./create-kubernetes-binaries-iso.sh OUTPUT_PATH KUBERNETES_VERSION CNI_VERSION CRICTL_VERSION WEAVENET_NETWORK_YAML_CONFIG HEADLAMP_DASHBOARD_VERSION BUILD_NAME [ARCH] [ETCD_VERSION] [CILIUM_VERSION]"
    echo "eg: ./create-kubernetes-binaries-iso.sh ./ 1.11.4 0.7.1 1.11.1 https://github.com/weaveworks/weave/releases/download/latest_release/weave-daemonset-k8s-1.11.yaml 0.40.1 setup-v1.11.4 amd64"
    echo "If CILIUM_VERSION is set, the Cilium manifest is generated with helm and WEAVENET_NETWORK_YAML_CONFIG is ignored."
    echo "eg: ./create-kubernetes-binaries-iso.sh ./ 1.35.0 1.9.0 1.35.0 - 0.40.1 setup-v1.35.0 amd64 3.6.7 1.19.0"
    echo "Optional environment variable:"
    echo "  CEPH_CSI_VERSION  include this ceph-csi release (RBD driver), e.g. 3.18.2, for clusters created with cephcsimonitors"
    exit 1
fi

CILIUM_VERSION="${10:-}"
if [ -n "${CILIUM_VERSION}" ] && ! command -v helm > /dev/null 2>&1; then
  echo "ERROR: helm is required to generate the Cilium manifest. See https://helm.sh/docs/intro/install/"
  exit 1
fi

ARCH="amd64"
ARCH_SUFFIX="x86_64"
if [ -n "${8:-}" ]; then
  if [ "${8}" = "x86_64" ] || [ "${8}" = "amd64" ]; then
    ARCH="amd64"
    ARCH_SUFFIX="x86_64"
  elif [ "${8}" = "aarch64" ] || [ "${8}" = "arm64" ]; then
    ARCH="arm64"
    ARCH_SUFFIX="aarch64"
  else
    echo "ERROR: ARCH must be one of: x86_64, amd64, aarch64 or arm64. If the optional parameter ARCH is not set then 'x86_64' is used."
    exit 1
  fi
fi

if ! command -v mkisofs > /dev/null 2>&1; then
  echo "ERROR: mkisofs is required to build the ISO (e.g. install the genisoimage package)."
  exit 1
fi

RELEASE="v${2}"
# Kubernetes versions older than this get kubelet.service and 10-kubeadm.conf from
# the kubernetes repository, newer versions use the copies shipped in ./cks/
MIN_UPSTREAM_VERSION="1.18.0"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# version_lt returns 0 (true) if $1 < $2 using version-aware comparison
version_lt() {
  [ "$(printf '%s\n%s' "$1" "$2" | sort -V | head -n1)" = "$1" ] && [ "$1" != "$2" ]
}

output_dir="${1}"
start_dir="$PWD"
iso_dir="$(mktemp -d)"
trap 'rm -rf "${iso_dir}"' EXIT
working_dir="${iso_dir}/"
if [ -n "${7:-}" ]; then
  build_name="${7}-${ARCH_SUFFIX}.iso"
else
  build_name="setup-${RELEASE}-${ARCH_SUFFIX}.iso"
fi

CNI_VERSION="v${3}"
echo "Downloading CNI ${CNI_VERSION}..."
cni_dir="${working_dir}/cni/"
mkdir -p "${cni_dir}"
if ! curl -fL "https://github.com/containernetworking/plugins/releases/download/${CNI_VERSION}/cni-plugins-linux-${ARCH}-${CNI_VERSION}.tgz" -o "${cni_dir}/cni-plugins-${ARCH}.tgz"; then
  echo "Primary CNI URL failed, trying legacy URL format..."
  curl -fL "https://github.com/containernetworking/plugins/releases/download/${CNI_VERSION}/cni-plugins-${ARCH}-${CNI_VERSION}.tgz" -o "${cni_dir}/cni-plugins-${ARCH}.tgz"
fi

CRICTL_VERSION="v${4}"
echo "Downloading CRI tools ${CRICTL_VERSION}..."
crictl_dir="${working_dir}/cri-tools/"
mkdir -p "${crictl_dir}"
curl -fL "https://github.com/kubernetes-incubator/cri-tools/releases/download/${CRICTL_VERSION}/crictl-${CRICTL_VERSION}-linux-${ARCH}.tar.gz" -o "${crictl_dir}/crictl-linux-${ARCH}.tar.gz"

echo "Downloading Kubernetes tools ${RELEASE}..."
k8s_dir="${working_dir}/k8s"
mkdir -p "${k8s_dir}"
cd "${k8s_dir}"
curl -fL --remote-name-all https://dl.k8s.io/release/${RELEASE}/bin/linux/${ARCH}/{kubeadm,kubelet,kubectl}
kubeadm_file_permissions=`stat --format '%a' kubeadm`
chmod +x kubeadm

echo "Downloading kubelet.service ${RELEASE}..."
cd "${start_dir}"
kubelet_service_file="${working_dir}/kubelet.service"
touch "${kubelet_service_file}"
if version_lt "${2}" "${MIN_UPSTREAM_VERSION}"; then
  curl -sSfL "https://raw.githubusercontent.com/kubernetes/kubernetes/${RELEASE}/build/debs/kubelet.service" | sed "s:/usr/bin:/opt/bin:g" > ${kubelet_service_file}
else
  sed "s:/usr/bin:/opt/bin:g" "${SCRIPT_DIR}/cks/kubelet.service" > ${kubelet_service_file}
fi

echo "Downloading 10-kubeadm.conf ${RELEASE}..."
kubeadm_conf_file="${working_dir}/10-kubeadm.conf"
touch "${kubeadm_conf_file}"
if version_lt "${2}" "${MIN_UPSTREAM_VERSION}"; then
  curl -sSfL "https://raw.githubusercontent.com/kubernetes/kubernetes/${RELEASE}/build/debs/10-kubeadm.conf" | sed "s:/usr/bin:/opt/bin:g" > ${kubeadm_conf_file}
else
  sed "s:/usr/bin:/opt/bin:g" "${SCRIPT_DIR}/cks/10-kubeadm.conf" > ${kubeadm_conf_file}
fi

network_conf_file="${working_dir}/network.yaml"
if [ -n "${CILIUM_VERSION}" ]; then
  echo "Generating Cilium ${CILIUM_VERSION} manifest..."
  # The pod CIDR avoids the default 10.0.0.0/8, which overlaps the usual CloudStack guest networks.
  # Images are referenced by tag only: with tag@digest references, the kubelet does not find the
  # images imported from the ISO and pulls them from the registry.
  helm template cilium cilium \
    --repo https://helm.cilium.io/ \
    --version "${CILIUM_VERSION}" \
    --kube-version "${RELEASE}" \
    --namespace kube-system \
    --set kubeProxyReplacement=true \
    --set "ipam.operator.clusterPoolIPv4PodCIDRList={10.168.0.0/16}" \
    --set image.useDigest=false \
    --set operator.image.useDigest=false \
    --set envoy.image.useDigest=false > "${network_conf_file}"
else
  NETWORK_CONFIG_URL="${5}"
  echo "Downloading network config ${NETWORK_CONFIG_URL}"
  curl -sSfL ${NETWORK_CONFIG_URL} -o ${network_conf_file}
fi

HEADLAMP_DASHBOARD_VERSION="${6}"
HEADLAMP_DASHBOARD_URL="https://raw.githubusercontent.com/kubernetes-sigs/headlamp/v${HEADLAMP_DASHBOARD_VERSION}/kubernetes-headlamp.yaml"
echo "Downloading Headlamp manifest from ${HEADLAMP_DASHBOARD_URL}"
headlamp_conf_file="${working_dir}/headlamp.yaml"
curl -sSfL ${HEADLAMP_DASHBOARD_URL} -o ${headlamp_conf_file}
# The upstream manifest always uses the latest image, pin it to the requested version
sed -i "s|ghcr.io/headlamp-k8s/headlamp:latest|ghcr.io/headlamp-k8s/headlamp:v${HEADLAMP_DASHBOARD_VERSION}|" ${headlamp_conf_file}

# TODO : Change the url once merged
AUTOSCALER_URL="https://raw.githubusercontent.com/kubernetes/autoscaler/master/cluster-autoscaler/cloudprovider/cloudstack/examples/cluster-autoscaler-standard.yaml"
echo "Downloading kubernetes cluster autoscaler ${AUTOSCALER_URL}"
autoscaler_conf_file="${working_dir}/autoscaler.yaml"
curl -sSfL ${AUTOSCALER_URL} -o ${autoscaler_conf_file}

PROVIDER_URL="https://raw.githubusercontent.com/apache/cloudstack-kubernetes-provider/main/deployment.yaml"
echo "Downloading kubernetes cluster provider ${PROVIDER_URL}"
provider_conf_file="${working_dir}/provider.yaml"
curl -sSfL ${PROVIDER_URL} -o ${provider_conf_file}

csi_conf_file="${working_dir}/manifest.yaml"
echo "Including CloudStack CSI Driver manifest"
wget https://github.com/cloudstack/cloudstack-csi-driver/releases/download/v3.0.0/snapshot-crds.yaml -O ${working_dir}/snapshot-crds.yaml
wget https://github.com/cloudstack/cloudstack-csi-driver/releases/download/v3.0.0/manifest.yaml -O ${csi_conf_file}

CEPH_CSI_VERSION="${CEPH_CSI_VERSION:-}"
if [ -n "${CEPH_CSI_VERSION}" ]; then
  CEPH_CSI_VERSION="v${CEPH_CSI_VERSION#v}"
  echo "Including ceph-csi ${CEPH_CSI_VERSION} RBD driver manifests"
  ceph_csi_dir="${working_dir}/ceph-csi"
  mkdir -p "${ceph_csi_dir}"
  for manifest in csidriver.yaml csi-provisioner-rbac.yaml csi-nodeplugin-rbac.yaml csi-rbdplugin-provisioner.yaml csi-rbdplugin.yaml; do
    curl -fsSL "https://raw.githubusercontent.com/ceph/ceph-csi/${CEPH_CSI_VERSION}/deploy/rbd/kubernetes/${manifest}" -o "${ceph_csi_dir}/${manifest}"
  done
  # The upstream manifests use the default namespace
  sed -i "s/namespace: default/namespace: ceph-csi-rbd/" "${ceph_csi_dir}"/*.yaml
fi

echo "Fetching k8s docker images..."
if ! ctr -v; then
    echo "Installing containerd..."
    if [ -f /etc/redhat-release ]; then
      sudo yum -y remove docker-common docker container-selinux docker-selinux docker-engine
      sudo yum -y install lvm2 device-mapper device-mapper-persistent-data device-mapper-event device-mapper-libs device-mapper-event-libs
      sudo yum install -y container-selinux containerd.io
    elif [ -f /etc/lsb-release ]; then
      sudo apt update && sudo apt install containerd.io -y
    fi
    sudo systemctl enable containerd && sudo systemctl start containerd
fi
mkdir -p "${working_dir}/docker"
output=`${k8s_dir}/kubeadm config images list --kubernetes-version=${RELEASE}`

# Don't forget about the yaml images !
for i in "${network_conf_file}" "${headlamp_conf_file}" "${autoscaler_conf_file}" "${provider_conf_file}" "${csi_conf_file}"
do
  images=$({ grep "image:" "$i" || true; } | cut -d ':' -f2- | tr -d " \"'")
  output=$(printf "%s\n%s" "${output}" "${images}")
done

if [ -n "${CEPH_CSI_VERSION}" ]; then
  ceph_csi_images=$({ grep -h "image:" "${ceph_csi_dir}"/*.yaml || true; } | cut -d ':' -f2- | tr -d " \"'")
  output=$(printf "%s\n%s" "${output}" "${ceph_csi_images}")
fi

# The same image can be referenced several times, pull each one only once
output=$(printf "%s\n" "${output}" | sed '/^$/d' | sort -u)

while read -r line; do
    echo "Downloading image $line ---"
    if [[ $line == kubernetesui* ]] || [[ $line == apache* ]] || [[ $line == weaveworks* ]]; then
      line="docker.io/${line}"
    fi
    sudo ctr image pull "$line"
    image_name=`echo "$line" | grep -oE "[^/]+$"`
    sudo ctr image export "${working_dir}/docker/$image_name.tar" "$line"
    sudo ctr image rm "$line"
done <<< "$output"

echo "Restore kubeadm permissions..."
if [ -z "${kubeadm_file_permissions}" ]; then
    kubeadm_file_permissions=644
fi
chmod ${kubeadm_file_permissions} "${working_dir}/k8s/kubeadm"

echo "Updating imagePullPolicy to IfNotPresent in yaml files..."
sed -i "s/imagePullPolicy:.*/imagePullPolicy: IfNotPresent/g" ${working_dir}/*.yaml

# Optional parameter ETCD_VERSION
if [ -n "${9:-}" ]; then
  # Install etcd dependencies
  etcd_dir="${working_dir}/etcd"
  mkdir -p "${etcd_dir}"
  ETCD_VERSION=v${9}
  # The file name stays etcd-linux-amd64.tar.gz for every ARCH, etcd-node.yml expects it
  wget -q --show-progress "https://github.com/etcd-io/etcd/releases/download/${ETCD_VERSION}/etcd-${ETCD_VERSION}-linux-${ARCH}.tar.gz" -O ${etcd_dir}/etcd-linux-amd64.tar.gz
fi

mkisofs -o "${output_dir}/${build_name}" -J -R -l "${iso_dir}"
