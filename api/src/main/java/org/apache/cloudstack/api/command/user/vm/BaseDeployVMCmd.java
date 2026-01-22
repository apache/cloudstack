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
package org.apache.cloudstack.api.command.user.vm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nonnull;

import org.apache.cloudstack.acl.RoleType;
import org.apache.cloudstack.affinity.AffinityGroupResponse;
import org.apache.cloudstack.api.ACL;
import org.apache.cloudstack.api.ApiArgValidator;
import org.apache.cloudstack.api.ApiCommandResourceType;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiConstants.IoDriverPolicy;
import org.apache.cloudstack.api.BaseAsyncCreateCustomIdCmd;
import org.apache.cloudstack.api.CancellableCmd;
import org.apache.cloudstack.api.Parameter;
import org.apache.cloudstack.api.command.user.UserCmd;
import org.apache.cloudstack.api.response.DiskOfferingResponse;
import org.apache.cloudstack.api.response.DomainResponse;
import org.apache.cloudstack.api.response.HostResponse;
import org.apache.cloudstack.api.response.KMSKeyResponse;
import org.apache.cloudstack.api.response.NetworkResponse;
import org.apache.cloudstack.api.response.ProjectResponse;
import org.apache.cloudstack.api.response.SecurityGroupResponse;
import org.apache.cloudstack.api.response.UserDataResponse;
import org.apache.cloudstack.api.response.ZoneResponse;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.kms.KMSKey;
import org.apache.cloudstack.error.Exceptions;
import org.apache.cloudstack.vm.lease.VMLeaseManager;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.StringUtils;

import com.cloud.agent.api.LogLevel;
import com.cloud.event.EventTypes;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.network.Network;
import com.cloud.network.Network.IpAddresses;
import com.cloud.network.NetworkService;
import com.cloud.offering.DiskOffering;
import com.cloud.template.VirtualMachineTemplate;
import com.cloud.user.Account;
import com.cloud.utils.net.Dhcp;
import com.cloud.utils.net.NetUtils;
import com.cloud.vm.VmDetailConstants;
import com.cloud.vm.VmDiskInfo;

public abstract class BaseDeployVMCmd extends BaseAsyncCreateCustomIdCmd implements SecurityGroupAction, UserCmd, CancellableCmd {

    private static final String s_name = "deployvirtualmachineresponse";

    /////////////////////////////////////////////////////
    //////////////// API parameters /////////////////////
    /////////////////////////////////////////////////////

    @Parameter(name = ApiConstants.ZONE_ID, type = CommandType.UUID, entityType = ZoneResponse.class, required = true, description = "availability zone for the virtual machine")
    protected Long zoneId;

    @Parameter(name = ApiConstants.NAME, type = CommandType.STRING, description = "host name for the virtual machine", validations = {ApiArgValidator.RFCComplianceDomainName})
    protected String name;

    @Parameter(name = ApiConstants.DISPLAY_NAME, type = CommandType.STRING, description = "an optional user generated name for the virtual machine")
    protected String displayName;

    @Parameter(name=ApiConstants.PASSWORD, type=CommandType.STRING, description="The password of the virtual machine. If null, a random password will be generated for the VM.",
            since="4.19.0.0")
    protected String password;

    //Owner information
    @Parameter(name = ApiConstants.ACCOUNT, type = CommandType.STRING, description = "an optional account for the virtual machine. Must be used with domainId.")
    protected String accountName;

    @Parameter(name = ApiConstants.DOMAIN_ID, type = CommandType.UUID, entityType = DomainResponse.class, description = "an optional domainId for the virtual machine. If the account parameter is used, domainId must also be used. If account is NOT provided then virtual machine will be assigned to the caller account and domain.")
    protected Long domainId;

    //Network information
    //@ACL(accessType = AccessType.UseEntry)
    @Parameter(name = ApiConstants.NETWORK_IDS, type = CommandType.LIST, collectionType = CommandType.UUID, entityType = NetworkResponse.class, description = "list of network ids used by virtual machine. Can't be specified with ipToNetworkList parameter")
    protected List<Long> networkIds;

    @Parameter(name = ApiConstants.BOOT_TYPE, type = CommandType.STRING, required = false, description = "Guest VM Boot option either custom[UEFI] or default boot [BIOS]. Not applicable with VMware if the template is marked as deploy-as-is, as we honour what is defined in the template.", since = "4.14.0.0")
    protected String bootType;

    @Parameter(name = ApiConstants.BOOT_MODE, type = CommandType.STRING, required = false, description = "Boot Mode [Legacy] or [Secure] Applicable when Boot Type Selected is UEFI, otherwise Legacy only for BIOS. Not applicable with VMware if the template is marked as deploy-as-is, as we honour what is defined in the template.", since = "4.14.0.0")
    protected String bootMode;

    @Parameter(name = ApiConstants.BOOT_INTO_SETUP, type = CommandType.BOOLEAN, required = false, description = "Boot into hardware setup or not (ignored if startVm = false, only valid for vmware)", since = "4.15.0.0")
    private Boolean bootIntoSetup;

    //DataDisk information
    @ACL
    @Parameter(name = ApiConstants.DISK_OFFERING_ID, type = CommandType.UUID, entityType = DiskOfferingResponse.class, description = "the ID of the disk offering for the virtual machine. If the template is of ISO format,"
            + " the diskOfferingId is for the root disk volume. Otherwise this parameter is used to indicate the "
            + "offering for the data disk volume. If the templateId parameter passed is from a Template object,"
            + " the diskOfferingId refers to a DATA Disk Volume created. If the templateId parameter passed is "
            + "from an ISO object, the diskOfferingId refers to a ROOT Disk Volume created.")
    private Long diskOfferingId;

    @Parameter(name = ApiConstants.SIZE, type = CommandType.LONG, description = "the arbitrary size for the DATADISK volume. Mutually exclusive with diskOfferingId")
    private Long size;

    @Parameter(name = ApiConstants.ROOT_DISK_SIZE,
            type = CommandType.LONG,
            description = "Optional field to resize root disk on deploy. Value is in GB. Only applies to template-based deployments. Analogous to details[0].rootdisksize, which takes precedence over this parameter if both are provided",
            since = "4.4")
    private Long rootdisksize;

    @ACL
    @Parameter(name = ApiConstants.ROOT_DISK_KMS_KEY_ID,
            type = CommandType.UUID,
            entityType = KMSKeyResponse.class,
            description = "ID of the KMS Key to use for root disk encryption",
            since = "4.23.0")
    private Long rootDiskKmsKeyId;

    @Parameter(name = ApiConstants.DATADISKS_DETAILS,
            type = CommandType.MAP,
            since = "4.21.0",
            description = "Disk offering details for creating multiple data volumes. Mutually exclusive with diskOfferingId." +
                    " Example: datadisksdetails[0].diskofferingid=a2a73a84-19db-4852-8930-dfddef053341&datadisksdetails[0].size=10&datadisksdetails[0].miniops=100&datadisksdetails[0].maxiops=200&datadisksdetails[0].kmskeyid=<uuid>")
    private Map dataDisksDetails;

    @Parameter(name = ApiConstants.GROUP, type = CommandType.STRING, description = "an optional group for the virtual machine")
    private String group;

    @Parameter(name = ApiConstants.HYPERVISOR, type = CommandType.STRING, description = "the hypervisor on which to deploy the virtual machine. "
            + "The parameter is required and respected only when hypervisor info is not set on the ISO/Template passed to the call")
    protected String hypervisor;

    @Parameter(name = ApiConstants.USER_DATA, type = CommandType.STRING,
            description = "an optional binary data that can be sent to the virtual machine upon a successful deployment. " +
                    "This binary data must be base64 encoded before adding it to the request. " +
                    "Using HTTP GET (via querystring), you can send up to 4KB of data after base64 encoding. " +
                    "Using HTTP POST (via POST body), you can send up to 1MB of data after base64 encoding. " +
                    "You also need to change vm.userdata.max.length value",
            length = 1048576)
    protected String userData;

    @ACL
    @Parameter(name = ApiConstants.USER_DATA_ID, type = CommandType.UUID, entityType = UserDataResponse.class, description = "the ID of the Userdata", since = "4.18")
    protected Long userdataId;

    @Parameter(name = ApiConstants.USER_DATA_DETAILS, type = CommandType.MAP, description = "used to specify the parameters values for the variables in userdata.", since = "4.18")
    private Map userdataDetails;

    @Deprecated
    @Parameter(name = ApiConstants.SSH_KEYPAIR, type = CommandType.STRING, description = "name of the ssh key pair used to login to the virtual machine")
    private String sshKeyPairName;

    @Parameter(name = ApiConstants.SSH_KEYPAIRS, type = CommandType.LIST, collectionType = CommandType.STRING, since="4.17", description = "names of the ssh key pairs used to login to the virtual machine")
    protected List<String> sshKeyPairNames;

    @Parameter(name = ApiConstants.HOST_ID, type = CommandType.UUID, entityType = HostResponse.class, description = "destination Host ID to deploy the VM to - parameter available for root admin only")
    private Long hostId;

    @ACL
    @Parameter(name = ApiConstants.SECURITY_GROUP_IDS, type = CommandType.LIST, collectionType = CommandType.UUID, entityType = SecurityGroupResponse.class, description = "comma separated list of security groups id that going to be applied to the virtual machine. "
            + "Should be passed only when vm is created from a zone with Basic Network support." + " Mutually exclusive with securitygroupnames parameter")
    protected List<Long> securityGroupIdList;

    @ACL
    @Parameter(name = ApiConstants.SECURITY_GROUP_NAMES, type = CommandType.LIST, collectionType = CommandType.STRING, entityType = SecurityGroupResponse.class, description = "comma separated list of security groups names that going to be applied to the virtual machine."
            + " Should be passed only when vm is created from a zone with Basic Network support. " + "Mutually exclusive with securitygroupids parameter")
    private List<String> securityGroupNameList;

    @Parameter(name = ApiConstants.IP_NETWORK_LIST, type = CommandType.MAP, description = "ip to network mapping. Can't be specified with networkIds parameter."
            + " Example: iptonetworklist[0].ip=10.10.10.11&iptonetworklist[0].ipv6=fc00:1234:5678::abcd&iptonetworklist[0].networkid=uuid&iptonetworklist[0].mac=aa:bb:cc:dd:ee::ff - requests to use ip 10.10.10.11 in network id=uuid")
    private Map ipToNetworkList;

    @Parameter(name = ApiConstants.NIC_NETWORKS_LIST, type = CommandType.MAP, since = "24.0.0",
            authorized = {RoleType.Admin},
            description = "one entry per nic, each naming the set of networks that nic is associated with as a multi-VLAN trunk. The first network id in each entry is the nic's primary network."
                    + " Can't be specified with networkIds or ipToNetworkList parameters."
                    + " Optional ip4addresses/ip6addresses request specific IPs for the entry's associated (non-primary) networks - comma-separated,"
                    + " positionally aligned to networkids after its first (primary) entry; a blank token auto-allocates that network's IP, same as omitting it."
                    + " Example: nicnetworkslist[0].networkids=uuid1,uuid2,uuid3&nicnetworkslist[0].ip4address=10.10.10.11&nicnetworkslist[0].ip4addresses=10.10.20.5,10.10.30.5")
    private Map nicNetworksList;

    @Parameter(name = ApiConstants.IP_ADDRESS, type = CommandType.STRING, description = "the ip address for default vm's network")
    private String ipAddress;

    @Parameter(name = ApiConstants.IP6_ADDRESS, type = CommandType.STRING, description = "the ipv6 address for default vm's network")
    private String ip6Address;

    @Parameter(name = ApiConstants.MAC_ADDRESS, type = CommandType.STRING, description = "the mac address for default vm's network")
    private String macAddress;

    @Parameter(name = ApiConstants.KEYBOARD, type = CommandType.STRING, description = "an optional keyboard device type for the virtual machine. valid value can be one of de,de-ch,es,es-latam,fi,fr,fr-be,fr-ch,is,it,jp,nl-be,no,pt,uk,us")
    protected String keyboard;

    @Parameter(name = ApiConstants.PROJECT_ID, type = CommandType.UUID, entityType = ProjectResponse.class, description = "Deploy vm for the project")
    protected Long projectId;

    @Parameter(name = ApiConstants.START_VM, type = CommandType.BOOLEAN, description = "true if start vm after creating; defaulted to true if not specified")
    private Boolean startVm;

    @ACL
    @Parameter(name = ApiConstants.AFFINITY_GROUP_IDS, type = CommandType.LIST, collectionType = CommandType.UUID, entityType = AffinityGroupResponse.class, description = "comma separated list of affinity groups id that are going to be applied to the virtual machine."
            + " Mutually exclusive with affinitygroupnames parameter")
    protected List<Long> affinityGroupIdList;

    @ACL
    @Parameter(name = ApiConstants.AFFINITY_GROUP_NAMES, type = CommandType.LIST, collectionType = CommandType.STRING, entityType = AffinityGroupResponse.class, description = "comma separated list of affinity groups names that are going to be applied to the virtual machine."
            + "Mutually exclusive with affinitygroupids parameter")
    private List<String> affinityGroupNameList;

    @Parameter(name = ApiConstants.DISPLAY_VM, type = CommandType.BOOLEAN, since = "4.2", description = "an optional field, whether to the display the vm to the end user or not.", authorized = {RoleType.Admin})
    protected Boolean displayVm;

    @Parameter(name = ApiConstants.DETAILS, type = CommandType.MAP, since = "4.3", description = "used to specify the custom parameters. 'extraconfig' is not allowed to be passed in details")
    protected Map details;

    @Parameter(name = ApiConstants.DEPLOYMENT_PLANNER, type = CommandType.STRING, description = "Deployment planner to use for vm allocation. Available to ROOT admin only", since = "4.4", authorized = { RoleType.Admin })
    private String deploymentPlanner;

    @Parameter(name = ApiConstants.DHCP_OPTIONS_NETWORK_LIST, type = CommandType.MAP, description = "DHCP options which are passed to the VM on start up"
            + " Example: dhcpoptionsnetworklist[0].dhcp:114=url&dhcpoptionsetworklist[0].networkid=networkid&dhcpoptionsetworklist[0].dhcp:66=www.test.com")
    private Map dhcpOptionsNetworkList;

    @Parameter(name = ApiConstants.DATADISK_OFFERING_LIST, type = CommandType.MAP, since = "4.11", description = "datadisk template to disk-offering mapping;" +
            " an optional parameter used to create additional data disks from datadisk templates; can't be specified with diskOfferingId parameter")
    private Map dataDiskTemplateToDiskOfferingList;

    @Parameter(name = ApiConstants.EXTRA_CONFIG, type = CommandType.STRING, since = "4.12", description = "an optional URL encoded string that can be passed to the virtual machine upon successful deployment", length = 5120)
    protected String extraConfig;

    @Parameter(name = ApiConstants.COPY_IMAGE_TAGS, type = CommandType.BOOLEAN, since = "4.13", description = "if true the image tags (if any) will be copied to the VM, default value is false")
    private Boolean copyImageTags;

    @Parameter(name = ApiConstants.PROPERTIES, type = CommandType.MAP, since = "4.15",
            description = "used to specify the vApp properties.")
    @LogLevel(LogLevel.Log4jLevel.Off)
    private Map vAppProperties;

    @Parameter(name = ApiConstants.NIC_NETWORK_LIST, type = CommandType.MAP, since = "4.15",
            description = "VMware only: used to specify network mapping of a vApp VMware template registered \"as-is\"." +
                    " Example nicnetworklist[0].ip=Nic-101&nicnetworklist[0].network=uuid")
    @LogLevel(LogLevel.Log4jLevel.Off)
    private Map vAppNetworks;

    @Parameter(name = ApiConstants.DYNAMIC_SCALING_ENABLED, type = CommandType.BOOLEAN, since = "4.16",
            description = "true if virtual machine needs to be dynamically scalable")
    protected Boolean dynamicScalingEnabled;

    @Parameter(name = ApiConstants.OVERRIDE_DISK_OFFERING_ID, type = CommandType.UUID, since = "4.17", entityType = DiskOfferingResponse.class, description = "the ID of the disk offering for the virtual machine to be used for root volume instead of the disk offering mapped in service offering." +
            "In case of virtual machine deploying from ISO, then the diskofferingid specified for root volume is ignored and uses this override disk offering id")
    private Long overrideDiskOfferingId;

    @Parameter(name = ApiConstants.IOTHREADS_ENABLED, type = CommandType.BOOLEAN, required = false,
            description = "IOThreads are dedicated event loop threads for supported disk devices to perform block I/O requests in order to improve scalability especially on an SMP host/guest with many LUNs.")
    private Boolean iothreadsEnabled;

    @Parameter(name = ApiConstants.IO_DRIVER_POLICY, type = CommandType.STRING, description = "Controls specific policies on IO")
    private String ioDriverPolicy;

    @Parameter(name = ApiConstants.NIC_MULTIQUEUE_NUMBER, type = CommandType.INTEGER, since = "4.18",
            description = "The number of queues for multiqueue NICs.")
    private Integer nicMultiqueueNumber;

    @Parameter(name = ApiConstants.NIC_PACKED_VIRTQUEUES_ENABLED, type = CommandType.BOOLEAN, since = "4.18",
            description = "Enable packed virtqueues or not.")
    private Boolean nicPackedVirtQueues;

    @Parameter(name = ApiConstants.INSTANCE_LEASE_DURATION, type = CommandType.INTEGER, since = "4.21.0",
            description = "Number of days instance is leased for.")
    private Integer leaseDuration;

    @Parameter(name = ApiConstants.INSTANCE_LEASE_EXPIRY_ACTION, type = CommandType.STRING, since = "4.21.0",
            description = "Lease expiry action, valid values are STOP and DESTROY")
    private String leaseExpiryAction;

    @Parameter(name = ApiConstants.EXTERNAL_DETAILS,
            type = CommandType.MAP,
            description = "Details in key/value pairs using format externaldetails[i].keyname=keyvalue. Example: externaldetails[0].server.type=typevalue",
            since = "4.21.0")
    protected Map externalDetails;

    private List<VmDiskInfo> dataDiskInfoList;

    /////////////////////////////////////////////////////
    /////////////////// Accessors ///////////////////////
    /////////////////////////////////////////////////////

    @Override
    public String getCommandName() {
        return s_name;
    }

    public String getAccountName() {
        if (accountName == null) {
            return CallContext.current().getCallingAccount().getAccountName();
        }
        return accountName;
    }

    public Long getDiskOfferingId() {
        return diskOfferingId;
    }

    public Long getRootDiskKmsKeyId() {
        return rootDiskKmsKeyId;
    }

    public String getDeploymentPlanner() {
        return deploymentPlanner;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Long getDomainId() {
        if (domainId == null) {
            return CallContext.current().getCallingAccount().getDomainId();
        }
        return domainId;
    }

    public ApiConstants.BootType getBootType() {
        if (StringUtils.isNotBlank(bootType)) {
            try {
                String type = bootType.trim().toUpperCase();
                return ApiConstants.BootType.valueOf(type);
            } catch (IllegalArgumentException e) {
                logger.warn("Invalid bootType {} specified for vm {}", bootType, getName());
                throw Exceptions.invalidParameterValueException("vm.deploy.boot.type.invalid", Map.of(
                        "bootType", bootType,
                        "validValues", Arrays.toString(ApiConstants.BootType.values())));
            }
        }
        return null;
    }

    public Map<String, String> getDetails() {
        Map<String, String> customparameterMap = convertDetailsToMap(details);

        if (getBootType() != null) {
            customparameterMap.put(getBootType().toString(), getBootMode().toString());
        }

        if (rootdisksize != null && !customparameterMap.containsKey(VmDetailConstants.ROOT_DISK_SIZE)) {
            customparameterMap.put(VmDetailConstants.ROOT_DISK_SIZE, rootdisksize.toString());
        }

        IoDriverPolicy ioPolicy = getIoDriverPolicy();
        if (ioPolicy != null) {
            customparameterMap.put(VmDetailConstants.IO_POLICY, ioPolicy.toString());
        }

        if (BooleanUtils.toBoolean(iothreadsEnabled)) {
            customparameterMap.put(VmDetailConstants.IOTHREADS, BooleanUtils.toStringTrueFalse(iothreadsEnabled));
        }

        if (nicMultiqueueNumber != null) {
            customparameterMap.put(VmDetailConstants.NIC_MULTIQUEUE_NUMBER, nicMultiqueueNumber.toString());
        }

        if (BooleanUtils.toBoolean(nicPackedVirtQueues)) {
            customparameterMap.put(VmDetailConstants.NIC_PACKED_VIRTQUEUES_ENABLED, BooleanUtils.toStringTrueFalse(nicPackedVirtQueues));
        }

        if (MapUtils.isNotEmpty(externalDetails)) {
            customparameterMap.putAll(getExternalDetails());
        }
        return customparameterMap;
    }

    public Map<String, String> getExternalDetails() {
        return convertExternalDetailsToMap(externalDetails);
    }

    public ApiConstants.BootMode getBootMode() {
        if (StringUtils.isNotBlank(bootMode)) {
            try {
                String mode = bootMode.trim().toUpperCase();
                return ApiConstants.BootMode.valueOf(mode);
            } catch (IllegalArgumentException e) {
                logger.error("Invalid {}: {} specified for VM: {}", ApiConstants.BOOT_MODE, bootMode, getName());
                throw Exceptions.invalidParameterValueException("vm.deploy.boot.mode.invalid", Map.of(
                        "bootMode", bootMode,
                        "validValues", Arrays.toString(ApiConstants.BootMode.values())));
            }
        }
        if (ApiConstants.BootType.UEFI.equals(getBootType())) {
            logger.error("{} must be specified for the VM with boot type: {}", ApiConstants.BOOT_MODE, getBootType());
            throw Exceptions.invalidParameterValueException("vm.deploy.boot.mode.required.for.uefi", Map.of(
                    "bootType", getBootType(),
                    "validValues", Arrays.toString(ApiConstants.BootMode.values())));
        }
        return null;
    }

    public Map<String, String> getVmProperties() {
        Map<String, String> map = new HashMap<>();
        if (MapUtils.isNotEmpty(vAppProperties)) {
            Collection parameterCollection = vAppProperties.values();
            Iterator iterator = parameterCollection.iterator();
            while (iterator.hasNext()) {
                HashMap<String, String> entry = (HashMap<String, String>)iterator.next();
                map.put(entry.get("key"), entry.get("value"));
            }
        }
        return map;
    }

    public Map<Integer, Long> getVmNetworkMap() {
        Map<Integer, Long> map = new HashMap<>();
        if (MapUtils.isNotEmpty(vAppNetworks)) {
            Collection parameterCollection = vAppNetworks.values();
            Iterator iterator = parameterCollection.iterator();
            while (iterator.hasNext()) {
                HashMap<String, String> entry = (HashMap<String, String>) iterator.next();
                Integer nic;
                try {
                    nic = Integer.valueOf(entry.get(VmDetailConstants.NIC));
                } catch (NumberFormatException nfe) {
                    nic = null;
                }
                String networkUuid = entry.get(VmDetailConstants.NETWORK);
                logger.trace("Checking if NIC '{}' can be mapped on network '{}'", nic, networkUuid);
                if (nic == null || StringUtils.isEmpty(networkUuid) || _entityMgr.findByUuid(Network.class, networkUuid) == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.vapp.nic.network.invalid", Map.of(
                            "networkId", String.valueOf(networkUuid),
                            "nicId", String.valueOf(nic)));
                }
                map.put(nic, _entityMgr.findByUuid(Network.class, networkUuid).getId());
            }
        }
        return map;
    }

    public String getGroup() {
        return group;
    }

    public HypervisorType getHypervisor() {
        return HypervisorType.getType(hypervisor);
    }

    public Boolean isDisplayVm() {
        return displayVm;
    }

    @Override
    public boolean isDisplay() {
        if(displayVm == null)
            return true;
        else
            return displayVm;
    }

    public List<String> getSecurityGroupNameList() {
        return securityGroupNameList;
    }

    public List<Long> getSecurityGroupIdList() {
        return securityGroupIdList;
    }

    public Long getSize() {
        return size;
    }

    public String getUserData() {
        return userData;
    }

    public Long getUserdataId() {
        return userdataId;
    }

    public Map<String, String> getUserdataDetails() {
        return convertDetailsToMap(userdataDetails);
    }

    public Long getZoneId() {
        return zoneId;
    }

    public String getPassword() {
        return password;
    }

    public Integer getLeaseDuration() {
        return leaseDuration;
    }

    public VMLeaseManager.ExpiryAction getLeaseExpiryAction() {
        if (StringUtils.isBlank(leaseExpiryAction)) {
            return null;
        }
        VMLeaseManager.ExpiryAction action = EnumUtils.getEnumIgnoreCase(VMLeaseManager.ExpiryAction.class, leaseExpiryAction);
        if (action == null) {
            throw Exceptions.invalidParameterValueException("vm.deploy.lease.expiry.action.invalid", Map.of(
                    "value", leaseExpiryAction,
                    "validValues", com.cloud.utils.EnumUtils.listValues(VMLeaseManager.ExpiryAction.values())));
        }
        return action;
    }

    public List<Long> getNetworkIds() {
        rejectNicNetworksListForNonRootAdmin(nicNetworksList, getFullUrlParams());
        if (MapUtils.isNotEmpty(nicNetworksList)) {
            if (CollectionUtils.isNotEmpty(networkIds) || ipAddress != null || getIp6Address() != null
                    || MapUtils.isNotEmpty(ipToNetworkList) || MapUtils.isNotEmpty(vAppNetworks)) {
                throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.mutually.exclusive", Map.of(
                        "nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST,
                        "networkIdsKey", ApiConstants.NETWORK_IDS,
                        "ipAddressKey", ApiConstants.IP_ADDRESS,
                        "ipNetworkListKey", ApiConstants.IP_NETWORK_LIST,
                        "nicNetworkListKey", ApiConstants.NIC_NETWORK_LIST));
            }
            List<Long> networks = new ArrayList<>();
            for (NicNetworkGrouping grouping : getNicNetworksList()) {
                networks.add(grouping.getPrimaryNetworkId());
            }
            return networks;
        }
        if (MapUtils.isNotEmpty(vAppNetworks)) {
            if (CollectionUtils.isNotEmpty(networkIds) || ipAddress != null || getIp6Address() != null || MapUtils.isNotEmpty(ipToNetworkList)) {
                throw Exceptions.invalidParameterValueException("vm.deploy.nic.network.list.mutually.exclusive", Map.of(
                        "nicNetworkListKey", ApiConstants.NIC_NETWORK_LIST,
                        "networkIdsKey", ApiConstants.NETWORK_IDS,
                        "ipAddressKey", ApiConstants.IP_ADDRESS,
                        "ipNetworkListKey", ApiConstants.IP_NETWORK_LIST));
            } else {
                return new ArrayList<>();
            }
        }
       if (ipToNetworkList != null && !ipToNetworkList.isEmpty()) {
           if ((networkIds != null && !networkIds.isEmpty()) || ipAddress != null || getIp6Address() != null) {
               throw Exceptions.invalidParameterValueException("vm.deploy.ip.to.network.map.mutually.exclusive");
           } else {
               List<Long> networks = new ArrayList<Long>();
               networks.addAll(getIpToNetworkMap().keySet());
               return networks;
           }
       }
        return networkIds;
    }

    // nicnetworkslist is authorized={RoleType.Admin}; the framework drops it silently for other callers instead of rejecting it.
    // Shared with AssignVMCmd, which carries the same parameter.
    public static void rejectNicNetworksListForNonRootAdmin(Map parsedNicNetworksList, Map<String, String> rawParams) {
        if (MapUtils.isNotEmpty(parsedNicNetworksList)) {
            return;
        }
        boolean nicNetworksListWasSupplied = rawParams != null && rawParams.keySet().stream()
                .anyMatch(key -> key.startsWith(ApiConstants.NIC_NETWORKS_LIST));
        if (!nicNetworksListWasSupplied) {
            return;
        }
        Account caller = CallContext.current().getCallingAccount();
        if (!Account.Type.ADMIN.equals(caller.getType())) {
            throw Exceptions.permissionDeniedException("vm.deploy.nic.networks.list.root.admin.only",
                    Map.of("nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST));
        }
    }

    public String getName() {
        return name;
    }

    public List<String> getSSHKeyPairNames() {
        List<String> sshKeyPairs = new ArrayList<String>();
        if(sshKeyPairNames != null) {
            sshKeyPairs = sshKeyPairNames;
        }
        if(sshKeyPairName != null && !sshKeyPairName.isEmpty()) {
            sshKeyPairs.add(sshKeyPairName);
        }
        return sshKeyPairs;
    }

    public List<VmDiskInfo> getDataDiskInfoList() {
        if (this.dataDiskInfoList != null) {
            return this.dataDiskInfoList;
        }
        if (dataDisksDetails == null || dataDisksDetails.isEmpty()) {
            return null;
        }
        if (dataDiskTemplateToDiskOfferingList != null) {
            throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.with.datadisktemplatetodiskofferinglist");
        }
        List<VmDiskInfo> vmDiskInfoList = new ArrayList<>();
        Collection dataDisksCollection = dataDisksDetails.values();
        Iterator iter = dataDisksCollection.iterator();
        while (iter.hasNext()) {
            HashMap<String, String> dataDisk = (HashMap<String, String>)iter.next();
            String diskOfferingUuid = dataDisk.get(ApiConstants.DISK_OFFERING_ID);
            if (diskOfferingUuid == null) {
                throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.diskofferingid.required");
            }
            DiskOffering diskOffering = _entityMgr.findByUuid(DiskOffering.class, diskOfferingUuid);
            if (diskOffering == null) {
                throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.diskoffering.not.found", Map.of("diskOfferingId", diskOfferingUuid));
            }
            if (diskOffering.isComputeOnly()) {
                throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.diskoffering.compute.only", Map.of("diskOffering", diskOffering));
            }

            Long size = null;
            Long minIops = null;
            Long maxIops = null;
            if (dataDisk.get(ApiConstants.DEVICE_ID) == null) {
                throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.deviceid.required");
            }
            Long deviceId = Long.parseLong(dataDisk.get(ApiConstants.DEVICE_ID));
            if (diskOffering.isCustomized()) {
                if (dataDisk.get(ApiConstants.SIZE) == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.size.required", Map.of("diskOffering", diskOffering));
                }
                size = Long.parseLong(dataDisk.get(ApiConstants.SIZE));
            } else {
                size = diskOffering.getDiskSize() / (1024 * 1024 * 1024);
            }
            if (diskOffering.isCustomizedIops() != null && diskOffering.isCustomizedIops()) {
                if (dataDisk.get(ApiConstants.MIN_IOPS) == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.miniops.required", Map.of("diskOffering", diskOffering));
                }
                if (dataDisk.get(ApiConstants.MAX_IOPS) == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.maxiops.required", Map.of("diskOffering", diskOffering));
                }
                minIops = Long.parseLong(dataDisk.get(ApiConstants.MIN_IOPS));
                maxIops = Long.parseLong(dataDisk.get(ApiConstants.MAX_IOPS));
            }

            // Extract KMS key ID if provided
            Long kmsKeyId = null;
            String kmsKeyUuid = dataDisk.get(ApiConstants.KMS_KEY_ID);
            if (kmsKeyUuid != null) {
                KMSKey kmsKey = _entityMgr.findByUuid(org.apache.cloudstack.kms.KMSKey.class, kmsKeyUuid);
                if (kmsKey == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadiskdetails.kms.key.not.found", Map.of("kmsKeyId", kmsKeyUuid));
                }
                kmsKeyId = kmsKey.getId();
            }

            VmDiskInfo vmDiskInfo = new VmDiskInfo(diskOffering, size, minIops, maxIops, deviceId, kmsKeyId);
            vmDiskInfoList.add(vmDiskInfo);
        }
        this.dataDiskInfoList = vmDiskInfoList;
        return dataDiskInfoList;
    }

    public Long getHostId() {
        return hostId;
    }

    public boolean getStartVm() {
        return startVm == null ? true : startVm;
    }

    public Map<Long, IpAddresses> getIpToNetworkMap() {
        if (MapUtils.isNotEmpty(nicNetworksList)) {
            LinkedHashMap<Long, IpAddresses> ipToNetworkMap = new LinkedHashMap<>();
            for (NicNetworkGrouping grouping : getNicNetworksList()) {
                if (grouping.getIp4Address() == null && grouping.getIp6Address() == null && grouping.getMacAddress() == null) {
                    continue;
                }
                HashMap<String, String> ips = new HashMap<>();
                ips.put("ip", grouping.getIp4Address());
                ips.put("ipv6", grouping.getIp6Address());
                ips.put("mac", grouping.getMacAddress());
                ipToNetworkMap.put(grouping.getPrimaryNetworkId(), getIpAddressesFromIpMap(ips));
            }
            return ipToNetworkMap.isEmpty() ? null : ipToNetworkMap;
        }
        if ((networkIds != null || ipAddress != null || getIp6Address() != null) && ipToNetworkList != null) {
            throw Exceptions.invalidParameterValueException("vm.deploy.network.ids.ip.address.with.ip.to.network.map");
        }
        LinkedHashMap<Long, IpAddresses> ipToNetworkMap = null;
        if (ipToNetworkList != null && !ipToNetworkList.isEmpty()) {
            ipToNetworkMap = new LinkedHashMap<Long, IpAddresses>();
            Collection ipsCollection = ipToNetworkList.values();
            Iterator iter = ipsCollection.iterator();
            while (iter.hasNext()) {
                HashMap<String, String> ips = (HashMap<String, String>)iter.next();
                Long networkId = getNetworkIdFomIpMap(ips);
                IpAddresses addrs = getIpAddressesFromIpMap(ips);
                ipToNetworkMap.put(networkId, addrs);
            }
        }

        return ipToNetworkMap;
    }

    /**
     * Parses nicnetworkslist into one grouping per requested nic, each naming the full ordered set of networks
     * (primary first) that nic is associated with. Legacy networkIds/ipToNetworkList/vAppNetworks are untouched
     * when nicnetworkslist is absent - this only returns a non-empty list when it was actually supplied.
     * <p>
     * Entries are read in ascending order of their nicnetworkslist[N] index, not map iteration order - the index
     * is what both the deploy-time nic creation order (device id) and VNF's per-device-id validation rely on, and
     * the underlying request map is not guaranteed to preserve insertion order.
     */
    public List<NicNetworkGrouping> getNicNetworksList() {
        return parseNicNetworksList(nicNetworksList, _networkService);
    }

    /**
     * Shared with {@link org.apache.cloudstack.api.command.admin.vm.AssignVMCmd}, which reuses this exact
     * nicnetworkslist parameter shape so a trunk nic's associations can be carried across an account
     * reassignment instead of being silently rebuilt as separate nics.
     */
    public static List<NicNetworkGrouping> parseNicNetworksList(Map rawNicNetworksList, NetworkService networkService) {
        List<NicNetworkGrouping> groupings = new ArrayList<>();
        if (MapUtils.isEmpty(rawNicNetworksList)) {
            return groupings;
        }
        // the request-binding framework hands back these keys as Integer, not String - sort on the parsed value
        // directly rather than assuming a type, so this works regardless of which one it actually is
        List<Object> indices = new ArrayList<>(rawNicNetworksList.keySet());
        try {
            indices.sort(Comparator.comparingInt(index -> Integer.parseInt(index.toString())));
        } catch (NumberFormatException e) {
            throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.index.invalid",
                    Map.of("nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST));
        }
        for (Object index : indices) {
            HashMap<String, String> entry = (HashMap<String, String>) rawNicNetworksList.get(index);
            String networkIdsCsv = entry.get("networkids");
            if (StringUtils.isBlank(networkIdsCsv)) {
                throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.networkids.required",
                        Map.of("nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST, "networkIdsKey", ApiConstants.NETWORK_IDS));
            }
            List<Long> resolvedNetworkIds = new ArrayList<>();
            for (String token : networkIdsCsv.split(",")) {
                resolvedNetworkIds.add(resolveNetworkId(token.trim(), networkService));
            }
            if (resolvedNetworkIds.size() != new HashSet<>(resolvedNetworkIds).size()) {
                throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.network.duplicate", Map.of(
                        "nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST, "networkIds", networkIdsCsv));
            }
            Map<Long, IpAddresses> associatedNetworkIps = parseAssociatedNetworkIps(resolvedNetworkIds, entry.get("ip4addresses"), entry.get("ip6addresses"));
            groupings.add(new NicNetworkGrouping(resolvedNetworkIds, entry.get("ip4address"), entry.get("ip6address"), entry.get("macaddress"), associatedNetworkIps));
        }
        return groupings;
    }

    @Nonnull
    private static Long resolveNetworkId(String networkIdOrUuid, NetworkService networkService) {
        Network network = networkService.getNetwork(networkIdOrUuid);
        if (network != null) {
            return network.getId();
        }
        try {
            return Long.parseLong(networkIdOrUuid);
        } catch (NumberFormatException e) {
            throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.network.not.found", Map.of(
                    "nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST, "networkId", networkIdOrUuid));
        }
    }

    /**
     * Parses a nicnetworkslist[N] entry's optional ip4addresses/ip6addresses - comma-separated, positionally
     * aligned to that entry's networkids starting from its 2nd id (the associated networks; the primary's own
     * ip4address/ip6address is handled separately). A blank token, or a shorter list than the associated-network
     * count, leaves that network to auto-allocate - same as not requesting an IP for it at all.
     */
    private static Map<Long, IpAddresses> parseAssociatedNetworkIps(List<Long> networkIds, String ip4AddressesCsv, String ip6AddressesCsv) {
        if (StringUtils.isBlank(ip4AddressesCsv) && StringUtils.isBlank(ip6AddressesCsv)) {
            return Collections.emptyMap();
        }
        List<Long> associatedNetworkIds = networkIds.subList(1, networkIds.size());
        String[] ip4Tokens = ip4AddressesCsv != null ? ip4AddressesCsv.split(",", -1) : new String[0];
        String[] ip6Tokens = ip6AddressesCsv != null ? ip6AddressesCsv.split(",", -1) : new String[0];
        if (ip4Tokens.length > associatedNetworkIds.size() || ip6Tokens.length > associatedNetworkIds.size()) {
            throw Exceptions.invalidParameterValueException("vm.deploy.nic.networks.list.ip.addresses.exceed",
                    Map.of("nicNetworksListKey", ApiConstants.NIC_NETWORKS_LIST, "count", associatedNetworkIds.size()));
        }
        Map<Long, IpAddresses> associatedNetworkIps = new HashMap<>();
        for (int i = 0; i < associatedNetworkIds.size(); i++) {
            String ip4 = i < ip4Tokens.length ? StringUtils.trimToNull(ip4Tokens[i]) : null;
            String ip6 = i < ip6Tokens.length ? StringUtils.trimToNull(ip6Tokens[i]) : null;
            if (ip4 != null || ip6 != null) {
                associatedNetworkIps.put(associatedNetworkIds.get(i), new IpAddresses(ip4, ip6));
            }
        }
        return associatedNetworkIps;
    }

    /**
     * One requested nic's full network association set, primary network first, from a nicnetworkslist entry.
     */
    public static class NicNetworkGrouping {
        private final List<Long> networkIds;
        private final String ip4Address;
        private final String ip6Address;
        private final String macAddress;
        private final Map<Long, IpAddresses> associatedNetworkIps;

        public NicNetworkGrouping(List<Long> networkIds, String ip4Address, String ip6Address, String macAddress, Map<Long, IpAddresses> associatedNetworkIps) {
            this.networkIds = networkIds;
            this.ip4Address = ip4Address;
            this.ip6Address = ip6Address;
            this.macAddress = macAddress;
            this.associatedNetworkIps = associatedNetworkIps;
        }

        public Long getPrimaryNetworkId() {
            return networkIds.get(0);
        }

        public List<Long> getAssociatedNetworkIds() {
            return networkIds.subList(1, networkIds.size());
        }

        public String getIp4Address() {
            return ip4Address;
        }

        public String getIp6Address() {
            return ip6Address;
        }

        public String getMacAddress() {
            return macAddress;
        }

        /**
         * Requested ip4/ip6 addresses for this entry's associated (non-primary) networks, keyed by network id.
         * A network with no entry here auto-allocates, same as today.
         */
        public Map<Long, IpAddresses> getAssociatedNetworkIps() {
            return associatedNetworkIps;
        }
    }

    @Nonnull
    private IpAddresses getIpAddressesFromIpMap(HashMap<String, String> ips) {
        String requestedIp = ips.get("ip");
        String requestedIpv6 = ips.get("ipv6");
        String requestedMac = ips.get("mac");
        if (requestedIpv6 != null) {
            requestedIpv6 = NetUtils.standardizeIp6Address(requestedIpv6);
        }
        if (requestedMac != null) {
            if(!NetUtils.isValidMac(requestedMac)) {
                throw Exceptions.invalidParameterValueException("vm.deploy.mac.address.invalid", Map.of("macAddress", requestedMac));
            } else if(!NetUtils.isUnicastMac(requestedMac)) {
                throw Exceptions.invalidParameterValueException("vm.deploy.mac.address.not.unicast", Map.of("macAddress", requestedMac));
            }
            requestedMac = NetUtils.standardizeMacAddress(requestedMac);
        }
        return new IpAddresses(requestedIp, requestedIpv6, requestedMac);
    }

    @Nonnull
    private Long getNetworkIdFomIpMap(HashMap<String, String> ips) {
        Long networkId;
        final String networkid = ips.get("networkid");
        Network network = _networkService.getNetwork(networkid);
        if (network != null) {
            networkId = network.getId();
        } else {
            try {
                networkId = Long.parseLong(networkid);
            } catch (NumberFormatException e) {
                throw Exceptions.invalidParameterValueException("vm.deploy.network.not.found.ip.map",
                        Map.of("networkId", networkid));
            }
        }
        return networkId;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public String getIp6Address() {
        if (ip6Address == null) {
            return null;
        }
        return NetUtils.standardizeIp6Address(ip6Address);
    }


    public String getMacAddress() {
        if (macAddress == null) {
            return null;
        }
        if(!NetUtils.isValidMac(macAddress)) {
            throw Exceptions.invalidParameterValueException("vm.deploy.mac.address.invalid", Map.of("macAddress", macAddress));
        } else if(!NetUtils.isUnicastMac(macAddress)) {
            throw Exceptions.invalidParameterValueException("vm.deploy.mac.address.not.unicast", Map.of("macAddress", macAddress));
        }
        return NetUtils.standardizeMacAddress(macAddress);
    }

    public List<Long> getAffinityGroupIdList() {
        if (affinityGroupNameList != null && affinityGroupIdList != null) {
            throw Exceptions.invalidParameterValueException("vm.deploy.affinity.group.ids.names.mutually.exclusive");
        }

        // transform group names to ids here
        if (affinityGroupNameList != null) {
            List<Long> affinityGroupIds = new ArrayList<Long>();
            for (String groupName : affinityGroupNameList) {
                Long groupId = _responseGenerator.getAffinityGroupId(groupName, getEntityOwnerId());
                if (groupId == null) {
                    throw Exceptions.invalidParameterValueException("vm.deploy.affinity.group.not.found.by.name", Map.of("groupName", groupName));
                } else {
                    affinityGroupIds.add(groupId);
                }
            }
            return affinityGroupIds;
        } else {
            return affinityGroupIdList;
        }
    }

    public String getKeyboard() {
        // TODO Auto-generated method stub
        return keyboard;
    }

    public Map<String, Map<Integer, String>> getDhcpOptionsMap() {
        Map<String, Map<Integer, String>> dhcpOptionsMap = new HashMap<>();
        if (dhcpOptionsNetworkList != null && !dhcpOptionsNetworkList.isEmpty()) {

            Collection<Map<String, String>> paramsCollection = this.dhcpOptionsNetworkList.values();
            for (Map<String, String> dhcpNetworkOptions : paramsCollection) {
                String networkId = dhcpNetworkOptions.get(ApiConstants.NETWORK_ID);

                if (networkId == null) {
                    throw new IllegalArgumentException("No networkid specified when providing extra dhcp options.");
                }

                Map<Integer, String> dhcpOptionsForNetwork = new HashMap<>();
                dhcpOptionsMap.put(networkId, dhcpOptionsForNetwork);

                for (String key : dhcpNetworkOptions.keySet()) {
                    if (key.startsWith(ApiConstants.DHCP_PREFIX)) {
                        int dhcpOptionValue = Integer.parseInt(key.replaceFirst(ApiConstants.DHCP_PREFIX, ""));
                        dhcpOptionsForNetwork.put(dhcpOptionValue, dhcpNetworkOptions.get(key));
                    } else if (!key.equals(ApiConstants.NETWORK_ID)) {
                        Dhcp.DhcpOptionCode dhcpOptionEnum = Dhcp.DhcpOptionCode.valueOfString(key);
                        dhcpOptionsForNetwork.put(dhcpOptionEnum.getCode(), dhcpNetworkOptions.get(key));
                    }
                }

            }
        }

        return dhcpOptionsMap;
    }

    public Map<Long, DiskOffering> getDataDiskTemplateToDiskOfferingMap() {
        if (diskOfferingId != null && dataDiskTemplateToDiskOfferingList != null) {
            throw Exceptions.invalidParameterValueException("vm.deploy.diskofferingid.with.datadisktemplatetodiskofferinglist");
        }
        if (MapUtils.isEmpty(dataDiskTemplateToDiskOfferingList)) {
            return new HashMap<Long, DiskOffering>();
        }

        HashMap<Long, DiskOffering> dataDiskTemplateToDiskOfferingMap = new HashMap<Long, DiskOffering>();
        for (Object objDataDiskTemplates : dataDiskTemplateToDiskOfferingList.values()) {
            HashMap<String, String> dataDiskTemplates = (HashMap<String, String>) objDataDiskTemplates;
            Long dataDiskTemplateId;
            DiskOffering dataDiskOffering = null;
            VirtualMachineTemplate dataDiskTemplate= _entityMgr.findByUuid(VirtualMachineTemplate.class, dataDiskTemplates.get("datadisktemplateid"));
            if (dataDiskTemplate == null) {
                dataDiskTemplate = _entityMgr.findById(VirtualMachineTemplate.class, dataDiskTemplates.get("datadisktemplateid"));
                if (dataDiskTemplate == null)
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadisktemplateid.not.found",
                            Map.of("templateId", String.valueOf(dataDiskTemplates.get("datadisktemplateid"))));
            }
            dataDiskTemplateId = dataDiskTemplate.getId();
            dataDiskOffering = _entityMgr.findByUuid(DiskOffering.class, dataDiskTemplates.get("diskofferingid"));
            if (dataDiskOffering == null) {
                dataDiskOffering = _entityMgr.findById(DiskOffering.class, dataDiskTemplates.get("diskofferingid"));
                if (dataDiskOffering == null)
                    throw Exceptions.invalidParameterValueException("vm.deploy.datadisktemplate.diskofferingid.not.found",
                            Map.of("diskOfferingId", String.valueOf(dataDiskTemplates.get("diskofferingid"))));
            }
            dataDiskTemplateToDiskOfferingMap.put(dataDiskTemplateId, dataDiskOffering);
        }
        return dataDiskTemplateToDiskOfferingMap;
    }

    public String getExtraConfig() {
        return extraConfig;
    }

    public boolean getCopyImageTags() {
        return copyImageTags == null ? false : copyImageTags;
    }

    public Boolean getBootIntoSetup() {
        return bootIntoSetup;
    }

    public boolean isDynamicScalingEnabled() {
        return dynamicScalingEnabled == null ? true : dynamicScalingEnabled;
    }

    public Long getOverrideDiskOfferingId() {
        return overrideDiskOfferingId;
    }

    public IoDriverPolicy getIoDriverPolicy() {
        if (StringUtils.isNotBlank(ioDriverPolicy)) {
            try {
                String policyType = ioDriverPolicy.trim().toUpperCase();
                return IoDriverPolicy.valueOf(policyType);
            } catch (IllegalArgumentException e) {
                logger.warn("Invalid io policy {} specified for vm {}", ioDriverPolicy, getName());
                throw Exceptions.invalidParameterValueException("vm.deploy.io.driver.policy.invalid", Map.of(
                        "ioDriverPolicy", ioDriverPolicy,
                        "validValues", Arrays.toString(IoDriverPolicy.values())));
            }
        }
        return null;
    }

    public String getInstanceType() {
        return null;
    }

    /////////////////////////////////////////////////////
    /////////////// API Implementation///////////////////
    /////////////////////////////////////////////////////

    public static String getResultObjectName() {
        return "virtualmachine";
    }

    @Override
    public long getEntityOwnerId() {
        Long accountId = _accountService.finalizeAccountId(accountName, domainId, projectId, true);
        if (accountId == null) {
            return CallContext.current().getCallingAccount().getId();
        }

        return accountId;
    }

    @Override
    public String getEventType() {
        return EventTypes.EVENT_VM_CREATE;
    }

    @Override
    public String getCreateEventType() {
        return EventTypes.EVENT_VM_CREATE;
    }

    @Override
    public String getCreateEventDescription() {
        return "Creating Instance";
    }

    @Override
    public String getEventDescription() {
        if(getStartVm()) {
            return "Starting Instance with ID: " + getEntityUuid();
        }
        return "Deploying Instance with ID: " + getEntityUuid();
    }

    @Override
    public ApiCommandResourceType getApiResourceType() {
        return ApiCommandResourceType.VirtualMachine;
    }

    public boolean isCancellable() {
        return true;
    }
}
