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

package org.apache.cloudstack.vm;

import static org.apache.cloudstack.api.ApiConstants.MAX_IOPS;
import static org.apache.cloudstack.api.ApiConstants.MIN_IOPS;
import static org.apache.cloudstack.storage.volume.VolumeImportUnmanageService.AllowImportVolumeWithBackingFile;
import static org.apache.cloudstack.vm.ImportVmTask.Step.CloningInstance;
import static org.apache.cloudstack.vm.ImportVmTask.Step.Completed;
import static org.apache.cloudstack.vm.ImportVmTask.Step.ConvertingInstance;
import static org.apache.cloudstack.vm.ImportVmTask.Step.Importing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.inject.Inject;

import org.apache.cloudstack.acl.ControlledEntity;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiErrorCode;
import org.apache.cloudstack.api.ResponseGenerator;
import org.apache.cloudstack.api.ResponseObject;
import org.apache.cloudstack.api.ServerApiException;
import org.apache.cloudstack.api.command.admin.vm.ImportUnmanagedInstanceCmd;
import org.apache.cloudstack.api.command.admin.vm.ImportVmCmd;
import org.apache.cloudstack.api.command.admin.vm.ListImportVMTasksCmd;
import org.apache.cloudstack.api.command.admin.vm.ListUnmanagedInstancesCmd;
import org.apache.cloudstack.api.command.admin.vm.ListVmsForImportCmd;
import org.apache.cloudstack.api.command.admin.vm.UnmanageVMInstanceCmd;
import org.apache.cloudstack.api.response.ListResponse;
import org.apache.cloudstack.api.response.UnmanagedInstanceResponse;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.engine.orchestration.service.VolumeOrchestrationService;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStore;
import org.apache.cloudstack.engine.subsystem.api.storage.DataStoreManager;
import org.apache.cloudstack.engine.subsystem.api.storage.PrimaryDataStoreDriver;
import org.apache.cloudstack.error.Exceptions;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.reservation.dao.ReservationDao;
import org.apache.cloudstack.resourcelimit.Reserver;
import org.apache.cloudstack.storage.datastore.db.ImageStoreDao;
import org.apache.cloudstack.storage.datastore.db.ImageStoreVO;
import org.apache.cloudstack.storage.datastore.db.PrimaryDataStoreDao;
import org.apache.cloudstack.storage.datastore.db.StoragePoolVO;
import org.apache.cloudstack.storage.volume.VolumeImportUnmanageService;
import org.apache.cloudstack.storage.volume.VolumeOnStorageTO;
import org.apache.cloudstack.utils.volume.VirtualMachineDiskInfo;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.agent.AgentManager;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckConvertInstanceAnswer;
import com.cloud.agent.api.CheckConvertInstanceCommand;
import com.cloud.agent.api.CheckVolumeAnswer;
import com.cloud.agent.api.CheckVolumeCommand;
import com.cloud.agent.api.CleanupConvertedInstanceDisksCommand;
import com.cloud.agent.api.ConvertInstanceAnswer;
import com.cloud.agent.api.ConvertInstanceCommand;
import com.cloud.agent.api.CopyRemoteVolumeAnswer;
import com.cloud.agent.api.CopyRemoteVolumeCommand;
import com.cloud.agent.api.GetRemoteVmsAnswer;
import com.cloud.agent.api.GetRemoteVmsCommand;
import com.cloud.agent.api.GetUnmanagedInstancesAnswer;
import com.cloud.agent.api.GetUnmanagedInstancesCommand;
import com.cloud.agent.api.ImportConvertedInstanceAnswer;
import com.cloud.agent.api.ImportConvertedInstanceCommand;
import com.cloud.agent.api.PrepareUnmanageVMInstanceAnswer;
import com.cloud.agent.api.PrepareUnmanageVMInstanceCommand;
import com.cloud.agent.api.to.DataStoreTO;
import com.cloud.agent.api.to.RemoteInstanceTO;
import com.cloud.agent.api.to.StorageFilerTO;
import com.cloud.agent.api.to.VmwareVddkSourceDiskTO;
import com.cloud.configuration.Config;
import com.cloud.configuration.Resource;
import com.cloud.dc.DataCenter;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.VmwareDatacenterVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.VmwareDatacenterDao;
import com.cloud.deploy.DataCenterDeployment;
import com.cloud.deploy.DeployDestination;
import com.cloud.deploy.DeploymentPlanner;
import com.cloud.deploy.DeploymentPlanningManager;
import com.cloud.event.ActionEvent;
import com.cloud.event.ActionEventUtils;
import com.cloud.event.EventTypes;
import com.cloud.event.EventVO;
import com.cloud.event.UsageEventUtils;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.InsufficientAddressCapacityException;
import com.cloud.exception.InsufficientCapacityException;
import com.cloud.exception.InsufficientVirtualNetworkCapacityException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.ResourceAllocationException;
import com.cloud.exception.UnsupportedServiceException;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.dao.HostDao;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.hypervisor.HypervisorGuru;
import com.cloud.hypervisor.HypervisorGuruManager;
import com.cloud.network.Network;
import com.cloud.network.NetworkModel;
import com.cloud.network.Networks;
import com.cloud.network.PhysicalNetwork;
import com.cloud.network.dao.NetworkDao;
import com.cloud.network.dao.NetworkVO;
import com.cloud.network.dao.PhysicalNetworkDao;
import com.cloud.offering.DiskOffering;
import com.cloud.offering.NetworkOffering;
import com.cloud.offering.ServiceOffering;
import com.cloud.offerings.NetworkOfferingVO;
import com.cloud.offerings.dao.NetworkOfferingDao;
import com.cloud.org.Cluster;
import com.cloud.resource.ResourceManager;
import com.cloud.resource.ResourceState;
import com.cloud.resourcelimit.CheckedReservation;
import com.cloud.resourcelimit.ReservationHelper;
import com.cloud.serializer.GsonHelper;
import com.cloud.server.ManagementService;
import com.cloud.service.ServiceOfferingVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DataStoreRole;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.GuestOS;
import com.cloud.storage.GuestOSHypervisor;
import com.cloud.storage.ScopeType;
import com.cloud.storage.Snapshot;
import com.cloud.storage.SnapshotVO;
import com.cloud.storage.Storage;
import com.cloud.storage.StoragePool;
import com.cloud.storage.VMTemplateStoragePoolVO;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.Volume;
import com.cloud.storage.VolumeApiService;
import com.cloud.storage.VolumeVO;
import com.cloud.storage.dao.DiskOfferingDao;
import com.cloud.storage.GuestOSVO;
import com.cloud.storage.GuestOSHypervisorVO;
import com.cloud.storage.dao.GuestOSDao;
import com.cloud.storage.dao.GuestOSHypervisorDao;
import com.cloud.storage.dao.SnapshotDao;
import com.cloud.storage.dao.StoragePoolHostDao;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VMTemplatePoolDao;
import com.cloud.storage.dao.VolumeDao;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.user.AccountService;
import com.cloud.user.ResourceLimitService;
import com.cloud.user.UserVO;
import com.cloud.user.dao.UserDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.LogUtils;
import com.cloud.utils.Pair;
import com.cloud.utils.UuidUtils;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.DiskProfile;
import com.cloud.vm.NicProfile;
import com.cloud.vm.NicVO;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.UserVmVO;
import com.cloud.vm.VMInstanceVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachineManager;
import com.cloud.vm.VirtualMachineProfile;
import com.cloud.vm.VirtualMachineProfileImpl;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.dao.NicDao;
import com.cloud.vm.dao.UserVmDao;
import com.cloud.vm.dao.VMInstanceDao;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import com.google.gson.Gson;

public class UnmanagedVMsManagerImpl implements UnmanagedVMsManager {
    protected Logger logger = LogManager.getLogger(UnmanagedVMsManagerImpl.class);
    private static final long OTHER_LINUX_64_GUEST_OS_ID = 99;
    private static final List<Hypervisor.HypervisorType> importUnmanagedInstancesSupportedHypervisors =
            Arrays.asList(Hypervisor.HypervisorType.VMware, Hypervisor.HypervisorType.KVM);

    private static final List<Storage.StoragePoolType> forceConvertToPoolAllowedTypes =
            Arrays.asList(Storage.StoragePoolType.NetworkFilesystem, Storage.StoragePoolType.Filesystem,
                    Storage.StoragePoolType.SharedMountPoint);
    private static final List<Storage.StoragePoolType> vddkDirectConvertToPoolAllowedTypes =
            Arrays.asList(Storage.StoragePoolType.NetworkFilesystem, Storage.StoragePoolType.Filesystem,
                    Storage.StoragePoolType.SharedMountPoint, Storage.StoragePoolType.RBD,
                    Storage.StoragePoolType.Linstor);
    private static final List<Storage.StoragePoolType> stagedConversionDestinationPoolTypes =
            Arrays.asList(Storage.StoragePoolType.NetworkFilesystem, Storage.StoragePoolType.RBD,
                    Storage.StoragePoolType.Linstor);
    private static final String DETAIL_VDDK_TRANSPORTS = "vddk.transports";
    private static final String DETAIL_VDDK_THUMBPRINT = "vddk.thumbprint";

    ConfigKey<Boolean> ConvertVmwareInstanceToKvmExtraParamsAllowed = new ConfigKey<>(Boolean.class,
            "convert.vmware.instance.to.kvm.extra.params.allowed",
            "Advanced",
            "false",
            "Disabled by default. If enabled, allows extra parameters to be passed to the virt-v2v binary on KVM conversion hosts",
            true,
            ConfigKey.Scope.Global,
            null);

    ConfigKey<String> ConvertVmwareInstanceToKvmExtraParamsAllowedList = new ConfigKey<>(ConfigKey.CATEGORY_ADVANCED,
            String.class,
            "convert.vmware.instance.to.kvm.extra.params.allowed.list",
            "",
            "Comma separated list of allowed extra parameters to be passed to the virt-v2v binary on KVM conversion hosts",
            true,
            ConfigKey.Kind.CSV,
            null);

    @Inject
    private AgentManager agentManager;
    @Inject
    private DataCenterDao dataCenterDao;
    @Inject
    private ClusterDao clusterDao;
    @Inject
    private HostDao hostDao;
    @Inject
    private AccountService accountService;
    @Inject
    private UserDao userDao;
    @Inject
    private VMTemplateDao templateDao;
    @Inject
    private VMTemplatePoolDao templatePoolDao;
    @Inject
    private ServiceOfferingDao serviceOfferingDao;
    @Inject
    private DiskOfferingDao diskOfferingDao;
    @Inject
    private ResourceManager resourceManager;
    @Inject
    private ResourceLimitService resourceLimitService;
    @Inject
    private ReservationDao reservationDao;
    @Inject
    private VMInstanceDetailsDao vmInstanceDetailsDao;
    @Inject
    private UserVmManager userVmManager;
    @Inject
    private ResponseGenerator responseGenerator;
    @Inject
    private VolumeOrchestrationService volumeManager;
    @Inject
    private VolumeDao volumeDao;
    @Inject
    private PrimaryDataStoreDao primaryDataStoreDao;
    @Inject
    private NetworkDao networkDao;
    @Inject
    private NetworkOrchestrationService networkOrchestrationService;
    @Inject
    private VMInstanceDao vmDao;
    @Inject
    private VolumeApiService volumeApiService;
    @Inject
    private DeploymentPlanningManager deploymentPlanningManager;
    @Inject
    private VirtualMachineManager virtualMachineManager;
    @Inject
    private ManagementService managementService;
    @Inject
    private NicDao nicDao;
    @Inject
    private NetworkModel networkModel;
    @Inject
    private ConfigurationDao configurationDao;
    @Inject
    private GuestOSDao guestOSDao;
    @Inject
    private GuestOSHypervisorDao guestOSHypervisorDao;
    @Inject
    private SnapshotDao snapshotDao;
    @Inject
    private UserVmDao userVmDao;
    @Inject
    private NetworkOfferingDao networkOfferingDao;
    @Inject
    EntityManager entityMgr;
    @Inject
    private NetworkOrchestrationService networkMgr;
    @Inject
    private PhysicalNetworkDao physicalNetworkDao;
    @Inject
    private StoragePoolHostDao storagePoolHostDao;
    @Inject
    private HypervisorGuruManager hypervisorGuruManager;
    @Inject
    private VmwareDatacenterDao vmwareDatacenterDao;
    @Inject
    private ImageStoreDao imageStoreDao;
    @Inject
    private DataStoreManager dataStoreManager;
    @Inject
    private VolumeImportUnmanageService volumeImportUnmanageService;
    @Inject
    private ImportVmTasksManager importVmTasksManager;

    protected Gson gson;

    public UnmanagedVMsManagerImpl() {
        gson = GsonHelper.getGsonLogger();
    }

    private VMTemplateVO createDefaultDummyVmImportTemplate(boolean isKVM) {
        String templateName = (isKVM) ? KVM_VM_IMPORT_DEFAULT_TEMPLATE_NAME : VM_IMPORT_DEFAULT_TEMPLATE_NAME;
        VMTemplateVO template = null;
        try {
            template = VMTemplateVO.createSystemIso(templateDao.getNextInSequence(Long.class, "id"), templateName, templateName, true,
                    "", true, 64, Account.ACCOUNT_ID_SYSTEM, "",
                    "VM Import Default Template", false, OTHER_LINUX_64_GUEST_OS_ID);
            template.setState(VirtualMachineTemplate.State.Inactive);
            template = templateDao.persist(template);
            if (template == null) {
                return null;
            }
            templateDao.remove(template.getId());
            template = templateDao.findByName(templateName);
        } catch (Exception e) {
            logger.error("Unable to create default dummy template for VM import", e);
        }
        return template;
    }

    private List<String> getAdditionalNameFilters(Cluster cluster) {
        List<String> additionalNameFilter = new ArrayList<>();
        if (cluster == null) {
            return additionalNameFilter;
        }
        if (cluster.getHypervisorType() == Hypervisor.HypervisorType.VMware) {
            // VMWare considers some templates as VM and they are not filtered by VirtualMachineMO.isTemplate()
            List<VMTemplateStoragePoolVO> templates = templatePoolDao.listAll();
            for (VMTemplateStoragePoolVO template : templates) {
                additionalNameFilter.add(template.getInstallPath());
            }

            // VMWare considers some removed volumes as VM
            List<VolumeVO> volumes = volumeDao.findIncludingRemovedByZone(cluster.getDataCenterId());
            for (VolumeVO volumeVO : volumes) {
                if (volumeVO.getRemoved() == null) {
                    continue;
                }
                if (StringUtils.isEmpty(volumeVO.getChainInfo())) {
                    continue;
                }
                List<String> volumeFileNames = new ArrayList<>();
                try {
                    VirtualMachineDiskInfo diskInfo = gson.fromJson(volumeVO.getChainInfo(), VirtualMachineDiskInfo.class);
                    String[] files = diskInfo.getDiskChain();
                    if (files.length == 1) {
                        continue;
                    }
                    boolean firstFile = true;
                    for (final String file : files) {
                        if (firstFile) {
                            firstFile = false;
                            continue;
                        }
                        String path = file;
                        String[] split = path.split(" ");
                        path = split[split.length - 1];
                        split = path.split("/");
                        path = split[split.length - 1];
                        split = path.split("\\.");
                        path = split[0];
                        if (StringUtils.isNotEmpty(path)) {
                            if (!additionalNameFilter.contains(path)) {
                                volumeFileNames.add(path);
                            }
                            if (path.contains("-")) {
                                split = path.split("-");
                                path = split[0];
                                if (StringUtils.isNotEmpty(path) && !path.equals("ROOT") && !additionalNameFilter.contains(path)) {
                                    volumeFileNames.add(path);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    logger.warn("Unable to find volume file name for volume: {} while adding filters unmanaged VMs", volumeVO, e);
                }
                if (!volumeFileNames.isEmpty()) {
                    additionalNameFilter.addAll(volumeFileNames);
                }
            }
        }
        return additionalNameFilter;
    }

    private List<String> getHostsManagedVms(List<HostVO> hosts) {
        if (CollectionUtils.isEmpty(hosts)) {
            return new ArrayList<>();
        }
        List<VMInstanceVO> instances = vmDao.listByHostOrLastHostOrHostPod(hosts.stream().map(HostVO::getId).collect(Collectors.toList()), hosts.get(0).getPodId());
        List<String> managedVms = instances.stream().map(VMInstanceVO::getInstanceName).collect(Collectors.toList());
        return managedVms;
    }

    private boolean hostSupportsServiceOfferingAndTemplate(HostVO host, ServiceOffering serviceOffering, VirtualMachineTemplate template) {
        if (StringUtils.isAllEmpty(serviceOffering.getHostTag(), template.getTemplateTag())) {
            return true;
        }
        hostDao.loadHostTags(host);
        return host.checkHostServiceOfferingAndTemplateTags(serviceOffering, template, UserVmManager.getStrictHostTags());
    }

    private boolean storagePoolSupportsDiskOffering(StoragePool pool, DiskOffering diskOffering) {
        if (pool == null) {
            return false;
        }
        if (diskOffering == null) {
            return false;
        }
        return volumeApiService.doesStoragePoolSupportDiskOffering(pool, diskOffering);
    }

    private ServiceOfferingVO getUnmanagedInstanceServiceOffering(final UnmanagedInstanceTO instance, ServiceOfferingVO serviceOffering, final Account owner, final DataCenter zone, final Map<String, String> details, Hypervisor.HypervisorType hypervisorType)
            throws ServerApiException, PermissionDeniedException, ResourceAllocationException {
        if (instance == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.not.found", Collections.emptyMap());
        }
        if (serviceOffering == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.service.offering.not.found", Map.of("instanceName", instance.getName()));
        }
        accountService.checkAccess(owner, serviceOffering, zone);
        final Integer cpu = instance.getCpuCores();
        final Integer memory = instance.getMemory();
        Integer cpuSpeed = instance.getCpuSpeed() == null ? 0 : instance.getCpuSpeed();

        if (cpu == null || cpu == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.invalid.cpu", Map.of("cpu", String.valueOf(cpu), "instanceName", instance.getName()));
        }
        if (memory == null || memory == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.invalid.memory", Map.of("memory", String.valueOf(memory), "instanceName", instance.getName()));
        }

        if (serviceOffering.isDynamic()) {
            if (details.containsKey(VmDetailConstants.CPU_SPEED)) {
                try {
                    cpuSpeed = Integer.parseInt(details.get(VmDetailConstants.CPU_SPEED));
                } catch (Exception e) {
                    logger.error("Failed to get CPU speed for importing VM [{}] due to [{}].", instance, e.getMessage(), e);
                }
            }
            Map<String, String> parameters = new HashMap<>();
            parameters.put(VmDetailConstants.CPU_NUMBER, String.valueOf(cpu));
            parameters.put(VmDetailConstants.MEMORY, String.valueOf(memory));
            if (serviceOffering.getSpeed() == null && cpuSpeed > 0) {
                parameters.put(VmDetailConstants.CPU_SPEED, String.valueOf(cpuSpeed));
            }
            serviceOffering.setDynamicFlag(true);
            userVmManager.validateCustomParameters(serviceOffering, parameters);
            serviceOffering = serviceOfferingDao.getComputeOffering(serviceOffering, parameters);
        } else {
            if (!cpu.equals(serviceOffering.getCpu()) && !instance.getPowerState().equals(UnmanagedInstanceTO.PowerState.PowerOff)) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.cpu.mismatch", Map.of("cpu", cpu, "serviceOffering", serviceOffering));
            }
            if (!memory.equals(serviceOffering.getRamSize()) && !instance.getPowerState().equals(UnmanagedInstanceTO.PowerState.PowerOff)) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.memory.mismatch", Map.of("memory", memory, "serviceOffering", serviceOffering));
            }
            if (hypervisorType == Hypervisor.HypervisorType.VMware && cpuSpeed != null && cpuSpeed > 0 && !cpuSpeed.equals(serviceOffering.getSpeed()) && !instance.getPowerState().equals(UnmanagedInstanceTO.PowerState.PowerOff)) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.cpu.speed.mismatch", Map.of("cpuSpeed", cpuSpeed, "serviceOffering", serviceOffering));
            }
        }
        return serviceOffering;
    }

    private Map<String, Network.IpAddresses> getNicIpAddresses(final List<UnmanagedInstanceTO.Nic> nics, final Map<String, Network.IpAddresses> callerNicIpAddressMap) {
        Map<String, Network.IpAddresses> nicIpAddresses = new HashMap<>();
        for (UnmanagedInstanceTO.Nic nic : nics) {
            Network.IpAddresses ipAddresses = null;
            if (MapUtils.isNotEmpty(callerNicIpAddressMap) && callerNicIpAddressMap.containsKey(nic.getNicId())) {
                ipAddresses = callerNicIpAddressMap.get(nic.getNicId());
            }
            // If IP is set to auto-assign, check NIC doesn't have more that one IP from SDK
            if (ipAddresses != null && ipAddresses.getIp4Address() != null && ipAddresses.getIp4Address().equals("auto") && !CollectionUtils.isEmpty(nic.getIpAddress())) {
                if (nic.getIpAddress().size() > 1) {
                    throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.multiple.ips", Map.of("ip1", nic.getIpAddress().get(0), "ip2", nic.getIpAddress().get(1), "nic", nic.getNicId()));
                }
                String address = nic.getIpAddress().get(0);
                if (NetUtils.isValidIp4(address)) {
                    ipAddresses.setIp4Address(address);
                }
            }
            if (ipAddresses != null) {
                nicIpAddresses.put(nic.getNicId(), ipAddresses);
            }
        }
        return nicIpAddresses;
    }

    private StoragePool getStoragePool(final String instanceName, final UnmanagedInstanceTO.Disk disk, final DataCenter zone, final Cluster cluster, DiskOffering diskOffering) {
        return getStoragePool(instanceName, disk, zone, cluster, diskOffering, null);
    }

    private StoragePool getStoragePool(final String instanceName, final UnmanagedInstanceTO.Disk disk, final DataCenter zone, final Cluster cluster, DiskOffering diskOffering,
                                       Long storagePoolId) {
        if (storagePoolId != null) {
            StoragePoolVO storagePool = primaryDataStoreDao.findById(storagePoolId);
            if (storagePool == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.storage.pool.id.not.found",
                        Map.of("instanceName", instanceName, "storagePoolId", storagePoolId, "diskId", disk.getDiskId()));
            }
            if (storagePool.getDataCenterId() != zone.getId()) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.storage.pool.zone.mismatch",
                        Map.of("instanceName", instanceName, "storagePool", storagePool, "zone", zone));
            }
            if (storagePool.getClusterId() != null && !storagePool.getClusterId().equals(cluster.getId())) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.storage.pool.cluster.mismatch",
                        Map.of("instanceName", instanceName, "storagePool", storagePool, "cluster", cluster));
            }
            if (!volumeApiService.doesStoragePoolSupportDiskOffering(storagePool, diskOffering)) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.pool.incompatible",
                        Map.of("instanceName", instanceName, "diskOffering", diskOffering, "diskId", disk.getDiskId(), "storagePool", storagePool));
            }
            return storagePool;
        }
        StoragePool storagePool = null;
        final String dsHost = disk.getDatastoreHost();
        final String dsPath = disk.getDatastorePath();
        final String dsType = disk.getDatastoreType();
        final String dsName = disk.getDatastoreName();
        if (dsType != null) {
            List<StoragePoolVO> pools = primaryDataStoreDao.listPoolByHostPath(dsHost, dsPath);
            for (StoragePool pool : pools) {
                if (pool.getDataCenterId() == zone.getId() &&
                        (pool.getClusterId() == null || pool.getClusterId().equals(cluster.getId())) &&
                        volumeApiService.doesStoragePoolSupportDiskOffering(pool, diskOffering)) {
                    storagePool = pool;
                    break;
                }
            }
        }

        if (storagePool == null) {
            Set<StoragePoolVO> pools = new HashSet<>(primaryDataStoreDao.listPoolsByCluster(cluster.getId()));
            pools.addAll(primaryDataStoreDao.listByDataCenterId(zone.getId()));
            boolean isNameUuid = StringUtils.isNotBlank(dsName) && UuidUtils.isUuid(dsName);
            for (StoragePool pool : pools) {
                String searchPoolParam = StringUtils.isNotBlank(dsPath) ? dsPath : dsName;
                if ((StringUtils.contains(pool.getPath(), searchPoolParam) || isNameUuid && pool.getUuid().equals(dsName)) &&
                        volumeApiService.doesStoragePoolSupportDiskOffering(pool, diskOffering)) {
                    storagePool = pool;
                    break;
                }
            }
        }
        if (storagePool == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.storage.pool.not.found", Map.of("instanceName", instanceName, "diskId", disk.getDiskId()));
        }
        return storagePool;
    }

    private Pair<UnmanagedInstanceTO.Disk, List<UnmanagedInstanceTO.Disk>> getRootAndDataDisks(
            final String instanceName,
            List<UnmanagedInstanceTO.Disk> disks,
            final Map<String, Long> dataDiskOfferingMap) {
        UnmanagedInstanceTO.Disk rootDisk = null;
        List<UnmanagedInstanceTO.Disk> dataDisks = new ArrayList<>();

        Set<String> callerDiskIds = dataDiskOfferingMap.keySet();
        if (callerDiskIds.size() != disks.size() - 1) {
            logger.error("VM has total {} disks for which {} disk offering mappings provided. {} disks need a disk offering for import. {} parameter can be used to provide disk offerings for the disks",
                    disks.size(), callerDiskIds.size(), disks.size() - 1, ApiConstants.DATADISK_OFFERING_LIST);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.mapping.mismatch", Map.of("instanceName", instanceName, "total", disks.size(), "provided", callerDiskIds.size(), "needed", disks.size() - 1));
        }
        List<String> diskIdsWithoutOffering = new ArrayList<>();
        for (UnmanagedInstanceTO.Disk disk : disks) {
            String diskId = disk.getDiskId();
            if (!callerDiskIds.contains(diskId)) {
                diskIdsWithoutOffering.add(diskId);
                rootDisk = disk;
            } else {
                dataDisks.add(disk);
                DiskOffering diskOffering = diskOfferingDao.findById(dataDiskOfferingMap.getOrDefault(disk.getDiskId(), null));
                if ((disk.getCapacity() == null || disk.getCapacity() <= 0) && diskOffering != null) {
                    disk.setCapacity(diskOffering.getDiskSize());
                }
            }
        }
        if (diskIdsWithoutOffering.size() > 1 || rootDisk == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.missing.offering", Map.of("total", disks.size(), "missing", diskIdsWithoutOffering.size() - 1, "diskIds", String.join(", ", diskIdsWithoutOffering)));
        }

        return new Pair<>(rootDisk, dataDisks);
    }

    private void checkUnmanagedDiskAndOfferingForImport(String instanceName, UnmanagedInstanceTO.Disk disk, DiskOffering diskOffering, ServiceOffering serviceOffering, final Account owner, final DataCenter zone, final Cluster cluster, final boolean migrateAllowed, List<Reserver> reservations)
            throws ServerApiException, PermissionDeniedException, ResourceAllocationException {
        checkUnmanagedDiskAndOfferingForImport(instanceName, disk, diskOffering, serviceOffering, owner, zone, cluster, migrateAllowed, reservations, null);
    }

    private void checkUnmanagedDiskAndOfferingForImport(String instanceName, UnmanagedInstanceTO.Disk disk, DiskOffering diskOffering, ServiceOffering serviceOffering, final Account owner, final DataCenter zone, final Cluster cluster, final boolean migrateAllowed, List<Reserver> reservations, Long storagePoolId)
            throws ServerApiException, PermissionDeniedException, ResourceAllocationException {
        if (serviceOffering == null && diskOffering == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.not.found", Map.of("diskId", disk.getDiskId(), "instanceName", instanceName));
        }
        if (diskOffering != null) {
            accountService.checkAccess(owner, diskOffering, zone);
        }
        if (disk.getCapacity() == null || disk.getCapacity() == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.size.invalid", Map.of("instanceName", instanceName, "diskId", disk.getDiskId()));
        }
        if (diskOffering != null && !diskOffering.isCustomized() && diskOffering.getDiskSize() == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.size.invalid", Map.of("instanceName", instanceName, "diskOffering", diskOffering, "size", diskOffering.getDiskSize()));
        }
        if (diskOffering != null && !diskOffering.isCustomized() && diskOffering.getDiskSize() < disk.getCapacity()) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.too.small", Map.of("instanceName", instanceName, "diskOffering", diskOffering, "offeringSize", diskOffering.getDiskSize() / Resource.ResourceType.bytesToGiB, "diskId", disk.getDiskId(), "diskSize", disk.getCapacity() / Resource.ResourceType.bytesToGiB));
        }
        diskOffering = diskOffering != null ? diskOffering : diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
        StoragePool storagePool = getStoragePool(instanceName, disk, zone, cluster, diskOffering, storagePoolId);
        if (diskOffering != null && !migrateAllowed && !storagePoolSupportsDiskOffering(storagePool, diskOffering)) {
            throw Exceptions.invalidParameterValueException("vm.import.disk.offering.pool.incompatible", Map.of("instanceName", instanceName, "diskOffering", diskOffering, "storagePool", storagePool, "diskId", disk.getDiskId()));
        }
        resourceLimitService.checkVolumeResourceLimit(owner, true, disk.getCapacity(), diskOffering, reservations);
    }

    private void checkUnmanagedDiskAndOfferingForImport(String intanceName, List<UnmanagedInstanceTO.Disk> disks, final Map<String, Long> diskOfferingMap, final Account owner, final DataCenter zone, final Cluster cluster, final boolean migrateAllowed, List<Reserver> reservations)
            throws ServerApiException, PermissionDeniedException, ResourceAllocationException {
        checkUnmanagedDiskAndOfferingForImport(intanceName, disks, diskOfferingMap, owner, zone, cluster, migrateAllowed, reservations, null);
    }

    private void checkUnmanagedDiskAndOfferingForImport(String intanceName, List<UnmanagedInstanceTO.Disk> disks, final Map<String, Long> diskOfferingMap, final Account owner, final DataCenter zone, final Cluster cluster, final boolean migrateAllowed, List<Reserver> reservations, Long storagePoolId)
            throws ServerApiException, PermissionDeniedException, ResourceAllocationException {
        String diskController = null;
        for (UnmanagedInstanceTO.Disk disk : disks) {
            if (disk == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.details.not.found", Map.of("instanceName", intanceName));
            }
            if (!diskOfferingMap.containsKey(disk.getDiskId())) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.offering.not.found", Map.of("diskId", disk.getDiskId(), "instanceName", intanceName));
            }
            if (StringUtils.isEmpty(diskController)) {
                diskController = disk.getController();
            } else {
                if (!diskController.equals(disk.getController())) {
                    throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.disk.controller.mismatch", Map.of("disk", disk.getDiskId(), "controller", diskController));
                }
            }
            checkUnmanagedDiskAndOfferingForImport(intanceName, disk, diskOfferingDao.findById(diskOfferingMap.get(disk.getDiskId())), null, owner, zone, cluster, migrateAllowed, reservations, storagePoolId);
        }
    }

    private void checkUnmanagedNicAndNetworkForImport(String instanceName, UnmanagedInstanceTO.Nic nic, Network network, final DataCenter zone, final Account owner, final boolean autoAssign, Hypervisor.HypervisorType hypervisorType) throws ServerApiException {
        basicNetworkChecks(instanceName, nic, network);
        if (network.getDataCenterId() != zone.getId()) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.network.zone.mismatch", Map.of("network", network.getUuid(), "nic", nic.getNicId()));
        }
        networkModel.checkNetworkPermissions(owner, network);
        if (!autoAssign && network.getGuestType().equals(Network.GuestType.Isolated)) {
            return;
        }
        checksOnlyNeededForVmware(nic, network, hypervisorType);
    }

    private void checksOnlyNeededForVmware(UnmanagedInstanceTO.Nic nic, Network network, final Hypervisor.HypervisorType hypervisorType) {
        if (hypervisorType == Hypervisor.HypervisorType.VMware) {
            String networkBroadcastUri = network.getBroadcastUri() == null ? null : network.getBroadcastUri().toString();
            if (nic.getVlan() != null && nic.getVlan() != 0 && nic.getPvlan() == null &&
                    (StringUtils.isEmpty(networkBroadcastUri) ||
                            !networkBroadcastUri.equals(String.format("vlan://%d", nic.getVlan())))) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.vlan.mismatch", Map.of("network", network.getUuid(), "networkVlan", networkBroadcastUri, "nic", nic.getNicId(), "nicVlan", nic.getVlan()));
            }
            String pvLanType = nic.getPvlanType() == null ? "" : nic.getPvlanType().toLowerCase().substring(0, 1);
            if (nic.getVlan() != null && nic.getVlan() != 0 && nic.getPvlan() != null && nic.getPvlan() != 0 &&
                    (StringUtils.isEmpty(networkBroadcastUri) || !String.format("pvlan://%d-%s%d", nic.getVlan(), pvLanType, nic.getPvlan()).equals(networkBroadcastUri))) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.pvlan.mismatch", Map.of("network", network.getUuid(), "networkPvlan", networkBroadcastUri, "nic", nic.getNicId(), "nicVlan", nic.getVlan(), "pvlanType", pvLanType, "nicPvlan", nic.getPvlan()));
            }
        }
    }

    private void basicNetworkChecks(String instanceName, UnmanagedInstanceTO.Nic nic, Network network) {
        if (nic == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.details.not.found", Map.of("instanceName", instanceName));
        }
        if (network == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.network.not.found", Map.of("nic", nic.getNicId()));
        }
    }

    private void checkUnmanagedNicAndNetworkHostnameForImport(String instanceName, UnmanagedInstanceTO.Nic nic, Network network, final String hostName) throws ServerApiException {
        basicNetworkChecks(instanceName, nic, network);
        // Check for duplicate hostname in network, get all vms hostNames in the network
        List<String> hostNames = vmDao.listDistinctHostNames(network.getId());
        if (CollectionUtils.isNotEmpty(hostNames) && hostNames.contains(hostName)) {
            throw Exceptions.invalidParameterValueException("vm.import.hostname.duplicate", Map.of("hostname", hostName, "zone", dataCenterDao.findById(network.getDataCenterId()), "network", network.toString(), "domain", network.getNetworkDomain()));
        }
    }

    private void checkUnmanagedNicIpAndNetworkForImport(String instanceName, UnmanagedInstanceTO.Nic nic, Network network, final Network.IpAddresses ipAddresses) throws ServerApiException {
        basicNetworkChecks(instanceName, nic, network);
        // Check IP is assigned for non L2 networks
        if (!network.getGuestType().equals(Network.GuestType.L2) && (ipAddresses == null || StringUtils.isEmpty(ipAddresses.getIp4Address()))) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.ip.required", Map.of("nic", nic.getNicId(), "network", network.getUuid(), "param", ApiConstants.NIC_IP_ADDRESS_LIST));
        }
        // If network is non L2, IP v4 is assigned and not set to auto-assign, check it is available for network
        if (!network.getGuestType().equals(Network.GuestType.L2) && ipAddresses != null && StringUtils.isNotEmpty(ipAddresses.getIp4Address()) && !ipAddresses.getIp4Address().equals("auto")) {
            Set<Long> ips = networkModel.getAvailableIps(network, ipAddresses.getIp4Address());
            if (CollectionUtils.isEmpty(ips) || !ips.contains(NetUtils.ip2Long(ipAddresses.getIp4Address()))) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.ip.not.available", Map.of("ip", ipAddresses.getIp4Address(), "nic", nic.getNicId(), "network", network.getUuid()));
            }
        }
    }

    private Map<String, Long> getUnmanagedNicNetworkMap(String instanceName, List<UnmanagedInstanceTO.Nic> nics, final Map<String, Long> callerNicNetworkMap,
                                                        final Map<String, Network.IpAddresses> callerNicIpAddressMap, final DataCenter zone, final String hostName,
                                                        final Account owner, Hypervisor.HypervisorType hypervisorType) throws ServerApiException {
        Map<String, Long> nicNetworkMap = new HashMap<>();
        String nicAdapter = null;
        for (int i = 0; i < nics.size(); i++) {
            UnmanagedInstanceTO.Nic nic = nics.get(i);
            if (StringUtils.isEmpty(nicAdapter)) {
                nicAdapter = nic.getAdapterType();
            } else {
                if (!nicAdapter.equals(nic.getAdapterType())) {
                    throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.adapter.mismatch", Map.of("nic", nic.getNicId(), "adapter1", nicAdapter, "adapter2", nic.getAdapterType()));
                }
            }
            Network network = null;
            Network.IpAddresses ipAddresses = null;
            if (MapUtils.isNotEmpty(callerNicIpAddressMap) && callerNicIpAddressMap.containsKey(nic.getNicId())) {
                ipAddresses = callerNicIpAddressMap.get(nic.getNicId());
            }
            if (!callerNicNetworkMap.containsKey(nic.getNicId())) {
                if (nic.getVlan() != null && nic.getVlan() != 0) {
                    // Find a suitable network
                    List<NetworkVO> networks = networkDao.listByZone(zone.getId());
                    for (NetworkVO networkVO : networks) {
                        if (networkVO.getTrafficType() == Networks.TrafficType.None || Networks.TrafficType.isSystemNetwork(networkVO.getTrafficType())) {
                            continue;
                        }
                        try {
                            checkUnmanagedNicAndNetworkForImport(instanceName, nic, networkVO, zone, owner, true, hypervisorType);
                            network = networkVO;
                        } catch (Exception e) {
                            logger.error(String.format("Error when checking NIC [%s] of unmanaged instance to import due to [%s].", nic.getNicId(), e.getMessage()), e);
                        }
                        if (network != null) {
                            checkUnmanagedNicAndNetworkHostnameForImport(instanceName, nic, network, hostName);
                            checkUnmanagedNicIpAndNetworkForImport(instanceName, nic, network, ipAddresses);
                            break;
                        }
                    }
                }
            } else {
                network = networkDao.findById(callerNicNetworkMap.get(nic.getNicId()));
                boolean autoImport = false;
                if (hypervisorType == Hypervisor.HypervisorType.KVM) {
                    autoImport = ipAddresses != null && ipAddresses.getIp4Address() != null && ipAddresses.getIp4Address().equalsIgnoreCase("auto");
                }
                checkUnmanagedNicAndNetworkForImport(instanceName, nic, network, zone, owner, autoImport, hypervisorType);
                checkUnmanagedNicAndNetworkHostnameForImport(instanceName, nic, network, hostName);
                checkUnmanagedNicIpAndNetworkForImport(instanceName, nic, network, ipAddresses);
            }
            if (network == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.network.suitable.not.found", Map.of("nic", nic.getNicId()));
            }
            nicNetworkMap.put(nic.getNicId(), network.getId());
        }
        return nicNetworkMap;
    }

    private Pair<DiskProfile, StoragePool> importExternalDisk(UnmanagedInstanceTO.Disk disk, VirtualMachine vm, DeployDestination dest, DiskOffering diskOffering,
                                                              Volume.Type type, VirtualMachineTemplate template,Long deviceId, String remoteUrl, String username, String password,
                                                              String tmpPath, DiskProfile diskProfile) {
        final String path = StringUtils.isEmpty(disk.getDatastorePath()) ? disk.getImagePath() : disk.getDatastorePath();
        String chainInfo = disk.getChainInfo();
        if (StringUtils.isEmpty(chainInfo)) {
            VirtualMachineDiskInfo diskInfo = new VirtualMachineDiskInfo();
            diskInfo.setDiskDeviceBusName(String.format("%s%d:%d", disk.getController(), disk.getControllerUnit(), disk.getPosition()));
            diskInfo.setDiskChain(new String[]{disk.getImagePath()});
            chainInfo = gson.toJson(diskInfo);
        }
        Map<Volume, StoragePool> storage = dest.getStorageForDisks();
        Volume volume = volumeDao.findById(diskProfile.getVolumeId());
        StoragePool storagePool = storage.get(volume);
        CopyRemoteVolumeCommand copyRemoteVolumeCommand = new CopyRemoteVolumeCommand();
        copyRemoteVolumeCommand.setRemoteIp(remoteUrl);
        copyRemoteVolumeCommand.setUsername(username);
        copyRemoteVolumeCommand.setPassword(password);
        copyRemoteVolumeCommand.setSrcFile(path);
        StorageFilerTO storageTO = new StorageFilerTO(storagePool);
        copyRemoteVolumeCommand.setStorageFilerTO(storageTO);
        if(tmpPath == null || tmpPath.length() < 1) {
            tmpPath = "/tmp/";
        } else {
            // Add / if path doesn't end with /
            if(tmpPath.charAt(tmpPath.length() - 1) != '/') {
                tmpPath += "/";
            }
        }
        copyRemoteVolumeCommand.setTempPath(tmpPath);
        int copyTimeout = UnmanagedVMsManager.RemoteKvmInstanceDisksCopyTimeout.value();
        if (copyTimeout <= 0) {
            copyTimeout = Integer.valueOf(UnmanagedVMsManager.RemoteKvmInstanceDisksCopyTimeout.defaultValue());
        }
        int copyTimeoutInSecs = copyTimeout * 60;
        copyRemoteVolumeCommand.setWait(copyTimeoutInSecs);
        logger.error(String.format("Initiating copy remote volume %s from %s, timeout %d secs", path, remoteUrl, copyTimeoutInSecs));
        Answer answer = agentManager.easySend(dest.getHost().getId(), copyRemoteVolumeCommand);
        if (!(answer instanceof CopyRemoteVolumeAnswer)) {
            throw Exceptions.cloudRuntimeException("vm.import.remote.volume.copy.error", Map.of("error", answer.getDetails()));
        }
        CopyRemoteVolumeAnswer copyRemoteVolumeAnswer = (CopyRemoteVolumeAnswer) answer;
        checkVolume(copyRemoteVolumeAnswer.getVolumeDetails());
        if (!copyRemoteVolumeAnswer.getResult()) {
            throw Exceptions.cloudRuntimeException("vm.import.remote.volume.copy.failed");
        }
        diskProfile.setSize(copyRemoteVolumeAnswer.getSize());
        DiskProfile profile = volumeManager.updateImportedVolume(type, diskOffering, vm, template, deviceId,
                storagePool.getId(), storagePool.getPoolType(), copyRemoteVolumeAnswer.getFilename(), chainInfo, diskProfile,
                getImageFormatFromVolumeDetails(copyRemoteVolumeAnswer.getVolumeDetails()));

        return new Pair<>(profile, storagePool);
    }

    private Pair<DiskProfile, StoragePool> importKVMLocalDisk(VirtualMachine vm, DiskOffering diskOffering,
                                                              Volume.Type type, VirtualMachineTemplate template,
                                                              Long deviceId, Long hostId, String diskPath, DiskProfile diskProfile,
                                                              Storage.ImageFormat format) {
        List<StoragePoolVO> storagePools = primaryDataStoreDao.findLocalStoragePoolsByHostAndTags(hostId, null);
        if(storagePools.size() < 1) {
            throw Exceptions.cloudRuntimeException("vm.import.local.storage.not.found");
        }

        StoragePool storagePool = storagePools.get(0);

        DiskProfile profile = volumeManager.updateImportedVolume(type, diskOffering, vm, template, deviceId,
                storagePool.getId(), storagePool.getPoolType(), diskPath, null, diskProfile, format);

        notifyStorageDriverOfVolumeImport(storagePool, profile.getVolumeId());

        return new Pair<>(profile, storagePool);
    }

    private Pair<DiskProfile, StoragePool> importKVMSharedDisk(VirtualMachine vm, DiskOffering diskOffering,
                                                              Volume.Type type, VirtualMachineTemplate template,
                                                              Long deviceId, Long poolId, String diskPath, DiskProfile diskProfile,
                                                              Storage.ImageFormat format) {
        StoragePool storagePool = primaryDataStoreDao.findById(poolId);

        DiskProfile profile = volumeManager.updateImportedVolume(type, diskOffering, vm, template, deviceId,
                poolId, storagePool.getPoolType(), diskPath, null, diskProfile, format);

        notifyStorageDriverOfVolumeImport(storagePool, profile.getVolumeId());

        return new Pair<>(profile, storagePool);
    }

    private void notifyStorageDriverOfVolumeImport(StoragePool pool, long volumeId) {
        Volume volume = volumeDao.findById(volumeId);
        if (volume == null) {
            logger.warn(String.format("Could not find volume with id [%s] to notify storage driver after import", volumeId));
            return;
        }
        volumeImportUnmanageService.notifyStorageDriverOfVolumeManagementChange(pool, volume, true);
    }

    /**
     * Reads the image format the hypervisor reported for an existing volume, so that the imported
     * volume records what is actually on the pool (raw on RBD, qcow2 on file based pools) instead of
     * the cluster default for the hypervisor. Returns null when the agent did not report a format.
     */
    protected Storage.ImageFormat getImageFormatFromVolumeDetails(Map<VolumeOnStorageTO.Detail, String> volumeDetails) {
        if (MapUtils.isEmpty(volumeDetails)) {
            return null;
        }
        String fileFormat = volumeDetails.get(VolumeOnStorageTO.Detail.FILE_FORMAT);
        if (StringUtils.isBlank(fileFormat)) {
            return null;
        }
        try {
            return Storage.ImageFormat.valueOf(fileFormat.toUpperCase());
        } catch (IllegalArgumentException e) {
            logger.warn("Unrecognised image format {} reported for the volume being imported, falling back to the hypervisor default", fileFormat);
            return null;
        }
    }

    private Pair<DiskProfile, StoragePool> importDisk(UnmanagedInstanceTO.Disk disk, VirtualMachine vm, Cluster cluster, DiskOffering diskOffering,
                                                      Volume.Type type, String name, Long diskSize, Long minIops, Long maxIops, VirtualMachineTemplate template,
                                                      Account owner, Long deviceId) {
        return importDisk(disk, vm, cluster, diskOffering, type, name, diskSize, minIops, maxIops, template, owner, deviceId, null);
    }

    private Pair<DiskProfile, StoragePool> importDisk(UnmanagedInstanceTO.Disk disk, VirtualMachine vm, Cluster cluster, DiskOffering diskOffering,
                                                      Volume.Type type, String name, Long diskSize, Long minIops, Long maxIops, VirtualMachineTemplate template,
                                                      Account owner, Long deviceId, Long storagePoolId) {
        final DataCenter zone = dataCenterDao.findById(vm.getDataCenterId());
        final String path = StringUtils.isEmpty(disk.getFileBaseName()) ? disk.getImagePath() : disk.getFileBaseName();
        String chainInfo = disk.getChainInfo();
        if (vm.getHypervisorType() == Hypervisor.HypervisorType.VMware && StringUtils.isEmpty(chainInfo)) {
            VirtualMachineDiskInfo diskInfo = new VirtualMachineDiskInfo();
            diskInfo.setDiskDeviceBusName(String.format("%s%d:%d", disk.getController(), disk.getControllerUnit(), disk.getPosition()));
            diskInfo.setDiskChain(new String[]{disk.getImagePath()});
            chainInfo = gson.toJson(diskInfo);
        }
        StoragePool storagePool = getStoragePool(vm.getInstanceName(), disk, zone, cluster, diskOffering, storagePoolId);
        DiskProfile profile = volumeManager.importVolume(type, name, diskOffering, diskSize,
                minIops, maxIops, vm.getDataCenterId(), vm.getHypervisorType(), vm, template, owner, deviceId, storagePool.getId(), storagePool.getPoolType(), path, chainInfo, null);

        return new Pair<DiskProfile, StoragePool>(profile, storagePool);
    }

    /**
     * Returns the device ids which cannot be used by the volumes of the imported Instance: the ones of the CD-ROM devices,
     * and the one of the config drive ISO (always kept free, as the NICs of the Instance are not imported yet at this point).
     */
    private Set<Long> getReservedDeviceIds(VirtualMachine vm) {
        return volumeApiService.getReservedDeviceIds(vm, true);
    }

    private long getNextDeviceId(long deviceId, Set<Long> reservedDeviceIds) {
        do {
            deviceId++;
        } while (reservedDeviceIds.contains(deviceId));
        return deviceId;
    }

    protected NicProfile importNic(UnmanagedInstanceTO.Nic nic, VirtualMachine vm, Network network, Network.IpAddresses ipAddresses, int deviceId, boolean isDefaultNic, boolean forced) throws InsufficientVirtualNetworkCapacityException, InsufficientAddressCapacityException {
        String macAddress = getEffectiveMacAddress(nic, ipAddresses);
        DataCenterVO dataCenterVO = dataCenterDao.findById(network.getDataCenterId());
        Pair<NicProfile, Integer> result = networkOrchestrationService.importNic(macAddress, deviceId, network, isDefaultNic, vm, ipAddresses, dataCenterVO, forced);
        if (result == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nic.import.failed", Map.of("nic", nic.getNicId()));
        }
        return result.first();
    }

    /**
     * Prefers the caller-supplied MAC (from nicmacaddresslist) and falls back to the hypervisor-reported one.
     */
    private String getEffectiveMacAddress(UnmanagedInstanceTO.Nic nic, Network.IpAddresses ipAddresses) {
        return ipAddresses != null && StringUtils.isNotEmpty(ipAddresses.getMacAddress())
                ? ipAddresses.getMacAddress()
                : nic.getMacAddress();
    }

    /**
     * Merges caller-supplied MAC addresses into the NIC IP address map.
     * For each NIC entry in {@code nicMacAddressMap}, the MAC address is set on the corresponding
     * {@link Network.IpAddresses} object. If no IP address entry exists for a given NIC, a new
     * {@link Network.IpAddresses} object is created to carry the MAC.
     *
     * @param nicIpAddressMap  map of NIC ID to IP addresses (may be empty, never null after cmd getter)
     * @param nicMacAddressMap map of NIC ID to validated/standardized MAC address strings
     * @return merged map with MAC addresses populated where supplied by the caller
     */
    protected Map<String, Network.IpAddresses> mergeNicMacAddresses(
            final Map<String, Network.IpAddresses> nicIpAddressMap,
            final Map<String, String> nicMacAddressMap) {
        if (MapUtils.isEmpty(nicMacAddressMap)) {
            return nicIpAddressMap;
        }
        Map<String, Network.IpAddresses> merged = new HashMap<>(nicIpAddressMap);
        for (Map.Entry<String, String> entry : nicMacAddressMap.entrySet()) {
            String nicId = entry.getKey();
            String mac = entry.getValue();
            Network.IpAddresses existing = merged.get(nicId);
            if (existing != null) {
                existing.setMacAddress(mac);
            } else {
                merged.put(nicId, new Network.IpAddresses(null, null, mac));
            }
        }
        return merged;
    }

    private void cleanupFailedImportVM(final UserVm userVm) {
        if (userVm == null) {
            return;
        }
        VirtualMachineProfile profile = new VirtualMachineProfileImpl(userVm);
        // Remove all volumes
        volumeDao.deleteVolumesByInstance(userVm.getId());
        // Remove all nics
        try {
            networkOrchestrationService.release(profile, true);
        } catch (Exception e) {
            logger.error("Unable to release NICs for unsuccessful import unmanaged VM: {}", userVm, e);
            nicDao.removeNicsForInstance(userVm.getId());
        }
        // Remove vm
        vmDao.remove(userVm.getId());
    }

    private UserVm migrateImportedVM(HostVO sourceHost, VirtualMachineTemplate template, ServiceOfferingVO serviceOffering, UserVm userVm, final Account owner, List<Pair<DiskProfile, StoragePool>> diskProfileStoragePoolList) {
        UserVm vm = userVm;
        if (vm == null) {
            logger.error("Failed to check migrations need during VM import");
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.migration.check.failed", Collections.emptyMap());
        }
        if (sourceHost == null || serviceOffering == null || diskProfileStoragePoolList == null) {
            logger.error(String.format("Failed to check migrations need during import, VM: %s", userVm));
            cleanupFailedImportVM(vm);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.migration.check.failed.vm", Map.of("instance", userVm));
        }
        if (!hostSupportsServiceOfferingAndTemplate(sourceHost, serviceOffering, template)) {
            logger.debug("VM {} needs to be migrated", vm);
            final VirtualMachineProfile profile = new VirtualMachineProfileImpl(vm, template, serviceOffering, owner, null);
            profile.setServiceOffering(serviceOfferingDao.findById(vm.getId(), serviceOffering.getId()));
            DeploymentPlanner.ExcludeList excludeList = new DeploymentPlanner.ExcludeList();
            excludeList.addHost(sourceHost.getId());
            final DataCenterDeployment plan = new DataCenterDeployment(sourceHost.getDataCenterId(), sourceHost.getPodId(), sourceHost.getClusterId(), null, null, null);
            DeployDestination dest = null;
            try {
                dest = deploymentPlanningManager.planDeployment(profile, plan, excludeList, null);
            } catch (Exception e) {
                String errorMsg = String.format("VM import failed for Unmanaged VM [%s] during VM migration, cannot find deployment destination due to [%s].", vm, e.getMessage());
                logger.warn(errorMsg, e);
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.migration.destination.error", Map.of("instance", vm, "error", e.getMessage()));
            }
            if (dest == null) {
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.migration.destination.not.found", Map.of("instance", vm));
            }
            try {
                if (vm.getState().equals(VirtualMachine.State.Stopped)) {
                    VMInstanceVO vmInstanceVO = vmDao.findById(userVm.getId());
                    vmInstanceVO.setHostId(dest.getHost().getId());
                    vmInstanceVO.setLastHostId(dest.getHost().getId());
                    vmDao.update(vmInstanceVO.getId(), vmInstanceVO);
                } else {
                    virtualMachineManager.migrate(vm.getUuid(), sourceHost.getId(), dest);
                }
                vm = userVmManager.getUserVm(vm.getId());
            } catch (Exception e) {
                String errorMsg = String.format("VM import failed for Unmanaged VM [%s] during VM migration due to [%s].", vm, e.getMessage());
                logger.error(errorMsg, e);
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.migration.failed", Map.of("instance", vm, "error", e.getMessage()));
            }
        }
        for (Pair<DiskProfile, StoragePool> diskProfileStoragePool : diskProfileStoragePoolList) {
            if (diskProfileStoragePool == null ||
                    diskProfileStoragePool.first() == null ||
                    diskProfileStoragePool.second() == null) {
                continue;
            }
            DiskProfile profile = diskProfileStoragePool.first();
            DiskOffering dOffering = diskOfferingDao.findById(profile.getDiskOfferingId());
            if (dOffering == null) {
                continue;
            }
            VolumeVO volumeVO = volumeDao.findById(profile.getVolumeId());
            if (volumeVO == null) {
                continue;
            }
            boolean poolSupportsOfferings = storagePoolSupportsDiskOffering(diskProfileStoragePool.second(), dOffering);
            if (poolSupportsOfferings) {
                continue;
            }
            logger.debug("Volume {} needs to be migrated", volumeVO);
            Pair<List<? extends StoragePool>, List<? extends StoragePool>> poolsPair = managementService.listStoragePoolsForSystemMigrationOfVolume(profile.getVolumeId(), null, null, null, null, false, true);
            if (CollectionUtils.isEmpty(poolsPair.first()) && CollectionUtils.isEmpty(poolsPair.second())) {
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volume.migration.no.pool", Map.of("instanceName", userVm.getInstanceName(), "volume", volumeVO.getUuid()));
            }
            List<? extends StoragePool> storagePools = poolsPair.second();
            StoragePool storagePool = null;
            if (CollectionUtils.isNotEmpty(storagePools)) {
                for (StoragePool pool : storagePools) {
                    if (diskProfileStoragePool.second().getId() != pool.getId() &&
                            storagePoolSupportsDiskOffering(pool, dOffering)
                    ) {
                        storagePool = pool;
                        break;
                    }
                }
            }
            // For zone-wide pools, at times, suitable storage pools are not returned therefore consider all pools.
            if (storagePool == null && CollectionUtils.isNotEmpty(poolsPair.first())) {
                storagePools = poolsPair.first();
                for (StoragePool pool : storagePools) {
                    if (diskProfileStoragePool.second().getId() != pool.getId() &&
                            storagePoolSupportsDiskOffering(pool, dOffering)
                    ) {
                        storagePool = pool;
                        break;
                    }
                }
            }
            if (storagePool == null) {
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volume.migration.no.pool.found", Map.of("instanceName", userVm.getInstanceName(), "volume", volumeVO.getUuid()));
            } else {
                logger.debug("Found storage pool {} for migrating the volume {} to", storagePool, volumeVO);
            }
            try {
                Volume volume = null;
                if (vm.getState().equals(VirtualMachine.State.Running)) {
                    volume = volumeManager.liveMigrateVolume(volumeVO, storagePool);
                } else {
                    volume = volumeManager.migrateVolume(volumeVO, storagePool);
                }
                if (volume == null) {
                    String msg = "";
                    if (vm.getState().equals(VirtualMachine.State.Running)) {
                        msg = String.format("Live migration for volume: %s to destination pool: %s failed", volumeVO, storagePool);
                    } else {
                        msg = String.format("Migration for volume: %s to destination pool: %s failed", volumeVO, storagePool);
                    }
                    logger.error(msg);
                    throw new CloudRuntimeException(msg);
                }
            } catch (Exception e) {
                logger.error("VM import failed for unmanaged vm: {} during volume migration", vm, e);
                cleanupFailedImportVM(vm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volume.migration.failed", Map.of("instanceName", userVm.getInstanceName(), "error", StringUtils.defaultString(e.getMessage())));
            }
        }
        return userVm;
    }

    private void publishVMUsageUpdateResourceCount(final UserVm userVm, ServiceOfferingVO serviceOfferingVO, VirtualMachineTemplate templateVO) {
        if (userVm == null || serviceOfferingVO == null) {
            logger.error("Failed to publish usage records during VM import because VM [{}] or ServiceOffering [{}] is null.", userVm, serviceOfferingVO);
            cleanupFailedImportVM(userVm);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.usage.publish.failed", Collections.emptyMap());
        }
        try {
            if (!serviceOfferingVO.isDynamic()) {
                UsageEventUtils.publishUsageEvent(EventTypes.EVENT_VM_CREATE, userVm.getAccountId(), userVm.getDataCenterId(), userVm.getId(), userVm.getHostName(), serviceOfferingVO.getId(), userVm.getTemplateId(),
                        userVm.getHypervisorType().toString(), VirtualMachine.class.getName(), userVm.getUuid(), userVm.isDisplayVm());
            } else {
                UsageEventUtils.publishUsageEvent(EventTypes.EVENT_VM_CREATE, userVm.getAccountId(), userVm.getAccountId(), userVm.getDataCenterId(), userVm.getHostName(), serviceOfferingVO.getId(), userVm.getTemplateId(),
                        userVm.getHypervisorType().toString(), VirtualMachine.class.getName(), userVm.getUuid(), userVm.getDetails(), userVm.isDisplayVm());
            }
            if (userVm.getState() == VirtualMachine.State.Running) {
                UsageEventUtils.publishUsageEvent(EventTypes.EVENT_VM_START, userVm.getAccountId(), userVm.getDataCenterId(), userVm.getId(), userVm.getHostName(), serviceOfferingVO.getId(), userVm.getTemplateId(),
                        userVm.getHypervisorType().toString(), VirtualMachine.class.getName(), userVm.getUuid(), userVm.isDisplayVm());
            }
        } catch (Exception e) {
            logger.error("Failed to publish usage records during VM import for unmanaged VM [{}] due to [{}].", userVm, e.getMessage(), e);
            cleanupFailedImportVM(userVm);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.usage.publish.failed.vm", Map.of("instance", userVm, "error", e.getMessage()));
        }
        resourceLimitService.incrementVmResourceCount(userVm.getAccountId(), userVm.isDisplayVm(), serviceOfferingVO, templateVO, null);
        // Save usage event and update resource count for user vm volumes
        List<VolumeVO> volumes = volumeDao.findByInstance(userVm.getId());
        for (VolumeVO volume : volumes) {
            try {
                UsageEventUtils.publishUsageEvent(EventTypes.EVENT_VOLUME_CREATE, volume.getAccountId(), volume.getDataCenterId(), volume.getId(), volume.getName(), volume.getDiskOfferingId(), null, volume.getSize(),
                        Volume.class.getName(), volume.getUuid(), volume.isDisplayVolume());
            } catch (Exception e) {
                logger.error("Failed to publish volume ID: {} usage records during VM import", volume, e);
            }
            resourceLimitService.incrementVolumeResourceCount(userVm.getAccountId(), volume.isDisplayVolume(),
                    volume.getSize(), diskOfferingDao.findById(volume.getDiskOfferingId()));
        }

        List<NicVO> nics = nicDao.listByVmId(userVm.getId());
        for (NicVO nic : nics) {
            try {
                UsageEventUtils.publishNicNetworkOfferingUsageEvents(EventTypes.EVENT_NETWORK_OFFERING_ASSIGN, userVm.getAccountId(), userVm.getDataCenterId(),
                        userVm.getId(), VirtualMachine.class.getName(), userVm.getUuid(), nic, 1L, userVm.isDisplay());
            } catch (Exception e) {
                logger.error(String.format("Failed to publish network usage records during VM import. %s", StringUtils.defaultString(e.getMessage())));
            }
        }
    }

    private UserVm importVirtualMachineInternal(final UnmanagedInstanceTO unmanagedInstance, final String instanceNameInternal, final DataCenter zone, final Cluster cluster, final HostVO host,
                                                final VirtualMachineTemplate template, final String displayName, final String hostName, final Account caller, final Account owner, final Long userId,
                                                final ServiceOfferingVO serviceOffering, final Map<String, Long> dataDiskOfferingMap,
                                                final Map<String, Long> nicNetworkMap, final Map<String, Network.IpAddresses> callerNicIpAddressMap, final Long guestOsId,
                                                final Map<String, String> details, final boolean migrateAllowed, final boolean forced, final boolean isImportUnmanagedFromSameHypervisor) {
        return importVirtualMachineInternal(unmanagedInstance, instanceNameInternal, zone, cluster, host, template, displayName, hostName, caller, owner,
                userId, serviceOffering, dataDiskOfferingMap, nicNetworkMap, callerNicIpAddressMap, guestOsId, details, migrateAllowed,
                forced, isImportUnmanagedFromSameHypervisor, null);
    }

    private UserVm importVirtualMachineInternal(final UnmanagedInstanceTO unmanagedInstance, final String instanceNameInternal, final DataCenter zone, final Cluster cluster, final HostVO host,
                                                final VirtualMachineTemplate template, final String displayName, final String hostName, final Account caller, final Account owner, final Long userId,
                                                final ServiceOfferingVO serviceOffering, final Map<String, Long> dataDiskOfferingMap,
                                                final Map<String, Long> nicNetworkMap, final Map<String, Network.IpAddresses> callerNicIpAddressMap, final Long guestOsId,
                                                final Map<String, String> details, final boolean migrateAllowed, final boolean forced, final boolean isImportUnmanagedFromSameHypervisor,
                                                final Long storagePoolId) {
        logger.debug(LogUtils.logGsonWithoutException("Trying to import VM [%s] with name [%s], in zone [%s], cluster [%s], and host [%s], using template [%s], service offering [%s], disks map [%s], NICs map [%s] and details [%s].",
                unmanagedInstance, displayName, zone, cluster, host, template, serviceOffering, dataDiskOfferingMap, nicNetworkMap, details));
        UserVm userVm = null;
        ServiceOfferingVO validatedServiceOffering = null;
        try {
            validatedServiceOffering = getUnmanagedInstanceServiceOffering(unmanagedInstance, serviceOffering, owner, zone, details, cluster.getHypervisorType());
        } catch (Exception e) {
            String errorMsg = String.format("Failed to import Unmanaged VM [%s] because the service offering [%s] is not compatible due to [%s].", unmanagedInstance, serviceOffering, StringUtils.defaultIfEmpty(e.getMessage(), ""));
            logger.error(errorMsg, e);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.service.offering.incompatible",
                    Map.of("instanceName", unmanagedInstance.getName(), "serviceOffering", serviceOffering, "error", StringUtils.defaultIfEmpty(e.getMessage(), "")));
        }

        String internalCSName = unmanagedInstance.getInternalCSName();
        if (StringUtils.isEmpty(internalCSName)) {
            internalCSName = instanceNameInternal;
        }
        Map<String, String> allDetails = new HashMap<>(details);
        if (validatedServiceOffering.isDynamic()) {
            allDetails.put(VmDetailConstants.CPU_NUMBER, String.valueOf(validatedServiceOffering.getCpu()));
            allDetails.put(VmDetailConstants.MEMORY, String.valueOf(validatedServiceOffering.getRamSize()));
            if (serviceOffering.getSpeed() == null) {
                allDetails.put(VmDetailConstants.CPU_SPEED, String.valueOf(validatedServiceOffering.getSpeed()));
            }
        }

        if (!migrateAllowed && host != null && !hostSupportsServiceOfferingAndTemplate(host, validatedServiceOffering, template)) {
            throw Exceptions.invalidParameterValueException("vm.import.host.offering.template.incompatible", Map.of("offering", serviceOffering.getUuid(), "template", template.getUuid(), "host", host.getUuid(), "instanceName", displayName));
        }
        // Check disks and supplied disk offerings
        List<UnmanagedInstanceTO.Disk> unmanagedInstanceDisks = unmanagedInstance.getDisks();
        if (CollectionUtils.isEmpty(unmanagedInstanceDisks)) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.no.disks.found", Map.of("instanceName", displayName));
        }
        Pair<UnmanagedInstanceTO.Disk, List<UnmanagedInstanceTO.Disk>> rootAndDataDisksPair = getRootAndDataDisks(displayName, unmanagedInstanceDisks, dataDiskOfferingMap);
        final UnmanagedInstanceTO.Disk rootDisk = rootAndDataDisksPair.first();
        final List<UnmanagedInstanceTO.Disk> dataDisks = rootAndDataDisksPair.second();
        if (rootDisk == null || StringUtils.isEmpty(rootDisk.getController())) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.root.disk.not.found", Map.of("instanceName", displayName));
        }
        if (cluster.getHypervisorType() == Hypervisor.HypervisorType.KVM) {
            Long rootDiskOfferingId = validatedServiceOffering.getDiskOfferingId();
            DiskOffering rootDiskOffering = diskOfferingDao.findById(rootDiskOfferingId);
            if ((rootDisk.getCapacity() == null || rootDisk.getCapacity() <= 0) && rootDiskOffering != null) {
                rootDisk.setCapacity(rootDiskOffering.getDiskSize());
            }
        }
        allDetails.put(VmDetailConstants.ROOT_DISK_CONTROLLER, rootDisk.getController());
        if (cluster.getHypervisorType() == Hypervisor.HypervisorType.KVM && isImportUnmanagedFromSameHypervisor) {
            long size = Double.valueOf(Math.ceil((double)rootDisk.getCapacity() / Resource.ResourceType.bytesToGiB)).longValue();
            allDetails.put(VmDetailConstants.ROOT_DISK_SIZE, String.valueOf(size));
        }

        List<Reserver> reservations = new ArrayList<>();
        try {
            checkUnmanagedDiskAndOfferingForImport(unmanagedInstance.getName(), rootDisk, null, validatedServiceOffering, owner, zone, cluster, migrateAllowed, reservations, storagePoolId);
            if (CollectionUtils.isNotEmpty(dataDisks)) { // Data disk(s) present
                checkUnmanagedDiskAndOfferingForImport(unmanagedInstance.getName(), dataDisks, dataDiskOfferingMap, owner, zone, cluster, migrateAllowed, reservations, storagePoolId);
                allDetails.put(VmDetailConstants.DATA_DISK_CONTROLLER, dataDisks.get(0).getController());
            }

            // Check NICs and supplied networks
            Map<String, Network.IpAddresses> nicIpAddressMap = getNicIpAddresses(unmanagedInstance.getNics(), callerNicIpAddressMap);
            Map<String, Long> allNicNetworkMap = getUnmanagedNicNetworkMap(unmanagedInstance.getName(), unmanagedInstance.getNics(), nicNetworkMap, nicIpAddressMap, zone, hostName, owner, cluster.getHypervisorType());
            if (!CollectionUtils.isEmpty(unmanagedInstance.getNics())) {
                allDetails.put(VmDetailConstants.NIC_ADAPTER, unmanagedInstance.getNics().get(0).getAdapterType());
            }

            if (StringUtils.isNotEmpty(unmanagedInstance.getVncPassword())) {
                allDetails.put(VmDetailConstants.KVM_VNC_PASSWORD, unmanagedInstance.getVncPassword());
            }

            addImportingVMBootTypeAndModeDetails(unmanagedInstance.getBootType(), unmanagedInstance.getBootMode(), allDetails);

            VirtualMachine.PowerState powerState = VirtualMachine.PowerState.PowerOff;
            if (unmanagedInstance.getPowerState().equals(UnmanagedInstanceTO.PowerState.PowerOn)) {
                powerState = VirtualMachine.PowerState.PowerOn;
            }

            try {
                userVm = userVmManager.importVM(zone, host, template, internalCSName, displayName, owner,
                        null, caller, true, null, owner.getAccountId(), userId,
                        validatedServiceOffering, null, guestOsId, hostName,
                        cluster.getHypervisorType(), allDetails, powerState, null);
            } catch (InsufficientCapacityException ice) {
                String errorMsg = String.format("Failed to import VM [%s] due to [%s].", displayName, ice.getMessage());
                logger.error(errorMsg, ice);
                throw Exceptions.serverApiException(ApiErrorCode.INSUFFICIENT_CAPACITY_ERROR, "vm.import.insufficient.capacity", Map.of("instanceName", displayName, "error", ice.getMessage()));
            }

            if (userVm == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.create.failed", Map.of("instanceName", displayName));
            }
            List<Pair<DiskProfile, StoragePool>> diskProfileStoragePoolList = new ArrayList<>();
            try {
                if (rootDisk.getCapacity() == null || rootDisk.getCapacity() == 0) {
                    throw Exceptions.invalidParameterValueException("vm.import.root.disk.size.invalid", Map.of("id", rootDisk.getDiskId()));
                }
                Long minIops = null;
                if (details.containsKey(MIN_IOPS)) {
                    minIops = Long.parseLong(details.get(MIN_IOPS));
                }
                Long maxIops = null;
                if (details.containsKey(MAX_IOPS)) {
                    maxIops = Long.parseLong(details.get(MAX_IOPS));
                }
                DiskOfferingVO diskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
                diskProfileStoragePoolList.add(importDisk(rootDisk, userVm, cluster, diskOffering, Volume.Type.ROOT, String.format("ROOT-%d", userVm.getId()),
                        rootDisk.getCapacity(), minIops, maxIops, template, owner, null, storagePoolId));
                Set<Long> reservedDeviceIds = getReservedDeviceIds(userVm);
                long deviceId = getNextDeviceId(0L, reservedDeviceIds);
                for (UnmanagedInstanceTO.Disk disk : dataDisks) {
                    if (disk.getCapacity() == null || disk.getCapacity() == 0) {
                        throw Exceptions.invalidParameterValueException("vm.import.data.disk.size.invalid", Map.of("id", disk.getDiskId()));
                    }
                    DiskOffering offering = diskOfferingDao.findById(dataDiskOfferingMap.get(disk.getDiskId()));
                    diskProfileStoragePoolList.add(importDisk(disk, userVm, cluster, offering, Volume.Type.DATADISK, String.format("DATA-%d-%s", userVm.getId(), disk.getDiskId()),
                            disk.getCapacity(), offering.getMinIops(), offering.getMaxIops(),
                            template, owner, deviceId, storagePoolId));
                    deviceId = getNextDeviceId(deviceId, reservedDeviceIds);
                }
            } catch (Exception e) {
                logger.error(String.format("Failed to import volumes while importing vm: %s", displayName), e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volumes.failed", Map.of("instanceName", displayName, "error", StringUtils.defaultString(e.getMessage())));
            }
            try {
                int nicIndex = 0;
                for (UnmanagedInstanceTO.Nic nic : unmanagedInstance.getNics()) {
                    Network network = networkDao.findById(allNicNetworkMap.get(nic.getNicId()));
                    Network.IpAddresses ipAddresses = nicIpAddressMap.get(nic.getNicId());
                    importNic(nic, userVm, network, ipAddresses, nicIndex, nicIndex == 0, forced);
                    nicIndex++;
                }
            } catch (Exception e) {
                logger.error(String.format("Failed to import NICs while importing vm: %s", displayName), e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nics.failed", Map.of("instanceName", displayName, "error", StringUtils.defaultString(e.getMessage())));
            }
            if (migrateAllowed) {
                userVm = migrateImportedVM(host, template, validatedServiceOffering, userVm, owner, diskProfileStoragePoolList);
            }
            publishVMUsageUpdateResourceCount(userVm, validatedServiceOffering, template);
            return userVm;

        } catch (ResourceAllocationException e) { // This will be thrown by checkUnmanagedDiskAndOfferingForImport, so the VM was not imported yet
            logger.error("Volume resource allocation error for owner: {}", owner, e);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volume.allocation.error", Map.of("owner", owner.getUuid(), "error", StringUtils.defaultString(e.getMessage())));
        } finally {
            ReservationHelper.closeAll(reservations);
        }
    }

    private void addImportingVMBootTypeAndModeDetails(String bootType, String bootMode, Map<String, String> allDetails) {
        if (StringUtils.isNotBlank(bootType) && bootType.equalsIgnoreCase("uefi") && StringUtils.isNotBlank(bootMode)) {
            allDetails.put("UEFI", bootMode);
        }
    }

    private HashMap<String, UnmanagedInstanceTO> getUnmanagedInstancesForHost(HostVO host, String instanceName, List<String> managedVms) {
        HashMap<String, UnmanagedInstanceTO> unmanagedInstances = new HashMap<>();
        if (host.isInMaintenanceStates()) {
            return unmanagedInstances;
        }

        GetUnmanagedInstancesCommand command = new GetUnmanagedInstancesCommand();
        command.setInstanceName(instanceName);
        command.setManagedInstancesNames(managedVms);
        Answer answer = agentManager.easySend(host.getId(), command);
        if (!(answer instanceof GetUnmanagedInstancesAnswer) || !answer.getResult()) {
            return unmanagedInstances;
        }
        GetUnmanagedInstancesAnswer unmanagedInstancesAnswer = (GetUnmanagedInstancesAnswer) answer;
        unmanagedInstances = unmanagedInstancesAnswer.getUnmanagedInstances();
        return unmanagedInstances;
    }

    protected Cluster basicAccessChecks(Long clusterId) {
        final Account caller = CallContext.current().getCallingAccount();
        if (caller.getType() != Account.Type.ADMIN) {
            throw Exceptions.permissionDeniedException("vm.import.permission.denied", Map.of("caller", caller));
        }
        if (clusterId == null) {
            throw Exceptions.invalidParameterValueException("vm.import.cluster.id.null");
        }
        final Cluster cluster = clusterDao.findById(clusterId);
        if (cluster == null) {
            throw Exceptions.invalidParameterValueException("vm.import.cluster.not.found", Map.of("clusterId", clusterId));
        }

        if (!importUnmanagedInstancesSupportedHypervisors.contains(cluster.getHypervisorType())) {
            throw Exceptions.invalidParameterValueException("vm.import.hypervisor.not.supported", Map.of("hypervisor", cluster.getHypervisorType().toString()));
        }
        return cluster;
    }

    protected void validateStorageVolumeForImport(StoragePool pool, String path) {
        if (pool.getPoolType() == Storage.StoragePoolType.Linstor) {
            ((PrimaryDataStoreDriver) dataStoreManager.getPrimaryDataStore(pool.getId()).getDriver())
                    .validateVolumeForImport(pool, path);
        }
    }

    @Override
    public ListResponse<UnmanagedInstanceResponse> listUnmanagedInstances(ListUnmanagedInstancesCmd cmd) {
        Long clusterId = cmd.getClusterId();
        Cluster cluster = basicAccessChecks(clusterId);
        String keyword = cmd.getKeyword();
        if (StringUtils.isNotEmpty(keyword)) {
            keyword = keyword.toLowerCase();
        }
        List<HostVO> hosts = resourceManager.listHostsInClusterByStatus(clusterId, Status.Up);
        List<String> additionalNameFilters = getAdditionalNameFilters(cluster);
        List<String> managedVms = new ArrayList<>(additionalNameFilters);
        managedVms.addAll(getHostsManagedVms(hosts));
        List<UnmanagedInstanceResponse> responses = new ArrayList<>();
        for (HostVO host : hosts) {
            HashMap<String, UnmanagedInstanceTO> unmanagedInstances = getUnmanagedInstancesForHost(host, cmd.getName(), managedVms);
            Set<String> keys = unmanagedInstances.keySet();
            for (String key : keys) {
                UnmanagedInstanceTO instance = unmanagedInstances.get(key);
                if (StringUtils.isNotEmpty(keyword) &&
                        !instance.getName().toLowerCase().contains(keyword)) {
                    continue;
                }
                responses.add(responseGenerator.createUnmanagedInstanceResponse(instance, cluster, host));
            }
        }
        ListResponse<UnmanagedInstanceResponse> listResponses = new ListResponse<>();
        listResponses.setResponses(responses, responses.size());
        return listResponses;
    }

    @Override
    public UserVmResponse importUnmanagedInstance(ImportUnmanagedInstanceCmd cmd) {
        return baseImportInstance(cmd);
    }

    /**
     * Base logic for import virtual machines (unmanaged, external) into CloudStack
     * @param cmd importVM or importUnmanagedInstance command
     * @return imported user vm
     */
    private UserVmResponse baseImportInstance(ImportUnmanagedInstanceCmd cmd) {
        basicParametersCheckForImportInstance(cmd.getName(), cmd.getDomainId(), cmd.getAccountName());

        final String instanceName = cmd.getName();
        Long clusterId = cmd.getClusterId();
        Cluster cluster = basicAccessChecks(clusterId);

        if (!cluster.getAllocationState().equals(Cluster.AllocationState.Enabled)) {
            throw Exceptions.invalidParameterValueException("vm.import.cluster.not.enabled", Map.of("cluster", cluster));
        }

        final Account caller = CallContext.current().getCallingAccount();
        final DataCenter zone = dataCenterDao.findById(cluster.getDataCenterId());
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        long userId = getUserIdForImportInstance(owner);

        VMTemplateVO template = getTemplateForImportInstance(cmd.getTemplateId(), cluster.getHypervisorType());
        ServiceOfferingVO serviceOffering = getServiceOfferingForImportInstance(cmd.getServiceOfferingId(), owner, zone);

        String displayName = getDisplayNameForImportInstance(cmd.getDisplayName(), instanceName);
        String hostName = getHostNameForImportInstance(cmd.getHostName(), cluster.getHypervisorType(), instanceName, displayName);

        checkVmwareInstanceNameForImportInstance(cluster.getHypervisorType(), instanceName, hostName, zone);
        final Map<String, Long> nicNetworkMap = cmd.getNicNetworkList();
        final Map<String, Network.IpAddresses> nicIpAddressMap = mergeNicMacAddresses(cmd.getNicIpAddressList(), cmd.getNicMacAddressList());
        final Map<String, Long> dataDiskOfferingMap = cmd.getDataDiskToDiskOfferingList();
        final Map<String, String> details = cmd.getDetails();
        final boolean forced = cmd.isForced();
        List<HostVO> hosts = resourceManager.listHostsInClusterByStatus(clusterId, Status.Up);
        UserVm userVm = null;
        List<String> additionalNameFilters = getAdditionalNameFilters(cluster);
        List<String> managedVms = new ArrayList<>(additionalNameFilters);
        managedVms.addAll(getHostsManagedVms(hosts));

        try {

            ActionEventUtils.onStartedActionEvent(userId, owner.getId(), EventTypes.EVENT_VM_IMPORT,
                    cmd.getEventDescription(), null, null, true, 0);

            if (cmd instanceof ImportVmCmd) {
                ImportVmCmd importVmCmd = (ImportVmCmd) cmd;
                if (StringUtils.isBlank(importVmCmd.getImportSource())) {
                    throw Exceptions.cloudRuntimeException("vm.import.source.required");
                }
                String source = importVmCmd.getImportSource().toUpperCase();
                ImportSource importSource = Enum.valueOf(ImportSource.class, source);
                if (ImportSource.VMWARE == importSource) {
                    userVm = importUnmanagedInstanceFromVmwareToKvm(zone, cluster,
                            template, instanceName, displayName, hostName, caller, owner, userId,
                            serviceOffering, dataDiskOfferingMap,
                            nicNetworkMap, nicIpAddressMap,
                            details, importVmCmd, forced);
                }
            } else {
                if (List.of(Hypervisor.HypervisorType.VMware, Hypervisor.HypervisorType.KVM).contains(cluster.getHypervisorType())) {
                    userVm = importUnmanagedInstanceFromHypervisor(zone, cluster, hosts, additionalNameFilters,
                            template, instanceName, displayName, hostName, caller, owner, userId,
                            serviceOffering, dataDiskOfferingMap,
                            nicNetworkMap, nicIpAddressMap,
                            details, cmd.getMigrateAllowed(), managedVms, forced);
                }
            }

        } catch (ResourceAllocationException e) {
            logger.error(String.format("VM resource allocation error for account: %s", owner.getUuid()), e);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.allocation.error", Map.of("owner", owner.getUuid(), "error", StringUtils.defaultString(e.getMessage())));
        }

        if (userVm == null) {
            ActionEventUtils.onCompletedActionEvent(userId, owner.getId(), EventVO.LEVEL_ERROR, EventTypes.EVENT_VM_IMPORT,
                    cmd.getEventDescription(), null, null, 0);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.unmanaged.vm.not.found", Map.of("instanceName", instanceName, "cluster", cluster.getUuid()));
        }
        ActionEventUtils.onCompletedActionEvent(userId, owner.getId(), EventVO.LEVEL_INFO, EventTypes.EVENT_VM_IMPORT,
                cmd.getEventDescription(), userVm.getId(), ApiCommandResourceType.VirtualMachine.toString(), 0);
        return responseGenerator.createUserVmResponse(ResponseObject.ResponseView.Full, "virtualmachine", userVm).get(0);
    }

    protected void checkExtraParamsAllowed(String extraParams) {
        if (StringUtils.isBlank(extraParams)) {
            return;
        }
        if (BooleanUtils.isFalse(ConvertVmwareInstanceToKvmExtraParamsAllowed.value())) {
            throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                    "vm.import.extra.params.disabled", Collections.emptyMap());
        }
        String allowedParamsStr = ConvertVmwareInstanceToKvmExtraParamsAllowedList.value();
        if (StringUtils.isBlank(allowedParamsStr)) {
            throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                    "vm.import.extra.params.list.empty", Collections.emptyMap());
        }
        List<String> allowedParams = Arrays.asList(allowedParamsStr.split(","));
        List<String> sanitizedParams = Arrays.asList(extraParams.split(" "))
                .stream()
                .filter(x -> x.startsWith("-"))
                .map(s -> s.replaceFirst("^-+", "").trim()) //Remove the starting hyphens as in --X or -x
                .collect(Collectors.toList());
        for (String param : sanitizedParams) {
            if (!allowedParams.contains(param)) {
                throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                        "vm.import.extra.param.not.allowed", Map.of("param", param));
            }
        }
    }

    private long getUserIdForImportInstance(Account owner) {
        long userId = CallContext.current().getCallingUserId();
        List<UserVO> userVOs = userDao.listByAccount(owner.getAccountId());
        if (CollectionUtils.isNotEmpty(userVOs)) {
            userId = userVOs.get(0).getId();
        }
        return userId;
    }

    protected void basicParametersCheckForImportInstance(String name, Long domainId, String accountName) {
        if (StringUtils.isEmpty(name)) {
            throw Exceptions.invalidParameterValueException("vm.import.instance.name.empty");
        }
        if (domainId != null && StringUtils.isEmpty(accountName)) {
            throw Exceptions.invalidParameterValueException("vm.import.domain.account.required", Map.of("domainParam", ApiConstants.DOMAIN_ID, "accountParam", ApiConstants.ACCOUNT));
        }
    }

    private void checkVmwareInstanceNameForImportInstance(Hypervisor.HypervisorType hypervisorType, String instanceName, String hostName, DataCenter zone) {
        if (hypervisorType.equals(Hypervisor.HypervisorType.VMware) &&
                Boolean.parseBoolean(configurationDao.getValue(Config.SetVmInternalNameUsingDisplayName.key()))) {
            // If global config vm.instancename.flag is set to true, then CS will set guest VM's name as it appears on the hypervisor, to its hostname.
            // In case of VMware since VM name must be unique within a DC, check if VM with the same hostname already exists in the zone.
            VMInstanceVO vmByHostName = vmDao.findVMByHostNameInZone(hostName, zone.getId());
            if (vmByHostName != null && vmByHostName.getState() != VirtualMachine.State.Expunging) {
                throw Exceptions.invalidParameterValueException("vm.import.hostname.exists", Map.of("instanceName", instanceName, "hostname", hostName, "zone", zone.getUuid()));
            }
        }
    }

    private String getHostNameForImportInstance(String hostName, Hypervisor.HypervisorType hypervisorType,
                                                String instanceName, String displayName) {
        if (StringUtils.isEmpty(hostName)) {
            hostName = hypervisorType == Hypervisor.HypervisorType.VMware ? instanceName : displayName;
            if (!NetUtils.verifyDomainNameLabel(hostName, true)) {
                throw Exceptions.invalidParameterValueException("vm.import.hostname.invalid.chars", Map.of("instanceName", instanceName, "hostname", hostName));
            }
        }
        if (!NetUtils.verifyDomainNameLabel(hostName, true)) {
            throw Exceptions.invalidParameterValueException("vm.import.hostname.invalid", Map.of("instanceName", instanceName, "hostname", hostName));
        }
        return hostName;
    }

    private String getDisplayNameForImportInstance(String displayName, String instanceName) {
        return StringUtils.isEmpty(displayName) ? instanceName : displayName;
    }

    private ServiceOfferingVO getServiceOfferingForImportInstance(Long serviceOfferingId, Account owner, DataCenter zone) {
        if (serviceOfferingId == null) {
            throw Exceptions.invalidParameterValueException("vm.import.service.offering.id.null");
        }
        final ServiceOfferingVO serviceOffering = serviceOfferingDao.findById(serviceOfferingId);
        if (serviceOffering == null) {
            throw Exceptions.invalidParameterValueException("vm.import.service.offering.id.not.found", Map.of("id", serviceOfferingId));
        }
        accountService.checkAccess(owner, serviceOffering, zone);
        return serviceOffering;
    }

    protected VMTemplateVO getTemplateForImportInstance(Long templateId, Hypervisor.HypervisorType hypervisorType) {
        VMTemplateVO template;
        if (templateId == null) {
            boolean isKVMHypervisor = Hypervisor.HypervisorType.KVM.equals(hypervisorType);
            String templateName = (isKVMHypervisor) ? KVM_VM_IMPORT_DEFAULT_TEMPLATE_NAME : VM_IMPORT_DEFAULT_TEMPLATE_NAME;
            template = templateDao.findByName(templateName);
            if (template == null) {
                template = createDefaultDummyVmImportTemplate(isKVMHypervisor);
                if (template == null) {
                    throw Exceptions.invalidParameterValueException("vm.import.default.template.create.failed", Map.of("templateName", templateName, "hypervisor", hypervisorType.toString()));
                }
            }
        } else {
            template = templateDao.findById(templateId);
        }
        if (template == null) {
            throw Exceptions.invalidParameterValueException("vm.import.template.not.found", Map.of("id", templateId));
        }
        return template;
    }

    @Override
    @ActionEvent(eventType = EventTypes.EVENT_VM_IMPORT, eventDescription = "importing VM", async = true)
    public UserVmResponse importVm(ImportVmCmd cmd) {
        String source = cmd.getImportSource().toUpperCase();
        ImportSource importSource = Enum.valueOf(ImportSource.class, source);
        if (ImportSource.VMWARE == importSource  || ImportSource.UNMANAGED == importSource) {
            checkExtraParamsAllowed(cmd.getExtraParams());
            return baseImportInstance(cmd);
        } else {
            return importKvmInstance(cmd);
        }
    }

    private UserVm importUnmanagedInstanceFromHypervisor(DataCenter zone, Cluster cluster,
                                                         List<HostVO> hosts, List<String> additionalNameFilters,
                                                         VMTemplateVO template, String instanceName, String displayName,
                                                         String hostName, Account caller, Account owner, long userId,
                                                         ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap,
                                                         Map<String, Long> nicNetworkMap, Map<String, Network.IpAddresses> nicIpAddressMap,
                                                         Map<String, String> details, Boolean migrateAllowed, List<String> managedVms, boolean forced) throws ResourceAllocationException {
        UserVm userVm = null;
        for (HostVO host : hosts) {
            HashMap<String, UnmanagedInstanceTO> unmanagedInstances = getUnmanagedInstancesForHost(host, instanceName, managedVms);
            if (MapUtils.isEmpty(unmanagedInstances)) {
                continue;
            }
            Set<String> names = unmanagedInstances.keySet();
            for (String name : names) {
                if (!instanceName.equals(name)) {
                    continue;
                }
                UnmanagedInstanceTO unmanagedInstance = unmanagedInstances.get(name);
                if (unmanagedInstance == null) {
                    throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.unmanaged.vm.details.not.found", Map.of("instanceName", name));
                }

                if (template.getName().equals(VM_IMPORT_DEFAULT_TEMPLATE_NAME) && cluster.getHypervisorType().equals(Hypervisor.HypervisorType.KVM)) {
                    throw Exceptions.invalidParameterValueException("vm.import.kvm.default.template.incompatible", Map.of("hypervisor", host.getHypervisorType().toString()));
                }

                if (template.getName().equals(VM_IMPORT_DEFAULT_TEMPLATE_NAME)) {
                    String osName = unmanagedInstance.getOperatingSystem();
                    GuestOS guestOS = null;
                    if (StringUtils.isNotEmpty(osName)) {
                        guestOS = guestOSDao.findOneByDisplayName(osName);
                    }

                    GuestOSHypervisor guestOSHypervisor = null;
                    if (guestOS != null) {
                        guestOSHypervisor = guestOSHypervisorDao.findByOsIdAndHypervisor(guestOS.getId(), host.getHypervisorType().toString(), host.getHypervisorVersion());
                    }
                    if (guestOSHypervisor == null && StringUtils.isNotEmpty(unmanagedInstance.getOperatingSystemId())) {
                        guestOSHypervisor = guestOSHypervisorDao.findByOsNameAndHypervisor(unmanagedInstance.getOperatingSystemId(), host.getHypervisorType().toString(), host.getHypervisorVersion());
                    }
                    if (guestOSHypervisor == null) {
                        if (guestOS != null) {
                            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR,
                                    "vm.import.guest.os.hypervisor.not.found",
                                    Map.of("os", guestOS, "instanceName", name,
                                            "hypervisor", host.getHypervisorType().toString(),
                                            "version", host.getHypervisorVersion()));
                        }
                        throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.guest.os.not.found",
                                Map.of("instanceName", name,
                                        "os", StringUtils.isNotEmpty(osName) ? osName : unmanagedInstance.getOperatingSystemId(),
                                        "hypervisor", host.getHypervisorType().toString(),
                                        "version", host.getHypervisorVersion()));
                    }

                    template.setGuestOSId(guestOSHypervisor.getGuestOsId());
                }

                List<Reserver> reservations = new ArrayList<>();
                try {
                    checkVmResourceLimitsForUnmanagedInstanceImport(owner, unmanagedInstance, serviceOffering, template, reservations);
                    userVm = importVirtualMachineInternal(unmanagedInstance, instanceName, zone, cluster, host,
                            template, displayName, hostName, CallContext.current().getCallingAccount(), owner, userId,
                            serviceOffering, dataDiskOfferingMap,
                            nicNetworkMap, nicIpAddressMap, null,
                            details, migrateAllowed, forced, true);
                } finally {
                    ReservationHelper.closeAll(reservations);
                }
                break;
            }
            if (userVm != null) {
                break;
            }
        }
        return userVm;
    }

    protected void checkVmResourceLimitsForUnmanagedInstanceImport(Account owner, UnmanagedInstanceTO unmanagedInstance, ServiceOfferingVO serviceOffering, VMTemplateVO template, List<Reserver> reservations) throws ResourceAllocationException {
        // When importing an unmanaged instance, the amount of CPUs and memory is obtained from the hypervisor unless powered off
        // and not using a dynamic offering, unlike the external VM import that always obtains it from the compute offering
        Integer cpu = serviceOffering.getCpu();
        Integer memory = serviceOffering.getRamSize();

        if (serviceOffering.isDynamic() || !UnmanagedInstanceTO.PowerState.PowerOff.equals(unmanagedInstance.getPowerState())) {
            cpu = unmanagedInstance.getCpuCores();
            memory = unmanagedInstance.getMemory();
        }

        if (cpu == null || cpu == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.invalid.cpu", Map.of("cpu", String.valueOf(cpu), "instanceName", unmanagedInstance.getName()));
        }
        if (memory == null || memory == 0) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.invalid.memory", Map.of("memory", String.valueOf(memory), "instanceName", unmanagedInstance.getName()));
        }

        List<String> resourceLimitHostTags = resourceLimitService.getResourceLimitHostTags(serviceOffering, template);

        CheckedReservation vmReservation = new CheckedReservation(owner, Resource.ResourceType.user_vm, resourceLimitHostTags, 1L, reservationDao, resourceLimitService);
        reservations.add(vmReservation);

        CheckedReservation cpuReservation = new CheckedReservation(owner, Resource.ResourceType.cpu, resourceLimitHostTags, cpu.longValue(), reservationDao, resourceLimitService);
        reservations.add(cpuReservation);

        CheckedReservation memReservation = new CheckedReservation(owner, Resource.ResourceType.memory, resourceLimitHostTags, memory.longValue(), reservationDao, resourceLimitService);
        reservations.add(memReservation);
    }

    private Pair<UnmanagedInstanceTO, Boolean> getSourceVmwareUnmanagedInstance(String vcenter, String datacenterName, String username,
                                                                                String password, String clusterName, String sourceHostName,
                                                                                String sourceVM, ServiceOfferingVO serviceOffering,
                                                                                Map<String, String> details) {
        HypervisorGuru vmwareGuru = hypervisorGuruManager.getGuru(Hypervisor.HypervisorType.VMware);

        Map<String, String> params = createParamsForTemplateFromVmwareVmMigration(vcenter, datacenterName,
                username, password, clusterName, sourceHostName, sourceVM);
        addServiceOfferingDetailsToParams(params, serviceOffering, details);

        return vmwareGuru.getHypervisorVMOutOfBandAndCloneIfRequired(sourceHostName, sourceVM, params);
    }

    /**
     * Add the minimum resources to check on the hypervisor source VM before converting the instance against the selected offering resources
     * @param params sets the minimum CPU number, CPU speed and memory to be checked against the source VM
     * @param serviceOffering service offering for the converted VM
     */
    protected void addServiceOfferingDetailsToParams(Map<String, String> params, ServiceOfferingVO serviceOffering) {
        addServiceOfferingDetailsToParams(params, serviceOffering, null);
    }

    protected void addServiceOfferingDetailsToParams(Map<String, String> params, ServiceOfferingVO serviceOffering, Map<String, String> callerDetails) {
        if (serviceOffering != null) {
            serviceOfferingDao.loadDetails(serviceOffering);
            Map<String, String> serviceOfferingDetails = serviceOffering.getDetails();
            Map<String, String> details = MapUtils.isEmpty(callerDetails) ? new HashMap<>() : callerDetails;

            if (serviceOffering.getCpu() != null) {
                params.put(VmDetailConstants.CPU_NUMBER, String.valueOf(serviceOffering.getCpu()));
            } else if (details.containsKey(VmDetailConstants.CPU_NUMBER)) {
                params.put(VmDetailConstants.CPU_NUMBER, details.get(VmDetailConstants.CPU_NUMBER));
            } else if (MapUtils.isNotEmpty(serviceOfferingDetails) && serviceOfferingDetails.containsKey(ApiConstants.MIN_CPU_NUMBER)) {
                params.put(VmDetailConstants.CPU_NUMBER, serviceOfferingDetails.get(ApiConstants.MIN_CPU_NUMBER));
            }

            if (serviceOffering.getSpeed() != null) {
                params.put(VmDetailConstants.CPU_SPEED, String.valueOf(serviceOffering.getSpeed()));
            } else if (details.containsKey(VmDetailConstants.CPU_SPEED)) {
                params.put(VmDetailConstants.CPU_SPEED, details.get(VmDetailConstants.CPU_SPEED));
            }

            if (serviceOffering.getRamSize() != null) {
                params.put(VmDetailConstants.MEMORY, String.valueOf(serviceOffering.getRamSize()));
            } else if (details.containsKey(VmDetailConstants.MEMORY)) {
                params.put(VmDetailConstants.MEMORY, details.get(VmDetailConstants.MEMORY));
            } else if (MapUtils.isNotEmpty(serviceOfferingDetails) && serviceOfferingDetails.containsKey(ApiConstants.MIN_MEMORY)) {
                params.put(VmDetailConstants.MEMORY, serviceOfferingDetails.get(ApiConstants.MIN_MEMORY));
            }
        }
    }

    private String createOvfTemplateOfSourceVmwareUnmanagedInstance(String vcenter, String datacenterName, String username,
                                                                    String password, String clusterName, String sourceHostName,
                                                                    String sourceVMwareInstanceName, DataStoreTO convertLocation, int threadsCountToExportOvf) {
        HypervisorGuru vmwareGuru = hypervisorGuruManager.getGuru(Hypervisor.HypervisorType.VMware);

        Map<String, String> params = createParamsForTemplateFromVmwareVmMigration(vcenter, datacenterName,
                username, password, clusterName, sourceHostName, sourceVMwareInstanceName);

        return vmwareGuru.createVMTemplateOutOfBand(sourceHostName, sourceVMwareInstanceName, params, convertLocation, threadsCountToExportOvf);
    }

    protected UserVm importUnmanagedInstanceFromVmwareToKvm(DataCenter zone, Cluster destinationCluster, VMTemplateVO template,
                                                            String sourceVMName, String displayName, String hostName,
                                                            Account caller, Account owner, long userId,
                                                            ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap,
                                                            Map<String, Long> nicNetworkMap, Map<String, Network.IpAddresses> nicIpAddressMap,
                                                            Map<String, String> details, ImportVmCmd cmd, boolean forced) throws ResourceAllocationException {
        Long existingVcenterId = cmd.getExistingVcenterId();
        String vcenter = cmd.getVcenter();
        String datacenterName = cmd.getDatacenterName();
        String username = cmd.getUsername();
        String password = cmd.getPassword();
        String clusterName = cmd.getClusterName();
        String sourceHostName = cmd.getHostIp();
        Long convertInstanceHostId = cmd.getConvertInstanceHostId();
        Long importInstanceHostId = cmd.getImportInstanceHostId();
        Long convertStoragePoolId = cmd.getConvertStoragePoolId();
        String extraParams = cmd.getExtraParams();
        boolean forceConvertToPool = cmd.getForceConvertToPool();
        Long guestOsId = cmd.getGuestOsId();
        boolean forceMsToImportVmFiles = Boolean.TRUE.equals(cmd.getForceMsToImportVmFiles());
        ImportVmCmd.VmwareMigrationMode vmwareMigrationMode = getVmwareMigrationMode(cmd, cmd.getUseVddk());
        if (ImportVmCmd.VmwareMigrationMode.CBT == vmwareMigrationMode) {
            throw new ServerApiException(ApiErrorCode.UNSUPPORTED_ACTION_ERROR,
                    "VMware CBT warm migration is not executable yet. Use OVF or VDDK migration mode until CBT replication support is implemented.");
        }
        boolean useVddk = ImportVmCmd.VmwareMigrationMode.VDDK == vmwareMigrationMode;

        if ((existingVcenterId == null && vcenter == null) || (existingVcenterId != null && vcenter != null)) {
            throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                    "vm.import.vcenter.param.exclusive", Collections.emptyMap());
        }
        if (existingVcenterId == null && StringUtils.isAnyBlank(vcenter, datacenterName, username, password)) {
            throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                    "vm.import.vcenter.params.incomplete", Collections.emptyMap());
        }
        if (forceMsToImportVmFiles && useVddk) {
            throw Exceptions.serverApiException(ApiErrorCode.PARAM_ERROR,
                    "vm.import.force.ms.vddk.exclusive", Map.of("param1", ApiConstants.FORCE_MS_TO_IMPORT_VM_FILES, "param2", ApiConstants.USE_VDDK));
        }

        convertStoragePoolId = resolveImplicitConversionStoragePoolId(destinationCluster, convertStoragePoolId, forceConvertToPool, useVddk);
        StoragePoolVO selectedConversionStoragePool = convertStoragePoolId == null ? null : primaryDataStoreDao.findById(convertStoragePoolId);
        boolean directRbdVddkImport = useVddk && forceConvertToPool && selectedConversionStoragePool != null &&
                selectedConversionStoragePool.getPoolType() == Storage.StoragePoolType.RBD;
        StoragePoolVO directLinstorVddkImportPool = (useVddk && forceConvertToPool && selectedConversionStoragePool != null &&
                selectedConversionStoragePool.getPoolType() == Storage.StoragePoolType.Linstor) ? selectedConversionStoragePool : null;
        boolean directLinstorVddkImport = directLinstorVddkImportPool != null;

        checkConversionStoragePool(convertStoragePoolId, forceConvertToPool, useVddk);
        validateSelectedConversionStoragePoolForVddk(useVddk, forceConvertToPool, convertStoragePoolId, serviceOffering, dataDiskOfferingMap);

        checkExtraParamsAllowed(extraParams);

        if (existingVcenterId != null) {
            VmwareDatacenterVO existingDC = vmwareDatacenterDao.findById(existingVcenterId);
            if (existingDC == null) {
                throw Exceptions.cloudRuntimeException("vm.import.vmware.dc.not.found", Map.of("id", existingVcenterId));
            }
            vcenter = existingDC.getVcenterHost();
            datacenterName = existingDC.getVmwareDatacenterName();
            username = existingDC.getUser();
            password = existingDC.getPassword();
        }

        boolean isClonedInstance = false;
        UnmanagedInstanceTO sourceVMwareInstance = null;
        DataStoreTO temporaryConvertLocation = null;
        String ovfTemplateOnConvertLocation = null;
        ImportVmTask importVMTask = null;
        List<Reserver> reservations = new ArrayList<>();
        try {
            HostVO convertHost = selectKVMHostForConversionInCluster(destinationCluster, convertInstanceHostId, useVddk, directRbdVddkImport, directLinstorVddkImportPool);
            HostVO importHost = (useVddk && importInstanceHostId == null)
                    ? convertHost
                    : selectKVMHostForImportingInCluster(destinationCluster, importInstanceHostId);

            boolean isOvfExportSupported = false;
            CheckConvertInstanceAnswer conversionSupportAnswer = checkConversionSupportOnHost(convertHost, sourceVMName, false, useVddk, details, directRbdVddkImport, directLinstorVddkImport);
            if (!useVddk) {
                isOvfExportSupported = conversionSupportAnswer.isOvfExportSupported();
            }
            logger.debug("The host {}  is selected to execute the conversion of the " +
                    "instance {} from VMware to KVM ", convertHost, sourceVMName);

            long importStartTime = System.currentTimeMillis();
            importVMTask = importVmTasksManager.createImportVMTaskRecord(zone, owner, userId, displayName, vcenter, datacenterName, sourceVMName,
                    convertHost, importHost);

            temporaryConvertLocation = selectInstanceConversionTemporaryLocation(
                    destinationCluster, convertHost, importHost, convertStoragePoolId, forceConvertToPool);
            List<StoragePoolVO> convertStoragePools = findInstanceConversionDestinationStoragePoolsInCluster(destinationCluster, serviceOffering, dataDiskOfferingMap, temporaryConvertLocation, forceConvertToPool);

            importVmTasksManager.updateImportVMTaskStep(importVMTask, zone, owner, convertHost, importHost, null, CloningInstance);

            // sourceVMwareInstance could be a cloned instance from sourceVMName, of the sourceVMName itself if its powered off.
            // isClonedInstance indicates if the VM is a clone of sourceVMName

            Pair<UnmanagedInstanceTO, Boolean> sourceInstanceDetails = getSourceVmwareUnmanagedInstance(vcenter, datacenterName, username, password, clusterName, sourceHostName, sourceVMName, serviceOffering, details);
            sourceVMwareInstance = sourceInstanceDetails.first();
            isClonedInstance = sourceInstanceDetails.second();
            validateDirectVddkImportSourceVm(directRbdVddkImport || directLinstorVddkImport, sourceVMName, sourceVMwareInstance, isClonedInstance);
            checkDataDiskOfferingsBeforeConvertingVmwareInstance(sourceVMName, sourceVMwareInstance, dataDiskOfferingMap);

            // Ensure that the configured resource limits will not be exceeded before beginning the conversion process
            checkVmResourceLimitsForUnmanagedInstanceImport(owner, sourceVMwareInstance, serviceOffering, template, reservations);

            boolean isWindowsVm = isWindowsGuest(sourceVMwareInstance);
            if (isWindowsVm) {
                checkConversionSupportOnHost(convertHost, sourceVMName, true, useVddk, details, directRbdVddkImport, directLinstorVddkImport);
            }

            nicIpAddressMap = autoFillStaticNicIpAddresses(nicNetworkMap, nicIpAddressMap, buildSourceNicCidrMap(sourceVMwareInstance));
            checkNetworkingBeforeConvertingVmwareInstance(zone, owner, displayName, hostName, sourceVMwareInstance, nicNetworkMap, nicIpAddressMap, forced);
            UnmanagedInstanceTO convertedInstance;
            if (!useVddk && (forceMsToImportVmFiles || !isOvfExportSupported)) {
                // Uses MS for OVF export to temporary conversion location
                int noOfThreads = UnmanagedVMsManager.ThreadsOnMSToImportVMwareVMFiles.value();
                importVmTasksManager.updateImportVMTaskStep(importVMTask, zone, owner, convertHost, importHost, null, ConvertingInstance);
                ovfTemplateOnConvertLocation = createOvfTemplateOfSourceVmwareUnmanagedInstance(
                        vcenter, datacenterName, username, password, clusterName, sourceHostName,
                        sourceVMwareInstance.getName(), temporaryConvertLocation, noOfThreads);
                convertedInstance = convertVmwareInstanceToKVMWithOVFOnConvertLocation(sourceVMName,
                        sourceVMwareInstance, convertHost, importHost, convertStoragePools,
                        serviceOffering, dataDiskOfferingMap, temporaryConvertLocation,
                        ovfTemplateOnConvertLocation, forceConvertToPool, extraParams);
            } else {
                // Uses KVM Host for direct conversion using VDDK, or for OVF export to temporary conversion location through ovftool
                importVmTasksManager.updateImportVMTaskStep(importVMTask, zone, owner, convertHost, importHost, null, ConvertingInstance);
                convertedInstance = convertVmwareInstanceToKVMUsingVDDKOrAfterExportingOVFToConvertLocation(
                        sourceVMName, sourceVMwareInstance, convertHost, importHost,
                        convertStoragePools, serviceOffering, dataDiskOfferingMap,
                        temporaryConvertLocation, vcenter, username, password, datacenterName, forceConvertToPool, extraParams, useVddk, details);
            }

            sanitizeConvertedInstance(convertedInstance, sourceVMwareInstance);
            importVmTasksManager.updateImportVMTaskStep(importVMTask, zone, owner, convertHost, importHost, null, Importing);
            if (guestOsId == null) {
                guestOsId = resolveGuestOsIdForVmwareImport(sourceVMwareInstance.getOperatingSystem(), sourceVMwareInstance.getOperatingSystemId());
            }
            UserVm userVm = importVirtualMachineInternal(convertedInstance, null, zone, destinationCluster, null,
                    template, displayName, hostName, caller, owner, userId,
                    serviceOffering, dataDiskOfferingMap,
                    nicNetworkMap, nicIpAddressMap, guestOsId,
                    applyVmwareSourceHardwareDetails(details, sourceVMwareInstance), false, forced, false);
            long timeElapsedInSecs = (System.currentTimeMillis() - importStartTime) / 1000;
            logger.debug(String.format("VMware VM %s imported successfully to CloudStack instance %s (%s), Time taken: %d secs, OVF files imported from %s, Source VMware VM details - OS: %s, PowerState: %s, Disks: %s, NICs: %s",
                    sourceVMName, displayName, displayName, timeElapsedInSecs, (ovfTemplateOnConvertLocation != null)? "MS" : "KVM Host", sourceVMwareInstance.getOperatingSystem(), sourceVMwareInstance.getPowerState(), sourceVMwareInstance.getDisks(), sourceVMwareInstance.getNics()));
            importVmTasksManager.updateImportVMTaskStep(importVMTask, zone, owner, convertHost, importHost, userVm.getId(), Completed);
            return userVm;
        } catch (CloudRuntimeException e) {
            logger.error(String.format("Error importing VM: %s", e.getMessage()), e);
            if (importVMTask != null) {
                importVmTasksManager.updateImportVMTaskErrorState(importVMTask, ImportVmTask.TaskState.Failed, e.getMessage());
            }
            ActionEventUtils.onCompletedActionEvent(userId, owner.getId(), EventVO.LEVEL_ERROR, EventTypes.EVENT_VM_IMPORT,
                    cmd.getEventDescription(), null, null, 0);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.error", Map.of("error", e.getMessage()));
        } finally {
            if (isClonedInstance && sourceVMwareInstance != null) {
                removeClonedInstance(vcenter, datacenterName, username, password, sourceHostName, sourceVMwareInstance.getName(), sourceVMName);
            }
            if (temporaryConvertLocation != null  && StringUtils.isNotBlank(ovfTemplateOnConvertLocation)) {
                removeTemplate(temporaryConvertLocation, ovfTemplateOnConvertLocation);
            }
            ReservationHelper.closeAll(reservations);
        }
    }

    @Override
    public UserVm importConvertedVmwareCbtInstanceToKvm(String vcenter, String datacenterName, String username, String password,
                                                        String clusterName, String sourceHostName, String sourceVMName,
                                                        UnmanagedInstanceTO convertedInstance, DataCenter zone,
                                                        Cluster destinationCluster, String displayName, String hostName,
                                                        Account caller, Account owner, long userId, Long templateId,
                                                        Long serviceOfferingId, Map<String, Long> dataDiskOfferingMap,
                                                        Map<String, Long> nicNetworkMap,
                                                        Map<String, Network.IpAddresses> nicIpAddressMap,
                                                        Long guestOsId, Map<String, String> details, boolean forced,
                                                        Long storagePoolId) {
        VMTemplateVO template = getTemplateForImportInstance(templateId, Hypervisor.HypervisorType.KVM);
        ServiceOfferingVO serviceOffering = getServiceOfferingForImportInstance(serviceOfferingId, owner, zone);
        String resolvedDisplayName = getDisplayNameForImportInstance(displayName, sourceVMName);
        String resolvedHostName = getHostNameForImportInstance(hostName, Hypervisor.HypervisorType.KVM,
                sourceVMName, resolvedDisplayName);
        checkVmwareInstanceNameForImportInstance(Hypervisor.HypervisorType.KVM, sourceVMName, resolvedHostName, zone);

        boolean isClonedInstance = false;
        UnmanagedInstanceTO sourceVMwareInstance = null;
        List<Reserver> reservations = new ArrayList<>();
        try {
            Pair<UnmanagedInstanceTO, Boolean> sourceInstanceDetails = getSourceVmwareUnmanagedInstance(vcenter, datacenterName,
                    username, password, clusterName, sourceHostName, sourceVMName, serviceOffering, details);
            sourceVMwareInstance = sourceInstanceDetails.first();
            isClonedInstance = sourceInstanceDetails.second();

            checkVmResourceLimitsForUnmanagedInstanceImport(owner, sourceVMwareInstance, serviceOffering, template, reservations);
            Map<String, Network.IpAddresses> effectiveNicIpAddressMap = autoFillStaticNicIpAddresses(nicNetworkMap,
                    nicIpAddressMap, buildSourceNicCidrMap(sourceVMwareInstance));
            checkNetworkingBeforeConvertingVmwareInstance(zone, owner, resolvedDisplayName, resolvedHostName,
                    sourceVMwareInstance, nicNetworkMap, effectiveNicIpAddressMap, forced);

            sanitizeConvertedInstance(convertedInstance, sourceVMwareInstance);
            if (guestOsId == null) {
                guestOsId = resolveGuestOsIdForVmwareImport(sourceVMwareInstance.getOperatingSystem(), sourceVMwareInstance.getOperatingSystemId());
            }
            return importVirtualMachineInternal(convertedInstance, null, zone, destinationCluster, null, template,
                    resolvedDisplayName, resolvedHostName, caller, owner, userId, serviceOffering, dataDiskOfferingMap,
                    nicNetworkMap, effectiveNicIpAddressMap, guestOsId,
                    applyVmwareSourceHardwareDetails(details, sourceVMwareInstance), false, forced, false, storagePoolId);
        } catch (CloudRuntimeException e) {
            throw new ServerApiException(ApiErrorCode.INTERNAL_ERROR, e.getMessage());
        } catch (ResourceAllocationException e) {
            throw new ServerApiException(ApiErrorCode.INTERNAL_ERROR, StringUtils.defaultString(e.getMessage()));
        } finally {
            if (isClonedInstance && sourceVMwareInstance != null) {
                removeClonedInstance(vcenter, datacenterName, username, password, sourceHostName,
                        sourceVMwareInstance.getName(), sourceVMName);
            }
            ReservationHelper.closeAll(reservations);
        }
    }

    protected ImportVmCmd.VmwareMigrationMode getVmwareMigrationMode(ImportVmCmd cmd, boolean useVddkFallback) {
        try {
            return ImportVmCmd.VmwareMigrationMode.fromValue(cmd.getVmwareMigrationMode(), useVddkFallback);
        } catch (IllegalArgumentException e) {
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, e.getMessage());
        }
    }

    /**
     * Check whether the conversion storage pool exists and is suitable for the conversion or not.
     * Secondary storage is only allowed when forceConvertToPool is false.
     * @param convertStoragePoolId the ID of the storage pool (primary or secondary)
     * @param forceConvertToPool when true, only primary storage pool must be allowed
     * @throws CloudRuntimeException in case these requirements are not met
     */
    protected void checkConversionStoragePool(Long convertStoragePoolId, boolean forceConvertToPool) {
        checkConversionStoragePool(convertStoragePoolId, forceConvertToPool, false);
    }

    protected void checkConversionStoragePool(Long convertStoragePoolId, boolean forceConvertToPool, boolean useVddk) {
        if (forceConvertToPool && convertStoragePoolId == null) {
            logFailureAndThrowException("vm.import.convert.force.pool.required", Collections.emptyMap());
        }
        if (convertStoragePoolId != null) {
            StoragePoolVO selectedStoragePool = primaryDataStoreDao.findById(convertStoragePoolId);
            if (selectedStoragePool == null) {
                logFailureAndThrowException("vm.import.convert.storage.pool.not.found", Map.of("id", convertStoragePoolId));
            }
            List<Storage.StoragePoolType> allowedTypes = useVddk ? vddkDirectConvertToPoolAllowedTypes : forceConvertToPoolAllowedTypes;
            if (forceConvertToPool && !allowedTypes.contains(selectedStoragePool.getPoolType())) {
                logFailureAndThrowException("vm.import.convert.storage.pool.type.not.supported",
                        Map.of("pool", selectedStoragePool, "poolType", selectedStoragePool.getPoolType()));
            }
            if (forceConvertToPool && !useVddk &&
                    (selectedStoragePool.getPoolType() == Storage.StoragePoolType.RBD || selectedStoragePool.getPoolType() == Storage.StoragePoolType.Linstor)) {
                logFailureAndThrowException("vm.import.convert.storage.pool.vddk.required",
                        Map.of("pool", selectedStoragePool, "poolType", selectedStoragePool.getPoolType(), "useVddkKey", ApiConstants.USE_VDDK));
            }
        }
    }

    protected Long resolveImplicitConversionStoragePoolId(Cluster destinationCluster, Long convertStoragePoolId,
                                                          boolean forceConvertToPool, boolean useVddk) {
        if (!forceConvertToPool || convertStoragePoolId != null) {
            return convertStoragePoolId;
        }

        List<StoragePoolVO> candidatePools = getImplicitForceConvertToPoolStoragePools(destinationCluster, useVddk);
        if (candidatePools.isEmpty()) {
            logFailureAndThrowException("vm.import.convert.force.pool.none.suitable",
                    Map.of("cluster", destinationCluster));
        }
        if (candidatePools.size() > 1) {
            logFailureAndThrowException("vm.import.convert.force.pool.multiple.suitable",
                    Map.of("cluster", destinationCluster));
        }

        StoragePoolVO implicitPool = candidatePools.get(0);
        logger.debug("The parameter forceconverttopool is set to true and no conversion storage pool was provided; using the only suitable primary storage pool [{}].",
                implicitPool.getName());
        return implicitPool.getId();
    }

    private List<StoragePoolVO> getImplicitForceConvertToPoolStoragePools(Cluster destinationCluster, boolean useVddk) {
        Set<StoragePoolVO> pools = new HashSet<>();
        List<Storage.StoragePoolType> allowedTypes = useVddk ? vddkDirectConvertToPoolAllowedTypes : forceConvertToPoolAllowedTypes;
        for (Storage.StoragePoolType poolType : allowedTypes) {
            List<StoragePoolVO> clusterPools = primaryDataStoreDao.findClusterWideStoragePoolsByHypervisorAndPoolType(destinationCluster.getId(),
                    Hypervisor.HypervisorType.KVM, poolType);
            if (clusterPools != null) {
                pools.addAll(clusterPools);
            }
            List<StoragePoolVO> zonePools = primaryDataStoreDao.findZoneWideStoragePoolsByHypervisorAndPoolType(destinationCluster.getDataCenterId(),
                    Hypervisor.HypervisorType.KVM, poolType);
            if (zonePools != null) {
                pools.addAll(zonePools);
            }
        }
        return new ArrayList<>(pools);
    }

    protected void validateSelectedConversionStoragePoolForVddk(boolean useVddk, Long convertStoragePoolId,
                                                                ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap) {
        validateSelectedConversionStoragePoolForVddk(useVddk, true, convertStoragePoolId, serviceOffering, dataDiskOfferingMap);
    }

    protected void validateSelectedConversionStoragePoolForVddk(boolean useVddk, boolean forceConvertToPool, Long convertStoragePoolId,
                                                                ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap) {
        if (!useVddk || !forceConvertToPool || convertStoragePoolId == null) {
            return;
        }

        StoragePoolVO selectedStoragePool = primaryDataStoreDao.findById(convertStoragePoolId);
        if (selectedStoragePool == null) {
            return;
        }

        if (serviceOffering.getDiskOfferingId() != null) {
            DiskOfferingVO rootDiskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
            if (rootDiskOffering == null) {
                throw Exceptions.invalidParameterValueException("vm.import.vddk.root.disk.offering.not.found", Map.of("id", serviceOffering.getDiskOfferingId(), "serviceOffering", serviceOffering));
            }
            if (!volumeApiService.doesStoragePoolSupportDiskOffering(selectedStoragePool, rootDiskOffering)) {
                throw Exceptions.invalidParameterValueException("vm.import.vddk.root.disk.offering.incompatible",
                        Map.of("diskOffering", rootDiskOffering, "storagePool", selectedStoragePool));
            }
        }

        if (MapUtils.isNotEmpty(dataDiskOfferingMap)) {
            for (Map.Entry<String, Long> dataDiskOffering : dataDiskOfferingMap.entrySet()) {
                Long diskOfferingId = dataDiskOffering.getValue();
                DiskOfferingVO diskOffering = diskOfferingDao.findById(diskOfferingId);
                if (diskOffering == null) {
                    throw Exceptions.invalidParameterValueException("vm.import.vddk.data.disk.offering.not.found", Map.of("id", diskOfferingId, "disk", dataDiskOffering.getKey()));
                }
                if (!volumeApiService.doesStoragePoolSupportDiskOffering(selectedStoragePool, diskOffering)) {
                    throw Exceptions.invalidParameterValueException("vm.import.vddk.data.disk.offering.incompatible",
                            Map.of("diskOffering", diskOffering, "storagePool", selectedStoragePool));
                }
            }
        }
    }

    private void checkNetworkingBeforeConvertingVmwareInstance(DataCenter zone, Account owner, String displayName,
                                                               String hostName, UnmanagedInstanceTO sourceVMwareInstance,
                                                               Map<String, Long> nicNetworkMap,
                                                               Map<String, Network.IpAddresses> nicIpAddressMap,
                                                               boolean forced) {
        List<UnmanagedInstanceTO.Nic> nics = sourceVMwareInstance.getNics();
        List<Long> networkIds = new ArrayList<>(nicNetworkMap.values());
        if (nics.size() != networkIds.size()) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.nic.count.mismatch",
                    Map.of("instance", sourceVMwareInstance, "nicCount", nics.size(), "networkCount", networkIds.size()));
        }

        for (UnmanagedInstanceTO.Nic nic : nics) {
            Long networkId = nicNetworkMap.get(nic.getNicId());
            NetworkVO network = networkDao.findById(networkId);
            if (network == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.network.not.found", Map.of("id", networkId));
            }
            Network.IpAddresses ipAddresses = null;
            if (MapUtils.isNotEmpty(nicIpAddressMap) && nicIpAddressMap.containsKey(nic.getNicId())) {
                ipAddresses = nicIpAddressMap.get(nic.getNicId());
            }
            boolean autoImport = ipAddresses != null && ipAddresses.getIp4Address() != null && ipAddresses.getIp4Address().equalsIgnoreCase("auto");
            checkUnmanagedNicAndNetworkMacAddressForImport(network, nic, ipAddresses, forced);
            checkUnmanagedNicAndNetworkForImport(displayName, nic, network, zone, owner, autoImport, Hypervisor.HypervisorType.KVM);
            checkUnmanagedNicAndNetworkHostnameForImport(displayName, nic, network, hostName);
            checkUnmanagedNicIpAndNetworkForImport(displayName, nic, network, ipAddresses);
        }
    }

    private void checkUnmanagedNicAndNetworkMacAddressForImport(NetworkVO network, UnmanagedInstanceTO.Nic nic, Network.IpAddresses ipAddresses, boolean forced) {
        String macAddress = getEffectiveMacAddress(nic, ipAddresses);
        NicVO existingNic = nicDao.findByNetworkIdAndMacAddress(network.getId(), macAddress);
        if (existingNic != null && !forced) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.nic.mac.exists",
                    Map.of("nic", nic, "macAddress", macAddress, "network", network));
        }
    }

    protected boolean isWindowsGuest(UnmanagedInstanceTO sourceVMwareInstance) {
        return sourceVMwareInstance != null
                && StringUtils.isNotBlank(sourceVMwareInstance.getOperatingSystem())
                && sourceVMwareInstance.getOperatingSystem().toLowerCase().contains("windows");
    }

    private static final Pattern OS_RELEASE_YEAR_PATTERN = Pattern.compile("(19|20)\\d{2}");

    @Override
    public Long resolveGuestOsIdForVmwareImport(String osName, String osId) {
        if (StringUtils.isNotBlank(osName)) {
            // VMware reports e.g. "Microsoft Windows Server 2022 (64-bit)" while the CloudStack
            // guest OS catalog names it "Windows Server 2022 (64-bit)" - try both forms.
            for (String candidate : new String[] {osName, osName.replaceFirst("(?i)^Microsoft\\s+", "")}) {
                GuestOSVO guestOS = guestOSDao.findOneByDisplayName(candidate);
                if (guestOS != null) {
                    return guestOS.getId();
                }
            }
        }
        if (StringUtils.isNotBlank(osId)) {
            GuestOSHypervisorVO mapping = guestOSHypervisorDao.findByOsNameAndHypervisorOrderByCreatedDesc(osId,
                    Hypervisor.HypervisorType.VMware.toString(), null);
            if (mapping != null) {
                return mapping.getGuestOsId();
            }
        }
        return resolveWindowsGuestOsIdByYear(osName, osId);
    }

    /**
     * Last-resort match for Windows guests whose exact release is newer than the guest OS catalog
     * (e.g. "Microsoft Windows Server 2025 ..." on a catalog that ends at 2022): pick the newest
     * catalog entry of the same family not newer than the source. The returned display name must
     * start with "Windows" - the KVM agent keys Windows guest behaviour (localtime clock, hyperv
     * enlightenments) off that prefix, and a generic non-Windows type would break the guest clock.
     */
    private Long resolveWindowsGuestOsIdByYear(String osName, String osId) {
        String reference = StringUtils.isNotBlank(osName) ? osName : StringUtils.defaultString(osId);
        if (!reference.toLowerCase().contains("win")) {
            return null;
        }
        boolean server = reference.toLowerCase().contains("server") || reference.toLowerCase().contains("srv");
        Matcher yearMatcher = OS_RELEASE_YEAR_PATTERN.matcher(reference);
        int sourceYear = yearMatcher.find() ? Integer.parseInt(yearMatcher.group()) : Integer.MAX_VALUE;
        List<GuestOSVO> candidates = guestOSDao.listLikeDisplayName(server ? "Windows Server" : "Windows");
        GuestOSVO best = null;
        int bestYear = -1;
        for (GuestOSVO candidate : candidates) {
            String name = candidate.getDisplayName();
            if (name == null || !name.startsWith("Windows") || !name.contains("64-bit")) {
                continue;
            }
            Matcher candidateYear = OS_RELEASE_YEAR_PATTERN.matcher(name);
            if (!candidateYear.find()) {
                continue;
            }
            int year = Integer.parseInt(candidateYear.group());
            if (year <= sourceYear && year > bestYear) {
                bestYear = year;
                best = candidate;
            }
        }
        if (best != null) {
            logger.info("Mapped VMware guest OS [{} / {}] to nearest catalog entry [{}] for import", osName, osId, best.getDisplayName());
            return best.getId();
        }
        return null;
    }

    /**
     * Copies the source VM's firmware and (for Windows) console-hardware requirements into the
     * imported VM's details, so the guest boots the way it booted on VMware. Without this every
     * import lands on the KVM defaults - BIOS firmware and libvirt's legacy cirrus video - which
     * leaves a UEFI source unbootable and a Windows Server Core console blank. Caller-provided
     * details always win; only absent keys are filled in.
     */
    @Override
    public Map<String, String> applyVmwareImportHardwareDetails(Map<String, String> details, String bootType, String bootMode, String osName) {
        Map<String, String> merged = details == null ? new HashMap<>() : new HashMap<>(details);
        if ("UEFI".equalsIgnoreCase(bootType)) {
            merged.putIfAbsent("UEFI", "SECURE".equalsIgnoreCase(bootMode) ? "SECURE" : "LEGACY");
            merged.putIfAbsent(VmDetailConstants.KVM_GUEST_OS_MACHINE_TYPE, "q35");
        }
        if (StringUtils.isNotBlank(osName) && osName.toLowerCase().contains("windows")) {
            merged.putIfAbsent(VmDetailConstants.VIDEO_HARDWARE, "vga");
            merged.putIfAbsent(VmDetailConstants.VIDEO_RAM, "32768");
        }
        return merged;
    }

    protected Map<String, String> applyVmwareSourceHardwareDetails(Map<String, String> details, UnmanagedInstanceTO sourceVMwareInstance) {
        if (sourceVMwareInstance == null) {
            return details == null ? new HashMap<>() : new HashMap<>(details);
        }
        return applyVmwareImportHardwareDetails(details, sourceVMwareInstance.getBootType(),
                sourceVMwareInstance.getBootMode(), sourceVMwareInstance.getOperatingSystem());
    }

    protected Map<String, List<String>> buildSourceNicCidrMap(UnmanagedInstanceTO sourceVMwareInstance) {
        Map<String, List<String>> nicIdToCidrs = new HashMap<>();
        if (sourceVMwareInstance == null || CollectionUtils.isEmpty(sourceVMwareInstance.getNics())) {
            return nicIdToCidrs;
        }
        for (UnmanagedInstanceTO.Nic nic : sourceVMwareInstance.getNics()) {
            if (StringUtils.isBlank(nic.getNicId())) {
                continue;
            }
            if (CollectionUtils.isNotEmpty(nic.getIpv4Cidrs())) {
                nicIdToCidrs.put(nic.getNicId(), nic.getIpv4Cidrs());
            } else if (CollectionUtils.isNotEmpty(nic.getIpAddress())) {
                // Older or limited VMware Tools report only the bare address list without
                // ipConfig; there is no prefix, but IP preservation only needs the address
                // itself (the fit test runs against the target network's CIDR).
                nicIdToCidrs.put(nic.getNicId(), nic.getIpAddress());
            }
        }
        return nicIdToCidrs;
    }

    @Override
    public Map<String, Network.IpAddresses> autoFillStaticNicIpAddresses(Map<String, Long> nicNetworkMap,
            Map<String, Network.IpAddresses> nicIpAddressMap, Map<String, List<String>> nicIdToIpv4Cidrs) {
        Map<String, Network.IpAddresses> effective = nicIpAddressMap == null ? new HashMap<>() : new HashMap<>(nicIpAddressMap);
        if (MapUtils.isEmpty(nicNetworkMap)) {
            return effective;
        }
        for (Map.Entry<String, Long> mapping : nicNetworkMap.entrySet()) {
            String nicId = mapping.getKey();
            // An entry may carry only a MAC address (nicmacaddresslist); its IP must still be auto-filled
            Network.IpAddresses callerAddresses = effective.get(nicId);
            if (callerAddresses != null && StringUtils.isNotEmpty(callerAddresses.getIp4Address())) {
                continue;
            }
            String callerMac = callerAddresses == null ? null : callerAddresses.getMacAddress();
            NetworkVO network = networkDao.findById(mapping.getValue());
            if (network == null || network.getGuestType() == Network.GuestType.L2 || StringUtils.isBlank(network.getCidr())) {
                continue;
            }
            String preservedIp = null;
            List<String> sourceCidrs = nicIdToIpv4Cidrs == null ? null : nicIdToIpv4Cidrs.get(nicId);
            if (CollectionUtils.isNotEmpty(sourceCidrs)) {
                for (String sourceCidr : sourceCidrs) {
                    String sourceIp = sourceCidr.contains("/") ? sourceCidr.substring(0, sourceCidr.indexOf('/')) : sourceCidr;
                    if (!NetUtils.isValidIp4(sourceIp) || !NetUtils.isIpWithInCidrRange(sourceIp, network.getCidr())) {
                        continue;
                    }
                    if (sourceIp.equals(network.getGateway())) {
                        logger.warn("Not preserving source IP {} for NIC {}: it is the gateway of network {}", sourceIp, nicId, network.getUuid());
                        continue;
                    }
                    if (nicDao.findByIp4AddressAndNetworkId(sourceIp, network.getId()) != null) {
                        logger.warn("Not preserving source IP {} for NIC {}: it is already in use in network {}; the NIC falls back to automatic allocation",
                                sourceIp, nicId, network.getUuid());
                        continue;
                    }
                    preservedIp = sourceIp;
                    break;
                }
            }
            if (preservedIp != null) {
                logger.info("Preserving static source IP {} for NIC {} in network {}", preservedIp, nicId, network.getUuid());
                effective.put(nicId, new Network.IpAddresses(preservedIp, null, callerMac));
            } else {
                // Isolated/shared networks reject import NICs without an IP; "auto" makes the
                // network orchestrator pick a free address instead (see allocateNic import path).
                logger.info("No preservable source IP for NIC {}; falling back to automatic allocation in network {}", nicId, network.getUuid());
                effective.put(nicId, new Network.IpAddresses("auto", null, callerMac));
            }
        }
        return effective;
    }

    // Matches the creation position embedded in a direct-to-pool converted disk image name:
    // RBD "<uuid>-disk-NNN" (see buildRbdImageName) and Linstor "<uuid>-dNN" (see buildLinstorDiskName).
    private static final Pattern CONVERTED_POOL_DISK_POSITION_PATTERN = Pattern.compile("-(?:disk-|d)(\\d+)");

    /**
     * Extracts the creation position encoded in a direct-to-pool converted disk's image path, or
     * {@code null} when the path carries no such position (e.g. OVF-converted qcow2 images). When a
     * path contains multiple candidate matches, the last one wins so that digits inside the conversion
     * UUID are not mistaken for the position.
     */
    protected Integer extractConvertedPoolDiskPosition(String imagePath) {
        if (StringUtils.isBlank(imagePath)) {
            return null;
        }
        Matcher matcher = CONVERTED_POOL_DISK_POSITION_PATTERN.matcher(imagePath);
        Integer position = null;
        while (matcher.find()) {
            position = Integer.parseInt(matcher.group(1));
        }
        return position;
    }

    /**
     * Resolves, for each converted disk, the index of the source VMware disk whose ID it should adopt.
     * Direct-to-pool (RBD/Linstor) converted disks are matched to source disks by the creation position
     * embedded in their image name; this is used only when every converted disk yields a distinct, valid
     * position for the given source disk count. Otherwise (OVF path) it falls back to list-index pairing.
     */
    protected int[] resolveConvertedToSourceDiskIndexes(List<UnmanagedInstanceTO.Disk> convertedDisks, int sourceDiskCount) {
        int[] indexes = new int[convertedDisks.size()];
        Integer[] positions = new Integer[convertedDisks.size()];
        boolean usePositions = convertedDisks.size() == sourceDiskCount;
        Set<Integer> seenPositions = new HashSet<>();
        for (int i = 0; i < convertedDisks.size(); i++) {
            Integer position = extractConvertedPoolDiskPosition(convertedDisks.get(i).getImagePath());
            positions[i] = position;
            if (position == null || position < 0 || position >= sourceDiskCount || !seenPositions.add(position)) {
                usePositions = false;
            }
        }
        for (int i = 0; i < convertedDisks.size(); i++) {
            indexes[i] = usePositions ? positions[i] : i;
        }
        return indexes;
    }

    private void sanitizeConvertedInstance(UnmanagedInstanceTO convertedInstance, UnmanagedInstanceTO sourceVMwareInstance) {
        convertedInstance.setCpuCores(sourceVMwareInstance.getCpuCores());
        convertedInstance.setCpuSpeed(sourceVMwareInstance.getCpuSpeed());
        convertedInstance.setCpuCoresPerSocket(sourceVMwareInstance.getCpuCoresPerSocket());
        convertedInstance.setMemory(sourceVMwareInstance.getMemory());
        convertedInstance.setPowerState(UnmanagedInstanceTO.PowerState.PowerOff);
        List<UnmanagedInstanceTO.Disk> convertedInstanceDisks = convertedInstance.getDisks();
        List<UnmanagedInstanceTO.Disk> sourceVMwareInstanceDisks = sourceVMwareInstance.getDisks();
        // The source disk IDs (which drive the root-vs-data classification during import) must be
        // copied onto the matching converted disk. Direct-to-pool conversions (RBD/Linstor) discover
        // the converted disks from the finalized libvirt domain, whose device order (vda, vdb, ...) need
        // not match the source disk order, so pairing purely by list index would swap root and data on
        // multi-disk imports. Their image names embed the creation position (<uuid>-disk-NNN for RBD,
        // <uuid>-dNN for Linstor), which follows the source order, so pair by that position when present
        // and fall back to index pairing for OVF conversions (whose image names carry no such position).
        int[] sourceIndexForConvertedDisk = resolveConvertedToSourceDiskIndexes(convertedInstanceDisks, sourceVMwareInstanceDisks.size());
        for (int i = 0; i < convertedInstanceDisks.size(); i++) {
            UnmanagedInstanceTO.Disk disk = convertedInstanceDisks.get(i);
            disk.setDiskId(sourceVMwareInstanceDisks.get(sourceIndexForConvertedDisk[i]).getDiskId());
        }
        List<UnmanagedInstanceTO.Nic> convertedInstanceNics = convertedInstance.getNics();
        List<UnmanagedInstanceTO.Nic> sourceVMwareInstanceNics = sourceVMwareInstance.getNics();
        if (CollectionUtils.isEmpty(convertedInstanceNics) && CollectionUtils.isNotEmpty(sourceVMwareInstanceNics)) {
            for (UnmanagedInstanceTO.Nic nic : sourceVMwareInstanceNics) {
                // In case the NICs information is not parsed from the converted XML domain, use the cloned instance NICs with virtio adapter
                nic.setAdapterType("virtio");
            }
            convertedInstance.setNics(sourceVMwareInstanceNics);
            for (int i = 0; i < convertedInstanceNics.size(); i++) {
                UnmanagedInstanceTO.Nic nic = convertedInstanceNics.get(i);
                nic.setNicId(sourceVMwareInstanceNics.get(i).getNicId());
            }
        } else if (CollectionUtils.isNotEmpty(convertedInstanceNics) && CollectionUtils.isNotEmpty(sourceVMwareInstanceNics)
                && convertedInstanceNics.size() == sourceVMwareInstanceNics.size()) {
            for (int i = 0; i < convertedInstanceNics.size(); i++) {
                UnmanagedInstanceTO.Nic nic = convertedInstanceNics.get(i);
                nic.setNicId(sourceVMwareInstanceNics.get(i).getNicId());
                if (nic.getMacAddress() == null) {
                    nic.setMacAddress(sourceVMwareInstanceNics.get(i).getMacAddress());
                }
            }
        }
    }

    private void removeClonedInstance(String vcenter, String datacenterName, String username, String password,
                                      String sourceHostName, String clonedInstanceName, String sourceVM) {
        HypervisorGuru vmwareGuru = hypervisorGuruManager.getGuru(Hypervisor.HypervisorType.VMware);
        Map<String, String> params = createParamsForRemoveClonedInstance(vcenter, datacenterName, username, password, sourceVM);
        boolean result = vmwareGuru.removeClonedHypervisorVMOutOfBand(sourceHostName, clonedInstanceName, params);
        if (!result) {
            String msg = String.format("Could not properly remove the cloned instance %s from VMware datacenter %s:%s",
                    clonedInstanceName, vcenter, datacenterName);
            logger.warn(msg);
            return;
        }
        logger.debug(String.format("Removed the cloned instance %s from VMWare datacenter %s/%s",
                clonedInstanceName, vcenter, datacenterName));
    }

    private void removeTemplate(DataStoreTO convertLocation, String ovfTemplateOnConvertLocation) {
        HypervisorGuru vmwareGuru = hypervisorGuruManager.getGuru(Hypervisor.HypervisorType.VMware);
        boolean result = vmwareGuru.removeVMTemplateOutOfBand(convertLocation, ovfTemplateOnConvertLocation);
        if (!result) {
            String msg = String.format("Could not remove the template file %s on datastore %s",
                    ovfTemplateOnConvertLocation, convertLocation.getUrl());
            logger.warn(msg);
            return;
        }
        logger.debug(String.format("Removed the template file %s on datastore %s",
                ovfTemplateOnConvertLocation, convertLocation.getUrl()));
    }

    private Map<String, String> createParamsForRemoveClonedInstance(String vcenter, String datacenterName, String username,
                                                                    String password, String sourceVM) {
        Map<String, String> params = new HashMap<>();
        params.put(VmDetailConstants.VMWARE_VCENTER_HOST, vcenter);
        params.put(VmDetailConstants.VMWARE_DATACENTER_NAME, datacenterName);
        params.put(VmDetailConstants.VMWARE_VCENTER_USERNAME, username);
        params.put(VmDetailConstants.VMWARE_VCENTER_PASSWORD, password);
        return params;
    }

    HostVO selectKVMHostForImportingInCluster(Cluster destinationCluster, Long importInstanceHostId) {
        if (importInstanceHostId != null) {
            HostVO selectedHost = hostDao.findById(importInstanceHostId);
            if (selectedHost == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.not.found", Map.of("id", importInstanceHostId));
            } else if (selectedHost.getResourceState() != ResourceState.Enabled) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.not.enabled", Map.of("host", selectedHost));
            } else if (selectedHost.getStatus() != Status.Up) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.not.running", Map.of("host", selectedHost));
            } else if (selectedHost.getType() != Host.Type.Routing) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.not.routing", Map.of("host", selectedHost));
            } else if (destinationCluster.getId() != selectedHost.getClusterId()) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.cluster.mismatch", Map.of("host", selectedHost));
            }
            return selectedHost;
        }

        List<HostVO> hosts = hostDao.listByClusterAndHypervisorType(destinationCluster.getId(), destinationCluster.getHypervisorType());
        if (CollectionUtils.isNotEmpty(hosts)) {
            return hosts.get(new Random().nextInt(hosts.size()));
        }

        throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.none.available",
                Map.of("hypervisorType", Objects.toString(destinationCluster.getHypervisorType(), "Unknown"), "cluster", destinationCluster));
    }

    HostVO selectKVMHostForConversionInCluster(Cluster destinationCluster, Long convertInstanceHostId, boolean useVddk) {
        return selectKVMHostForConversionInCluster(destinationCluster, convertInstanceHostId, useVddk, false);
    }

    HostVO selectKVMHostForConversionInCluster(Cluster destinationCluster, Long convertInstanceHostId, boolean useVddk, boolean requireVddkRbdDirectImportSupport) {
        return selectKVMHostForConversionInCluster(destinationCluster, convertInstanceHostId, useVddk, requireVddkRbdDirectImportSupport, null);
    }

    HostVO selectKVMHostForConversionInCluster(Cluster destinationCluster, Long convertInstanceHostId, boolean useVddk, boolean requireVddkRbdDirectImportSupport,
                                               StoragePoolVO linstorDirectImportPool) {
        if (convertInstanceHostId != null) {
            HostVO selectedHost = hostDao.findById(convertInstanceHostId);
            if (selectedHost == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.not.found", Map.of("id", convertInstanceHostId));
            } else if (!List.of(ResourceState.Enabled, ResourceState.Disabled).contains(selectedHost.getResourceState())) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.invalid.state",
                        Map.of("host", selectedHost, "state", selectedHost.getResourceState()));
            } else if (selectedHost.getStatus() != Status.Up) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.not.running", Map.of("host", selectedHost));
            } else if (selectedHost.getType() != Host.Type.Routing) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.not.routing", Map.of("host", selectedHost));
            } else if (destinationCluster.getDataCenterId() != selectedHost.getDataCenterId()) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.zone.mismatch", Map.of("host", selectedHost));
            } else if (linstorDirectImportPool != null &&
                    storagePoolHostDao.findByPoolHost(linstorDirectImportPool.getId(), selectedHost.getId()) == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.host.linstor.pool.not.accessible",
                        Map.of("host", selectedHost, "storagePool", linstorDirectImportPool));
            }
            return selectedHost;
        }

        // Auto select host with conversion capability
        List<HostVO> hosts = hostDao.listByClusterHypervisorTypeAndHostCapability(destinationCluster.getId(), destinationCluster.getHypervisorType(), Host.HOST_INSTANCE_CONVERSION);
        if (CollectionUtils.isNotEmpty(hosts)) {
            if (useVddk) {
                List<HostVO> vddkHosts = filterHostsWithVddkSupport(hosts);
                if (CollectionUtils.isNotEmpty(vddkHosts)) {
                    hosts = vddkHosts;
                }
            }
            if (requireVddkRbdDirectImportSupport) {
                List<HostVO> directRbdHosts = filterHostsWithVddkRbdDirectImportSupport(hosts);
                hosts = directRbdHosts;
            }
            if (linstorDirectImportPool != null) {
                hosts = filterHostsForLinstorDirectImport(hosts, linstorDirectImportPool);
            }
            if (CollectionUtils.isNotEmpty(hosts)) {
                return hosts.get(new Random().nextInt(hosts.size()));
            }
        }

        // Try without host capability check
        hosts = hostDao.listByClusterAndHypervisorType(destinationCluster.getId(), destinationCluster.getHypervisorType());
        if (CollectionUtils.isNotEmpty(hosts)) {
            if (useVddk) {
                List<HostVO> vddkHosts = filterHostsWithVddkSupport(hosts);
                if (CollectionUtils.isNotEmpty(vddkHosts)) {
                    hosts = vddkHosts;
                }
            }
            if (requireVddkRbdDirectImportSupport) {
                List<HostVO> directRbdHosts = filterHostsWithVddkRbdDirectImportSupport(hosts);
                hosts = directRbdHosts;
            }
            if (linstorDirectImportPool != null) {
                hosts = filterHostsForLinstorDirectImport(hosts, linstorDirectImportPool);
            }
            if (CollectionUtils.isNotEmpty(hosts)) {
                return hosts.get(new Random().nextInt(hosts.size()));
            }
        }

        if (requireVddkRbdDirectImportSupport) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.host.none.available.vddk.rbd",
                    Map.of("hypervisorType", Objects.toString(destinationCluster.getHypervisorType(), "Unknown"), "cluster", destinationCluster, "capability", Host.HOST_VDDK_RBD_DIRECT_IMPORT_SUPPORT));
        }
        if (linstorDirectImportPool != null) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.host.none.available.linstor",
                    Map.of("hypervisorType", Objects.toString(destinationCluster.getHypervisorType(), "Unknown"), "cluster", destinationCluster, "capability", Host.HOST_VIRTV2V_INPLACE_SUPPORT,
                            "storagePool", linstorDirectImportPool));
        }
        if (useVddk) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.host.none.available.vddk",
                    Map.of("hypervisorType", Objects.toString(destinationCluster.getHypervisorType(), "Unknown"), "cluster", destinationCluster, "capability", Host.HOST_VDDK_SUPPORT));
        }
        throw Exceptions.cloudRuntimeException("vm.import.convert.host.none.available",
                Map.of("hypervisorType", Objects.toString(destinationCluster.getHypervisorType(), "Unknown"), "cluster", destinationCluster));
    }

    private List<HostVO> filterHostsForLinstorDirectImport(List<HostVO> hosts, StoragePoolVO linstorPool) {
        return hosts.stream().filter(h -> {
            hostDao.loadDetails(h);
            return Boolean.parseBoolean(h.getDetail(Host.HOST_VIRTV2V_INPLACE_SUPPORT)) &&
                    storagePoolHostDao.findByPoolHost(linstorPool.getId(), h.getId()) != null;
        }).collect(Collectors.toList());
    }

    private List<HostVO> filterHostsWithVddkSupport(List<HostVO> hosts) {
        return hosts.stream().filter(h -> {
            hostDao.loadDetails(h);
            return Boolean.parseBoolean(h.getDetail(Host.HOST_VDDK_SUPPORT));
        }).collect(Collectors.toList());
    }

    private List<HostVO> filterHostsWithVddkRbdDirectImportSupport(List<HostVO> hosts) {
        return hosts.stream().filter(h -> {
            hostDao.loadDetails(h);
            return Boolean.parseBoolean(h.getDetail(Host.HOST_VDDK_RBD_DIRECT_IMPORT_SUPPORT));
        }).collect(Collectors.toList());
    }

    private CheckConvertInstanceAnswer checkConversionSupportOnHost(HostVO convertHost, String sourceVM,
                                                                    boolean checkWindowsGuestConversionSupport,
                                                                    boolean useVddk, Map<String, String> details) {
        return checkConversionSupportOnHost(convertHost, sourceVM, checkWindowsGuestConversionSupport, useVddk, details, false, false);
    }

    private CheckConvertInstanceAnswer checkConversionSupportOnHost(HostVO convertHost, String sourceVM,
                                                                    boolean checkWindowsGuestConversionSupport,
                                                                    boolean useVddk, Map<String, String> details,
                                                                    boolean checkVddkRbdDirectImportSupport,
                                                                    boolean checkVddkInPlaceFinalizationSupport) {
        logger.debug(String.format("Checking the %s%s conversion support on the host %s",
                useVddk ? "VDDK " : "",
                checkWindowsGuestConversionSupport ? "windows guest " : "",
                convertHost));
        CheckConvertInstanceCommand cmd = new CheckConvertInstanceCommand(checkWindowsGuestConversionSupport, useVddk);
        cmd.setCheckVddkRbdDirectImportSupport(checkVddkRbdDirectImportSupport);
        cmd.setCheckVddkInPlaceFinalizationSupport(checkVddkInPlaceFinalizationSupport);
        if (MapUtils.isNotEmpty(details)) {
            cmd.setVddkLibDir(StringUtils.trimToNull(details.get(Host.HOST_VDDK_LIB_DIR)));
        }
        int timeoutSeconds = 60;
        cmd.setWait(timeoutSeconds);

        CheckConvertInstanceAnswer checkConvertInstanceAnswer;
        try {
            checkConvertInstanceAnswer = (CheckConvertInstanceAnswer) agentManager.send(convertHost.getId(), cmd);
        } catch (AgentUnavailableException | OperationTimedoutException e) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.support.check.failed",
                    Map.of("host", convertHost, "instanceName", sourceVM, "error", StringUtils.defaultString(e.getMessage())));
        }

        if (!checkConvertInstanceAnswer.getResult()) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.not.supported.on.host",
                    Map.of("host", convertHost, "instanceName", sourceVM, "error", checkConvertInstanceAnswer.getDetails()));
        }

        return checkConvertInstanceAnswer;
    }

    private UnmanagedInstanceTO convertVmwareInstanceToKVMWithOVFOnConvertLocation(
            String sourceVM, UnmanagedInstanceTO sourceVMwareInstance, HostVO convertHost,
            HostVO importHost, List<StoragePoolVO> convertStoragePools,
            ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap,
            DataStoreTO temporaryConvertLocation, String ovfTemplateDirConvertLocation,
            boolean forceConvertToPool, String extraParams) {

        logger.debug("Delegating the conversion of instance {} from VMware to KVM to the host {} using OVF {} on conversion datastore",
                sourceVM, convertHost, ovfTemplateDirConvertLocation);

        RemoteInstanceTO remoteInstanceTO = new RemoteInstanceTO(sourceVM, sourceVMwareInstance.getClusterName(), sourceVMwareInstance.getHostName());
        List<StoragePoolVO> destinationStoragePools = selectInstanceConversionDestinationStoragePools(convertStoragePools, sourceVMwareInstance.getDisks(), serviceOffering, dataDiskOfferingMap);
        validateStagedImportHostSupport(forceConvertToPool, destinationStoragePools, importHost);
        ConvertInstanceCommand cmd = new ConvertInstanceCommand(remoteInstanceTO,
                Hypervisor.HypervisorType.KVM, temporaryConvertLocation,
                ovfTemplateDirConvertLocation, false, false, sourceVM);
        if (StringUtils.isNotBlank(extraParams)) {
            cmd.setExtraParams(extraParams);
        }
        cmd.setWindowsGuest(isWindowsGuest(sourceVMwareInstance));
        int timeoutSeconds = UnmanagedVMsManager.ConvertVmwareInstanceToKvmTimeout.value() * 60 * 60;
        cmd.setWait(timeoutSeconds);

        return convertAndImportToKVM(cmd, convertHost, importHost, sourceVM,
                remoteInstanceTO, getStoragePoolUuids(destinationStoragePools), getStoragePoolTypes(destinationStoragePools),
                temporaryConvertLocation, forceConvertToPool);
    }

    private UnmanagedInstanceTO convertVmwareInstanceToKVMUsingVDDKOrAfterExportingOVFToConvertLocation(
            String sourceVM, UnmanagedInstanceTO sourceVMwareInstance, HostVO convertHost,
            HostVO importHost, List<StoragePoolVO> convertStoragePools,
            ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap,
            DataStoreTO temporaryConvertLocation, String vcenterHost, String vcenterUsername,
            String vcenterPassword, String datacenterName, boolean forceConvertToPool, String extraParams,
            boolean useVddk, Map<String, String> details) {
        logger.debug("Delegating the conversion of instance {} from VMware to KVM to the host {} after OVF export through ovftool", sourceVM, convertHost);

        RemoteInstanceTO remoteInstanceTO = new RemoteInstanceTO(sourceVMwareInstance.getName(), sourceVMwareInstance.getPath(), vcenterHost, vcenterUsername, vcenterPassword, datacenterName, sourceVMwareInstance.getClusterName(), sourceVMwareInstance.getHostName());
        remoteInstanceTO.setVmwareMoref(sourceVMwareInstance.getVmwareMoref());
        List<StoragePoolVO> destinationStoragePools = selectInstanceConversionDestinationStoragePools(convertStoragePools, sourceVMwareInstance.getDisks(), serviceOffering, dataDiskOfferingMap);
        validateStagedImportHostSupport(forceConvertToPool, destinationStoragePools, importHost);
        ConvertInstanceCommand cmd = new ConvertInstanceCommand(remoteInstanceTO,
                Hypervisor.HypervisorType.KVM, temporaryConvertLocation, null, false, true, sourceVM);
        int timeoutSeconds = UnmanagedVMsManager.ConvertVmwareInstanceToKvmTimeout.value() * 60 * 60;
        cmd.setWait(timeoutSeconds);
        int noOfThreads = UnmanagedVMsManager.ThreadsOnKVMHostToImportVMwareVMFiles.value();
        if (noOfThreads == 0) {
            // Use no. of threads as the disks count
            noOfThreads = sourceVMwareInstance.getDisks().size();
        }
        cmd.setThreadsCountToExportOvf(noOfThreads);
        if (StringUtils.isNotBlank(extraParams)) {
            cmd.setExtraParams(extraParams);
        }
        cmd.setUseVddk(useVddk);
        if (useVddk) {
            cmd.setVmwareVddkSourceDisks(toVmwareVddkSourceDisks(sourceVMwareInstance.getDisks()));
        }
        cmd.setWindowsGuest(isWindowsGuest(sourceVMwareInstance));
        applyVddkOverridesFromDetails(cmd, details);
        return convertAndImportToKVM(cmd, convertHost, importHost, sourceVM,
                remoteInstanceTO, getStoragePoolUuids(destinationStoragePools), getStoragePoolTypes(destinationStoragePools),
                temporaryConvertLocation, forceConvertToPool);
    }

    private List<VmwareVddkSourceDiskTO> toVmwareVddkSourceDisks(List<UnmanagedInstanceTO.Disk> disks) {
        if (CollectionUtils.isEmpty(disks)) {
            return Collections.emptyList();
        }
        List<VmwareVddkSourceDiskTO> sourceDisks = new ArrayList<>(disks.size());
        for (int i = 0; i < disks.size(); i++) {
            UnmanagedInstanceTO.Disk disk = disks.get(i);
            sourceDisks.add(new VmwareVddkSourceDiskTO(disk.getDiskId(), disk.getImagePath(),
                    disk.getCapacity() == null ? 0L : disk.getCapacity(), i));
        }
        return sourceDisks;
    }

    private void applyVddkOverridesFromDetails(ConvertInstanceCommand cmd, Map<String, String> details) {
        if (MapUtils.isEmpty(details)) {
            return;
        }

        cmd.setVddkLibDir(StringUtils.trimToNull(details.get(Host.HOST_VDDK_LIB_DIR)));
        cmd.setVddkTransports(StringUtils.trimToNull(details.get(DETAIL_VDDK_TRANSPORTS)));
        cmd.setVddkThumbprint(StringUtils.trimToNull(details.get(DETAIL_VDDK_THUMBPRINT)));
    }

    /**
     * Pre-conversion twin of the getRootAndDataDisks() disk-offering requirement:
     * the same mismatch used to surface only AFTER every byte of the source disks
     * had been copied and converted. Fail before the conversion starts instead.
     */
    protected void checkDataDiskOfferingsBeforeConvertingVmwareInstance(String sourceVMName, UnmanagedInstanceTO sourceVMwareInstance,
                                                                        Map<String, Long> dataDiskOfferingMap) {
        int diskCount = sourceVMwareInstance == null || CollectionUtils.isEmpty(sourceVMwareInstance.getDisks()) ?
                0 : sourceVMwareInstance.getDisks().size();
        int mappedCount = dataDiskOfferingMap == null ? 0 : dataDiskOfferingMap.size();
        if (diskCount > 0 && mappedCount != diskCount - 1) {
            String msg = String.format("Source VM %s has total %d disks for which %d disk offering mappings were provided; %d disk(s) need a disk offering. " +
                    "%s parameter can be used to provide disk offerings for the data disks", sourceVMName, diskCount, mappedCount, diskCount - 1,
                    ApiConstants.DATADISK_OFFERING_LIST);
            logger.error(msg);
            throw new ServerApiException(ApiErrorCode.PARAM_ERROR, msg);
        }
    }

    private void validateDirectVddkImportSourceVm(boolean directBlockVddkImport, String sourceVM,
                                               UnmanagedInstanceTO sourceVMwareInstance, boolean isClonedInstance) {
        if (!directBlockVddkImport) {
            return;
        }
        if (isClonedInstance || sourceVMwareInstance == null || sourceVMwareInstance.getPowerState() != UnmanagedInstanceTO.PowerState.PowerOff) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.vddk.direct.block.vm.not.powered.off",
                    Map.of("instanceName", sourceVM, "forceConvertToPoolKey", ApiConstants.FORCE_CONVERT_TO_POOL));
        }
    }

    protected void validateStagedImportHostSupport(boolean forceConvertToPool, List<StoragePoolVO> destinationStoragePools, HostVO importHost) {
        if (forceConvertToPool) {
            return;
        }
        if (destinationStoragePools.stream().anyMatch(pool -> pool.getPoolType() == Storage.StoragePoolType.RBD)) {
            hostDao.loadDetails(importHost);
            if (!Boolean.parseBoolean(importHost.getDetail(Host.HOST_QEMU_RBD_SUPPORT))) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.rbd.not.supported",
                        Map.of("host", importHost, "capability", Host.HOST_QEMU_RBD_SUPPORT));
            }
        }
        for (StoragePoolVO pool : destinationStoragePools) {
            if (pool.getPoolType() == Storage.StoragePoolType.Linstor &&
                    storagePoolHostDao.findByPoolHost(pool.getId(), importHost.getId()) == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.host.linstor.pool.not.accessible",
                        Map.of("host", importHost, "storagePool", pool));
            }
        }
    }

    private UnmanagedInstanceTO convertAndImportToKVM(ConvertInstanceCommand convertInstanceCommand, HostVO convertHost, HostVO importHost,
                                                      String sourceVM,
                                                      RemoteInstanceTO remoteInstanceTO,
                                                      List<String> destinationStoragePools,
                                                      List<Storage.StoragePoolType> destinationStoragePoolTypes,
                                                      DataStoreTO temporaryConvertLocation,
                                                      boolean forceConvertToPool) {
        Answer convertAnswer;
        try {
            convertAnswer = agentManager.send(convertHost.getId(), convertInstanceCommand);
        } catch (AgentUnavailableException | OperationTimedoutException e) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.command.send.failed",
                    Map.of("host", convertHost, "error", StringUtils.defaultString(e.getMessage())));
        }

        if (!convertAnswer.getResult()) {
            throw Exceptions.cloudRuntimeException("vm.import.convert.process.failed",
                    Map.of("instanceName", sourceVM, "host", convertHost, "error", convertAnswer.getDetails()));
        }

        boolean cleanupConvertedDisks = false;
        String convertedDisksPrefix = null;
        Answer importAnswer;
        try {
            convertedDisksPrefix = ((ConvertInstanceAnswer)convertAnswer).getTemporaryConvertUuid();
            ImportConvertedInstanceCommand importCmd = new ImportConvertedInstanceCommand(
                    remoteInstanceTO, destinationStoragePools, destinationStoragePoolTypes, temporaryConvertLocation,
                    convertedDisksPrefix, forceConvertToPool);
            importAnswer = agentManager.send(importHost.getId(), importCmd);

            if (!importAnswer.getResult()) {
                cleanupConvertedDisks = true;
                throw Exceptions.cloudRuntimeException("vm.import.convert.import.process.failed",
                        Map.of("instanceName", sourceVM, "host", importHost, "error", StringUtils.defaultString(importAnswer.getDetails())));
            }
        } catch (AgentUnavailableException | OperationTimedoutException e) {
            cleanupConvertedDisks = true;
            throw Exceptions.cloudRuntimeException("vm.import.convert.import.command.send.failed",
                    Map.of("host", importHost, "error", StringUtils.defaultString(e.getMessage())), e);
        } finally {
            if (cleanupConvertedDisks) {
                cleanupConvertedDisks(sourceVM, convertHost, temporaryConvertLocation, convertedDisksPrefix);
            }
        }

        return ((ImportConvertedInstanceAnswer) importAnswer).getConvertedInstance();
    }

    private void cleanupConvertedDisks(String sourceVM, HostVO convertHost, DataStoreTO temporaryConvertLocation, String convertedDisksPrefix) {
        logger.debug("Cleaning up the converted disks for the VM {} through the conversion host {}", sourceVM, convertHost.getName());
        CleanupConvertedInstanceDisksCommand cleanupCommand =
                new CleanupConvertedInstanceDisksCommand(temporaryConvertLocation, convertedDisksPrefix);
        try {
            Answer cleanupAnswer = agentManager.send(convertHost.getId(), cleanupCommand);
            if (!cleanupAnswer.getResult()) {
                logger.warn("Failed to cleanup the converted disks for the VM {} through " +
                        "the conversion host {}: {}", sourceVM, convertHost.getName(), cleanupAnswer.getDetails());
            }
        } catch (AgentUnavailableException | OperationTimedoutException e) {
            logger.error("Error cleaning up converted disks for VM {} through the conversion host {}",
                    sourceVM, convertHost.getName(), e);
        }
    }

    private List<StoragePoolVO> findInstanceConversionDestinationStoragePoolsInCluster(
            Cluster destinationCluster, ServiceOfferingVO serviceOffering,
            Map<String, Long> dataDiskOfferingMap,
            DataStoreTO temporaryConvertLocation, boolean forceConvertToPool) {
        List<StoragePoolVO> poolsList;
        if (!forceConvertToPool) {
            List<StoragePoolVO> pools = new ArrayList<>();
            for (Storage.StoragePoolType poolType : stagedConversionDestinationPoolTypes) {
                Set<StoragePoolVO> poolsForType = new HashSet<>(primaryDataStoreDao.findClusterWideStoragePoolsByHypervisorAndPoolType(destinationCluster.getId(), Hypervisor.HypervisorType.KVM, poolType));
                poolsForType.addAll(primaryDataStoreDao.findZoneWideStoragePoolsByHypervisorAndPoolType(destinationCluster.getDataCenterId(), Hypervisor.HypervisorType.KVM, poolType));
                pools.addAll(poolsForType);
            }
            if (pools.isEmpty()) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.no.suitable.storage.pools", Map.of("cluster", destinationCluster));
            }
            poolsList = new ArrayList<>(pools);
        } else {
            DataStore dataStore = dataStoreManager.getDataStore(temporaryConvertLocation.getUuid(), temporaryConvertLocation.getRole());
            poolsList = Collections.singletonList(primaryDataStoreDao.findById(dataStore.getId()));
        }

        if (serviceOffering.getDiskOfferingId() != null) {
            DiskOfferingVO diskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
            if (diskOffering == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.service.offering.disk.offering.not.found",
                        Map.of("id", serviceOffering.getDiskOfferingId(), "serviceOffering", serviceOffering));
            }
            if (getStoragePoolWithTags(poolsList, diskOffering.getTags()) == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.service.offering.storage.pool.not.found",
                        Map.of("diskOffering", diskOffering, "serviceOffering", serviceOffering));
            }
        }
        for (Long diskOfferingId : dataDiskOfferingMap.values()) {
            DiskOfferingVO diskOffering = diskOfferingDao.findById(diskOfferingId);
            if (diskOffering == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.data.disk.offering.not.found", Map.of("id", diskOfferingId));
            }
            if (getStoragePoolWithTags(poolsList, diskOffering.getTags()) == null) {
                throw Exceptions.cloudRuntimeException("vm.import.convert.data.disk.storage.pool.not.found", Map.of("diskOffering", diskOffering));
            }
        }

        return poolsList;
    }

    private StoragePoolVO getStoragePoolWithTags(List<StoragePoolVO> pools, String tags) {
        if (StringUtils.isEmpty(tags)) {
            return pools.get(0);
        }
        for (StoragePoolVO pool : pools) {
            if (volumeApiService.doesStoragePoolSupportDiskOfferingTags(pool, tags)) {
                return pool;
            }
        }
        return null;
    }

    private List<String> selectInstanceConversionStoragePools(
            List<StoragePoolVO> pools, List<UnmanagedInstanceTO.Disk> disks,
            ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap
    ) {
        return getStoragePoolUuids(selectInstanceConversionDestinationStoragePools(pools, disks, serviceOffering, dataDiskOfferingMap));
    }

    private List<StoragePoolVO> selectInstanceConversionDestinationStoragePools(
            List<StoragePoolVO> pools, List<UnmanagedInstanceTO.Disk> disks,
            ServiceOfferingVO serviceOffering, Map<String, Long> dataDiskOfferingMap
    ) {
        List<StoragePoolVO> storagePools = new ArrayList<>(disks.size());
        Set<String> dataDiskIds = dataDiskOfferingMap.keySet();
        for (UnmanagedInstanceTO.Disk disk : disks) {
            Long diskOfferingId = null;
            if (dataDiskIds.contains(disk.getDiskId())) {
                diskOfferingId = dataDiskOfferingMap.get(disk.getDiskId());
            } else {
                diskOfferingId = serviceOffering.getDiskOfferingId();
            }

            //TODO: Choose pools by capacity
            if (diskOfferingId == null) {
                storagePools.add(pools.get(0));
            } else {
                DiskOfferingVO diskOffering = diskOfferingDao.findById(diskOfferingId);
                StoragePoolVO pool = getStoragePoolWithTags(pools, diskOffering.getTags());
                storagePools.add(pool);
            }
        }
        return storagePools;
    }

    private List<String> getStoragePoolUuids(List<StoragePoolVO> pools) {
        return pools.stream().map(StoragePoolVO::getUuid).collect(Collectors.toList());
    }

    private List<Storage.StoragePoolType> getStoragePoolTypes(List<StoragePoolVO> pools) {
        return pools.stream().map(StoragePoolVO::getPoolType).collect(Collectors.toList());
    }

    private void logFailureAndThrowException(String errorKey, Map<String, Object> metadata) {
        CloudRuntimeException ex = Exceptions.cloudRuntimeException(errorKey, metadata);
        logger.error(ex.getMessage());
        throw ex;
    }

    private void checkBeforeSelectingTemporaryConversionStoragePool(StoragePoolVO selectedStoragePool, Long convertStoragePoolId, Cluster destinationCluster, HostVO convertHost) {
        if (selectedStoragePool == null) {
            logFailureAndThrowException("vm.import.convert.storage.pool.not.found", Map.of("id", convertStoragePoolId));
        }
        if ((selectedStoragePool.getScope() == ScopeType.CLUSTER && selectedStoragePool.getClusterId() != destinationCluster.getId()) ||
                (selectedStoragePool.getScope() == ScopeType.ZONE && selectedStoragePool.getDataCenterId() != destinationCluster.getDataCenterId())) {
            logFailureAndThrowException("vm.import.convert.storage.pool.scope.mismatch",
                    Map.of("pool", selectedStoragePool, "cluster", destinationCluster));
        }
        if (convertHost != null && selectedStoragePool.getScope() == ScopeType.CLUSTER && !selectedStoragePool.getClusterId().equals(convertHost.getClusterId())) {
            logFailureAndThrowException("vm.import.convert.storage.pool.host.cluster.mismatch",
                    Map.of("pool", selectedStoragePool, "host", convertHost));
        }
    }

    private DataStoreTO getImageStoreOnDestinationZoneForTemporaryConversion(Cluster destinationCluster, boolean forceConvertToPool) {
        if (forceConvertToPool) {
            logFailureAndThrowException("vm.import.convert.force.pool.required", Collections.emptyMap());
        }
        long zoneId = destinationCluster.getDataCenterId();
        ImageStoreVO imageStore = imageStoreDao.findOneByZoneAndProtocol(zoneId, "nfs");
        if (imageStore == null) {
            logFailureAndThrowException("vm.import.convert.temp.storage.not.found", Map.of("zoneId", zoneId));
        }
        DataStore dataStore = dataStoreManager.getDataStore(imageStore.getId(), DataStoreRole.Image);
        return dataStore.getTO();
    }

    private void checkDestinationOrTemporaryStoragePoolForConversion(StoragePoolVO selectedStoragePool, boolean forceConvertToPool, HostVO convertHost, HostVO importHost) {
        if (selectedStoragePool.getScope() == ScopeType.HOST && (ObjectUtils.anyNull(convertHost, importHost) ||
                ObjectUtils.allNotNull(convertHost, importHost) && convertHost.getId() != importHost.getId() ||
                !forceConvertToPool) ) {
            logFailureAndThrowException("vm.import.convert.temp.pool.same.host.required", Collections.emptyMap());
        }
        if (!forceConvertToPool && selectedStoragePool.getPoolType() != Storage.StoragePoolType.NetworkFilesystem) {
            logFailureAndThrowException("vm.import.convert.temp.pool.nfs.required", Map.of("pool", selectedStoragePool));
        }
    }

    protected DataStoreTO selectInstanceConversionTemporaryLocation(Cluster destinationCluster,
                                                                    HostVO convertHost, HostVO importHost,
                                                                    Long convertStoragePoolId, boolean forceConvertToPool) {
        if (convertStoragePoolId == null) {
            String msg = String.format("No convert storage pool has been provided, " +
                    "selecting an NFS secondary storage pool from the destination cluster (%s) zone", destinationCluster.getName());
            logger.debug(msg);
            return getImageStoreOnDestinationZoneForTemporaryConversion(destinationCluster, forceConvertToPool);
        }

        StoragePoolVO selectedStoragePool = primaryDataStoreDao.findById(convertStoragePoolId);
        checkBeforeSelectingTemporaryConversionStoragePool(selectedStoragePool, convertStoragePoolId, destinationCluster, convertHost);
        checkDestinationOrTemporaryStoragePoolForConversion(selectedStoragePool, forceConvertToPool, convertHost, importHost);

        return dataStoreManager.getPrimaryDataStore(convertStoragePoolId).getTO();
    }

    protected Map<String, String> createParamsForTemplateFromVmwareVmMigration(String vcenterHost, String datacenterName,
                                                                               String username, String password,
                                                                               String clusterName, String sourceHostName,
                                                                               String sourceVMName) {
        Map<String, String> params = new HashMap<>();
        params.put(VmDetailConstants.VMWARE_VCENTER_HOST, vcenterHost);
        params.put(VmDetailConstants.VMWARE_DATACENTER_NAME, datacenterName);
        params.put(VmDetailConstants.VMWARE_VCENTER_USERNAME, username);
        params.put(VmDetailConstants.VMWARE_VCENTER_PASSWORD, password);
        params.put(VmDetailConstants.VMWARE_CLUSTER_NAME, clusterName);
        params.put(VmDetailConstants.VMWARE_HOST_NAME, sourceHostName);
        params.put(VmDetailConstants.VMWARE_VM_NAME, sourceVMName);
        return params;
    }

    @Override
    public List<Class<?>> getCommands() {
        final List<Class<?>> cmdList = new ArrayList<Class<?>>();
        cmdList.add(ListUnmanagedInstancesCmd.class);
        cmdList.add(ImportUnmanagedInstanceCmd.class);
        cmdList.add(UnmanageVMInstanceCmd.class);
        cmdList.add(ListVmsForImportCmd.class);
        cmdList.add(ImportVmCmd.class);
        cmdList.add(ListImportVMTasksCmd.class);
        return cmdList;
    }

    /**
     * Perform validations before attempting to unmanage a VM from CloudStack:
     * - VM must not have any associated volume snapshot
     * - VM must not have an attached ISO
     * - VM must not belong to any CKS cluster
     * @throws UnsupportedServiceException in case any of the validations above fail
     */
    void performUnmanageVMInstancePrechecks(VMInstanceVO vmVO) {
        if (hasVolumeSnapshotsPriorToUnmanageVM(vmVO)) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.volume.snapshots.exist", Map.of("instance", vmVO));
        }

        if (hasISOAttached(vmVO)) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.iso.attached", Map.of("instance", vmVO));
        }

        if (userVmManager.isVMPartOfAnyCKSCluster(vmVO)) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.cks.not.supported", Map.of("instance", vmVO));
        }
    }

    private boolean hasVolumeSnapshotsPriorToUnmanageVM(VMInstanceVO vmVO) {
        List<VolumeVO> volumes = volumeDao.findByInstance(vmVO.getId());
        for (VolumeVO volume : volumes) {
            List<SnapshotVO> snaps = snapshotDao.listByVolumeId(volume.getId());
            if (CollectionUtils.isNotEmpty(snaps)) {
                for (SnapshotVO snap : snaps) {
                    if (snap.getState() != Snapshot.State.Destroyed && snap.getRemoved() == null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean hasISOAttached(VMInstanceVO vmVO) {
        UserVmVO userVM = userVmDao.findById(vmVO.getId());
        if (userVM == null) {
            throw Exceptions.invalidParameterValueException("vm.unmanage.user.vm.not.found", Map.of("id", vmVO.getUuid()));
        }
        return userVM.getIsoId() != null;
    }

    /**
     * Find a suitable host within the scope of the VM to unmanage to verify the VM exists
     */
    private Long findSuitableHostId(VMInstanceVO vmVO) {
        Long hostId = vmVO.getHostId();
        if (hostId == null) {
            long zoneId = vmVO.getDataCenterId();
            List<HostVO> hosts = hostDao.listAllHostsUpByZoneAndHypervisor(zoneId, vmVO.getHypervisorType());
            for (HostVO host : hosts) {
                if (host.isInMaintenanceStates() || host.getState() != Status.Up || host.getStatus() != Status.Up) {
                    continue;
                }
                hostId = host.getId();
                break;
            }
        }

        if (hostId == null) {
            throw Exceptions.cloudRuntimeException("vm.unmanage.host.not.found", Map.of("instance", vmVO));
        }
        return hostId;
    }

    @Override
    @ActionEvent(eventType = EventTypes.EVENT_VM_UNMANAGE, eventDescription = "unmanaging VM", async = true)
    public Pair<Boolean, String> unmanageVMInstance(long vmId, Long paramHostId, boolean isForced) {
        VMInstanceVO vmVO = vmDao.findById(vmId);
        if (vmVO == null || vmVO.getRemoved() != null) {
            throw Exceptions.invalidParameterValueException("vm.unmanage.vm.not.found");
        } else if (vmVO.getState() != VirtualMachine.State.Running && vmVO.getState() != VirtualMachine.State.Stopped) {
            throw Exceptions.invalidParameterValueException("vm.unmanage.vm.invalid.state", Map.of("instance", vmVO, "state", vmVO.getState()));
        } else if (!UnmanagedVMsManager.isSupported(vmVO.getHypervisorType())) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.hypervisor.not.supported",
                    Map.of("instance", vmVO, "hypervisorType", vmVO.getHypervisorType().toString()));
        } else if (vmVO.getType() != VirtualMachine.Type.User) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.guest.vm.only");
        } else if (paramHostId != null &&
                (vmVO.getHypervisorType() != Hypervisor.HypervisorType.KVM || vmVO.getState() != VirtualMachine.State.Stopped)) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.hostid.kvm.stopped.only");
        } else if (!isForced && vmVO.getHypervisorType() == Hypervisor.HypervisorType.KVM
                && vmInstanceDetailsDao.findDetail(vmId, VmDetailConstants.CONFIG_DRIVE_LOCATION) != null) {
            throw Exceptions.unsupportedServiceException("vm.unmanage.config.drive.attached");
        }

        if (vmVO.getType().equals(VirtualMachine.Type.User)) {
            UserVmVO userVm = userVmDao.findById(vmId);
            if (UserVmManager.SHAREDFSVM.equals(userVm.getUserVmType())) {
                throw Exceptions.invalidParameterValueException("vm.unmanage.sharedfs.not.supported", Map.of("instance", userVm));
            }
        }

        performUnmanageVMInstancePrechecks(vmVO);

        boolean isKvmVmStopped = VirtualMachine.State.Stopped.equals(vmVO.getState()) && vmVO.getHypervisorType() == Hypervisor.HypervisorType.KVM;
        Long hostId = isKvmVmStopped ? vmVO.getLastHostId() : findSuitableHostId(vmVO);
        String instanceName = vmVO.getInstanceName();

        if (!isKvmVmStopped && !existsVMToUnmanage(instanceName, hostId)) {
            throw Exceptions.cloudRuntimeException("vm.unmanage.vm.not.found.hypervisor", Map.of("instance", vmVO));
        }

        return userVmManager.unmanageUserVM(vmId, paramHostId);
    }

    /**
     * Verify the VM to unmanage exists on the hypervisor
     */
    private boolean existsVMToUnmanage(String instanceName, Long hostId) {
        PrepareUnmanageVMInstanceCommand command = new PrepareUnmanageVMInstanceCommand();
        command.setInstanceName(instanceName);
        Answer ans = agentManager.easySend(hostId, command);
        if (!(ans instanceof PrepareUnmanageVMInstanceAnswer)) {
            throw Exceptions.cloudRuntimeException("vm.unmanage.host.communication.failed", Map.of("host", hostDao.findById(hostId)));
        }
        PrepareUnmanageVMInstanceAnswer answer = (PrepareUnmanageVMInstanceAnswer) ans;
        if (!answer.getResult()) {
            logger.error("Error verifying VM {} exists on host {}: {}", instanceName::toString, () -> hostDao.findById(hostId), answer::getDetails);
        }
        return answer.getResult();
    }

    private UserVmResponse importKvmInstance(ImportVmCmd cmd) {
        final Account caller = CallContext.current().getCallingAccount();
        if (caller.getType() != Account.Type.ADMIN) {
            throw Exceptions.permissionDeniedException("vm.import.permission.denied", Map.of("caller", caller));
        }
        final Long zoneId = cmd.getZoneId();
        final DataCenterVO zone = dataCenterDao.findById(zoneId);
        if (zone == null) {
            throw Exceptions.invalidParameterValueException("vm.import.zone.invalid");
        }
        final String hypervisorType = cmd.getHypervisor();
        if (!Hypervisor.HypervisorType.KVM.toString().equalsIgnoreCase(hypervisorType)) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.hypervisor.not.supported", Map.of("hypervisor", hypervisorType));
        }

        final String instanceName = cmd.getName();
        if (StringUtils.isEmpty(instanceName)) {
            throw Exceptions.invalidParameterValueException("vm.import.instance.name.empty");
        }
        if (cmd.getDomainId() != null && StringUtils.isEmpty(cmd.getAccountName())) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.domain.account.required");
        }
        final Account owner = accountService.getActiveAccountById(cmd.getEntityOwnerId());
        long userId = CallContext.current().getCallingUserId();
        List<UserVO> userVOs = userDao.listByAccount(owner.getAccountId());
        if (CollectionUtils.isNotEmpty(userVOs)) {
            userId = userVOs.get(0).getId();
        }
        VMTemplateVO template = getTemplateForImportInstance(cmd.getTemplateId(), Hypervisor.HypervisorType.KVM);
        final Long serviceOfferingId = cmd.getServiceOfferingId();
        if (serviceOfferingId == null) {
            throw Exceptions.invalidParameterValueException("vm.import.service.offering.id.null");
        }
        final ServiceOfferingVO serviceOffering = serviceOfferingDao.findById(serviceOfferingId);
        if (serviceOffering == null) {
            throw Exceptions.invalidParameterValueException("vm.import.service.offering.id.not.found", Map.of("id", serviceOfferingId));
        }
        accountService.checkAccess(owner, serviceOffering, zone);
        String displayName = cmd.getDisplayName();
        if (StringUtils.isEmpty(displayName)) {
            displayName = instanceName;
        }
        String hostName = cmd.getHostName();
        if (StringUtils.isEmpty(hostName)) {
            if (!NetUtils.verifyDomainNameLabel(instanceName, true)) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.hostname.invalid.chars", Map.of("hostname", instanceName));
            }
            hostName = instanceName;
        }
        if (!NetUtils.verifyDomainNameLabel(hostName, true)) {
            throw Exceptions.invalidParameterValueException("vm.import.hostname.invalid", Map.of("instanceName", instanceName, "hostname", hostName));
        }

        final Map<String, Long> nicNetworkMap = cmd.getNicNetworkList();
        final Map<String, Network.IpAddresses> nicIpAddressMap = mergeNicMacAddresses(cmd.getNicIpAddressList(), cmd.getNicMacAddressList());
        final Map<String, Long> dataDiskOfferingMap = cmd.getDataDiskToDiskOfferingList();
        final Map<String, String> details = cmd.getDetails();

        String remoteUrl = cmd.getHost();
        String source = cmd.getImportSource().toUpperCase();
        String diskPath = cmd.getDiskPath();
        ImportSource importSource = Enum.valueOf(ImportSource.class, source);
        Long hostId = cmd.getHostId();
        Long poolId = cmd.getStoragePoolId();
        Long networkId = cmd.getNetworkId();

        UnmanagedInstanceTO unmanagedInstanceTO = null;
        if (ImportSource.EXTERNAL == importSource) {
            if (StringUtils.isBlank(cmd.getUsername())) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.username.required");
            }

            HashMap<String, UnmanagedInstanceTO> instancesMap = getRemoteVmsOnKVMHost(zoneId, remoteUrl, cmd.getUsername(), cmd.getPassword());
            unmanagedInstanceTO = instancesMap.get(cmd.getName());
            if (unmanagedInstanceTO == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.remote.vm.not.found", Map.of("instanceName", instanceName, "host", remoteUrl));
            }
        }

        if (ImportSource.SHARED == importSource || ImportSource.LOCAL == importSource) {
            if (diskPath == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.disk.path.required");
            }

            if (MapUtils.isNotEmpty(dataDiskOfferingMap)) {
                // The shared/local path only ever adopts the single root disk; silently accepting
                // the parameter would let callers believe their data disks were imported.
                throw Exceptions.invalidParameterValueException("vm.import.kvm.datadiskofferinglist.not.supported",
                        Map.of("dataDiskOfferingListKey", ApiConstants.DATADISK_OFFERING_LIST));
            }

            if (networkId == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.network.required");
            }

            if (poolId == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.storage.pool.required");
            }

            StoragePool storagePool = primaryDataStoreDao.findById(poolId);
            if (storagePool == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.storage.pool.not.found");
            }

            if (volumeDao.findByPoolIdAndPath(poolId, diskPath) != null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.disk.in.use", Map.of("disk", diskPath));
            }

            validateStorageVolumeForImport(storagePool, diskPath);

            // A host the planner is pinned to must be able to see the pool, otherwise the volume check
            // runs on a host that cannot reach the image and reports it as missing.
            if (ImportSource.SHARED == importSource && hostId != null && storagePoolHostDao.findByPoolHost(poolId, hostId) == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.host.cannot.access.storage.pool", Map.of("storagePool", storagePool));
            }

            DiskOffering diskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());

            if (diskOffering != null && !storagePoolSupportsDiskOffering(storagePool, diskOffering)) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.offering.pool.incompatible", Map.of("offering", serviceOffering.getUuid(), "pool", storagePool.getUuid()));
            }
        }

        if (ImportSource.LOCAL == importSource) {
            if (hostId == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.host.required");
            }

            if (hostDao.findById(hostId) == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.host.not.found");
            }

            if(storagePoolHostDao.findByPoolHost(poolId, hostId) == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.local.pool.not.found");
            }
        }

        UserVm userVm = null;

        try {

            if (ImportSource.EXTERNAL == importSource) {
                String username = cmd.getUsername();
                String password = cmd.getPassword();
                String tmpPath = cmd.getTmpPath();
                userVm = importExternalKvmVirtualMachine(unmanagedInstanceTO, instanceName, zone,
                        template, displayName, hostName, caller, owner, userId,
                        serviceOffering, dataDiskOfferingMap,
                        nicNetworkMap, nicIpAddressMap, remoteUrl, username, password, tmpPath, details);
            } else if (ImportSource.SHARED == importSource || ImportSource.LOCAL == importSource) {
                try {
                    userVm = importKvmVirtualMachineFromDisk(importSource, instanceName, zone,
                            template, displayName, hostName, caller, owner, userId,
                            serviceOffering, dataDiskOfferingMap, networkId, hostId, poolId, diskPath,
                            details);
                } catch (InsufficientCapacityException e) {
                    throw new RuntimeException(e);
                } catch (ResourceAllocationException e) {
                    throw new RuntimeException(e);
                }
            }

        } catch (ResourceAllocationException e) {
            logger.error(String.format("VM resource allocation error for account: %s", owner.getUuid()), e);
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.allocation.error", Map.of("owner", owner.getUuid(), "error", StringUtils.defaultString(e.getMessage())));
        }

        if (userVm == null) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.create.failed", Map.of("instanceName", instanceName));
        }

        CallContext.current().setEventResourceId(userVm.getId());
        CallContext.current().setEventResourceType(ApiCommandResourceType.VirtualMachine);
        return responseGenerator.createUserVmResponse(ResponseObject.ResponseView.Full, "virtualmachine", userVm).get(0);
    }

    private UserVm importExternalKvmVirtualMachine(final UnmanagedInstanceTO unmanagedInstance, final String instanceName, final DataCenter zone,
                                                   final VirtualMachineTemplate template, final String displayName, final String hostName, final Account caller, final Account owner, final Long userId,
                                                   final ServiceOfferingVO serviceOffering, final Map<String, Long> dataDiskOfferingMap,
                                                   final Map<String, Long> nicNetworkMap, final Map<String, Network.IpAddresses> callerNicIpAddressMap,
                                                   final String remoteUrl, String username, String password, String tmpPath, final Map<String, String> details) throws ResourceAllocationException {
        UserVm userVm = null;

        Map<String, String> allDetails = new HashMap<>(details);
        // Check disks and supplied disk offerings
        List<UnmanagedInstanceTO.Disk> unmanagedInstanceDisks = unmanagedInstance.getDisks();

        if (CollectionUtils.isEmpty(unmanagedInstanceDisks)) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.no.disks.found", Map.of("instanceName", instanceName));
        }

        DiskOfferingVO diskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
        Pair<UnmanagedInstanceTO.Disk, List<UnmanagedInstanceTO.Disk>> rootAndDataDisksPair = getRootAndDataDisks(instanceName, unmanagedInstanceDisks, dataDiskOfferingMap);
        final UnmanagedInstanceTO.Disk rootDisk = rootAndDataDisksPair.first();
        final List<UnmanagedInstanceTO.Disk> dataDisks = rootAndDataDisksPair.second();
        if (rootDisk == null || StringUtils.isEmpty(rootDisk.getController())) {
            throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.root.disk.not.found", Map.of("instanceName", instanceName));
        }
        allDetails.put(VmDetailConstants.ROOT_DISK_CONTROLLER, rootDisk.getController());

        List<Reserver> reservations = new ArrayList<>();
        try {
            checkVmResourceLimitsForExternalKvmVmImport(owner, serviceOffering, (VMTemplateVO) template, details, reservations);
            checkVolumeResourceLimitsForExternalKvmVmImport(owner, rootDisk, dataDisks, diskOffering, dataDiskOfferingMap, reservations);

            // Check NICs and supplied networks
            Map<String, Network.IpAddresses> nicIpAddressMap = getNicIpAddresses(unmanagedInstance.getNics(), callerNicIpAddressMap);
            Map<String, Long> allNicNetworkMap = getUnmanagedNicNetworkMap(unmanagedInstance.getName(), unmanagedInstance.getNics(), nicNetworkMap, nicIpAddressMap, zone, hostName, owner, Hypervisor.HypervisorType.KVM);
            if (!CollectionUtils.isEmpty(unmanagedInstance.getNics())) {
                allDetails.put(VmDetailConstants.NIC_ADAPTER, unmanagedInstance.getNics().get(0).getAdapterType());
            }
            VirtualMachine.PowerState powerState = VirtualMachine.PowerState.PowerOff;

            try {
                userVm = userVmManager.importVM(zone, null, template, null, displayName, owner,
                        null, caller, true, null, owner.getAccountId(), userId,
                        serviceOffering, null, null, hostName,
                        Hypervisor.HypervisorType.KVM, allDetails, powerState, null);
            } catch (InsufficientCapacityException ice) {
                logger.error(String.format("Failed to import vm name: %s", instanceName), ice);
                throw new ServerApiException(ApiErrorCode.INSUFFICIENT_CAPACITY_ERROR, ice.getMessage());
            }
            if (userVm == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.create.failed", Map.of("instanceName", instanceName));
            }
            String rootVolumeName = String.format("ROOT-%s", userVm.getId());
            DiskProfile diskProfile = volumeManager.allocateRawVolume(Volume.Type.ROOT, rootVolumeName, diskOffering, null, null, null, userVm, template, owner, null, null, false);

            DiskProfile[] dataDiskProfiles = new DiskProfile[dataDisks.size()];
            int diskSeq = 0;
            for (UnmanagedInstanceTO.Disk disk : dataDisks) {
                DiskOffering offering = diskOfferingDao.findById(dataDiskOfferingMap.get(disk.getDiskId()));
                DiskProfile dataDiskProfile = volumeManager.allocateRawVolume(Volume.Type.DATADISK, String.format("DATA-%d-%s", userVm.getId(), disk.getDiskId()), offering, null, null, null, userVm, template, owner, null, null, false);
                dataDiskProfiles[diskSeq++] = dataDiskProfile;
            }

            final VirtualMachineProfile profile = new VirtualMachineProfileImpl(userVm, template, serviceOffering, owner, null);
            ServiceOfferingVO dummyOffering = serviceOfferingDao.findById(userVm.getId(), serviceOffering.getId());
            profile.setServiceOffering(dummyOffering);
            DeploymentPlanner.ExcludeList excludeList = new DeploymentPlanner.ExcludeList();
            final DataCenterDeployment plan = new DataCenterDeployment(zone.getId(), null, null, null, null, null);
            DeployDestination dest = null;
            try {
                dest = deploymentPlanningManager.planDeployment(profile, plan, excludeList, null);
            } catch (Exception e) {
                logger.warn("Import failed for Vm: {} while finding deployment destination", userVm, e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.deployment.destination.error", Map.of("instanceName", userVm.getInstanceName()));
            }
            if(dest == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.deployment.destination.not.found", Map.of("instanceName", userVm.getInstanceName()));
            }

            List<Pair<DiskProfile, StoragePool>> diskProfileStoragePoolList = new ArrayList<>();
            try {
                diskProfileStoragePoolList.add(importExternalDisk(rootDisk, userVm, dest, diskOffering, Volume.Type.ROOT,
                        template, null, remoteUrl, username, password, tmpPath, diskProfile));

                Set<Long> reservedDeviceIds = getReservedDeviceIds(userVm);
                long deviceId = getNextDeviceId(0L, reservedDeviceIds);
                diskSeq = 0;
                for (UnmanagedInstanceTO.Disk disk : dataDisks) {
                    DiskProfile dataDiskProfile = dataDiskProfiles[diskSeq++];
                    DiskOffering offering = diskOfferingDao.findById(dataDiskOfferingMap.get(disk.getDiskId()));

                    diskProfileStoragePoolList.add(importExternalDisk(disk, userVm, dest, offering, Volume.Type.DATADISK,
                            template, deviceId, remoteUrl, username, password, tmpPath, dataDiskProfile));
                    deviceId = getNextDeviceId(deviceId, reservedDeviceIds);
                }
            } catch (Exception e) {
                logger.error(String.format("Failed to import volumes while importing vm: %s", instanceName), e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volumes.failed", Map.of("instanceName", instanceName, "error", StringUtils.defaultString(e.getMessage())));
            }
            try {
                int nicIndex = 0;
                for (UnmanagedInstanceTO.Nic nic : unmanagedInstance.getNics()) {
                    Network network = networkDao.findById(allNicNetworkMap.get(nic.getNicId()));
                    Network.IpAddresses ipAddresses = nicIpAddressMap.get(nic.getNicId());
                    importNic(nic, userVm, network, ipAddresses, nicIndex, nicIndex==0, true);
                    nicIndex++;
                }
            } catch (Exception e) {
                logger.error(String.format("Failed to import NICs while importing vm: %s", instanceName), e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.nics.failed", Map.of("instanceName", instanceName, "error", StringUtils.defaultString(e.getMessage())));
            }
            publishVMUsageUpdateResourceCount(userVm, dummyOffering, template);
            return userVm;

        } finally {
            ReservationHelper.closeAll(reservations);
        }
    }

    protected void checkVolumeResourceLimitsForExternalKvmVmImport(Account owner, UnmanagedInstanceTO.Disk rootDisk,
                                                                   List<UnmanagedInstanceTO.Disk> dataDisks, DiskOfferingVO rootDiskOffering,
                                                                   Map<String, Long> dataDiskOfferingMap, List<Reserver> reservations) throws ResourceAllocationException {
        if (rootDisk.getCapacity() == null || rootDisk.getCapacity() == 0) {
            throw Exceptions.invalidParameterValueException("vm.import.root.disk.size.invalid", Map.of("id", rootDisk.getDiskId()));
        }
        resourceLimitService.checkVolumeResourceLimit(owner, true, rootDisk.getCapacity(), rootDiskOffering, reservations);

        if (CollectionUtils.isEmpty(dataDisks)) {
            return;
        }
        for (UnmanagedInstanceTO.Disk disk : dataDisks) {
            if (disk.getCapacity() == null || disk.getCapacity() == 0) {
                throw Exceptions.invalidParameterValueException("vm.import.data.disk.size.invalid", Map.of("id", disk.getDiskId()));
            }
            DiskOffering offering = diskOfferingDao.findById(dataDiskOfferingMap.get(disk.getDiskId()));
            resourceLimitService.checkVolumeResourceLimit(owner, true, disk.getCapacity(), offering, reservations);
        }
    }

    private UserVm importKvmVirtualMachineFromDisk(final ImportSource importSource, final String instanceName, final DataCenter zone,
                                                   final VirtualMachineTemplate template, final String displayName, final String hostName, final Account caller, final Account owner, final Long userId,
                                                   final ServiceOfferingVO serviceOffering, final Map<String, Long> dataDiskOfferingMap, final Long networkId,
                                                   final Long hostId, final Long poolId, final String diskPath, final Map<String, String> details) throws InsufficientCapacityException, ResourceAllocationException {

        UserVm userVm = null;

        Map<String, String> allDetails = new HashMap<>(details);

        VirtualMachine.PowerState powerState = VirtualMachine.PowerState.PowerOff;

        NetworkVO network = networkDao.findById(networkId);
        if (network == null) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.network.by.id.not.found", Map.of("id", networkId));
        }

        networkModel.checkNetworkPermissions(owner, network);

        // don't allow to use system networks
        NetworkOffering networkOffering = entityMgr.findById(NetworkOffering.class, network.getNetworkOfferingId());
        if (networkOffering.isSystemOnly()) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.network.system.only", Map.of("id", networkId));
        }

        LinkedHashMap<String, List<NicProfile>> networkNicMap = new LinkedHashMap<>();

        if ((network.getDataCenterId() != zone.getId())) {
            if (!network.isStrechedL2Network()) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.network.zone.mismatch", Map.of("id", network.getId(), "zone", zone.getId()));
            }
        }

        String macAddress = networkModel.getNextAvailableMacAddressInNetwork(networkId);

        String ipAddress = network.getGuestType() != Network.GuestType.L2 ? "auto" : null;

        Network.IpAddresses requestedIpPair = new Network.IpAddresses(ipAddress, null, macAddress);

        NicProfile nicProfile = new NicProfile(requestedIpPair.getIp4Address(), requestedIpPair.getIp6Address(), requestedIpPair.getMacAddress());
        nicProfile.setOrderIndex(0);

        boolean securityGroupEnabled = false;
        if (networkModel.isSecurityGroupSupportedInNetwork(network)) {
            securityGroupEnabled = true;
        }
        List<NicProfile> profiles = networkNicMap.get(network.getUuid());
        if (CollectionUtils.isEmpty(profiles)) {
            profiles = new ArrayList<>();
        }
        profiles.add(nicProfile);
        networkNicMap.put(network.getUuid(), profiles);

        List<Reserver> reservations = new ArrayList<>();
        try {
            checkVmResourceLimitsForExternalKvmVmImport(owner, serviceOffering, (VMTemplateVO) template, details, reservations);
            userVm = userVmManager.importVM(zone, null, template, null, displayName, owner,
                    null, caller, true, null, owner.getAccountId(), userId,
                    serviceOffering, null, null, hostName,
                    Hypervisor.HypervisorType.KVM, allDetails, powerState, networkNicMap);

            if (userVm == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.vm.create.failed", Map.of("instanceName", instanceName));
            }

            DiskOfferingVO diskOffering = diskOfferingDao.findById(serviceOffering.getDiskOfferingId());
            List<String> resourceLimitStorageTags = resourceLimitService.getResourceLimitStorageTagsForResourceCountOperation(true, diskOffering, null);
            CheckedReservation volumeReservation = new CheckedReservation(owner, Resource.ResourceType.volume, resourceLimitStorageTags,
                    CollectionUtils.isNotEmpty(resourceLimitStorageTags) ? 1L : 0L, reservationDao, resourceLimitService);
            reservations.add(volumeReservation);

            String rootVolumeName = String.format("ROOT-%s", userVm.getId());
            DiskProfile diskProfile = volumeManager.allocateRawVolume(Volume.Type.ROOT, rootVolumeName, diskOffering, null, null, null, userVm, template, owner, null, null, false);

            final VirtualMachineProfile profile = new VirtualMachineProfileImpl(userVm, template, serviceOffering, owner, null);
            ServiceOfferingVO dummyOffering = serviceOfferingDao.findById(userVm.getId(), serviceOffering.getId());
            profile.setServiceOffering(dummyOffering);
            DeploymentPlanner.ExcludeList excludeList = new DeploymentPlanner.ExcludeList();
            // Confine the plan to the pod and cluster of the pool the caller asked for. Otherwise the
            // planner is free to pick a host in another cluster that cannot see the pool, and the volume
            // check then runs against whichever pool that cluster does have. Both are null for a zone
            // wide pool, which every host can see.
            StoragePoolVO importStoragePool = primaryDataStoreDao.findById(poolId);
            if (importStoragePool == null) {
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.storage.pool.id.not.found",
                        Map.of("instanceName", userVm.getInstanceName(), "storagePoolId", poolId));
            }
            final DataCenterDeployment plan = new DataCenterDeployment(zone.getId(), importStoragePool.getPodId(),
                    importStoragePool.getClusterId(), hostId, poolId, null);
            DeployDestination dest = null;
            try {
                dest = deploymentPlanningManager.planDeployment(profile, plan, excludeList, null);
            } catch (Exception e) {
                logger.warn("Import failed for Vm: {} while finding deployment destination", userVm, e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.deployment.destination.error", Map.of("instanceName", userVm.getInstanceName()));
            }
            if(dest == null) {
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.kvm.deployment.destination.not.found", Map.of("instanceName", userVm.getInstanceName()));
            }

            Map<Volume, StoragePool> storage = dest.getStorageForDisks();
            Volume volume = volumeDao.findById(diskProfile.getVolumeId());
            StoragePool storagePool = storage.get(volume);
            try {
                validateStorageVolumeForImport(storagePool, diskPath);
            } catch (RuntimeException e) {
                cleanupFailedImportVM(userVm);
                throw e;
            }
            CheckVolumeCommand checkVolumeCommand = new CheckVolumeCommand();
            checkVolumeCommand.setSrcFile(diskPath);
            StorageFilerTO storageTO = new StorageFilerTO(storagePool);
            checkVolumeCommand.setStorageFilerTO(storageTO);
            Answer answer = agentManager.easySend(dest.getHost().getId(), checkVolumeCommand);
            if (!(answer instanceof CheckVolumeAnswer)) {
                cleanupFailedImportVM(userVm);
                throw Exceptions.cloudRuntimeException("vm.import.kvm.disk.invalid", Map.of("instanceName", userVm.getInstanceName()));
            }
            CheckVolumeAnswer checkVolumeAnswer = (CheckVolumeAnswer) answer;

            Pair<Map<VolumeOnStorageTO.Detail, String>, Long> volumeDetailsAndSize;
            try {
                volumeDetailsAndSize = getVolumeDetailsAndSize(storagePool, diskPath, dest.getHost().getId());
            } catch (CloudRuntimeException e) {
                cleanupFailedImportVM(userVm);
                throw e;
            }
            Map<VolumeOnStorageTO.Detail, String> volumeDetails = volumeDetailsAndSize.first();
            diskProfile.setSize(volumeDetailsAndSize.second());

            CheckedReservation primaryStorageReservation = new CheckedReservation(owner, Resource.ResourceType.primary_storage, resourceLimitStorageTags,
                    CollectionUtils.isNotEmpty(resourceLimitStorageTags) ? diskProfile.getSize() : 0L, reservationDao, resourceLimitService);
            reservations.add(primaryStorageReservation);

            List<Pair<DiskProfile, StoragePool>> diskProfileStoragePoolList = new ArrayList<>();
            try {
                long deviceId = 1L;
                Storage.ImageFormat diskFormat = getImageFormatFromVolumeDetails(volumeDetails);
                if (storagePool.getPoolType() == Storage.StoragePoolType.StorPool) {
                    diskFormat = Storage.ImageFormat.QCOW2;
                }
                if(ImportSource.SHARED == importSource) {
                    diskProfileStoragePoolList.add(importKVMSharedDisk(userVm, diskOffering, Volume.Type.ROOT,
                            template, deviceId, poolId, diskPath, diskProfile, diskFormat));
                } else if(ImportSource.LOCAL == importSource) {
                    diskProfileStoragePoolList.add(importKVMLocalDisk(userVm, diskOffering, Volume.Type.ROOT,
                            template, deviceId, hostId, diskPath, diskProfile, diskFormat));
                }
            } catch (Exception e) {
                logger.error(String.format("Failed to import volumes while importing vm: %s", instanceName), e);
                cleanupFailedImportVM(userVm);
                throw Exceptions.serverApiException(ApiErrorCode.INTERNAL_ERROR, "vm.import.volumes.failed",
                        Map.of("instanceName", instanceName, "error", StringUtils.defaultString(e.getMessage())));
            }
            networkOrchestrationService.importNic(macAddress, 0, network, true, userVm, requestedIpPair, zone, true);
            publishVMUsageUpdateResourceCount(userVm, dummyOffering, template);
            return userVm;

        } catch (InsufficientCapacityException ice) { // This will be thrown by com.cloud.vm.UserVmService.importVM
            logger.error(String.format("Failed to import vm name: %s", instanceName), ice);
            throw Exceptions.serverApiException(ApiErrorCode.INSUFFICIENT_CAPACITY_ERROR,
                    "vm.import.insufficient.capacity.error",
                    Map.of("instanceName", instanceName, "error", ice.getMessage()));
        } catch (ResourceAllocationException e) {
            cleanupFailedImportVM(userVm);
            throw e;
        } finally {
            ReservationHelper.closeAll(reservations);
        }
    }

    protected void checkVmResourceLimitsForExternalKvmVmImport(Account owner, ServiceOfferingVO serviceOffering, VMTemplateVO template, Map<String, String> details, List<Reserver> reservations) throws ResourceAllocationException {
        // When importing an external VM, the amount of CPUs and memory is always obtained from the compute offering,
        // unlike the unmanaged instance import that obtains it from the hypervisor unless the VM is powered off and the offering is fixed
        Integer cpu = serviceOffering.getCpu();
        Integer memory = serviceOffering.getRamSize();

        if (serviceOffering.isDynamic()) {
            cpu = getDetailAsInteger(VmDetailConstants.CPU_NUMBER, details);
            memory = getDetailAsInteger(VmDetailConstants.MEMORY, details);
        }

        List<String> resourceLimitHostTags = resourceLimitService.getResourceLimitHostTags(serviceOffering, template);

        CheckedReservation vmReservation = new CheckedReservation(owner, Resource.ResourceType.user_vm, resourceLimitHostTags, 1L, reservationDao, resourceLimitService);
        reservations.add(vmReservation);

        CheckedReservation cpuReservation = new CheckedReservation(owner, Resource.ResourceType.cpu, resourceLimitHostTags, cpu.longValue(), reservationDao, resourceLimitService);
        reservations.add(cpuReservation);

        CheckedReservation memReservation = new CheckedReservation(owner, Resource.ResourceType.memory, resourceLimitHostTags, memory.longValue(), reservationDao, resourceLimitService);
        reservations.add(memReservation);
    }

    protected Integer getDetailAsInteger(String key, Map<String, String> details) {
        String detail = details.get(key);
        if (detail == null) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.detail.missing", Map.of("key", key));
        }
        try {
            return Integer.valueOf(detail);
        } catch (NumberFormatException e) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.detail.invalid", Map.of("key", key));
        }
    }

    /**
     * @return null if the pool's storage driver does not support enumerating its own volumes
     * (the caller should fall back to a host agent command), otherwise the (possibly empty)
     * list of volumes the driver found at volumePath.
     */
    private List<VolumeOnStorageTO> listVolumesForImportFromDriver(StoragePool pool, String volumePath) {
        DataStore dataStore = dataStoreManager.getPrimaryDataStore(pool.getId());
        if (dataStore == null || !(dataStore.getDriver() instanceof PrimaryDataStoreDriver)) {
            return null;
        }
        return ((PrimaryDataStoreDriver) dataStore.getDriver()).listVolumesForImport(pool, volumePath, null, false);
    }

    /**
     * Retrieves the details and the virtual size of the disk at diskPath, either from the pool's
     * storage driver (if it can enumerate its own volumes) or from the host agent.
     * @throws CloudRuntimeException if the disk is not found, is invalid or fails the volume checks
     */
    private Pair<Map<VolumeOnStorageTO.Detail, String>, Long> getVolumeDetailsAndSize(StoragePool storagePool, String diskPath, long hostId) {
        List<VolumeOnStorageTO> volumesFromDriver = listVolumesForImportFromDriver(storagePool, diskPath);
        if (volumesFromDriver != null) {
            // The storage driver can enumerate its own volumes (e.g. StorPool, via its
            // management API), so there is no need to reach the host agent just to read size.
            if (CollectionUtils.isEmpty(volumesFromDriver)) {
                throw Exceptions.cloudRuntimeException("vm.import.disk.not.found.or.invalid");
            }
            VolumeOnStorageTO volumeOnStorage = volumesFromDriver.get(0);
            checkVolume(volumeOnStorage.getDetails());
            return new Pair<>(volumeOnStorage.getDetails(), volumeOnStorage.getVirtualSize());
        }

        CheckVolumeCommand checkVolumeCommand = new CheckVolumeCommand();
        checkVolumeCommand.setSrcFile(diskPath);
        checkVolumeCommand.setStorageFilerTO(new StorageFilerTO(storagePool));
        Answer answer = agentManager.easySend(hostId, checkVolumeCommand);
        if (!(answer instanceof CheckVolumeAnswer)) {
            throw Exceptions.cloudRuntimeException("vm.import.disk.not.found.or.invalid");
        }
        CheckVolumeAnswer checkVolumeAnswer = (CheckVolumeAnswer) answer;
        checkVolume(checkVolumeAnswer.getVolumeDetails());
        if (!checkVolumeAnswer.getResult()) {
            throw Exceptions.cloudRuntimeException("vm.import.disk.not.found.or.invalid");
        }
        return new Pair<>(checkVolumeAnswer.getVolumeDetails(), checkVolumeAnswer.getSize());
    }

    private void checkVolume(Map<VolumeOnStorageTO.Detail, String> volumeDetails) {
        if (MapUtils.isEmpty(volumeDetails)) {
            return;
        }

        if (volumeDetails.containsKey(VolumeOnStorageTO.Detail.IS_LOCKED)) {
            String isLocked = volumeDetails.get(VolumeOnStorageTO.Detail.IS_LOCKED);
            if (Boolean.parseBoolean(isLocked)) {
                logFailureAndThrowException("vm.import.volume.locked", Collections.emptyMap());
            }
        }
        if (volumeDetails.containsKey(VolumeOnStorageTO.Detail.IS_ENCRYPTED)) {
            String isEncrypted = volumeDetails.get(VolumeOnStorageTO.Detail.IS_ENCRYPTED);
            if (Boolean.parseBoolean(isEncrypted)) {
                logFailureAndThrowException("vm.import.volume.encrypted", Collections.emptyMap());
            }
        }
        if (volumeDetails.containsKey(VolumeOnStorageTO.Detail.BACKING_FILE)) {
            String backingFile = volumeDetails.get(VolumeOnStorageTO.Detail.BACKING_FILE);
            if (StringUtils.isNotBlank(backingFile) && !AllowImportVolumeWithBackingFile.value()) {
                logFailureAndThrowException("vm.import.volume.backing.file", Collections.emptyMap());
            }
        }
    }

    private NetworkVO getDefaultNetwork(DataCenter zone, Account owner, boolean selectAny) throws InsufficientCapacityException, ResourceAllocationException {
        NetworkVO defaultNetwork = null;

        // if no network is passed in
        // Check if default virtual network offering has
        // Availability=Required. If it's true, search for corresponding
        // network
        // * if network is found, use it. If more than 1 virtual network is
        // found, throw an error
        // * if network is not found, create a new one and use it

        List<NetworkOfferingVO> requiredOfferings = networkOfferingDao.listByAvailability(NetworkOffering.Availability.Required, false);
        if (requiredOfferings.size() < 1) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.required.network.offering.not.found", Map.of("availability", NetworkOffering.Availability.Required));
        }

        if (requiredOfferings.get(0).getState() == NetworkOffering.State.Enabled) {
            // get Virtual networks
            List<? extends Network> virtualNetworks = networkModel.listNetworksForAccount(owner.getId(), zone.getId(), Network.GuestType.Isolated);
            if (virtualNetworks == null) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.no.virtual.network", Map.of("owner", owner));
            }
            if (virtualNetworks.isEmpty()) {
                defaultNetwork = createDefaultNetworkForAccount(zone, owner, requiredOfferings);
            } else if (virtualNetworks.size() > 1 && !selectAny) {
                throw Exceptions.invalidParameterValueException("vm.import.kvm.multiple.default.networks", Map.of("owner", owner));
            } else {
                defaultNetwork = networkDao.findById(virtualNetworks.get(0).getId());
            }
        } else {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.required.network.offering.disabled", Map.of("id", requiredOfferings.get(0).getId(), "state", NetworkOffering.State.Enabled));
        }

        return defaultNetwork;
    }

    private NetworkVO createDefaultNetworkForAccount(DataCenter zone, Account owner, List<NetworkOfferingVO> requiredOfferings)
            throws InsufficientCapacityException, ResourceAllocationException {
        NetworkVO defaultNetwork = null;
        long physicalNetworkId = networkModel.findPhysicalNetworkId(zone.getId(), requiredOfferings.get(0).getTags(), requiredOfferings.get(0).getTrafficType());
        // Validate physical network
        PhysicalNetwork physicalNetwork = physicalNetworkDao.findById(physicalNetworkId);
        if (physicalNetwork == null) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.physical.network.not.found", Map.of("id", physicalNetworkId, "tag", requiredOfferings.get(0).getTags()));
        }
        logger.debug("Creating network for account {} from the network offering {} as a part of deployVM process", owner, requiredOfferings.get(0));
        Network newNetwork = networkMgr.createGuestNetwork(requiredOfferings.get(0).getId(), owner.getAccountName() + "-network", owner.getAccountName() + "-network",
                null, null, null, false, null, owner, null, physicalNetwork, zone.getId(), ControlledEntity.ACLType.Account, null, null, null, null, true, null, null,
                null, null, null, null, null, null, null, null, null);
        if (newNetwork != null) {
            defaultNetwork = networkDao.findById(newNetwork.getId());
        }
        return defaultNetwork;
    }

    public ListResponse<UnmanagedInstanceResponse> listVmsForImport(ListVmsForImportCmd cmd) {
        final Account caller = CallContext.current().getCallingAccount();
        if (caller.getType() != Account.Type.ADMIN) {
            throw Exceptions.permissionDeniedException("vm.import.permission.denied", Map.of("caller", caller));
        }
        final Long zoneId = cmd.getZoneId();
        final DataCenterVO zone = dataCenterDao.findById(zoneId);
        if (zone == null) {
            throw Exceptions.invalidParameterValueException("vm.import.zone.invalid");
        }
        final String hypervisorType = cmd.getHypervisor();
        if (!Hypervisor.HypervisorType.KVM.toString().equalsIgnoreCase(hypervisorType)) {
            throw Exceptions.invalidParameterValueException("vm.import.kvm.list.hypervisor.not.supported",
                    Map.of("hypervisor", StringUtils.defaultIfEmpty(hypervisorType, "null")));
        }

        String keyword = cmd.getKeyword();
        if (StringUtils.isNotEmpty(keyword)) {
            keyword = keyword.toLowerCase();
        }

        List<UnmanagedInstanceResponse> responses = new ArrayList<>();
        HashMap<String, UnmanagedInstanceTO> vmMap = getRemoteVmsOnKVMHost(zoneId, cmd.getHost(), cmd.getUsername(), cmd.getPassword());
        for (String key : vmMap.keySet()) {
            UnmanagedInstanceTO instance = vmMap.get(key);
            if (StringUtils.isNotEmpty(keyword) &&
                    !instance.getName().toLowerCase().contains(keyword)) {
                continue;
            }
            responses.add(responseGenerator.createUnmanagedInstanceResponse(instance, null, null));
        }
        ListResponse<UnmanagedInstanceResponse> listResponses = new ListResponse<>();
        listResponses.setResponses(responses, responses.size());
        return listResponses;
    }

    private HashMap<String, UnmanagedInstanceTO> getRemoteVmsOnKVMHost(long zoneId, String remoteHostUrl, String username, String password) {
        //ToDo: add option to list one Vm by name
        List<HostVO> hosts = resourceManager.listAllUpAndEnabledHostsInOneZoneByHypervisor(Hypervisor.HypervisorType.KVM, zoneId);
        if (hosts.size() < 1) {
            throw Exceptions.cloudRuntimeException("vm.import.kvm.list.no.hosts", Map.of("remoteHost", remoteHostUrl));
        }
        HostVO host = hosts.get(0);
        GetRemoteVmsCommand getRemoteVmsCommand = new GetRemoteVmsCommand(remoteHostUrl, username, password);
        Answer answer = agentManager.easySend(host.getId(), getRemoteVmsCommand);
        if (!(answer instanceof GetRemoteVmsAnswer)) {
            throw Exceptions.cloudRuntimeException("vm.import.kvm.list.failed", Map.of("error", answer.getDetails()));
        }
        GetRemoteVmsAnswer getRemoteVmsAnswer = (GetRemoteVmsAnswer) answer;
        return getRemoteVmsAnswer.getUnmanagedInstances();
    }

    @Override
    public String getConfigComponentName() {
        return UnmanagedVMsManagerImpl.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{
                UnmanageVMPreserveNic,
                RemoteKvmInstanceDisksCopyTimeout,
                ConvertVmwareInstanceToKvmTimeout,
                ThreadsOnMSToImportVMwareVMFiles,
                ThreadsOnKVMHostToImportVMwareVMFiles,
                ConvertVmwareInstanceToKvmExtraParamsAllowed,
                ConvertVmwareInstanceToKvmExtraParamsAllowedList
        };
    }
}
