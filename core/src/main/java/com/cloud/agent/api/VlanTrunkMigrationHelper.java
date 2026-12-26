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
package com.cloud.agent.api;

import java.net.URI;
import java.util.Collection;
import java.util.Map;

import org.apache.commons.collections.MapUtils;
import org.apache.logging.log4j.Logger;

import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.network.Network;
import com.cloud.network.Networks;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.vm.NicVO;
import com.cloud.vm.dao.NicDao;

public class VlanTrunkMigrationHelper {

    private static final String NATIVE_VLAN_ON_FILTERING_HOST_REASON =
            "Instance has a NIC on VLAN 1, the native VLAN of the guest bridge, but this host has VLAN filtering enabled";

    // matches AgentManager.send's signature so callers can pass agentManager::send without core depending on AgentManager
    @FunctionalInterface
    public interface CommandSender {
        Answer send(Long hostId, Command cmd) throws AgentUnavailableException, OperationTimedoutException;
    }

    private VlanTrunkMigrationHelper() {
    }

    public static void populateVlanTrunkMigrationDetails(MigrateCommand migrateCommand, PrepareForMigrationAnswer prepareForMigrationAnswer,
            HostDetailsDao hostDetailsDao, long destHostId) {
        Map<String, String> nicBridgeMapping = prepareForMigrationAnswer.getNicBridgeMapping();
        if (MapUtils.isNotEmpty(nicBridgeMapping)) {
            migrateCommand.setNicBridgeMapping(nicBridgeMapping);
        }

        // per-nic, read live off the destination host's own resolved bridge during PrepareForMigration -
        // not a single host-wide flag, since a host can have vlan_filtering enabled on one Guest physical
        // network's bridge and not another
        Map<String, Boolean> nicVlanFilteringMapping = prepareForMigrationAnswer.getNicVlanFilteringMapping();
        if (MapUtils.isNotEmpty(nicVlanFilteringMapping)) {
            migrateCommand.setNicVlanFilteringMapping(nicVlanFilteringMapping);
        }

        DetailVO destVlanTrunkXmlDetail = hostDetailsDao.findDetail(destHostId, Host.HOST_VLAN_TRUNK_XML_SUPPORTED);
        migrateCommand.setDestVlanTrunkXmlSupported(destVlanTrunkXmlDetail == null ? null : Boolean.parseBoolean(destVlanTrunkXmlDetail.getValue()));
    }

    public static boolean vmNeedsPostMigrationVlanTrunkMembership(long vmId, long dstHostId, NicDao nicDao, NetworkDao networkDao, HostDetailsDao hostDetailsDao) {
        DetailVO trunkXmlDetail = hostDetailsDao.findDetail(dstHostId, Host.HOST_VLAN_TRUNK_XML_SUPPORTED);
        if (trunkXmlDetail != null && Boolean.parseBoolean(trunkXmlDetail.getValue())) {
            return false;
        }
        return nicDao.listByVmId(vmId).stream().anyMatch(nic -> nicNeedsManualVlanMembership(nic, dstHostId, networkDao, hostDetailsDao));
    }

    // A multi-VLAN trunk nic needs a VLAN-filtering host (on its own physical network's bridge); a Guest VLAN 1
    // nic needs a legacy (non-filtering) host on ITS physical network, as the shared bridge's PVID is VLAN 1.
    // Each nic is checked against its own network's physical network, not one flag for the whole host. Null when the host fits.
    public static String getVlanFilteringUnsuitableReason(long vmId, long hostId, NicDao nicDao, NetworkDao networkDao, HostDetailsDao hostDetailsDao) {
        for (NicVO nic : nicDao.listByVmId(vmId)) {
            Long physicalNetworkId = resolvePhysicalNetworkId(nic, networkDao);
            if (physicalNetworkId == null) {
                continue;
            }
            boolean vlanFilteringEnabled = isVlanFilteringEnabled(hostId, physicalNetworkId, hostDetailsDao);
            if (nic.getMultiNetwork() && !vlanFilteringEnabled) {
                return "Instance has a multi-VLAN trunk NIC, but this host's bridge for that NIC's physical network does not have VLAN filtering enabled";
            }
            if (isNativeVlanGuestNic(nic, networkDao) && vlanFilteringEnabled) {
                return NATIVE_VLAN_ON_FILTERING_HOST_REASON;
            }
        }
        return null;
    }

    // For a network about to be plugged into a running Instance on this host.
    public static String getNativeVlanUnsuitableReason(Network network, long hostId, HostDetailsDao hostDetailsDao) {
        return isNativeVlanGuestNetwork(network) && network.getPhysicalNetworkId() != null
                && isVlanFilteringEnabled(hostId, network.getPhysicalNetworkId(), hostDetailsDao) ? NATIVE_VLAN_ON_FILTERING_HOST_REASON : null;
    }

    public static boolean hasTrunkNic(Collection<NicVO> nics) {
        return nics.stream().anyMatch(NicVO::getMultiNetwork);
    }

    // Only Guest nics ride the shared bridge; Public, Management and Storage nics use their own bridges.
    public static boolean hasNativeVlanGuestNic(Collection<NicVO> nics, NetworkDao networkDao) {
        return nics.stream().anyMatch(nic -> isNativeVlanGuestNic(nic, networkDao));
    }

    public static boolean isNativeVlanGuestNetwork(Network network) {
        return network.getTrafficType() == Networks.TrafficType.Guest && isNativeVlan(network.getBroadcastUri());
    }

    private static boolean isVlanFilteringEnabled(long hostId, long physicalNetworkId, HostDetailsDao hostDetailsDao) {
        DetailVO vlanFilteringDetail = hostDetailsDao.findDetail(hostId, Host.HOST_VLAN_FILTERING_ENABLED_PREFIX + physicalNetworkId);
        return vlanFilteringDetail != null && Boolean.parseBoolean(vlanFilteringDetail.getValue());
    }

    private static Long resolvePhysicalNetworkId(NicVO nic, NetworkDao networkDao) {
        NetworkVO network = networkDao.findById(nic.getNetworkId());
        return network == null ? null : network.getPhysicalNetworkId();
    }

    // a stopped Instance's nics carry no broadcast URI (released on stop), so fall back to the network's
    private static boolean isNativeVlanGuestNic(NicVO nic, NetworkDao networkDao) {
        if (nic.getMultiNetwork()) {
            return false;
        }
        URI nicBroadcastUri = nic.getBroadcastUri();
        if (nicBroadcastUri != null && !isNativeVlan(nicBroadcastUri)) {
            return false;
        }
        NetworkVO network = networkDao.findById(nic.getNetworkId());
        if (network == null || network.getTrafficType() != Networks.TrafficType.Guest) {
            return false;
        }
        return isNativeVlan(nicBroadcastUri != null ? nicBroadcastUri : network.getBroadcastUri());
    }

    private static boolean isNativeVlan(URI broadcastUri) {
        return broadcastUri != null && Networks.BroadcastDomainType.getSchemeValue(broadcastUri) == Networks.BroadcastDomainType.Vlan
                && "1".equals(Networks.BroadcastDomainType.getValue(broadcastUri));
    }

    public static boolean nicNeedsManualVlanMembership(NicVO nic, long hostId, NetworkDao networkDao, HostDetailsDao hostDetailsDao) {
        if (nic.getBroadcastUri() == null || Networks.BroadcastDomainType.getSchemeValue(nic.getBroadcastUri()) != Networks.BroadcastDomainType.Vlan) {
            return false;
        }
        if (nic.getMultiNetwork()) {
            return true;
        }
        Long physicalNetworkId = resolvePhysicalNetworkId(nic, networkDao);
        return physicalNetworkId != null && isVlanFilteringEnabled(hostId, physicalNetworkId, hostDetailsDao);
    }

    public static void sendPostMigrationVlanTrunkMembershipIfNeeded(VirtualMachineTO vmTO, long dstHostId,
            NicDao nicDao, NetworkDao networkDao, HostDetailsDao hostDetailsDao, CommandSender commandSender, Logger logger) {
        if (!vmNeedsPostMigrationVlanTrunkMembership(vmTO.getId(), dstHostId, nicDao, networkDao, hostDetailsDao)) {
            return;
        }
        final String warningMsg = "Post-migration VLAN trunk membership tasks did not complete for VM [{}] "
                + "on destination host [{}]: {}. Migration completed but VLAN membership may need manual correction.";
        try {
            PostMigrationCommand postMigrationCommand = new PostMigrationCommand(vmTO, vmTO.getName());
            Answer postMigrationAnswer = commandSender.send(dstHostId, postMigrationCommand);
            if (postMigrationAnswer == null || !postMigrationAnswer.getResult()) {
                String details = postMigrationAnswer != null ? postMigrationAnswer.getDetails() : "null answer returned";
                logger.warn(warningMsg, vmTO, dstHostId, details);
            }
        } catch (Exception e) {
            logger.warn(warningMsg, vmTO, dstHostId, e.getMessage(), e);
        }
    }
}
