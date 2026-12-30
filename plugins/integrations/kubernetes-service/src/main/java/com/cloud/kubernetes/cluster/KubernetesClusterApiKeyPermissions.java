// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.kubernetes.cluster;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.cloudstack.api.BaseCmd;
import org.apache.cloudstack.api.command.user.address.AssociateIPAddrCmd;
import org.apache.cloudstack.api.command.user.address.DisassociateIPAddrCmd;
import org.apache.cloudstack.api.command.user.address.ListPublicIpAddressesCmd;
import org.apache.cloudstack.api.command.user.config.ListCapabilitiesCmd;
import org.apache.cloudstack.api.command.user.firewall.CreateFirewallRuleCmd;
import org.apache.cloudstack.api.command.user.firewall.DeleteFirewallRuleCmd;
import org.apache.cloudstack.api.command.user.firewall.ListFirewallRulesCmd;
import org.apache.cloudstack.api.command.user.job.QueryAsyncJobResultCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.ListKubernetesClustersCmd;
import org.apache.cloudstack.api.command.user.kubernetes.cluster.ScaleKubernetesClusterCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.AssignToLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.CreateLBStickinessPolicyCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.CreateLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.DeleteLBStickinessPolicyCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.DeleteLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.ListLBStickinessPoliciesCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.ListLoadBalancerRuleInstancesCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.ListLoadBalancerRulesCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.RemoveFromLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.loadbalancer.UpdateLoadBalancerRuleCmd;
import org.apache.cloudstack.api.command.user.network.CreateNetworkACLCmd;
import org.apache.cloudstack.api.command.user.network.DeleteNetworkACLCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworkACLListsCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworkACLsCmd;
import org.apache.cloudstack.api.command.user.network.ListNetworksCmd;
import org.apache.cloudstack.api.command.user.network.UpdateNetworkACLItemCmd;
import org.apache.cloudstack.api.command.user.offering.ListDiskOfferingsCmd;
import org.apache.cloudstack.api.command.user.snapshot.CreateSnapshotCmd;
import org.apache.cloudstack.api.command.user.snapshot.DeleteSnapshotCmd;
import org.apache.cloudstack.api.command.user.snapshot.ListSnapshotsCmd;
import org.apache.cloudstack.api.command.user.vm.ListVMsCmd;
import org.apache.cloudstack.api.command.user.volume.AttachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.CreateVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DeleteVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.DetachVolumeCmd;
import org.apache.cloudstack.api.command.user.volume.ListVolumesCmd;
import org.apache.cloudstack.api.command.user.volume.ResizeVolumeCmd;
import org.apache.cloudstack.api.command.user.zone.ListZonesCmd;

/**
 * APIs which the API key of a CloudManaged Kubernetes cluster can call, grouped by the component that needs them.
 * Existing clusters get changes made here only when their API key is rotated.
 */
public final class KubernetesClusterApiKeyPermissions {

    // APIs called by apache/cloudstack-kubernetes-provider
    public static final List<Class<?>> CLOUD_PROVIDER_APIS = Arrays.asList(
            QueryAsyncJobResultCmd.class,
            ListCapabilitiesCmd.class,
            ListVMsCmd.class,
            ListNetworksCmd.class,
            ListPublicIpAddressesCmd.class,
            AssociateIPAddrCmd.class,
            DisassociateIPAddrCmd.class,
            ListLoadBalancerRulesCmd.class,
            CreateLoadBalancerRuleCmd.class,
            UpdateLoadBalancerRuleCmd.class,
            DeleteLoadBalancerRuleCmd.class,
            AssignToLoadBalancerRuleCmd.class,
            RemoveFromLoadBalancerRuleCmd.class,
            ListLoadBalancerRuleInstancesCmd.class,
            ListLBStickinessPoliciesCmd.class,
            CreateLBStickinessPolicyCmd.class,
            DeleteLBStickinessPolicyCmd.class,
            ListFirewallRulesCmd.class,
            CreateFirewallRuleCmd.class,
            DeleteFirewallRuleCmd.class,
            ListNetworkACLListsCmd.class,
            ListNetworkACLsCmd.class,
            CreateNetworkACLCmd.class,
            UpdateNetworkACLItemCmd.class,
            DeleteNetworkACLCmd.class
    );
    // APIs called by cloudstack/cloudstack-csi-driver
    public static final List<Class<?>> CSI_DRIVER_APIS = Arrays.asList(
            QueryAsyncJobResultCmd.class,
            ListZonesCmd.class,
            ListDiskOfferingsCmd.class,
            ListVMsCmd.class,
            ListVolumesCmd.class,
            CreateVolumeCmd.class,
            DeleteVolumeCmd.class,
            AttachVolumeCmd.class,
            DetachVolumeCmd.class,
            ResizeVolumeCmd.class,
            ListSnapshotsCmd.class,
            CreateSnapshotCmd.class,
            DeleteSnapshotCmd.class
    );
    // APIs called by the CloudStack provider of kubernetes/autoscaler
    public static final List<Class<?>> CLUSTER_AUTOSCALER_APIS = Arrays.asList(
            QueryAsyncJobResultCmd.class,
            ListKubernetesClustersCmd.class,
            ScaleKubernetesClusterCmd.class
    );
    // Called by version 1.2.0 of the Kubernetes provider. Only effective for admin accounts
    public static final String LIST_MANAGEMENT_SERVERS_METRICS_API = "listManagementServersMetrics";

    /** Names of all the APIs above. */
    public static final List<String> ALLOWED_APIS = Collections.unmodifiableList(
            Stream.concat(
                    Stream.of(CLOUD_PROVIDER_APIS, CSI_DRIVER_APIS, CLUSTER_AUTOSCALER_APIS)
                            .flatMap(List::stream)
                            .map(BaseCmd::getCommandNameByClass),
                    Stream.of(LIST_MANAGEMENT_SERVERS_METRICS_API))
            .distinct()
            .collect(Collectors.toList()));

    /** All the APIs of the account, used when dynamic roles are disabled. */
    public static final List<String> ALL_APIS = List.of("*");

    private KubernetesClusterApiKeyPermissions() {
    }
}
