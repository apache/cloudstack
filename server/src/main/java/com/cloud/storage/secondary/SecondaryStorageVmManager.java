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
package com.cloud.storage.secondary;

import java.util.List;
import java.util.Map;

import org.apache.cloudstack.framework.config.ConfigKey;

import com.cloud.agent.api.Command;
import com.cloud.agent.api.StartupCommand;
import com.cloud.deploy.DeploymentPlanner;
import com.cloud.exception.ConcurrentOperationException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.exception.ResourceUnavailableException;
import com.cloud.host.HostVO;
import com.cloud.utils.Pair;
import com.cloud.utils.component.Manager;
import com.cloud.vm.SecondaryStorageVm;
import com.cloud.vm.SecondaryStorageVmVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineProfile;

public interface SecondaryStorageVmManager extends Manager {

    static final ConfigKey<Long> SecondaryStorageCapacityScanInterval = new ConfigKey<>("Advanced", Long.class,
            "secstorage.capacityscan.interval",
            "30000",
            "The time interval(in millisecond) to scan whether or not system needs more SSVM to ensure minimal standby capacity",
            false);

    ConfigKey<String> SecondaryStorageVmUserData = new ConfigKey<>(String.class, "secstorage.vm.userdata",
            ConfigKey.CATEGORY_ADVANCED, "",
            "UUID for user data for secondary storage VMs. This works only when systemvm.userdata.enabled is set to true",
            true, ConfigKey.Scope.Zone, null, "User Data for SSVMs",
            null, ConfigKey.GROUP_SYSTEM_VMS, ConfigKey.SUBGROUP_SEC_STORAGE_VM);

    ConfigKey<Boolean> UseSecondaryStorageVm = new ConfigKey<>("Hidden", Boolean.class, "secondary.storage.vm", "false",
            "Deploys a VM per zone to manage secondary storage if true, otherwise secondary storage is mounted on management server", true);

    ConfigKey<String> MountParent = new ConfigKey<>("Advanced", String.class, "mount.parent", "/var/cloudstack/mnt",
            "The mount point on the Management Server for Secondary Storage.", true);

    ConfigKey<Boolean> SystemVMAutoReserveCapacity = new ConfigKey<>("Advanced", Boolean.class, "system.vm.auto.reserve.capacity", "true",
            "Indicates whether or not to automatically reserve system VM standby capacity.", true);

    ConfigKey<Boolean> SystemVMRandomPassword = new ConfigKey<>("Advanced", Boolean.class, "system.vm.random.password", "false",
            "Randomize system vm password the first time management server starts", true);

    ConfigKey<Long> MaxTemplateAndIsoSize = new ConfigKey<>("Advanced", Long.class, "max.template.iso.size", "50",
            "The maximum size for a downloaded template or ISO (in GB).", true);

    ConfigKey<String> SecStorageAllowedInternalDownloadSites = new ConfigKey<>("Advanced", String.class, "secstorage.allowed.internal.sites", null,
            "Comma separated list of cidrs internal to the datacenter that can host template download servers, please note 0.0.0.0 is not a valid site", true);

    ConfigKey<Boolean> SecStorageEncryptCopy = new ConfigKey<>("Advanced", Boolean.class, "secstorage.encrypt.copy", "false",
            "Use SSL method used to encrypt copy traffic between zones. Also ensures that the certificate assigned to the zone is used when generating links for external access.", true);

    ConfigKey<String> SecStorageSecureCopyCert = new ConfigKey<>("Advanced", String.class, "secstorage.ssl.cert.domain", "",
            "SSL certificate used to encrypt copy traffic between zones", true);

    ConfigKey<String> SecStorageCopyPassword = new ConfigKey<>("Hidden", String.class, "secstorage.copy.password", null,
            "Password used to authenticate zone-to-zone template copy requests", true);

    ConfigKey<Integer> ExtractURLCleanUpInterval = new ConfigKey<>("Advanced", Integer.class, "extract.url.cleanup.interval", "7200",
            "The interval (in seconds) to wait before cleaning up the extract URL's ", false);

    ConfigKey<Boolean> DisableExtraction = new ConfigKey<>("Advanced", Boolean.class, "disable.extraction", "false",
            "Flag for disabling extraction of Templates, ISOs, Snapshots and volumes", true);

    ConfigKey<Integer> ExtractURLExpirationInterval = new ConfigKey<>("Advanced", Integer.class, "extract.url.expiration.interval", "14400",
            "The life of an extract URL after which it is deleted ", true);

    ConfigKey<String> SecondaryStorageServiceOffering = new ConfigKey<>("Advanced", String.class, "secstorage.service.offering", null,
            "Uuid of the service offering used by secondary storage; if NULL - system offering will be used", false);

    public static final int DEFAULT_SS_VM_RAMSIZE = 512;            // 512M
    public static final int DEFAULT_SS_VM_CPUMHZ = 500;             // 500 MHz

    ConfigKey<Integer> SecStorageVmRamSize = new ConfigKey<>("Advanced", Integer.class, "ssvm.ram.size", String.valueOf(DEFAULT_SS_VM_RAMSIZE),
            "Secondary storage VM default RAM size (in MB)", false);

    ConfigKey<Integer> SecStorageVmCpuMhz = new ConfigKey<>("Advanced", Integer.class, "ssvm.cpu.mhz", String.valueOf(DEFAULT_SS_VM_CPUMHZ),
            "Secondary storage VM default CPU speed (in MHz)", false);
    public static final int DEFAULT_SS_VM_MTUSIZE = 1500;
    public static final int DEFAULT_SS_VM_CAPACITY = 50;            // max command execution session per SSVM
    public static final int DEFAULT_MIGRATE_SS_VM_CAPACITY = 2;     // number of concurrent migrate operations to happen per SSVM
    public static final int DEFAULT_STANDBY_CAPACITY = 10;          // standy capacity to reserve per zone

    public static final String ALERT_SUBJECT = "secondarystoragevm-alert";

    public SecondaryStorageVmVO startSecStorageVm(long ssVmVmId);

    void startSecStorageVmForHA(VirtualMachine vm, Map<VirtualMachineProfile.Param, Object> params,
            DeploymentPlanner planner) throws InsufficientCapacityException, ResourceUnavailableException,
            ConcurrentOperationException, OperationTimedoutException;

    public boolean stopSecStorageVm(long ssVmVmId);

    public boolean rebootSecStorageVm(long ssVmVmId);

    public boolean destroySecStorageVm(long ssVmVmId);

    public void onAgentConnect(Long dcId, StartupCommand cmd);

    public boolean generateFirewallConfiguration(Long agentId);

    public boolean generateVMSetupCommand(Long hostId);

    public Pair<HostVO, SecondaryStorageVmVO> assignSecStorageVm(long zoneId, Command cmd);

    boolean generateSetupCommand(Long hostId);

    public List<HostVO> listUpAndConnectingSecondaryStorageVmHost(Long dcId);

    public HostVO pickSsvmHost(HostVO ssHost);

    void allocCapacity(long dataCenterId, SecondaryStorageVm.Role role);
}
