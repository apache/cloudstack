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

package com.cloud.hypervisor.vmware.util;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import javax.annotation.Nonnull;
import javax.xml.datatype.DatatypeConfigurationException;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;

import com.cloud.agent.api.to.DiskTO;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.hypervisor.vmware.mo.ClusterMO;
import com.cloud.hypervisor.vmware.mo.DatastoreFile;
import com.cloud.hypervisor.vmware.mo.DistributedVirtualSwitchMO;
import com.cloud.hypervisor.vmware.mo.HypervisorHostHelper;
import com.cloud.serializer.GsonHelper;
import com.cloud.storage.Volume;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;
import com.vmware.vim25.DatastoreInfo;
import com.vmware.vim25.DistributedVirtualPort;
import com.vmware.vim25.DistributedVirtualSwitchPortCriteria;
import com.vmware.vim25.GuestInfo;
import com.vmware.vim25.GuestNicInfo;
import com.vmware.vim25.GuestStackInfo;
import com.vmware.vim25.NetIpConfigInfoIpAddress;
import com.vmware.vim25.NetIpRouteConfigInfoIpRoute;
import com.vmware.vim25.HostPortGroupSpec;
import com.vmware.vim25.NasDatastoreInfo;
import com.vmware.vim25.VMwareDVSPortSetting;
import com.vmware.vim25.VirtualController;
import com.vmware.vim25.VirtualDeviceConfigSpec;
import com.vmware.vim25.VirtualDeviceConfigSpecOperation;
import com.vmware.vim25.VirtualDeviceFileBackingInfo;
import com.vmware.vim25.VirtualIDEController;
import com.vmware.vim25.VirtualLsiLogicController;
import com.vmware.vim25.VirtualMachineBootOptions;
import com.vmware.vim25.VirtualMachineConfigInfo;
import com.vmware.vim25.VirtualMachineConfigSummary;
import com.vmware.vim25.VirtualMachineGuestOsIdentifier;
import com.vmware.vim25.VirtualMachineToolsStatus;
import com.vmware.vim25.VirtualSCSIController;
import com.vmware.vim25.VirtualSCSISharing;
import com.vmware.vim25.VmwareDistributedVirtualSwitchPvlanSpec;
import com.vmware.vim25.VmwareDistributedVirtualSwitchVlanIdSpec;
import org.apache.cloudstack.utils.volume.VirtualMachineDiskInfo;
import org.apache.cloudstack.vm.UnmanagedInstanceTO;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import com.cloud.hypervisor.vmware.mo.CustomFieldConstants;
import com.cloud.hypervisor.vmware.mo.DatastoreMO;
import com.cloud.hypervisor.vmware.mo.DiskControllerType;
import com.cloud.hypervisor.vmware.mo.HostMO;
import com.cloud.hypervisor.vmware.mo.LicenseAssignmentManagerMO;
import com.cloud.hypervisor.vmware.mo.VirtualEthernetCardType;
import com.cloud.hypervisor.vmware.mo.VirtualMachineMO;
import com.cloud.hypervisor.vmware.mo.VmwareHypervisorHost;
import com.cloud.utils.LogUtils;
import com.cloud.utils.Pair;
import com.cloud.utils.Ternary;
import com.cloud.utils.exception.ExceptionUtil;
import com.vmware.vim25.DistributedVirtualSwitchPortConnection;
import com.vmware.vim25.DynamicProperty;
import com.vmware.vim25.GuestOsDescriptor;
import com.vmware.vim25.ManagedObjectReference;
import com.vmware.vim25.MethodFault;
import com.vmware.vim25.ObjectContent;
import com.vmware.vim25.OptionValue;
import com.vmware.vim25.PerfCounterInfo;
import com.vmware.vim25.PerfMetricId;
import com.vmware.vim25.ResourceAllocationInfo;
import com.vmware.vim25.StorageIOAllocationInfo;
import com.vmware.vim25.VirtualCdrom;
import com.vmware.vim25.VirtualCdromIsoBackingInfo;
import com.vmware.vim25.VirtualCdromRemotePassthroughBackingInfo;
import com.vmware.vim25.VirtualDevice;
import com.vmware.vim25.VirtualDeviceBackingInfo;
import com.vmware.vim25.VirtualDeviceConnectInfo;
import com.vmware.vim25.VirtualDisk;
import com.vmware.vim25.VirtualDiskFlatVer1BackingInfo;
import com.vmware.vim25.VirtualDiskFlatVer2BackingInfo;
import com.vmware.vim25.VirtualDiskMode;
import com.vmware.vim25.VirtualDiskRawDiskMappingVer1BackingInfo;
import com.vmware.vim25.VirtualDiskSparseVer1BackingInfo;
import com.vmware.vim25.VirtualDiskSparseVer2BackingInfo;
import com.vmware.vim25.VirtualE1000;
import com.vmware.vim25.VirtualEthernetCard;
import com.vmware.vim25.VirtualEthernetCardDistributedVirtualPortBackingInfo;
import com.vmware.vim25.VirtualEthernetCardNetworkBackingInfo;
import com.vmware.vim25.VirtualEthernetCardOpaqueNetworkBackingInfo;
import com.vmware.vim25.VirtualMachineConfigSpec;
import com.vmware.vim25.VirtualMachineSnapshotTree;
import com.vmware.vim25.VirtualPCNet32;
import com.vmware.vim25.VirtualUSBController;
import com.vmware.vim25.VirtualVmxnet2;
import com.vmware.vim25.VirtualVmxnet3;

public class VmwareHelper {
    protected static Logger LOGGER = LogManager.getLogger(VmwareHelper.class);

    public static final int MAX_SCSI_CONTROLLER_COUNT = 4;
    public static final int MAX_ALLOWED_DEVICES_SCSI_CONTROLLER = 16;
    public static final int MAX_SUPPORTED_DEVICES_SCSI_CONTROLLER = MAX_ALLOWED_DEVICES_SCSI_CONTROLLER - 1; // One device node is unavailable for hard disks or SCSI devices
    public static final String MIN_VERSION_UEFI_LEGACY = "5.5";
    public static final String MIN_VERSION_VMFS6 = "6.5";

    private static final ConcurrentHashMap<Long, ActiveVmTaskInfo> activeVmTasks = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Set<Long>> vmNameToTaskSequences = new ConcurrentHashMap<>();
    private static final ThreadLocal<TaskContext> currentTaskContext = new ThreadLocal<>();

    public static class ActiveVmTaskInfo {
        final long cmdSequence;
        final String vmName;
        final String commandType;
        final ManagedObjectReference taskMor;
        final VmwareContext context;
        final long startTime;

        ActiveVmTaskInfo(long cmdSequence, String vmName, String commandType,
                         ManagedObjectReference taskMor, VmwareContext context) {
            this.cmdSequence = cmdSequence;
            this.vmName = vmName;
            this.commandType = commandType;
            this.taskMor = taskMor;
            this.context = context;
            this.startTime = System.currentTimeMillis();
        }
    }

    private static void registerActiveVmTask(String taskName, long cmdSequence, String vmName, String commandType,
                              ManagedObjectReference taskMor, VmwareContext context) {
        if (StringUtils.isBlank(vmName)) {
            LOGGER.debug("No active VM to registered VM task for sequence={}, command={}, task={}", cmdSequence, commandType, taskMor);
            return;
        }

        ActiveVmTaskInfo taskInfo = new ActiveVmTaskInfo(cmdSequence, vmName, commandType, taskMor, context);
        activeVmTasks.put(cmdSequence, taskInfo);
        vmNameToTaskSequences.computeIfAbsent(vmName, k -> ConcurrentHashMap.newKeySet()).add(cmdSequence);

        LOGGER.debug("Registered active VM task: {} - sequence={}, vm={}, command={}, task={}",
                taskName, cmdSequence, vmName, commandType, taskMor.getValue());
    }

    private static void unregisterActiveVmTask(long cmdSequence) {
        ActiveVmTaskInfo taskInfo = activeVmTasks.remove(cmdSequence);
        if (taskInfo != null) {
            Set<Long> sequences = vmNameToTaskSequences.get(taskInfo.vmName);
            if (sequences != null) {
                sequences.remove(cmdSequence);
                if (sequences.isEmpty()) {
                    vmNameToTaskSequences.remove(taskInfo.vmName);
                }
            }
            LOGGER.debug("Unregistered active VM task: sequence={}, vm={}, command={}, duration={} ms",
                    cmdSequence, taskInfo.vmName, taskInfo.commandType,
                    System.currentTimeMillis() - taskInfo.startTime);
        }
    }

    public static int cancelActiveVmTasks(String vmName) {
        Set<Long> sequences = vmNameToTaskSequences.get(vmName);
        if (sequences == null || sequences.isEmpty()) {
            return 0;
        }

        int cancelled = 0;
        for (Long seq : sequences) {
            if (cancelActiveVmTask(seq)) {
                cancelled++;
            }
        }
        return cancelled;
    }

    public static boolean isActiveVmTaskCancellable(long cmdSequence) {
        LOGGER.info("Check if active vm task for sequence: {} is cancellable or not", cmdSequence);
        ActiveVmTaskInfo taskInfo = activeVmTasks.get(cmdSequence);
        if (taskInfo == null) {
            LOGGER.debug("No active vm task registered for sequence: {}", cmdSequence);
            return true;
        }

        try {
            boolean cancellable = taskInfo.context.getVimClient().isTaskCancellable(taskInfo.taskMor);
            LOGGER.debug("Active vm task registered for sequence: {} is ", cmdSequence, cancellable ? "cancellable" : "not cancellable");
            return cancellable;
        } catch (Exception e) {
            LOGGER.warn("Failed to verify vCenter task cancellability for sequence={}, vm={}, error={}",
                    cmdSequence, taskInfo.vmName, e.getMessage(), e);
            return false;
        }
    }

    public static boolean cancelActiveVmTask(long cmdSequence) {
        LOGGER.info("Cancel active vm tasks for sequence: {}", cmdSequence);
        ActiveVmTaskInfo taskInfo = activeVmTasks.get(cmdSequence);
        if (taskInfo == null) {
            LOGGER.debug("No active vm tasks for sequence: {}", cmdSequence);
            return true;
        }

        try {
            if (!taskInfo.context.getVimClient().isTaskCancellable(taskInfo.taskMor)) {
                LOGGER.debug("Active vCenter VM task is not cancellable: sequence={}, vm={}, command={}",
                        cmdSequence, taskInfo.vmName, taskInfo.commandType);
                return false;
            }

            Pair<Boolean, String> cancellationResult = taskInfo.context.getVimClient().cancelTask(taskInfo.taskMor);
            if (!cancellationResult.first()) {
                LOGGER.debug("Unable to cancel vCenter VM task: sequence={}, vm={}, reason={}",
                        cmdSequence, taskInfo.vmName, cancellationResult.second());
                return false;
            }

            LOGGER.info("Cancelled vCenter VM task: sequence={}, vm={}, command={}, task={}",
                    cmdSequence, taskInfo.vmName, taskInfo.commandType, taskInfo.taskMor.getValue());

            // Unregister the task
            unregisterActiveVmTask(cmdSequence);
            return true;
        } catch (Exception e) {
            LOGGER.warn("Failed to cancel vCenter VM task: sequence={}, vm={}, error={}",
                    cmdSequence, taskInfo.vmName, e.getMessage(), e);
            return false;
        }
    }

    public static List<ActiveVmTaskInfo> getActiveVmTasks(String vmName) {
        Set<Long> sequences = vmNameToTaskSequences.get(vmName);
        if (sequences == null || sequences.isEmpty()) {
            return Collections.emptyList();
        }

        List<ActiveVmTaskInfo> tasks = new ArrayList<>();
        for (Long seq : sequences) {
            ActiveVmTaskInfo taskInfo = activeVmTasks.get(seq);
            if (taskInfo != null) {
                tasks.add(taskInfo);
            }
        }
        return tasks;
    }

    public static List<ActiveVmTaskInfo> getAllActiveVmTasks() {
        return new ArrayList<>(activeVmTasks.values());
    }

    public static class TaskContext {
        private final long cmdSequence;
        private final String vmName;
        private final String commandType;

        public TaskContext(long cmdSequence, String vmName, String commandType) {
            this.cmdSequence = cmdSequence;
            this.vmName = vmName;
            this.commandType = commandType;
        }

        public void registerTask(String taskName, ManagedObjectReference taskMor, VmwareContext context) {
            registerActiveVmTask(taskName, cmdSequence, vmName, commandType, taskMor, context);
        }

        public void unregisterTask() {
            unregisterActiveVmTask(cmdSequence);
        }
    }

    public static void setTaskContext(long cmdSequence, String vmName, String commandType) {
        LOGGER.debug("Setting task context: sequence={}, vm={}, command={}", cmdSequence, vmName, commandType);
        currentTaskContext.set(new TaskContext(cmdSequence, vmName, commandType));
    }

    public static void clearTaskContext() {
        TaskContext taskContext = currentTaskContext.get();
        if (taskContext != null) {
            LOGGER.debug("Clearing task context: sequence={}, vm={}, command={}", taskContext.cmdSequence, taskContext.vmName, taskContext.commandType);
        }
        currentTaskContext.remove();
    }

    public static TaskContext getCurrentTaskContext() {
        return currentTaskContext.get();
    }

    public static boolean isReservedScsiDeviceNumber(int deviceNumber) {
        // The SCSI controller is assigned to virtual device node (z:7), so that device node is unavailable for hard disks or SCSI devices.
        return (deviceNumber % MAX_ALLOWED_DEVICES_SCSI_CONTROLLER) == 7;
    }

    @Nonnull
    private static VirtualDeviceConnectInfo getVirtualDeviceConnectInfo(boolean connected, boolean connectOnStart) {
        VirtualDeviceConnectInfo connectInfo = new VirtualDeviceConnectInfo();
        connectInfo.setAllowGuestControl(true);
        connectInfo.setConnected(connected);
        connectInfo.setStartConnected(connectOnStart);
        return connectInfo;
    }

    @Nonnull
    private static VirtualEthernetCard createVirtualEthernetCard(VirtualEthernetCardType deviceType) {
        VirtualEthernetCard nic;
        switch (deviceType) {
            case E1000:
                nic = new VirtualE1000();
                break;

            case PCNet32:
                nic = new VirtualPCNet32();
                break;

            case Vmxnet2:
                nic = new VirtualVmxnet2();
                break;

            case Vmxnet3:
                nic = new VirtualVmxnet3();
                break;

            default:
                assert (false);
                nic = new VirtualE1000();
        }
        return nic;
    }

    public static VirtualDevice prepareNicOpaque(VirtualMachineMO vmMo, VirtualEthernetCardType deviceType, String portGroupName,
            String macAddress, int contextNumber, boolean connected, boolean connectOnStart) throws Exception {
        assert(vmMo.getRunningHost().hasOpaqueNSXNetwork());

        VirtualEthernetCard nic = createVirtualEthernetCard(deviceType);

        VirtualEthernetCardOpaqueNetworkBackingInfo nicBacking = new VirtualEthernetCardOpaqueNetworkBackingInfo();
        nicBacking.setOpaqueNetworkId("br-int");
        nicBacking.setOpaqueNetworkType("nsx.network");

        nic.setBacking(nicBacking);

        nic.setAddressType("Manual");
        nic.setConnectable(getVirtualDeviceConnectInfo(connected, connectOnStart));
        nic.setMacAddress(macAddress);
        nic.setKey(-contextNumber);
        return nic;
    }

    public static void updateNicDevice(VirtualDevice nic, ManagedObjectReference morNetwork, String portGroupName) throws Exception {
        VirtualEthernetCardNetworkBackingInfo nicBacking = new VirtualEthernetCardNetworkBackingInfo();
        nicBacking.setDeviceName(portGroupName);
        nicBacking.setNetwork(morNetwork);
        nic.setBacking(nicBacking);
    }

    public static void updateDvNicDevice(VirtualDevice nic, ManagedObjectReference morNetwork, String dvSwitchUuid) throws Exception {
        final VirtualEthernetCardDistributedVirtualPortBackingInfo dvPortBacking = new VirtualEthernetCardDistributedVirtualPortBackingInfo();
        final DistributedVirtualSwitchPortConnection dvPortConnection = new DistributedVirtualSwitchPortConnection();

        dvPortConnection.setSwitchUuid(dvSwitchUuid);
        dvPortConnection.setPortgroupKey(morNetwork.getValue());
        dvPortBacking.setPort(dvPortConnection);
        nic.setBacking(dvPortBacking);
    }

    public static VirtualDevice prepareNicDevice(VirtualMachineMO vmMo, ManagedObjectReference morNetwork, VirtualEthernetCardType deviceType, String portGroupName,
            String macAddress, int contextNumber, boolean connected, boolean connectOnStart) throws Exception {

        VirtualEthernetCard nic = createVirtualEthernetCard(deviceType);

        VirtualEthernetCardNetworkBackingInfo nicBacking = new VirtualEthernetCardNetworkBackingInfo();
        nicBacking.setDeviceName(portGroupName);
        nicBacking.setNetwork(morNetwork);
        nic.setBacking(nicBacking);

        nic.setAddressType("Manual");
        nic.setConnectable(getVirtualDeviceConnectInfo(connected, connectOnStart));
        nic.setMacAddress(macAddress);
        nic.setKey(-contextNumber);
        return nic;
    }

    public static VirtualDevice prepareDvNicDevice(VirtualMachineMO vmMo, ManagedObjectReference morNetwork, VirtualEthernetCardType deviceType, String dvPortGroupName,
            String dvSwitchUuid, String macAddress, int contextNumber, boolean connected, boolean connectOnStart) throws Exception {

        VirtualEthernetCard nic = createVirtualEthernetCard(deviceType);

        final VirtualEthernetCardDistributedVirtualPortBackingInfo dvPortBacking = new VirtualEthernetCardDistributedVirtualPortBackingInfo();
        final DistributedVirtualSwitchPortConnection dvPortConnection = new DistributedVirtualSwitchPortConnection();

        dvPortConnection.setSwitchUuid(dvSwitchUuid);
        dvPortConnection.setPortgroupKey(morNetwork.getValue());
        dvPortBacking.setPort(dvPortConnection);
        nic.setBacking(dvPortBacking);

        nic.setAddressType("Manual");
        nic.setConnectable(getVirtualDeviceConnectInfo(connected, connectOnStart));
        nic.setMacAddress(macAddress);
        nic.setKey(-contextNumber);
        return nic;
    }

    // vmdkDatastorePath: [datastore name] vmdkFilePath
    public static VirtualDevice prepareDiskDevice(VirtualMachineMO vmMo, VirtualDisk device, int controllerKey, String vmdkDatastorePathChain[],
                                                  ManagedObjectReference morDs, int deviceNumber, int contextNumber, Long maxIops) throws Exception {
        LOGGER.debug(LogUtils.logGsonWithoutException("Trying to prepare disk device to virtual machine [%s], using the following details: Virtual device [%s], "
                + "ManagedObjectReference [%s], ControllerKey [%s], VMDK path chain [%s], DeviceNumber [%s], ContextNumber [%s] and max IOPS [%s].",
                vmMo, device, morDs, controllerKey, vmdkDatastorePathChain, deviceNumber, contextNumber, maxIops));
        assert (vmdkDatastorePathChain != null);
        assert (vmdkDatastorePathChain.length >= 1);

        VirtualDisk disk;
        VirtualDiskFlatVer2BackingInfo backingInfo;
        if (device != null) {
            disk = device;
            backingInfo = (VirtualDiskFlatVer2BackingInfo)disk.getBacking();
        } else {
            disk = new VirtualDisk();
            backingInfo = new VirtualDiskFlatVer2BackingInfo();
            backingInfo.setDatastore(morDs);
            backingInfo.setDiskMode(VirtualDiskMode.PERSISTENT.value());
            disk.setBacking(backingInfo);

            int ideControllerKey = vmMo.getIDEDeviceControllerKey();
            if (controllerKey < 0)
                controllerKey = ideControllerKey;
            if (deviceNumber < 0) {
                deviceNumber = vmMo.getNextDeviceNumber(controllerKey);
            }

            disk.setControllerKey(controllerKey);
            disk.setKey(-contextNumber);
            disk.setUnitNumber(deviceNumber);

            if (maxIops != null && maxIops > 0) {
                LOGGER.debug(LogUtils.logGsonWithoutException("Defining [%s] as the max IOPS of disk [%s].", maxIops, disk));
                StorageIOAllocationInfo storageIOAllocationInfo = new StorageIOAllocationInfo();
                storageIOAllocationInfo.setLimit(maxIops);
                disk.setStorageIOAllocation(storageIOAllocationInfo);
            }

            VirtualDeviceConnectInfo connectInfo = new VirtualDeviceConnectInfo();
            connectInfo.setConnected(true);
            connectInfo.setStartConnected(true);
            disk.setConnectable(connectInfo);
        }

        backingInfo.setFileName(vmdkDatastorePathChain[0]);
        if (vmdkDatastorePathChain.length > 1) {
            String[] parentDisks = Arrays.copyOfRange(vmdkDatastorePathChain, 1, vmdkDatastorePathChain.length);
            setParentBackingInfo(backingInfo, morDs, parentDisks);
        }

        LOGGER.debug(LogUtils.logGsonWithoutException("Prepared disk device, to attach to virtual machine [%s], has the following details: Virtual device [%s], "
                + "ManagedObjectReference [%s], ControllerKey [%s], VMDK path chain [%s], DeviceNumber [%s], ContextNumber [%s] and max IOPS [%s], is: [%s].",
                vmMo, device, morDs, controllerKey, vmdkDatastorePathChain, deviceNumber, contextNumber, maxIops, disk));
        return disk;
    }

    // vmdkDatastorePath: [datastore name] vmdkFilePath, create delta disk based on disk from template
    public static VirtualDevice prepareDiskDevice(VirtualMachineMO vmMo, int controllerKey, String vmdkDatastorePath, int sizeInMb, ManagedObjectReference morDs,
            VirtualDisk templateDisk, int deviceNumber, int contextNumber) throws Exception {

        assert (templateDisk != null);
        VirtualDeviceBackingInfo parentBacking = templateDisk.getBacking();
        assert (parentBacking != null);

        // TODO Not sure if we need to check if the disk in template and the new disk needs to share the
        // same datastore
        VirtualDisk disk = new VirtualDisk();
        if (parentBacking instanceof VirtualDiskFlatVer1BackingInfo) {
            VirtualDiskFlatVer1BackingInfo backingInfo = new VirtualDiskFlatVer1BackingInfo();
            backingInfo.setDiskMode(((VirtualDiskFlatVer1BackingInfo)parentBacking).getDiskMode());
            backingInfo.setDatastore(morDs);
            backingInfo.setFileName(vmdkDatastorePath);
            backingInfo.setParent((VirtualDiskFlatVer1BackingInfo)parentBacking);
            disk.setBacking(backingInfo);
        } else if (parentBacking instanceof VirtualDiskFlatVer2BackingInfo) {
            VirtualDiskFlatVer2BackingInfo backingInfo = new VirtualDiskFlatVer2BackingInfo();
            backingInfo.setDiskMode(((VirtualDiskFlatVer2BackingInfo)parentBacking).getDiskMode());
            backingInfo.setDatastore(morDs);
            backingInfo.setFileName(vmdkDatastorePath);
            backingInfo.setParent((VirtualDiskFlatVer2BackingInfo)parentBacking);
            disk.setBacking(backingInfo);
        } else if (parentBacking instanceof VirtualDiskRawDiskMappingVer1BackingInfo) {
            VirtualDiskRawDiskMappingVer1BackingInfo backingInfo = new VirtualDiskRawDiskMappingVer1BackingInfo();
            backingInfo.setDiskMode(((VirtualDiskRawDiskMappingVer1BackingInfo)parentBacking).getDiskMode());
            backingInfo.setDatastore(morDs);
            backingInfo.setFileName(vmdkDatastorePath);
            backingInfo.setParent((VirtualDiskRawDiskMappingVer1BackingInfo)parentBacking);
            disk.setBacking(backingInfo);
        } else if (parentBacking instanceof VirtualDiskSparseVer1BackingInfo) {
            VirtualDiskSparseVer1BackingInfo backingInfo = new VirtualDiskSparseVer1BackingInfo();
            backingInfo.setDiskMode(((VirtualDiskSparseVer1BackingInfo)parentBacking).getDiskMode());
            backingInfo.setDatastore(morDs);
            backingInfo.setFileName(vmdkDatastorePath);
            backingInfo.setParent((VirtualDiskSparseVer1BackingInfo)parentBacking);
            disk.setBacking(backingInfo);
        } else if (parentBacking instanceof VirtualDiskSparseVer2BackingInfo) {
            VirtualDiskSparseVer2BackingInfo backingInfo = new VirtualDiskSparseVer2BackingInfo();
            backingInfo.setDiskMode(((VirtualDiskSparseVer2BackingInfo)parentBacking).getDiskMode());
            backingInfo.setDatastore(morDs);
            backingInfo.setFileName(vmdkDatastorePath);
            backingInfo.setParent((VirtualDiskSparseVer2BackingInfo)parentBacking);
            disk.setBacking(backingInfo);
        } else {
            throw new Exception("Unsupported disk backing: " + parentBacking.getClass().getCanonicalName());
        }

        int ideControllerKey = vmMo.getIDEDeviceControllerKey();
        if (controllerKey < 0)
            controllerKey = ideControllerKey;
        disk.setControllerKey(controllerKey);
        if (deviceNumber < 0) {
            deviceNumber = vmMo.getNextDeviceNumber(controllerKey);
        }

        disk.setKey(-contextNumber);
        disk.setUnitNumber(deviceNumber);
        disk.setCapacityInKB(sizeInMb * 1024);

        VirtualDeviceConnectInfo connectInfo = new VirtualDeviceConnectInfo();
        connectInfo.setConnected(true);
        connectInfo.setStartConnected(true);
        disk.setConnectable(connectInfo);
        return disk;
    }

    private static void setParentBackingInfo(VirtualDiskFlatVer2BackingInfo backingInfo, ManagedObjectReference morDs, String[] parentDatastorePathList) {

        VirtualDiskFlatVer2BackingInfo parentBacking = new VirtualDiskFlatVer2BackingInfo();
        parentBacking.setDatastore(morDs);
        parentBacking.setDiskMode(VirtualDiskMode.PERSISTENT.value());

        if (parentDatastorePathList.length > 1) {
            String[] nextDatastorePathList = new String[parentDatastorePathList.length - 1];
            for (int i = 0; i < parentDatastorePathList.length - 1; i++)
                nextDatastorePathList[i] = parentDatastorePathList[i + 1];
            setParentBackingInfo(parentBacking, morDs, nextDatastorePathList);
        }
        parentBacking.setFileName(parentDatastorePathList[0]);

        backingInfo.setParent(parentBacking);
    }

    @SuppressWarnings("unchecked")
    private static void setParentBackingInfo(VirtualDiskFlatVer2BackingInfo backingInfo, Pair<String, ManagedObjectReference>[] parentDatastorePathList) {

        VirtualDiskFlatVer2BackingInfo parentBacking = new VirtualDiskFlatVer2BackingInfo();
        parentBacking.setDatastore(parentDatastorePathList[0].second());
        parentBacking.setDiskMode(VirtualDiskMode.PERSISTENT.value());

        if (parentDatastorePathList.length > 1) {
            Pair<String, ManagedObjectReference>[] nextDatastorePathList = new Pair[parentDatastorePathList.length - 1];
            for (int i = 0; i < parentDatastorePathList.length - 1; i++)
                nextDatastorePathList[i] = parentDatastorePathList[i + 1];
            setParentBackingInfo(parentBacking, nextDatastorePathList);
        }
        parentBacking.setFileName(parentDatastorePathList[0].first());

        backingInfo.setParent(parentBacking);
    }

    public static Pair<VirtualDevice, Boolean> prepareIsoDevice(VirtualMachineMO vmMo, String isoDatastorePath, ManagedObjectReference morDs, boolean connect,
            boolean connectAtBoot, int ideUnitNumber, int contextNumber) throws Exception {

        boolean newCdRom = false;
        VirtualCdrom cdRom = (VirtualCdrom)vmMo.getIsoDevice();
        if (cdRom == null) {
            newCdRom = true;
            cdRom = new VirtualCdrom();

            int ideControllerNumber = 0;
            if (ideUnitNumber < 0) {
                ideUnitNumber = vmMo.getNextIDEDeviceNumber();
            } else {
                ideControllerNumber = ideUnitNumber / DiskControllerType.ide.getMaxDeviceCount();
                ideUnitNumber %= DiskControllerType.ide.getMaxDeviceCount();
            }
            VirtualController ideController = (VirtualController) vmMo.getNthDevice(DiskControllerType.ide.getControllerReference(), ideControllerNumber);
            cdRom.setControllerKey(ideController.getKey());
            cdRom.setUnitNumber(ideUnitNumber);
            cdRom.setKey(-contextNumber);
        }

        VirtualDeviceConnectInfo cInfo = new VirtualDeviceConnectInfo();
        cInfo.setConnected(connect);
        cInfo.setStartConnected(connectAtBoot);
        cdRom.setConnectable(cInfo);

        if (isoDatastorePath != null) {
            VirtualCdromIsoBackingInfo backingInfo = new VirtualCdromIsoBackingInfo();
            backingInfo.setFileName(isoDatastorePath);
            backingInfo.setDatastore(morDs);
            cdRom.setBacking(backingInfo);
        } else {
            VirtualCdromRemotePassthroughBackingInfo backingInfo = new VirtualCdromRemotePassthroughBackingInfo();
            backingInfo.setDeviceName("");
            cdRom.setBacking(backingInfo);
        }

        return new Pair<VirtualDevice, Boolean>(cdRom, newCdRom);
    }

    public static VirtualDisk getRootDisk(VirtualDisk[] disks) {
        if (disks.length == 1)
            return disks[0];

        // TODO : for now, always return the first disk as root disk
        return disks[0];
    }

    public static ManagedObjectReference findSnapshotInTree(List<VirtualMachineSnapshotTree> snapTree, String findName) {
        assert (findName != null);

        ManagedObjectReference snapMor = null;
        if (snapTree == null)
            return snapMor;

        for (int i = 0; i < snapTree.size() && snapMor == null; i++) {
            VirtualMachineSnapshotTree node = snapTree.get(i);

            if (node.getName().equals(findName)) {
                snapMor = node.getSnapshot();
            } else {
                List<VirtualMachineSnapshotTree> childTree = node.getChildSnapshotList();
                snapMor = findSnapshotInTree(childTree, findName);
            }
        }
        return snapMor;
    }

    public static byte[] composeDiskInfo(List<Ternary<String, String, String>> diskInfo, int disksInChain, boolean includeBase) throws IOException {

        BufferedWriter out = null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();

        try {
            out = new BufferedWriter(new OutputStreamWriter(bos,"UTF-8"));

            out.write("disksInChain=" + disksInChain);
            out.newLine();

            out.write("disksInBackup=" + diskInfo.size());
            out.newLine();

            out.write("baseDiskIncluded=" + includeBase);
            out.newLine();

            int seq = disksInChain - 1;
            for (Ternary<String, String, String> item : diskInfo) {
                out.write(String.format("disk%d.fileName=%s", seq, item.first()));
                out.newLine();

                out.write(String.format("disk%d.baseFileName=%s", seq, item.second()));
                out.newLine();

                if (item.third() != null) {
                    out.write(String.format("disk%d.parentFileName=%s", seq, item.third()));
                    out.newLine();
                }
                seq--;
            }

            out.newLine();
        } finally {
            if (out != null)
                out.close();
        }

        return bos.toByteArray();
    }

    public static OptionValue[] composeVncOptions(OptionValue[] optionsToMerge, boolean enableVnc, String vncPassword, int vncPort, String keyboardLayout) {

        int numOptions = 3;
        boolean needKeyboardSetup = false;
        if (keyboardLayout != null && !keyboardLayout.isEmpty()) {
            numOptions++;
            needKeyboardSetup = true;
        }

        if (optionsToMerge != null)
            numOptions += optionsToMerge.length;

        OptionValue[] options = new OptionValue[numOptions];
        int i = 0;
        if (optionsToMerge != null) {
            for (int j = 0; j < optionsToMerge.length; j++)
                options[i++] = optionsToMerge[j];
        }

        options[i] = new OptionValue();
        options[i].setKey("RemoteDisplay.vnc.enabled");
        options[i++].setValue(enableVnc ? "true" : "false");

        options[i] = new OptionValue();
        options[i].setKey("RemoteDisplay.vnc.password");
        options[i++].setValue(vncPassword);

        options[i] = new OptionValue();
        options[i].setKey("RemoteDisplay.vnc.port");
        options[i++].setValue("" + vncPort);

        if (needKeyboardSetup) {
            options[i] = new OptionValue();
            options[i].setKey("RemoteDisplay.vnc.keymap");
            options[i++].setValue(keyboardLayout);
        }

        return options;
    }

    public static void setVmScaleUpConfig(VirtualMachineConfigSpec vmConfig, int cpuCount, int cpuSpeedMHz, int cpuReservedMhz, int memoryMB, int memoryReserveMB,
            boolean limitCpuUse) {

        // VM config for scaling up
        vmConfig.setMemoryMB((long)memoryMB);
        vmConfig.setNumCPUs(cpuCount);

        ResourceAllocationInfo cpuInfo = new ResourceAllocationInfo();
        if (limitCpuUse) {
            cpuInfo.setLimit((long)(cpuSpeedMHz * cpuCount));
        } else {
            cpuInfo.setLimit(-1L);
        }

        cpuInfo.setReservation((long)cpuReservedMhz);
        vmConfig.setCpuAllocation(cpuInfo);

        ResourceAllocationInfo memInfo = new ResourceAllocationInfo();
        memInfo.setLimit((long)memoryMB);
        memInfo.setReservation((long)memoryReserveMB);
        vmConfig.setMemoryAllocation(memInfo);

    }

    public static void setBasicVmConfig(VirtualMachineConfigSpec vmConfig, int cpuCount, int cpuSpeedMHz, int cpuReservedMhz, int memoryMB, int memoryReserveMB,
                                        String guestOsIdentifier, boolean limitCpuUse, boolean deployAsIs) {

        // VM config basics
        vmConfig.setMemoryMB((long)memoryMB);
        vmConfig.setNumCPUs(cpuCount);

        ResourceAllocationInfo cpuInfo = new ResourceAllocationInfo();
        if (limitCpuUse) {
            cpuInfo.setLimit(((long)cpuSpeedMHz * cpuCount));
        } else {
            cpuInfo.setLimit(-1L);
        }

        cpuInfo.setReservation((long)cpuReservedMhz);
        vmConfig.setCpuAllocation(cpuInfo);
        ResourceAllocationInfo memInfo = new ResourceAllocationInfo();
        memInfo.setLimit((long)memoryMB);
        memInfo.setReservation((long)memoryReserveMB);
        vmConfig.setMemoryAllocation(memInfo);

        if (!deployAsIs) {
            // Deploy as-is uses the cloned VM guest OS
            vmConfig.setGuestId(guestOsIdentifier);
        }

    }

    public static VirtualDevice prepareUSBControllerDevice() {
        LOGGER.debug("Preparing USB controller(EHCI+UHCI) device");
        VirtualUSBController usbController = new VirtualUSBController(); //EHCI+UHCI
        usbController.setEhciEnabled(true);
        usbController.setAutoConnectDevices(true);

        return usbController;
    }

    public static PerfMetricId createPerfMetricId(PerfCounterInfo counterInfo, String instance) {
        PerfMetricId metricId = new PerfMetricId();
        metricId.setCounterId(counterInfo.getKey());
        metricId.setInstance(instance);
        return metricId;
    }

    public static String getDiskDeviceFileName(VirtualDisk diskDevice) {
        VirtualDeviceBackingInfo backingInfo = diskDevice.getBacking();
        if (backingInfo instanceof VirtualDiskFlatVer2BackingInfo) {
            final String vmdkName = ((VirtualDiskFlatVer2BackingInfo)backingInfo).getFileName().replace(".vmdk", "");
            if (vmdkName.contains("/")) {
                return vmdkName.split("/", 2)[1];
            }
            return vmdkName;
        }
        return null;
    }

    public static ManagedObjectReference getDiskDeviceDatastore(VirtualDisk diskDevice) throws Exception {
        VirtualDeviceBackingInfo backingInfo = diskDevice.getBacking();
        assert (backingInfo instanceof VirtualDiskFlatVer2BackingInfo);
        return ((VirtualDiskFlatVer2BackingInfo)backingInfo).getDatastore();
    }

    public static Object getPropValue(ObjectContent oc, String name) {
        List<DynamicProperty> props = oc.getPropSet();

        for (DynamicProperty prop : props) {
            if (prop.getName().equalsIgnoreCase(name))
                return prop.getVal();
        }

        return null;
    }

    public static String getFileExtension(String fileName, String defaultExtension) {
        int pos = fileName.lastIndexOf('.');
        if (pos < 0)
            return defaultExtension;

        return fileName.substring(pos);
    }

    public static boolean isSameHost(String ipAddress, String destName) {
        // TODO : may need to do DNS lookup to compare IP address exactly
        return ipAddress.equals(destName);
    }

    public static String getExceptionMessage(Throwable e) {
        return getExceptionMessage(e, false);
    }

    public static String getExceptionMessage(Throwable e, boolean printStack) {
        //TODO: in vim 5.1, exceptions do not have a base exception class, MethodFault becomes a FaultInfo that we can only get
        // from individual exception through getFaultInfo, so we have to use reflection here to get MethodFault information.
        try {
            Class<? extends Throwable> cls = e.getClass();
            Method mth = cls.getDeclaredMethod("getFaultInfo", (Class<?>)null);
            if (mth != null) {
                Object fault = mth.invoke(e, (Object[])null);
                if (fault instanceof MethodFault) {
                    final StringWriter writer = new StringWriter();
                    writer.append("Exception: " + fault.getClass().getName() + "\n");
                    writer.append("message: " + ((MethodFault)fault).getFaultMessage() + "\n");

                    if (printStack) {
                        writer.append("stack: ");
                        e.printStackTrace(new PrintWriter(writer));
                    }
                    return writer.toString();
                }
            }
        } catch (Exception ex) {
            LOGGER.info("[ignored]"
                    + "failed to get message for exception: " + e.getLocalizedMessage());
        }

        return ExceptionUtil.toString(e, printStack);
    }

    public static VirtualMachineMO pickOneVmOnRunningHost(List<VirtualMachineMO> vmList, boolean bFirstFit) throws Exception {
        List<VirtualMachineMO> candidates = new ArrayList<VirtualMachineMO>();

        for (VirtualMachineMO vmMo : vmList) {
            HostMO hostMo = vmMo.getRunningHost();
            if (hostMo.isHyperHostConnected())
                candidates.add(vmMo);
        }

        if (candidates.size() == 0)
            return null;

        if (bFirstFit)
            return candidates.get(0);

        Random random = new Random();
        return candidates.get(random.nextInt(candidates.size()));
    }

    public static boolean isDvPortGroup(ManagedObjectReference networkMor) {
        return "DistributedVirtualPortgroup".equalsIgnoreCase(networkMor.getType());
    }

    public static boolean isFeatureLicensed(VmwareHypervisorHost hyperHost, String featureKey) throws Exception {
        boolean hotplugSupportedByLicense = false;
        String licenseName;
        LicenseAssignmentManagerMO licenseAssignmentMgrMo;

        licenseAssignmentMgrMo = hyperHost.getLicenseAssignmentManager();
        // Check if license supports the feature
        hotplugSupportedByLicense = licenseAssignmentMgrMo.isFeatureSupported(featureKey, hyperHost.getMor());
        // Fetch license name
        licenseName = licenseAssignmentMgrMo.getHostLicenseName(hyperHost.getMor());

        if (!hotplugSupportedByLicense) {
            throw new Exception("hotplug feature is not supported by license : [" + licenseName + "] assigned to host : " + hyperHost.getHyperHostName());
        }

        return hotplugSupportedByLicense;
    }

    public static String getVCenterSafeUuid(DatastoreMO dsMo) throws Exception{
        // Object name that is greater than 32 is not safe in vCenter
        String uuid = UUID.randomUUID().toString().replaceAll("-", "");
        if (dsMo.getDatastoreType().equalsIgnoreCase("VVOL")) {
            return CustomFieldConstants.CLOUD_UUID + "-" + uuid;
        }
        return uuid;
    }

    public static String getRecommendedDiskControllerFromDescriptor(GuestOsDescriptor guestOsDescriptor) throws Exception {
        String recommendedController = guestOsDescriptor.getRecommendedDiskController();

        // Bypass auto detected PVSCSI controller to use LsiLogic Parallel instead
        if (matchesDiskControllerName(DiskControllerType.pvscsi, normalizeDiskControllerName(recommendedController))) {
            return VirtualLsiLogicController.class.getSimpleName();
        }

        return recommendedController;
    }

    public static String trimSnapshotDeltaPostfix(String name) {
        String[] tokens = name.split("-");
        if (tokens.length > 1 && tokens[tokens.length - 1].matches("[0-9]{6,}")) {
            List<String> trimmedTokens = new ArrayList<String>();
            for (int i = 0; i < tokens.length - 1; i++)
                trimmedTokens.add(tokens[i]);
            return StringUtils.join(trimmedTokens, "-");
        }
        return name;
    }

    /**
     * Returns true if the provided controller type's name is "osdefault".
     */
    public static boolean isControllerOsRecommended(DiskControllerType controllerType) {
        return DiskControllerType.osdefault.toString().equals(controllerType.getName());
    }

    /**
     * Returns true if the provided controller type's bus name is "scsi".
     */
    public static boolean isControllerScsi(DiskControllerType controllerType) {
        return DiskControllerType.scsi.toString().equals(controllerType.getBusName());
    }

    public static XMLGregorianCalendar getXMLGregorianCalendar(final Date date, final int offsetSeconds) throws DatatypeConfigurationException {
        if (offsetSeconds > 0) {
            date.setTime(date.getTime() - offsetSeconds * 1000);
        }
        final GregorianCalendar gregorianCalendar = new GregorianCalendar();
        gregorianCalendar.setTime(date);
        return DatatypeFactory.newInstance().newXMLGregorianCalendar(gregorianCalendar);
    }

    public static HostMO getHostMOFromHostName(final VmwareContext context, final String hostName) {
        HostMO host = null;
        if (StringUtils.isNotBlank(hostName) && hostName.contains("@")) {
            String hostMorInfo = hostName.split("@")[0];
            if (hostMorInfo.contains(":")) {
                ManagedObjectReference morHost = new ManagedObjectReference();
                morHost.setType(hostMorInfo.split(":")[0]);
                morHost.setValue(hostMorInfo.split(":")[1]);
                host = new HostMO(context, morHost);
            }
        }
        return host;
    }

    public static UnmanagedInstanceTO getUnmanagedInstance(VmwareHypervisorHost hyperHost, VirtualMachineMO vmMo) {
        UnmanagedInstanceTO instance = null;
        try {
            instance = new UnmanagedInstanceTO();
            instance.setName(vmMo.getVmName());
            instance.setInternalCSName(vmMo.getInternalCSName());
            instance.setPath((vmMo.getPath()));
            instance.setVmwareMoref(vmMo.getMor().getValue());
            instance.setCpuCoresPerSocket(vmMo.getCoresPerSocket());
            instance.setOperatingSystemId(vmMo.getVmGuestInfo().getGuestId());
            VirtualMachineConfigSummary configSummary = vmMo.getConfigSummary();
            if (configSummary != null) {
                instance.setCpuCores(configSummary.getNumCpu());
                instance.setCpuSpeed(configSummary.getCpuReservation());
                instance.setMemory(configSummary.getMemorySizeMB());
            }
            VirtualMachineConfigInfo configInfo = vmMo.getConfigInfo();
            if (configInfo != null) {
                String firmware = configInfo.getFirmware();
                instance.setBootType(firmware.equalsIgnoreCase("efi") ? "UEFI" : "BIOS");
                VirtualMachineBootOptions bootOptions = configInfo.getBootOptions();
                String bootMode = "LEGACY";
                if (bootOptions != null && Boolean.TRUE.equals(bootOptions.isEfiSecureBootEnabled())) {
                    bootMode = "SECURE";
                }
                instance.setBootMode(bootMode);
            }

            try {
                ClusterMO clusterMo = new ClusterMO(hyperHost.getContext(), hyperHost.getHyperHostCluster());
                instance.setClusterName(clusterMo.getName());
            } catch (Exception e) {
                LOGGER.warn("Unable to get unmanaged instance cluster info, due to: " + e.getMessage());
            }

            instance.setHostName(hyperHost.getHyperHostName());
            instance.setHypervisorType(Hypervisor.HypervisorType.VMware.name());
            instance.setHostHypervisorVersion(getVmwareHostVersion(hyperHost));

            if (StringUtils.isEmpty(instance.getOperatingSystemId()) && configSummary != null) {
                instance.setOperatingSystemId(configSummary.getGuestId());
            }
            VirtualMachineGuestOsIdentifier osIdentifier = VirtualMachineGuestOsIdentifier.OTHER_GUEST;
            try {
                osIdentifier = VirtualMachineGuestOsIdentifier.fromValue(instance.getOperatingSystemId());
            } catch (IllegalArgumentException iae) {
                if (StringUtils.isNotEmpty(instance.getOperatingSystemId()) && instance.getOperatingSystemId().contains("64")) {
                    osIdentifier = VirtualMachineGuestOsIdentifier.OTHER_GUEST_64;
                }
            }
            instance.setOperatingSystem(vmMo.getGuestInfo().getGuestFullName());
            if (StringUtils.isEmpty(instance.getOperatingSystem()) && configSummary != null) {
                instance.setOperatingSystem(configSummary.getGuestFullName());
            }
            UnmanagedInstanceTO.PowerState powerState = UnmanagedInstanceTO.PowerState.PowerUnknown;
            if (vmMo.getPowerState().toString().equalsIgnoreCase("POWERED_ON")) {
                powerState = UnmanagedInstanceTO.PowerState.PowerOn;
                instance.setCpuSpeed(vmMo.getRuntimeInfo().getMaxCpuUsage() / instance.getCpuCores());
            }
            if (vmMo.getPowerState().toString().equalsIgnoreCase("POWERED_OFF")) {
                powerState = UnmanagedInstanceTO.PowerState.PowerOff;
            }
            instance.setPowerState(powerState);
            instance.setDisks(getUnmanageInstanceDisks(vmMo));
            instance.setNics(getUnmanageInstanceNics(hyperHost, vmMo));
        } catch (Exception e) {
            LOGGER.error("Unable to retrieve unmanaged instance info, due to: " + e.getMessage());
        }
        return instance;
    }

    protected static String getVmwareHostVersion(VmwareHypervisorHost hyperHost) {
        if (hyperHost instanceof HostMO) {
            try {
                return ((HostMO) hyperHost).getProductVersion();
            } catch (Exception e) {
                LOGGER.warn("Unable to get unmanaged instance host version, due to: " + e.getMessage(), e);
            }
        }
        return null;
    }

    protected static List<UnmanagedInstanceTO.Disk> getUnmanageInstanceDisks(VirtualMachineMO vmMo) {
        List<UnmanagedInstanceTO.Disk> instanceDisks = new ArrayList<>();
        VirtualDisk[] disks = null;
        try {
            disks = vmMo.getAllDiskDevice();
        } catch (Exception e) {
            LOGGER.info("Unable to retrieve unmanaged instance disks. " + e.getMessage());
        }
        if (disks != null) {
            for (VirtualDevice diskDevice : disks) {
                try {
                    if (diskDevice instanceof VirtualDisk) {
                        UnmanagedInstanceTO.Disk instanceDisk = new UnmanagedInstanceTO.Disk();
                        VirtualDisk disk = (VirtualDisk) diskDevice;
                        instanceDisk.setDiskId(disk.getDiskObjectId());
                        instanceDisk.setLabel(disk.getDeviceInfo() != null ? disk.getDeviceInfo().getLabel() : "");
                        instanceDisk.setFileBaseName(vmMo.getVmdkFileBaseName(disk));
                        instanceDisk.setImagePath(getAbsoluteVmdkFile(disk));
                        instanceDisk.setCapacity(disk.getCapacityInBytes());
                        instanceDisk.setPosition(diskDevice.getUnitNumber());
                        DatastoreFile file = new DatastoreFile(getAbsoluteVmdkFile(disk));
                        if (StringUtils.isNoneEmpty(file.getFileBaseName(), file.getDatastoreName())) {
                            VirtualMachineDiskInfo diskInfo = vmMo.getDiskInfoBuilder().getDiskInfoByBackingFileBaseName(file.getFileBaseName(), file.getDatastoreName());
                            instanceDisk.setChainInfo(GsonHelper.getGsonLogger().toJson(diskInfo));
                        }
                        for (VirtualDevice device : vmMo.getAllDeviceList()) {
                            if (diskDevice.getControllerKey() != device.getKey()) {
                                continue;
                            }
                            try {
                                DiskControllerType diskController = VmwareHelper.getDiskControllerType(null, device.getClass().getName());
                                instanceDisk.setController(diskController.getName());
                                instanceDisk.setControllerUnit(((VirtualController) device).getBusNumber());
                            } catch (CloudRuntimeException e) {
                                LOGGER.debug("Unable to find a disk controller type for class [{}]; defaulting disk controller to 'none'.", device.getClass().getName());
                                instanceDisk.setController(DiskControllerType.none.toString());
                            }
                            break;
                        }
                        if (disk.getBacking() instanceof VirtualDeviceFileBackingInfo) {
                            VirtualDeviceFileBackingInfo diskBacking = (VirtualDeviceFileBackingInfo) disk.getBacking();
                            ManagedObjectReference morDs = diskBacking.getDatastore();
                            DatastoreInfo info = (DatastoreInfo)vmMo.getContext().getVimClient().getDynamicProperty(diskBacking.getDatastore(), "info");
                            if (info instanceof NasDatastoreInfo) {
                                NasDatastoreInfo dsInfo = (NasDatastoreInfo) info;
                                instanceDisk.setDatastoreName(dsInfo.getName());
                                if (dsInfo.getNas() != null) {
                                    instanceDisk.setDatastoreHost(dsInfo.getNas().getRemoteHost());
                                    instanceDisk.setDatastorePath(dsInfo.getNas().getRemotePath());
                                    instanceDisk.setDatastoreType(dsInfo.getNas().getType());
                                }
                            } else {
                                instanceDisk.setDatastoreName(info.getName());
                            }
                        }
                        LOGGER.info(vmMo.getName() + " " + disk.getDeviceInfo().getLabel() + " " + disk.getDeviceInfo().getSummary() + " " + disk.getDiskObjectId() + " " + disk.getCapacityInKB() + " " + instanceDisk.getController());
                        instanceDisks.add(instanceDisk);
                    }
                } catch (Exception e) {
                    LOGGER.info("Unable to retrieve unmanaged instance disk info. " + e.getMessage());
                }
            }
            Collections.sort(instanceDisks, new Comparator<UnmanagedInstanceTO.Disk>() {
                @Override
                public int compare(final UnmanagedInstanceTO.Disk disk1, final UnmanagedInstanceTO.Disk disk2) {
                    return extractInt(disk1) - extractInt(disk2);
                }

                int extractInt(UnmanagedInstanceTO.Disk disk) {
                    String num = disk.getLabel().replaceAll("\\D", "");
                    // return 0 if no digits found
                    return num.isEmpty() ? 0 : Integer.parseInt(num);
                }
            });
        }
        return instanceDisks;
    }

    private static List<UnmanagedInstanceTO.Nic> getUnmanageInstanceNics(VmwareHypervisorHost hyperHost, VirtualMachineMO vmMo) {
        List<UnmanagedInstanceTO.Nic> instanceNics = new ArrayList<>();

        HashMap<String, List<String>> guestNicMacIPAddressMap = new HashMap<>();
        HashMap<String, List<String>> guestNicMacIpv4CidrMap = new HashMap<>();
        List<String> guestDnsServers = new ArrayList<>();
        List<String> guestDefaultGateways = new ArrayList<>();
        try {
            GuestInfo guestInfo = vmMo.getGuestInfo();
            if (guestInfo.getToolsStatus() == VirtualMachineToolsStatus.TOOLS_OK) {
                for (GuestNicInfo nicInfo: guestInfo.getNet()) {
                    if (CollectionUtils.isNotEmpty(nicInfo.getIpAddress())) {
                        List<String> ipAddresses = new ArrayList<>();
                        for (String ipAddress : nicInfo.getIpAddress()) {
                            if (NetUtils.isValidIp4(ipAddress)) {
                                ipAddresses.add(ipAddress);
                            }
                        }
                        guestNicMacIPAddressMap.put(nicInfo.getMacAddress(), ipAddresses);
                    }
                    // The plain ipAddress list carries no prefix; ipConfig has address plus
                    // prefix length, which static-IP preservation needs for the subnet.
                    if (nicInfo.getIpConfig() != null && CollectionUtils.isNotEmpty(nicInfo.getIpConfig().getIpAddress())) {
                        List<String> cidrs = new ArrayList<>();
                        for (NetIpConfigInfoIpAddress configuredAddress : nicInfo.getIpConfig().getIpAddress()) {
                            if (configuredAddress.getIpAddress() != null && NetUtils.isValidIp4(configuredAddress.getIpAddress())) {
                                cidrs.add(configuredAddress.getIpAddress() + "/" + configuredAddress.getPrefixLength());
                            }
                        }
                        if (!cidrs.isEmpty()) {
                            guestNicMacIpv4CidrMap.put(nicInfo.getMacAddress(), cidrs);
                        }
                    }
                }
                // Default gateways and DNS servers are reported per IP stack rather than per
                // NIC; each NIC gets the gateway inside one of its subnets further below.
                if (CollectionUtils.isNotEmpty(guestInfo.getIpStack())) {
                    for (GuestStackInfo stackInfo : guestInfo.getIpStack()) {
                        if (stackInfo.getIpRouteConfig() != null && CollectionUtils.isNotEmpty(stackInfo.getIpRouteConfig().getIpRoute())) {
                            for (NetIpRouteConfigInfoIpRoute route : stackInfo.getIpRouteConfig().getIpRoute()) {
                                if ("0.0.0.0".equals(route.getNetwork()) && route.getPrefixLength() == 0
                                        && route.getGateway() != null && route.getGateway().getIpAddress() != null
                                        && NetUtils.isValidIp4(route.getGateway().getIpAddress())
                                        && !guestDefaultGateways.contains(route.getGateway().getIpAddress())) {
                                    guestDefaultGateways.add(route.getGateway().getIpAddress());
                                }
                            }
                        }
                        if (stackInfo.getDnsConfig() != null && CollectionUtils.isNotEmpty(stackInfo.getDnsConfig().getIpAddress())) {
                            for (String dnsServer : stackInfo.getDnsConfig().getIpAddress()) {
                                if (NetUtils.isValidIp4(dnsServer) && !guestDnsServers.contains(dnsServer)) {
                                    guestDnsServers.add(dnsServer);
                                }
                            }
                        }
                    }
                }
            } else {
                LOGGER.info(String.format("Unable to retrieve guest nics for instance: %s from VMware tools as tools status: %s", vmMo.getName(), guestInfo.getToolsStatus().toString()));
            }
        } catch (Exception e) {
            LOGGER.info("Unable to retrieve guest nics for instance from VMware tools. " + e.getMessage());
        }
        VirtualDevice[] nics = null;
        try {
            nics = vmMo.getNicDevices();
        } catch (Exception e) {
            LOGGER.info("Unable to retrieve unmanaged instance nics. " + e.getMessage());
        }
        if (nics != null) {
            for (VirtualDevice nic : nics) {
                try {
                    VirtualEthernetCard ethCardDevice = (VirtualEthernetCard) nic;
                    LOGGER.error(nic.getClass().getCanonicalName() + " " + nic.getBacking().getClass().getCanonicalName() + " " + ethCardDevice.getMacAddress());
                    UnmanagedInstanceTO.Nic instanceNic = new UnmanagedInstanceTO.Nic();
                    instanceNic.setNicId(ethCardDevice.getDeviceInfo().getLabel());
                    if (ethCardDevice instanceof VirtualPCNet32) {
                        instanceNic.setAdapterType(VirtualEthernetCardType.PCNet32.toString());
                    } else if (ethCardDevice instanceof VirtualVmxnet2) {
                        instanceNic.setAdapterType(VirtualEthernetCardType.Vmxnet2.toString());
                    } else if (ethCardDevice instanceof VirtualVmxnet3) {
                        instanceNic.setAdapterType(VirtualEthernetCardType.Vmxnet3.toString());
                    } else {
                        instanceNic.setAdapterType(VirtualEthernetCardType.E1000.toString());
                    }
                    instanceNic.setMacAddress(ethCardDevice.getMacAddress());
                    if (guestNicMacIPAddressMap.containsKey(instanceNic.getMacAddress())) {
                        instanceNic.setIpAddress(guestNicMacIPAddressMap.get(instanceNic.getMacAddress()));
                    }
                    if (guestNicMacIpv4CidrMap.containsKey(instanceNic.getMacAddress())) {
                        List<String> nicCidrs = guestNicMacIpv4CidrMap.get(instanceNic.getMacAddress());
                        instanceNic.setIpv4Cidrs(nicCidrs);
                        // Attach the default gateway that lives inside one of this NIC's subnets;
                        // gateways of other NICs' subnets do not apply to this NIC.
                        for (String gateway : guestDefaultGateways) {
                            boolean matchesNicSubnet = nicCidrs.stream().anyMatch(cidr -> NetUtils.isIpWithInCidrRange(gateway, cidr));
                            if (matchesNicSubnet) {
                                instanceNic.setIpv4Gateway(gateway);
                                break;
                            }
                        }
                        if (!guestDnsServers.isEmpty()) {
                            instanceNic.setDnsServers(new ArrayList<>(guestDnsServers));
                        }
                    }
                    if (ethCardDevice.getSlotInfo() != null) {
                        instanceNic.setPciSlot(ethCardDevice.getSlotInfo().toString());
                    }
                    VirtualDeviceBackingInfo backing = ethCardDevice.getBacking();
                    if (backing instanceof VirtualEthernetCardDistributedVirtualPortBackingInfo) {
                        VirtualEthernetCardDistributedVirtualPortBackingInfo backingInfo = (VirtualEthernetCardDistributedVirtualPortBackingInfo) backing;
                        DistributedVirtualSwitchPortConnection port = backingInfo.getPort();
                        String portKey = port.getPortKey();
                        String portGroupKey = port.getPortgroupKey();
                        String dvSwitchUuid = port.getSwitchUuid();

                        LOGGER.debug("NIC " + nic.toString() + " is connected to dvSwitch " + dvSwitchUuid + " pg " + portGroupKey + " port " + portKey);

                        ManagedObjectReference dvSwitchManager = vmMo.getContext().getVimClient().getServiceContent().getDvSwitchManager();
                        ManagedObjectReference dvSwitch = vmMo.getContext().getVimClient().getService().queryDvsByUuid(dvSwitchManager, dvSwitchUuid);

                        // Get all ports
                        DistributedVirtualSwitchPortCriteria criteria = new DistributedVirtualSwitchPortCriteria();
                        criteria.setInside(true);
                        criteria.getPortgroupKey().add(portGroupKey);
                        List<DistributedVirtualPort> dvPorts = vmMo.getContext().getVimClient().getService().fetchDVPorts(dvSwitch, criteria);

                        for (DistributedVirtualPort dvPort : dvPorts) {
                            // Find the port for this NIC by portkey
                            if (portKey.equals(dvPort.getKey())) {
                                VMwareDVSPortSetting settings = (VMwareDVSPortSetting) dvPort.getConfig().getSetting();
                                if (settings.getVlan() instanceof VmwareDistributedVirtualSwitchVlanIdSpec) {
                                    VmwareDistributedVirtualSwitchVlanIdSpec vlanId = (VmwareDistributedVirtualSwitchVlanIdSpec) settings.getVlan();
                                    LOGGER.trace("Found port " + dvPort.getKey() + " with vlan " + vlanId.getVlanId());
                                    if (vlanId.getVlanId() > 0 && vlanId.getVlanId() < 4095) {
                                        instanceNic.setVlan(vlanId.getVlanId());
                                    }
                                } else if (settings.getVlan() instanceof VmwareDistributedVirtualSwitchPvlanSpec) {
                                    VmwareDistributedVirtualSwitchPvlanSpec pvlanSpec = (VmwareDistributedVirtualSwitchPvlanSpec) settings.getVlan();
                                    LOGGER.trace("Found port " + dvPort.getKey() + " with pvlan " + pvlanSpec.getPvlanId());
                                    if (pvlanSpec.getPvlanId() > 0 && pvlanSpec.getPvlanId() < 4095) {
                                        DistributedVirtualSwitchMO dvSwitchMo = new DistributedVirtualSwitchMO(vmMo.getContext(), dvSwitch);
                                        Pair<Integer, HypervisorHostHelper.PvlanType> vlanDetails = dvSwitchMo.retrieveVlanFromPvlan(pvlanSpec.getPvlanId(), dvSwitch);
                                        if (vlanDetails != null && vlanDetails.first() != null && vlanDetails.second() != null) {
                                            instanceNic.setVlan(vlanDetails.first());
                                            instanceNic.setPvlan(pvlanSpec.getPvlanId());
                                            instanceNic.setPvlanType(vlanDetails.second().toString());
                                        }
                                    }
                                }
                                break;
                            }
                        }
                    } else if (backing instanceof VirtualEthernetCardNetworkBackingInfo) {
                        VirtualEthernetCardNetworkBackingInfo backingInfo = (VirtualEthernetCardNetworkBackingInfo) backing;
                        instanceNic.setNetwork(backingInfo.getDeviceName());
                        if (hyperHost instanceof HostMO) {
                            HostMO hostMo = (HostMO) hyperHost;
                            HostPortGroupSpec portGroupSpec = hostMo.getHostPortGroupSpec(backingInfo.getDeviceName());
                            instanceNic.setVlan(portGroupSpec.getVlanId());
                        }
                    }
                    instanceNics.add(instanceNic);
                } catch (Exception e) {
                    LOGGER.info("Unable to retrieve unmanaged instance nic info. " + e.getMessage());
                }
            }
            Collections.sort(instanceNics, new Comparator<UnmanagedInstanceTO.Nic>() {
                @Override
                public int compare(final UnmanagedInstanceTO.Nic nic1, final UnmanagedInstanceTO.Nic nic2) {
                    return extractInt(nic1) - extractInt(nic2);
                }

                int extractInt(UnmanagedInstanceTO.Nic nic) {
                    String num = nic.getNicId().replaceAll("\\D", "");
                    // return 0 if no digits found
                    return num.isEmpty() ? 0 : Integer.parseInt(num);
                }
            });
        }
        return  instanceNics;
    }

    public static String getAbsoluteVmdkFile(VirtualDisk disk) {
        String vmdkAbsFile = null;
        VirtualDeviceBackingInfo backingInfo = disk.getBacking();
        if (backingInfo instanceof VirtualDiskFlatVer2BackingInfo) {
            VirtualDiskFlatVer2BackingInfo diskBackingInfo = (VirtualDiskFlatVer2BackingInfo) backingInfo;
            vmdkAbsFile = diskBackingInfo.getFileName();
        }
        return vmdkAbsFile;
    }

    /**
     * Returns a disk controller type that has the provided name or the provided controller reference.
     * @throws CloudRuntimeException if there is no configured disk controller matching the provided params.
     */
    public static DiskControllerType getDiskControllerType(String name, String controllerReference) {
        String normalizedName = normalizeDiskControllerName(name);
        for (DiskControllerType controllerType : getAllSupportedDiskControllerTypes()) {
            if (matchesDiskControllerName(controllerType, normalizedName) || matchesDiskControllerReference(controllerType, controllerReference)) {
                return controllerType;
            }
        }
        LOGGER.debug("No corresponding disk controller type found for name [{}] and controller reference [{}].", name, controllerReference);
        throw new CloudRuntimeException("Specified disk controller is invalid.");
    }

    private static String normalizeDiskControllerName(String name) {
        if (name == null) {
            return null;
        }
        String lowerCaseName = name.toLowerCase(Locale.ROOT);
        if (lowerCaseName.equals("lsilogicsas")) {
            return DiskControllerType.lsisas1068.getName();
        }
        if (lowerCaseName.equals("virtualscsi")) {
            return DiskControllerType.pvscsi.getName();
        }
        return name;
    }

    private static boolean matchesDiskControllerName(DiskControllerType controllerType, String name) {
        if (name == null) {
            return false;
        }
        if (controllerType.getName().equalsIgnoreCase(name)) {
            return true;
        }
        String controllerClassName = getSimpleClassName(controllerType.getControllerReference());
        return controllerClassName != null && controllerClassName.equalsIgnoreCase(getSimpleClassName(name));
    }

    private static boolean matchesDiskControllerReference(DiskControllerType controllerType, String controllerReference) {
        if (controllerReference == null || controllerType.getControllerReference() == null) {
            return false;
        }
        String typeReference = controllerType.getControllerReference();
        return typeReference.equalsIgnoreCase(controllerReference)
                || getSimpleClassName(typeReference).equalsIgnoreCase(getSimpleClassName(controllerReference));
    }

    private static String getSimpleClassName(String className) {
        if (className == null) {
            return null;
        }
        int lastDotIndex = className.lastIndexOf('.');
        return lastDotIndex < 0 ? className : className.substring(lastDotIndex + 1);
    }

    public static List<DiskControllerType> getAllSupportedDiskControllerTypes() {
        return DiskControllerType.getSupportedDiskControllerTypes();
    }

    public static List<DiskControllerType> getAllSupportedDiskControllerTypesExceptOsDefault() {
        return getAllSupportedDiskControllerTypes().stream()
                .filter(c -> !isControllerOsRecommended(c))
                .collect(Collectors.toList());
    }

    /**
     * Returns a set containing the disk controllers an instance should have based on the provided params.
     * @param controllerInfo pair containing the root disk and data disk controllers, respectively.
     * @param isSystemVm if true, only the root disk controller is required; otherwise, both controllers are required.
     */
    public static Set<DiskControllerType> getRequiredDiskControllers(Pair<DiskControllerType, DiskControllerType> controllerInfo,
                                                                          boolean isSystemVm) {
        Set<DiskControllerType> requiredDiskControllers = new HashSet<>();
        requiredDiskControllers.add(controllerInfo.first());
        if (!isSystemVm) {
            requiredDiskControllers.add(controllerInfo.second());
        }
        return requiredDiskControllers;
    }

    /**
     * Validates if the provided disk controllers are supported by the provided virtual hardware version.
     * @throws CloudRuntimeException if one of the disk controllers requires a greater virtual hardware version.
     */
    public static void validateDiskControllersHardwareVersion(Set<DiskControllerType> requiredDiskControllers, int hardwareVersion) {
        List<DiskControllerType> unsupportedDiskControllers = new ArrayList<>();
        for (DiskControllerType diskController : requiredDiskControllers) {
            if (diskController.getMinHardwareVersion() == null) {
                continue;
            }
            int requiredVersion = Integer.parseInt(diskController.getMinHardwareVersion());
            if (hardwareVersion < requiredVersion) {
                unsupportedDiskControllers.add(diskController);
            }
        }

        if (!unsupportedDiskControllers.isEmpty()) {
            String names = unsupportedDiskControllers.stream().map(DiskControllerType::getName).collect(Collectors.joining(", "));
            LOGGER.debug("Virtual hardware version [{}] does not support disk controllers [{}].", hardwareVersion, names);
            throw new CloudRuntimeException(String.format("Disk controllers [%s] are not supported by virtual hardware version [%s].", names, hardwareVersion));
        }
    }

    /**
     * Instructs the provided <code>VirtualMachineConfigSpec</code> to create the disk controllers contained in <code>requiredDiskControllers</code>.
     * @param isSystemVm if true, only one disk controller of each type will be created; otherwise, the maximum amount of each controller will be created.
     * @throws Exception if a disk controller type has an invalid controller reference.
     */
    public static void addDiskControllersToVmConfigSpec(VirtualMachineConfigSpec vmConfigSpec, Set<DiskControllerType> requiredDiskControllers,
                                                        boolean isSystemVm) throws Exception {
        int currentKey = -1;

        for (DiskControllerType diskController : requiredDiskControllers) {
            if (diskController.getControllerReference() == null) {
                throw new CloudRuntimeException(String.format("Disk controller type [%s] cannot be used to create controllers.", diskController.getName()));
            }
            Class<?> controllerClass = Class.forName(diskController.getControllerReference());
            if (controllerClass == VirtualIDEController.class) {
                continue;
            }
            for (int bus = 0; bus < diskController.getMaxControllerCount(); bus++) {
                VirtualController controller = (VirtualController) controllerClass.getDeclaredConstructor().newInstance();
                controller.setBusNumber(bus);
                controller.setKey(currentKey);
                currentKey--;

                if (controller instanceof VirtualSCSIController) {
                    ((VirtualSCSIController) controller).setSharedBus(VirtualSCSISharing.NO_SHARING);
                }

                VirtualDeviceConfigSpec controllerConfigSpec = new VirtualDeviceConfigSpec();
                controllerConfigSpec.setDevice(controller);
                controllerConfigSpec.setOperation(VirtualDeviceConfigSpecOperation.ADD);
                vmConfigSpec.getDeviceChange().add(controllerConfigSpec);

                if (isSystemVm) {
                    break;
                }
            }
        }
    }

    /**
     * Based on an instance's <code>rootDiskController</code> and <code>dataDiskController</code> details, returns a pair
     * containing the disk controller types that should be used for root disk and the data disks, respectively.
     * @param isSystemVm if true, the root disk controller detail will be ignored, and the chosen root disk controller will be <code>lsilogic</code>.
     */
    public static Pair<DiskControllerType, DiskControllerType> getDiskControllersFromVmSettings(String rootDiskControllerDetail,
                                                                                                          String dataDiskControllerDetail,
                                                                                                          boolean isSystemVm) {
        String updatedRootDiskControllerDetail = isSystemVm ? DiskControllerType.lsilogic.toString() : ObjectUtils.defaultIfNull(rootDiskControllerDetail, DiskControllerType.osdefault.toString());
        String updatedDataDiskControllerDetail = ObjectUtils.defaultIfNull(dataDiskControllerDetail, isSystemVm ? updatedRootDiskControllerDetail : DiskControllerType.osdefault.toString());

        DiskControllerType specifiedRootDiskController = getDiskControllerType(updatedRootDiskControllerDetail, null);
        DiskControllerType specifiedDataDiskController = getDiskControllerType(updatedDataDiskControllerDetail, null);

        return new Pair<>(specifiedRootDiskController, specifiedDataDiskController);
    }

    /**
     * Based on an instance's <code>rootDiskController</code> and <code>dataDiskController</code> details, returns a pair
     * containing the disk controllers that should be used for root disk and the data disks, respectively.
     * @param controllerInfo pair containing the root disk and data disk controllers, respectively.
     * @param vmMo virtual machine to derive the recommended disk controllers from. If not null, <code>host</code> and <code>guestOsIdentifier</code> will be ignored.
     * @param host host to derive the recommended disk controllers from. Must be provided with <code>guestOsIdentifier</code>.
     * @param guestOsIdentifier used to derive the recommended disk controllers from the host.
     * @throws Exception if no disk controller type matching the recommended disk controller exists.
     */
    public static Pair<DiskControllerType, DiskControllerType> chooseDiskControllers(Pair<DiskControllerType, DiskControllerType> controllerInfo,
                                                                                               VirtualMachineMO vmMo,
                                                                                               VmwareHypervisorHost host,
                                                                                               String guestOsIdentifier) throws Exception {
        DiskControllerType convertedRootDiskController = controllerInfo.first();
        DiskControllerType convertedDataDiskController = controllerInfo.second();
        if (isControllerOsRecommended(convertedRootDiskController) || isControllerOsRecommended(convertedDataDiskController)) {
            String recommendedDiskControllerClassName = vmMo != null ? vmMo.getRecommendedDiskController(null) : host.getRecommendedDiskController(guestOsIdentifier);
            String normalizedRecommendedDiskControllerName = normalizeDiskControllerName(recommendedDiskControllerClassName);
            DiskControllerType recommendedDiskController = getAllSupportedDiskControllerTypesExceptOsDefault().stream()
                    .filter(c -> matchesDiskControllerName(c, normalizedRecommendedDiskControllerName))
                    .findFirst()
                    .orElseThrow(() -> new CloudRuntimeException("Recommended disk controller is not supported."));

            if (isControllerOsRecommended(convertedRootDiskController)) {
                convertedRootDiskController = recommendedDiskController;
            }

            if (isControllerOsRecommended(convertedDataDiskController)) {
                convertedDataDiskController = recommendedDiskController;
            }
        }

        if (convertedRootDiskController.getBusName().equals(convertedDataDiskController.getBusName())) {
            LOGGER.debug("Root and data disk controllers share the same bus type; therefore, we will only use the controllers specified for the root disk.");
            return new Pair<>(convertedRootDiskController, convertedRootDiskController);
        }

        return new Pair<>(convertedRootDiskController, convertedDataDiskController);
    }

    /**
     * Identifies whether the disk is a root or data disk, and returns the controller from the provided pair that should
     * be used for the disk.
     * @param controllerInfo pair containing the root disk and data disk controllers, respectively.
     */
    public static DiskControllerType getControllerBasedOnDiskType(Pair<DiskControllerType, DiskControllerType> controllerInfo,
                                                                       DiskTO disk) {
        if (disk.getType() == Volume.Type.ROOT || disk.getDiskSeq() == 0) {
            LOGGER.debug("Choosing disk controller [{}] for the root disk.", controllerInfo.first());
            return controllerInfo.first();
        }
        LOGGER.debug("Choosing disk controller [{}] for the data disks.", controllerInfo.second());
        return controllerInfo.second();
    }
}
