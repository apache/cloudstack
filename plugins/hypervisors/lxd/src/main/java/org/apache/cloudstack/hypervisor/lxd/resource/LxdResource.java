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

package org.apache.cloudstack.hypervisor.lxd.resource;

import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckHealthAnswer;
import com.cloud.agent.api.CheckHealthCommand;
import com.cloud.agent.api.CheckNetworkAnswer;
import com.cloud.agent.api.CheckNetworkCommand;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.CreateStoragePoolCommand;
import com.cloud.agent.api.DeleteStoragePoolCommand;
import com.cloud.agent.api.GetHostStatsAnswer;
import com.cloud.agent.api.GetHostStatsCommand;
import com.cloud.agent.api.GetStorageStatsAnswer;
import com.cloud.agent.api.GetStorageStatsCommand;
import com.cloud.agent.api.GetVmStatsAnswer;
import com.cloud.agent.api.GetVmStatsCommand;
import com.cloud.agent.api.GetVncPortAnswer;
import com.cloud.agent.api.GetVncPortCommand;
import com.cloud.agent.api.HostStatsEntry;
import com.cloud.agent.api.HostVmStateReportEntry;
import com.cloud.agent.api.MaintainAnswer;
import com.cloud.agent.api.MaintainCommand;
import com.cloud.agent.api.MigrateAnswer;
import com.cloud.agent.api.MigrateCommand;
import com.cloud.agent.api.PingCommand;
import com.cloud.agent.api.PingRoutingCommand;
import com.cloud.agent.api.PlugNicAnswer;
import com.cloud.agent.api.PlugNicCommand;
import com.cloud.agent.api.ReadyAnswer;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.api.RebootAnswer;
import com.cloud.agent.api.RebootCommand;
import com.cloud.agent.api.SecurityGroupRuleAnswer;
import com.cloud.agent.api.SecurityGroupRulesCmd;
import com.cloud.agent.api.StartAnswer;
import com.cloud.agent.api.StartCommand;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.agent.api.StopAnswer;
import com.cloud.agent.api.StopCommand;
import com.cloud.agent.api.UnPlugNicAnswer;
import com.cloud.agent.api.UnPlugNicCommand;
import com.cloud.agent.api.VmStatsEntry;
import com.cloud.agent.api.storage.DestroyCommand;
import com.cloud.agent.api.to.DataTO;
import com.cloud.agent.api.to.DiskTO;
import com.cloud.agent.api.to.NicTO;
import com.cloud.agent.api.to.StorageFilerTO;
import com.cloud.agent.api.to.VirtualMachineTO;
import com.cloud.cpu.CPU;
import com.cloud.host.Host.Type;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.network.Networks;
import com.cloud.resource.ServerResource;
import com.cloud.resource.ServerResourceBase;
import com.cloud.storage.Volume;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.PowerState;

import org.apache.cloudstack.hypervisor.lxd.client.LxdClient;
import org.apache.cloudstack.hypervisor.lxd.storage.LxdStorageAdaptor;
import org.apache.cloudstack.storage.command.AttachAnswer;
import org.apache.cloudstack.storage.command.AttachCommand;
import org.apache.cloudstack.storage.command.CopyCmdAnswer;
import org.apache.cloudstack.storage.command.CopyCommand;
import org.apache.cloudstack.storage.command.CreateObjectAnswer;
import org.apache.cloudstack.storage.command.CreateObjectCommand;
import org.apache.cloudstack.storage.command.DettachAnswer;
import org.apache.cloudstack.storage.command.DettachCommand;
import org.apache.cloudstack.storage.to.TemplateObjectTO;
import org.apache.cloudstack.storage.to.VolumeObjectTO;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.naming.ConfigurationException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ServerResource implementation for managing LXD / Incus container hosts.
 * Handles container lifecycle (user VMs & System VMs), live migration, NIC hot-plugging,
 * cloud-init injection, and storage volume attachments & snapshots.
 */
public class LxdResource extends ServerResourceBase implements ServerResource {
    private static final Logger s_logger = LogManager.getLogger(LxdResource.class);

    private LxdClient client;
    private LxdStorageAdaptor storageAdaptor;
    private String guid;
    private String zoneId;
    private String podId;
    private String clusterId;
    private String ipaddress;

    public void setLxdClient(LxdClient client) {
        this.client = client;
    }

    public void setStorageAdaptor(LxdStorageAdaptor storageAdaptor) {
        this.storageAdaptor = storageAdaptor;
    }

    @Override
    public String getDefaultScriptsDir() {
        return "scripts/hypervisor/lxd";
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        super.configure(name, params);
        this.name = name;
        this.guid = (String) params.get("guid");
        this.zoneId = params.get("zoneId") != null ? (String) params.get("zoneId") : (String) params.get("zone");
        this.podId = params.get("podId") != null ? (String) params.get("podId") : (String) params.get("pod");
        this.clusterId = params.get("clusterId") != null ? (String) params.get("clusterId") : (String) params.get("cluster");
        this.ipaddress = params.get("ipaddress") != null ? (String) params.get("ipaddress") : (String) params.get("ip");
        if (StringUtils.isBlank(this.ipaddress)) {
            try {
                this.ipaddress = InetAddress.getLocalHost().getHostAddress();
            } catch (UnknownHostException e) {
                this.ipaddress = "127.0.0.1";
            }
        }
        String url = (String) params.get("url");
        if (StringUtils.isBlank(url)) {
            url = "unix://local";
        }
        if (client == null) {
            String keyStore = params.get("keystore.path") != null
                    ? (String) params.get("keystore.path") : System.getProperty("lxd.keystore.path");
            String keyPass = params.get("keystore.password") != null
                    ? (String) params.get("keystore.password") : System.getProperty("lxd.keystore.password");
            String trustStore = params.get("truststore.path") != null
                    ? (String) params.get("truststore.path") : System.getProperty("lxd.truststore.path");
            client = new LxdClient(url, keyStore, keyPass, trustStore);
        }
        if (storageAdaptor == null) {
            String poolName = params.get("poolName") != null ? (String) params.get("poolName") : "default";
            String poolType = params.get("poolType") != null ? (String) params.get("poolType") : "dir";
            storageAdaptor = new LxdStorageAdaptor(poolName, poolType, client);
        }
        s_logger.info("Configured LXD ServerResource with GUID: {}, IP: {}", guid, ipaddress);
        return true;
    }

    @Override
    public StartupCommand[] initialize() {
        LxdClient.HostResources res = client != null ? client.getHostResources() : new LxdClient.HostResources();
        int cpus = res.getCpus() > 0 ? res.getCpus() : Runtime.getRuntime().availableProcessors();
        long speedMhz = res.getCpuSpeedMhz() > 0 ? res.getCpuSpeedMhz() : 2000L;
        long totalRam = res.getTotalMemoryBytes() > 0 ? res.getTotalMemoryBytes() : 4L * 1024L * 1024L * 1024L;
        long dom0Ram = Math.min(1024L * 1024L * 1024L, totalRam / 8);

        final StartupRoutingCommand cmd = new StartupRoutingCommand(
                cpus, speedMhz, totalRam, dom0Ram, "hvm", HypervisorType.LXD, Networks.RouterPrivateIpStrategy.HostLocal);
        cmd.setDataCenter(zoneId != null ? zoneId : "1");
        cmd.setPod(podId != null ? podId : "1");
        cmd.setCluster(clusterId != null ? clusterId : "1");
        cmd.setHostType(Type.Routing);
        cmd.setName(name);
        cmd.setGuid(guid);
        cmd.setPrivateIpAddress(ipaddress);
        cmd.setPrivateNetmask("255.255.255.0");
        cmd.setPrivateMacAddress("02:00:1a:2b:3c:4d");
        String version = LxdResource.class.getPackage().getImplementationVersion();
        cmd.setVersion(StringUtils.isNotBlank(version) ? version : "4.23.0.0");
        cmd.setCpuArch(resolveCpuArch(res.getArchitecture()));
        return new StartupCommand[] {cmd};
    }

    static String resolveCpuArch(String rawArch) {
        String candidate = StringUtils.isNotBlank(rawArch) ? rawArch : System.getProperty("os.arch", "x86_64");
        String lower = candidate.trim().toLowerCase(java.util.Locale.ROOT);
        if ("aarch64".equals(lower) || "arm64".equals(lower)) {
            return CPU.CPUArch.arm64.getType();
        }
        return CPU.CPUArch.amd64.getType();
    }

    @Override
    public Answer executeRequest(Command cmd) {
        if (cmd instanceof ReadyCommand) {
            return new ReadyAnswer((ReadyCommand) cmd);
        } else if (cmd instanceof CheckNetworkCommand) {
            return new CheckNetworkAnswer((CheckNetworkCommand) cmd, true, null);
        } else if (cmd instanceof MaintainCommand) {
            return new MaintainAnswer((MaintainCommand) cmd);
        } else if (cmd instanceof CheckHealthCommand) {
            boolean healthy = client != null && client.checkConnectivity();
            return new CheckHealthAnswer((CheckHealthCommand) cmd, healthy);
        } else if (cmd instanceof StartCommand) {
            return execute((StartCommand) cmd);
        } else if (cmd instanceof StopCommand) {
            return execute((StopCommand) cmd);
        } else if (cmd instanceof RebootCommand) {
            return execute((RebootCommand) cmd);
        } else if (cmd instanceof DestroyCommand) {
            return execute((DestroyCommand) cmd);
        } else if (cmd instanceof GetHostStatsCommand) {
            return execute((GetHostStatsCommand) cmd);
        } else if (cmd instanceof GetVmStatsCommand) {
            return execute((GetVmStatsCommand) cmd);
        } else if (cmd instanceof GetVncPortCommand) {
            return execute((GetVncPortCommand) cmd);
        } else if (cmd instanceof MigrateCommand) {
            return execute((MigrateCommand) cmd);
        } else if (cmd instanceof PlugNicCommand) {
            return execute((PlugNicCommand) cmd);
        } else if (cmd instanceof UnPlugNicCommand) {
            return execute((UnPlugNicCommand) cmd);
        } else if (cmd instanceof AttachCommand) {
            return execute((AttachCommand) cmd);
        } else if (cmd instanceof DettachCommand) {
            return execute((DettachCommand) cmd);
        } else if (cmd instanceof CreateObjectCommand) {
            return execute((CreateObjectCommand) cmd);
        } else if (cmd instanceof CopyCommand) {
            return execute((CopyCommand) cmd);
        } else if (cmd instanceof GetStorageStatsCommand) {
            return execute((GetStorageStatsCommand) cmd);
        } else if (cmd instanceof CreateStoragePoolCommand) {
            return execute((CreateStoragePoolCommand) cmd);
        } else if (cmd instanceof DeleteStoragePoolCommand) {
            return execute((DeleteStoragePoolCommand) cmd);
        } else if (cmd instanceof SecurityGroupRulesCmd) {
            return execute((SecurityGroupRulesCmd) cmd);
        }
        return Answer.createUnsupportedCommandAnswer(cmd);
    }

    private Answer execute(CopyCommand cmd) {
        DataTO srcTO = cmd.getSrcTO();
        DataTO destTO = cmd.getDestTO();
        s_logger.info("Executing CopyCommand from {} to {}",
                srcTO != null ? srcTO.getPath() : "null",
                destTO != null ? destTO.getObjectType() : "null");
        if (destTO instanceof TemplateObjectTO) {
            TemplateObjectTO destTemplate = new TemplateObjectTO();
            destTemplate.setPath(srcTO != null ? srcTO.getPath() : destTO.getPath());
            destTemplate.setSize(((TemplateObjectTO) destTO).getSize());
            return new CopyCmdAnswer(destTemplate);
        }
        if (destTO instanceof VolumeObjectTO) {
            VolumeObjectTO srcVol = (VolumeObjectTO) destTO;
            VolumeObjectTO destVol = new VolumeObjectTO();
            String volName = (srcTO != null && StringUtils.isNotBlank(srcTO.getPath()))
                    ? srcTO.getPath()
                    : (StringUtils.isNotBlank(srcVol.getUuid()) ? srcVol.getUuid() : srcVol.getName());
            destVol.setPath(volName);
            destVol.setSize(srcVol.getSize());
            return new CopyCmdAnswer(destVol);
        }
        return new CopyCmdAnswer(destTO);
    }

    private Answer execute(GetVncPortCommand cmd) {
        s_logger.info("Executing GetVncPortCommand for VM: {}", cmd.getName());
        LxdClient.ContainerInfo info = client.getContainer(cmd.getName());
        if (info == null || !"Running".equalsIgnoreCase(info.getState())) {
            return new GetVncPortAnswer(cmd, "Container '" + cmd.getName() + "' is not running");
        }
        String consoleEndpoint = client.getConsoleEndpoint(cmd.getName());
        s_logger.debug("Resolved console endpoint for '{}': {}", cmd.getName(), consoleEndpoint);
        return new GetVncPortAnswer(cmd, ipaddress, 5900);
    }

    private String resolveVlanId(NicTO nic) {
        if (nic == null || nic.getBroadcastUri() == null) {
            return null;
        }
        if (Networks.BroadcastDomainType.Vlan.scheme().equalsIgnoreCase(nic.getBroadcastUri().getScheme())) {
            String val = Networks.BroadcastDomainType.getValue(nic.getBroadcastUri());
            return StringUtils.isNumeric(val) ? val : null;
        }
        return null;
    }

    private String resolveTemplateImage(VirtualMachineTO vmTO) {
        if (vmTO.getDisks() != null) {
            for (DiskTO disk : vmTO.getDisks()) {
                if (disk.getType() == Volume.Type.ROOT && disk.getData() != null && StringUtils.isNotBlank(disk.getData().getPath())) {
                    return disk.getData().getPath();
                }
            }
        }
        if (StringUtils.isNotBlank(vmTO.getOs())) {
            String osLower = vmTO.getOs().toLowerCase();
            if (osLower.contains("debian")) {
                return "images:debian/12";
            } else if (osLower.contains("alpine")) {
                return "images:alpine/3.22";
            } else if (osLower.contains("alma")) {
                return "images:almalinux/9";
            }
        }
        return "ubuntu:22.04";
    }

    private Answer execute(StartCommand cmd) {
        VirtualMachineTO vmTO = cmd.getVirtualMachine();
        String vmName = vmTO.getName();
        int cpus = vmTO.getCpus();
        long ramMB = vmTO.getMaxRam() / (1024L * 1024L);
        String image = resolveTemplateImage(vmTO);

        s_logger.info("Executing StartCommand for LXD container: {} (image: {})", vmName, image);
        if (!client.createContainer(vmName, image, cpus, ramMB)) {
            return new StartAnswer(cmd, "Failed to create/configure LXD container " + vmName);
        }

        if (vmTO.getType() != null && vmTO.getType() != VirtualMachine.Type.User) {
            if (!client.configureSystemVm(vmName)) {
                return new StartAnswer(cmd, "Failed to configure SystemVM nesting/modules for " + vmName);
            }
        }

        if (StringUtils.isNotBlank(vmTO.getBootArgs())) {
            if (!client.pushFile(vmName, vmTO.getBootArgs(), "/var/cache/cloud/cmdline")) {
                s_logger.warn("Failed to push bootArgs cmdline for container {}", vmName);
            }
        }

        String userData = vmTO.getDetails() != null ? vmTO.getDetails().get("userData") : null;
        if (StringUtils.isNotBlank(userData)) {
            if (!client.applyCloudInit(vmName, userData, null)) {
                s_logger.warn("Failed to apply cloud-init user-data for container {}", vmName);
            }
        }

        if (vmTO.getNics() != null) {
            for (NicTO nic : vmTO.getNics()) {
                String nicName = "eth" + nic.getDeviceId();
                String bridgeName = StringUtils.isNotBlank(nic.getName()) ? nic.getName() : "cloudbr0";
                String vlanId = resolveVlanId(nic);
                if (!client.plugNic(vmName, nicName, bridgeName, nic.getMac(), vlanId)) {
                    return new StartAnswer(cmd, "Failed to plug NIC " + nicName + " on LXD container " + vmName);
                }
            }
        }

        if (!client.startContainer(vmName)) {
            return new StartAnswer(cmd, "Failed to start LXD container " + vmName);
        }
        return new StartAnswer(cmd);
    }

    private Answer execute(StopCommand cmd) {
        String vmName = cmd.getVmName();
        boolean force = cmd.isForceStop();
        s_logger.info("Executing StopCommand for LXD container: {} (force: {})", vmName, force);
        boolean stopped = client.stopContainer(vmName, force);
        if (stopped) {
            return new StopAnswer(cmd, "Container stopped", true);
        }
        return new StopAnswer(cmd, "Failed to stop LXD container " + vmName, false);
    }

    private Answer execute(RebootCommand cmd) {
        String vmName = cmd.getVmName();
        s_logger.info("Executing RebootCommand for LXD container: {}", vmName);
        boolean rebooted = client.rebootContainer(vmName);
        if (rebooted) {
            return new RebootAnswer(cmd, "Rebooted successfully", true);
        }
        return new RebootAnswer(cmd, "Failed to reboot LXD container " + vmName, false);
    }

    private Answer execute(DestroyCommand cmd) {
        String vmName = cmd.getVmName();
        if (StringUtils.isNotBlank(vmName)) {
            s_logger.info("Executing DestroyCommand for LXD container: {}", vmName);
            boolean deleted = client.deleteContainer(vmName);
            return new Answer(cmd, deleted, deleted ? "Container destroyed" : "Failed to destroy LXD container " + vmName);
        }
        if (cmd.getVolume() != null && StringUtils.isNotBlank(cmd.getVolume().getPath())) {
            boolean deleted = storageAdaptor.deleteVolume(cmd.getVolume().getPath());
            return new Answer(cmd, deleted, deleted ? "Volume destroyed" : "Failed to destroy LXD volume");
        }
        return new Answer(cmd, false, "Missing VM name or volume path in DestroyCommand");
    }

    private Answer execute(MigrateCommand cmd) {
        String vmName = cmd.getVmName();
        String targetHost = cmd.getDestinationIp();
        s_logger.info("Executing Live Migration for LXD container '{}' -> host '{}'", vmName, targetHost);
        boolean migrated = client.migrateContainer(vmName, targetHost);
        return new MigrateAnswer(cmd, migrated, migrated ? "Live Migration completed successfully" : "Migration failed", null);
    }

    private Answer execute(PlugNicCommand cmd) {
        NicTO nic = cmd.getNic();
        String vmName = cmd.getVmName();
        String nicName = "eth" + nic.getDeviceId();
        String bridgeName = StringUtils.isNotBlank(nic.getName()) ? nic.getName() : "cloudbr0";
        String vlanId = resolveVlanId(nic);
        s_logger.info("Executing PlugNicCommand: Container '{}', NIC '{}', Bridge '{}', VLAN '{}'",
                vmName, nicName, bridgeName, vlanId);
        boolean plugged = client.plugNic(vmName, nicName, bridgeName, nic.getMac(), vlanId);
        return new PlugNicAnswer(cmd, plugged, plugged ? "NIC plugged successfully" : "Failed to plug NIC");
    }

    private Answer execute(SecurityGroupRulesCmd cmd) {
        String vmName = cmd.getVmName();
        s_logger.info("Executing SecurityGroupRulesCmd for LXD container '{}' (Guest IP: {})", vmName, cmd.getGuestIp());
        List<Map<String, Object>> ingress = toLxdAclRules(cmd.getIngressRuleSet(), true);
        List<Map<String, Object>> egress = toLxdAclRules(cmd.getEgressRuleSet(), false);
        boolean applied = client.applySecurityGroupRules(vmName, "eth0", cmd.getGuestIp(), ingress, egress);
        return new SecurityGroupRuleAnswer(cmd, applied, applied ? null : "Failed to apply security group rules");
    }

    private List<Map<String, Object>> toLxdAclRules(List<SecurityGroupRulesCmd.IpPortAndProto> rules, boolean ingress) {
        List<Map<String, Object>> aclRules = new ArrayList<>();
        if (rules == null) {
            return aclRules;
        }
        for (SecurityGroupRulesCmd.IpPortAndProto rule : rules) {
            Map<String, Object> entry = new HashMap<>();
            entry.put("action", "allow");
            entry.put("state", "enabled");
            if (StringUtils.isNotBlank(rule.getProto()) && !"all".equalsIgnoreCase(rule.getProto())) {
                entry.put("protocol", rule.getProto().toLowerCase());
            }
            if (rule.getStartPort() > 0) {
                String portSpec = rule.getEndPort() > rule.getStartPort()
                        ? rule.getStartPort() + "-" + rule.getEndPort()
                        : String.valueOf(rule.getStartPort());
                entry.put("destination_port", portSpec);
            }
            if (rule.getAllowedCidrs() != null && !rule.getAllowedCidrs().isEmpty()) {
                entry.put(ingress ? "source" : "destination", String.join(",", rule.getAllowedCidrs()));
            }
            aclRules.add(entry);
        }
        return aclRules;
    }

    private Answer execute(UnPlugNicCommand cmd) {
        NicTO nic = cmd.getNic();
        String vmName = cmd.getVmName();
        String nicName = "eth" + nic.getDeviceId();
        s_logger.info("Executing UnPlugNicCommand: Container '{}', NIC '{}'", vmName, nicName);
        boolean unplugged = client.unplugNic(vmName, nicName);
        return new UnPlugNicAnswer(cmd, unplugged, unplugged ? "NIC unplugged successfully" : "Failed to unplug NIC");
    }

    private Answer execute(AttachCommand cmd) {
        DiskTO disk = cmd.getDisk();
        String vmName = cmd.getVmName();
        String deviceName = "disk" + (disk != null ? disk.getDiskSeq() : "1");
        String mountPath = "/mnt/" + deviceName;
        String volumePath = disk != null && disk.getPath() != null ? disk.getPath() : "vol-1";
        s_logger.info("Executing AttachCommand: Container '{}', Volume '{}'", vmName, volumePath);
        boolean attached = client.attachVolume(vmName, deviceName, storageAdaptor.getPoolName(), volumePath, mountPath);
        if (!attached) {
            return new AttachAnswer("Failed to attach volume " + volumePath + " to container " + vmName);
        }
        return new AttachAnswer(disk);
    }

    private Answer execute(DettachCommand cmd) {
        DiskTO disk = cmd.getDisk();
        String vmName = cmd.getVmName();
        String deviceName = "disk" + (disk != null ? disk.getDiskSeq() : "1");
        s_logger.info("Executing DettachCommand: Container '{}', Device '{}'", vmName, deviceName);
        boolean detached = client.detachVolume(vmName, deviceName);
        if (!detached) {
            return new DettachAnswer("Failed to detach device " + deviceName + " from container " + vmName);
        }
        return new DettachAnswer(disk);
    }

    private Answer execute(CreateObjectCommand cmd) {
        DataTO data = cmd.getData();
        String volumePath = StringUtils.isNotBlank(data.getPath()) ? data.getPath() : "vol-" + data.getId();
        String snapshotName = "snap-" + data.getId();
        s_logger.info("Executing CreateObjectCommand: Volume '{}', Snapshot '{}'", volumePath, snapshotName);
        boolean snapshotted = storageAdaptor.createSnapshot(volumePath, snapshotName);
        if (!snapshotted) {
            return new CreateObjectAnswer("Failed to create snapshot " + snapshotName + " for volume " + volumePath);
        }
        return new CreateObjectAnswer(data);
    }

    private Answer execute(GetStorageStatsCommand cmd) {
        long[] stats = storageAdaptor.getPoolStats();
        return new GetStorageStatsAnswer(cmd, stats[0], stats[1]);
    }

    private Answer execute(CreateStoragePoolCommand cmd) {
        StorageFilerTO pool = cmd.getPool();
        boolean ok = storageAdaptor.createPool(pool.getPath(), pool.getType().toString().toLowerCase(), null);
        return new Answer(cmd, ok, ok ? null : "Failed to create LXD storage pool");
    }

    private Answer execute(DeleteStoragePoolCommand cmd) {
        StorageFilerTO pool = cmd.getPool();
        boolean ok = storageAdaptor.deletePool(pool.getPath());
        return new Answer(cmd, ok, ok ? null : "Failed to delete LXD storage pool");
    }

    private Answer execute(GetHostStatsCommand cmd) {
        LxdClient.HostResources res = client.getHostResources();
        double totalMemKb = res.getTotalMemoryBytes() > 0 ? res.getTotalMemoryBytes() / 1024.0 : 4.0 * 1024.0 * 1024.0;
        double freeMemKb = res.getFreeMemoryBytes() > 0 ? res.getFreeMemoryBytes() / 1024.0 : totalMemKb / 2.0;
        HostStatsEntry stats = new HostStatsEntry(cmd.getHostId(), 0.0, 0.0, 0.0, "LXD", totalMemKb, freeMemKb, 0.0, 0.0);
        return new GetHostStatsAnswer(cmd, stats);
    }

    private Answer execute(GetVmStatsCommand cmd) {
        HashMap<String, VmStatsEntry> vmStatsNameMap = new HashMap<>();
        Map<String, LxdClient.ContainerInfo> containerMap = client.listContainers();

        for (String vmName : cmd.getVmNames()) {
            LxdClient.ContainerInfo info = containerMap.get(vmName);
            if (info != null) {
                double memoryKb = info.getMemoryUsageBytes() > 0 ? (double) info.getMemoryUsageBytes() / 1024.0 : 0.0;
                double rxKb = info.getNetworkRxBytes() / 1024.0;
                double txKb = info.getNetworkTxBytes() / 1024.0;
                VmStatsEntry entry = new VmStatsEntry(
                        1L, memoryKb, 0.0, 0.0,
                        0.0, rxKb, txKb, info.getCpus(), 0.0, 0.0, 0.0, 0.0, "LXD");
                vmStatsNameMap.put(vmName, entry);
            }
        }
        return new GetVmStatsAnswer(cmd, vmStatsNameMap);
    }

    @Override
    public PingCommand getCurrentStatus(long id) {
        HashMap<String, HostVmStateReportEntry> map = new HashMap<>();
        if (client != null) {
            Map<String, LxdClient.ContainerInfo> containerMap = client.listContainers();
            for (Map.Entry<String, LxdClient.ContainerInfo> entry : containerMap.entrySet()) {
                String vmName = entry.getKey();
                LxdClient.ContainerInfo info = entry.getValue();
                PowerState state = "Running".equalsIgnoreCase(info.getState()) ? PowerState.PowerOn : PowerState.PowerOff;
                map.put(vmName, new HostVmStateReportEntry(state, name));
            }
        }
        return new PingRoutingCommand(getType(), id, map);
    }

    @Override
    public Type getType() {
        return Type.Routing;
    }

    public HypervisorType getHypervisorType() {
        return HypervisorType.LXD;
    }

    @Override
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public void setConfigParams(Map<String, Object> params) {
    }

    @Override
    public Map<String, Object> getConfigParams() {
        return null;
    }

    @Override
    public int getRunLevel() {
        return 0;
    }

    @Override
    public void setRunLevel(int level) {
    }
}
