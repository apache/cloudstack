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
package com.cloud.api.query.dao;

import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.inject.Inject;

import org.apache.cloudstack.affinity.AffinityGroupResponse;
import org.apache.cloudstack.annotation.AnnotationService;
import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.api.ApiConstants;
import org.apache.cloudstack.api.ApiConstants.VMDetails;
import org.apache.cloudstack.api.ResponseObject.ResponseView;
import org.apache.cloudstack.api.response.AttachedIsoResponse;
import org.apache.cloudstack.api.response.MigrationProgressResponse;
import org.apache.cloudstack.api.response.NicExtraDhcpOptionResponse;
import org.apache.cloudstack.api.response.NicResponse;
import org.apache.cloudstack.api.response.NicSecondaryIpResponse;
import org.apache.cloudstack.api.response.SecurityGroupResponse;
import org.apache.cloudstack.api.response.UserVmResponse;
import org.apache.cloudstack.api.response.VnfNicResponse;
import org.apache.cloudstack.backup.dao.BackupOfferingDao;
import org.apache.cloudstack.context.CallContext;
import org.apache.cloudstack.extension.ExtensionHelper;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.framework.jobs.dao.AsyncJobJournalDao;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobJournalVO;
import org.apache.cloudstack.framework.jobs.dao.VmWorkJobDao;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.query.QueryService;
import org.apache.cloudstack.vm.lease.VMLeaseManager;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import com.cloud.agent.api.VmMigrationProgress;
import com.cloud.api.ApiDBUtils;
import com.cloud.api.ApiResponseHelper;
import com.cloud.api.query.vo.UserVmJoinVO;
import com.cloud.gpu.GPU;
import com.cloud.gpu.dao.VgpuProfileDao;
import com.cloud.host.ControlState;
import com.cloud.hypervisor.Hypervisor;
import com.cloud.host.DetailVO;
import com.cloud.host.Host;
import com.cloud.host.HostVO;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.network.IpAddress;
import com.cloud.network.vpc.VpcVO;
import com.cloud.network.vpc.dao.VpcDao;
import com.cloud.service.ServiceOfferingDetailsVO;
import com.cloud.service.dao.ServiceOfferingDao;
import com.cloud.storage.DiskOfferingVO;
import com.cloud.storage.GuestOS;
import com.cloud.storage.Storage.TemplateType;
import com.cloud.storage.VMTemplateVO;
import com.cloud.storage.VnfTemplateDetailVO;
import com.cloud.template.TemplateManager;
import com.cloud.storage.VnfTemplateNicVO;
import com.cloud.storage.Volume;
import com.cloud.storage.dao.VMTemplateDao;
import com.cloud.storage.dao.VnfTemplateDetailsDao;
import com.cloud.storage.dao.VnfTemplateNicDao;
import com.cloud.user.Account;
import com.cloud.user.AccountManager;
import com.cloud.user.User;
import com.cloud.user.UserStatisticsVO;
import com.cloud.user.dao.UserDao;
import com.cloud.user.dao.UserStatisticsDao;
import com.cloud.uservm.UserVm;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;
import com.cloud.utils.db.SearchCriteria.Op;
import com.cloud.utils.net.Dhcp;
import com.cloud.vm.UserVmManager;
import com.cloud.vm.VMInstanceDetailVO;
import com.cloud.vm.VirtualMachine;
import com.cloud.vm.VirtualMachine.State;
import com.cloud.vm.VmIsoMapVO;
import com.cloud.vm.VmStats;
import com.cloud.vm.dao.NicExtraDhcpOptionDao;
import com.cloud.vm.dao.NicNetworkMapDao;
import com.cloud.vm.dao.NicNetworkMapVO;
import com.cloud.vm.dao.NicSecondaryIpVO;
import com.cloud.vm.dao.VMInstanceDetailsDao;
import org.apache.cloudstack.framework.jobs.impl.VmWorkJobVO;
import org.apache.cloudstack.framework.jobs.impl.JobSerializerHelper;
import com.cloud.vm.dao.VmIsoMapDao;

@Component
public class UserVmJoinDaoImpl extends GenericDaoBaseWithTagInformation<UserVmJoinVO, UserVmResponse> implements UserVmJoinDao {

    @Inject
    private ConfigurationDao _configDao;
    @Inject
    public AccountManager _accountMgr;
    @Inject
    private VMInstanceDetailsDao _vmInstanceDetailsDao;
    @Inject
    private UserDao _userDao;
    @Inject
    private NicExtraDhcpOptionDao _nicExtraDhcpOptionDao;
    @Inject
    private NicNetworkMapDao _nicNetworkMapDao;
    @Inject
    private AnnotationDao annotationDao;
    @Inject
    private VpcDao vpcDao;
    @Inject
    UserStatisticsDao userStatsDao;
    @Inject
    VnfTemplateDetailsDao vnfTemplateDetailsDao;
    @Inject
    VnfTemplateNicDao vnfTemplateNicDao;
    @Inject
    ConfigurationDao configurationDao;
    @Inject
    private ServiceOfferingDao serviceOfferingDao;
    @Inject
    private VgpuProfileDao vgpuProfileDao;
    @Inject
    VMTemplateDao vmTemplateDao;
    @Inject
    VmIsoMapDao vmIsoMapDao;
    @Inject
    HostDetailsDao hostDetailsDao;
    @Inject
    HostDao hostDao;
    @Inject
    ExtensionHelper extensionHelper;
    @Inject
    private BackupOfferingDao backupOfferingDao;
    @Inject
    private VmWorkJobDao vmWorkJobDao;
    @Inject
    private AsyncJobJournalDao asyncJobJournalDao;

    private final SearchBuilder<UserVmJoinVO> VmDetailSearch;
    private final SearchBuilder<UserVmJoinVO> activeVmByIsoSearch;
    private final SearchBuilder<UserVmJoinVO> leaseExpiredInstanceSearch;
    private final SearchBuilder<UserVmJoinVO> remainingLeaseInDaysSearch;


    protected UserVmJoinDaoImpl() {

        VmDetailSearch = createSearchBuilder();
        VmDetailSearch.and("idIN", VmDetailSearch.entity().getId(), SearchCriteria.Op.IN);
        VmDetailSearch.done();

        _count = "select count(distinct id) from user_vm_view WHERE ";

        activeVmByIsoSearch = createSearchBuilder();
        activeVmByIsoSearch.and("isoId", activeVmByIsoSearch.entity().getIsoId(), SearchCriteria.Op.EQ);
        activeVmByIsoSearch.and("stateNotIn", activeVmByIsoSearch.entity().getState(), SearchCriteria.Op.NIN);
        activeVmByIsoSearch.done();

        leaseExpiredInstanceSearch = createSearchBuilder();
        leaseExpiredInstanceSearch.selectFields(leaseExpiredInstanceSearch.entity().getId(), leaseExpiredInstanceSearch.entity().getState(),
                leaseExpiredInstanceSearch.entity().isDeleteProtection(), leaseExpiredInstanceSearch.entity().getName(),
                leaseExpiredInstanceSearch.entity().getUuid(), leaseExpiredInstanceSearch.entity().getLeaseExpiryAction());

        leaseExpiredInstanceSearch.and(leaseExpiredInstanceSearch.entity().getLeaseActionExecution(), Op.EQ).values(VMLeaseManager.LeaseActionExecution.PENDING.name());
        leaseExpiredInstanceSearch.and("leaseExpired", leaseExpiredInstanceSearch.entity().getLeaseExpiryDate(), Op.LT);
        leaseExpiredInstanceSearch.and("leaseExpiryActions", leaseExpiredInstanceSearch.entity().getLeaseExpiryAction(), Op.IN);
        leaseExpiredInstanceSearch.and("instanceStateNotIn", leaseExpiredInstanceSearch.entity().getState(), Op.NOTIN);
        leaseExpiredInstanceSearch.done();

        remainingLeaseInDaysSearch = createSearchBuilder();
        remainingLeaseInDaysSearch.selectFields(remainingLeaseInDaysSearch.entity().getId(),
                remainingLeaseInDaysSearch.entity().getUuid(), remainingLeaseInDaysSearch.entity().getName(),
                remainingLeaseInDaysSearch.entity().getUserId(), remainingLeaseInDaysSearch.entity().getDomainId(),
                remainingLeaseInDaysSearch.entity().getAccountId(), remainingLeaseInDaysSearch.entity().getLeaseExpiryAction());

        remainingLeaseInDaysSearch.and(remainingLeaseInDaysSearch.entity().getLeaseActionExecution(), Op.EQ).values(VMLeaseManager.LeaseActionExecution.PENDING.name());
        remainingLeaseInDaysSearch.and("leaseCurrentDate", remainingLeaseInDaysSearch.entity().getLeaseExpiryDate(), Op.GTEQ);
        remainingLeaseInDaysSearch.and("leaseExpiryEndDate", remainingLeaseInDaysSearch.entity().getLeaseExpiryDate(), Op.LT);
        remainingLeaseInDaysSearch.done();

    }

    @Override
    public List<UserVmJoinVO> listActiveByIsoId(Long isoId) {
        SearchCriteria<UserVmJoinVO> sc = activeVmByIsoSearch.create();
        sc.setParameters("isoId", isoId);
        State[] states = new State[2];
        states[0] = State.Error;
        states[1] = State.Expunging;
        return listBy(sc);
    }

    private void populateMigrationProgress(UserVmResponse response, UserVmJoinVO userVm, Account caller) {
        if (caller == null || !_accountMgr.isRootAdmin(caller.getId())
                || userVm.getState() != State.Migrating) {
            return;
        }

        VmWorkJobVO job = vmWorkJobDao.findPendingWorkJob(VirtualMachine.Type.User, userVm.getId());
        if (job == null) {
            return;
        }

        List<AsyncJobJournalVO> journals = asyncJobJournalDao.getJobJournal(job.getId());
        AsyncJobJournalVO latestProgressJournal = null;

        for (AsyncJobJournalVO journal : journals) {
            if (journal.getJournalType() == AsyncJob.JournalType.MIGRATION_PROGRESS
                    && (latestProgressJournal == null
                    || journal.getId() > latestProgressJournal.getId())) {
                latestProgressJournal = journal;
            }
        }

        if (latestProgressJournal == null || latestProgressJournal.getJournalObjJsonString() == null) {
            return;
        }

        Object result = JobSerializerHelper.fromSerializedString(
                latestProgressJournal.getJournalObjJsonString());

        if (!(result instanceof VmMigrationProgress)) {
            return;
        }

        VmMigrationProgress progress = (VmMigrationProgress) result;
        MigrationProgressResponse migrationResponse = new MigrationProgressResponse();

        migrationResponse.setDataTotal(progress.getDataTotal());
        migrationResponse.setDataProcessed(progress.getDataProcessed());
        migrationResponse.setDataRemaining(progress.getDataRemaining());

        migrationResponse.setMemoryTotal(progress.getMemoryTotal());
        migrationResponse.setMemoryProcessed(progress.getMemoryProcessed());
        migrationResponse.setMemoryRemaining(progress.getMemoryRemaining());

        migrationResponse.setDiskTotal(progress.getDiskTotal());
        migrationResponse.setDiskProcessed(progress.getDiskProcessed());
        migrationResponse.setDiskRemaining(progress.getDiskRemaining());

        migrationResponse.setElapsedTime(progress.getElapsedTime());
        migrationResponse.setRemainingTime(progress.getRemainingTime());

        long dataTotal = progress.getDataTotal();
        long dataRemaining = progress.getDataRemaining();

        double percent = dataTotal > 0
                ? 100.0 * (dataTotal - dataRemaining) / dataTotal : 0.0;

        migrationResponse.setPercent(Math.min(100.0, Math.max(0.0, percent)));

        response.setMigrationProgress(migrationResponse);
    }

    @Override
    public UserVmResponse newUserVmResponse(ResponseView view, String objectName, UserVmJoinVO userVm, Set<VMDetails> details, Boolean accumulateStats, Boolean showUserData,
            Account caller) {
        UserVmResponse userVmResponse = new UserVmResponse();

        if (userVm.getHypervisorType() != null) {
            userVmResponse.setHypervisor(userVm.getHypervisorType().getHypervisorDisplayName());
        }
        userVmResponse.setId(userVm.getUuid());
        userVmResponse.setName(userVm.getName());

        if (userVm.getDisplayName() != null) {
            userVmResponse.setDisplayName(userVm.getDisplayName());
        } else {
            userVmResponse.setDisplayName(userVm.getName());
        }

        ApiResponseHelper.populateOwner(userVmResponse, userVm);

        User user = _userDao.getUser(userVm.getUserId());
        if (user != null) {
            userVmResponse.setUserId(user.getUuid());
            userVmResponse.setUserName(user.getUsername());
        }

        userVmResponse.setCreated(userVm.getCreated());
        userVmResponse.setLastUpdated(userVm.getLastUpdated());
        userVmResponse.setDisplayVm(userVm.isDisplayVm());
        userVmResponse.setVmType(userVm.getUserVmType());

        if (userVm.getState() != null) {
            userVmResponse.setState(userVm.getState().toString());
        }
        populateMigrationProgress(userVmResponse, userVm, caller);
        userVmResponse.setHaEnable(userVm.isHaEnabled());
        if (details.contains(VMDetails.all) || details.contains(VMDetails.group)) {
            userVmResponse.setGroupId(userVm.getInstanceGroupUuid());
            userVmResponse.setGroup(userVm.getInstanceGroupName());
        }
        userVmResponse.setZoneId(userVm.getDataCenterUuid());
        userVmResponse.setZoneName(userVm.getDataCenterName());
        if (view == ResponseView.Full) {
            userVmResponse.setInstanceName(userVm.getInstanceName());
            userVmResponse.setHostId(userVm.getHostUuid());
            userVmResponse.setHostName(userVm.getHostName());
            userVmResponse.setArch(userVm.getArch());
        }
        if (userVm.getHostStatus() != null) {
            userVmResponse.setHostControlState(ControlState.getControlState(userVm.getHostStatus(), userVm.getHostResourceState()).toString());
        }

        if (details.contains(VMDetails.all) || details.contains(VMDetails.tmpl)) {
            userVmResponse.setTemplateId(userVm.getTemplateUuid());
            userVmResponse.setTemplateName(userVm.getTemplateName());
            userVmResponse.setTemplateDisplayText(userVm.getTemplateDisplayText());
            userVmResponse.setPasswordEnabled(userVm.isPasswordEnabled());
            userVmResponse.setTemplateType(userVm.getTemplateType().toString());
            userVmResponse.setTemplateFormat(userVm.getTemplateFormat().toString());
        }
        if (details.contains(VMDetails.all) || details.contains(VMDetails.iso)) {
            userVmResponse.setIsoId(userVm.getIsoUuid());
            userVmResponse.setIsoName(userVm.getIsoName());
            userVmResponse.setIsoDisplayText(userVm.getIsoDisplayText());

            List<AttachedIsoResponse> attachedIsos = new ArrayList<>();
            if (userVm.getIsoUuid() != null) {
                VMTemplateVO bootIso = vmTemplateDao.findById(userVm.getIsoId());
                boolean bootIsoBootable = bootIso != null && bootIso.isBootable();
                attachedIsos.add(new AttachedIsoResponse(userVm.getIsoUuid(), userVm.getIsoName(),
                        userVm.getIsoDisplayText(), TemplateManager.CDROM_PRIMARY_DEVICE_SEQ, bootIsoBootable));
            }
            for (VmIsoMapVO row : vmIsoMapDao.listByVmId(userVm.getId())) {
                VMTemplateVO tmpl = vmTemplateDao.findById(row.getIsoId());
                if (tmpl != null) {
                    attachedIsos.add(new AttachedIsoResponse(tmpl.getUuid(), tmpl.getName(),
                            tmpl.getDisplayText(), row.getDeviceSeq(), false));
                }
            }
            userVmResponse.setIsos(attachedIsos);
            userVmResponse.setIsoMaxCount(effectiveCdromMaxCount(userVm));
        }
        if (details.contains(VMDetails.all) || details.contains(VMDetails.servoff)) {
            userVmResponse.setServiceOfferingId(userVm.getServiceOfferingUuid());
            userVmResponse.setServiceOfferingName(userVm.getServiceOfferingName());
        }
        if (details.contains(VMDetails.all) || details.contains(VMDetails.diskoff)) {
            DiskOfferingVO diskOfferingVO = ApiDBUtils.findNonComputeDiskOfferingById(userVm.getDiskOfferingId());
            if (diskOfferingVO != null) {
                userVmResponse.setDiskOfferingId(userVm.getDiskOfferingUuid());
                userVmResponse.setDiskOfferingName(userVm.getDiskOfferingName());
            }
        }

        if (details.contains(VMDetails.all) || details.contains(VMDetails.backoff)) {
            userVmResponse.setBackupOfferingId(userVm.getBackupOfferingUuid());
            userVmResponse.setBackupOfferingName(userVm.getBackupOfferingName());
            if (userVm.getBackupOfferingUuid() != null) {
                userVmResponse.setBackupProvider(backupOfferingDao.findByUuidIncludingRemoved(userVm.getBackupOfferingUuid()).getProvider());
            }
        }
        if (details.contains(VMDetails.all) || details.contains(VMDetails.servoff) || details.contains(VMDetails.stats)) {
            userVmResponse.setCpuNumber(userVm.getCpu());
            userVmResponse.setCpuSpeed(userVm.getSpeed());
            userVmResponse.setMemory(userVm.getRamSize());
            userVmResponse.setGpuCount(userVm.getGpuCount());
            userVmResponse.setGpuCardName(userVm.getGpuCardName());
            if (caller.getType() == Account.Type.ADMIN) {
                userVmResponse.setGpuCardId(userVm.getGpuCardUuid());
                userVmResponse.setVgpuProfileId(userVm.getVgpuProfileUuid());
            }
            userVmResponse.setVgpuProfileName(userVm.getVgpuProfileName());
            userVmResponse.setVideoRam(userVm.getVideoRam());
            userVmResponse.setMaxHeads(userVm.getMaxHeads());
            userVmResponse.setMaxResolutionX(userVm.getMaxResolutionX());
            userVmResponse.setMaxResolutionY(userVm.getMaxResolutionY());
            userVmResponse.setVgpu(userVm.getVgpuProfileName());

            ServiceOfferingDetailsVO serviceOfferingDetail = ApiDBUtils.findServiceOfferingDetail(userVm.getServiceOfferingId(), GPU.Keys.vgpuType.toString());
            if (serviceOfferingDetail != null) {
                userVmResponse.setVgpu(serviceOfferingDetail.getValue());
            }
        }
        userVmResponse.setGuestOsId(userVm.getGuestOsUuid());
        if (details.contains(VMDetails.all) || details.contains(VMDetails.volume)) {
            userVmResponse.setRootDeviceId(userVm.getVolumeDeviceId());
            if (userVm.getVolumeType() != null) {
                userVmResponse.setRootDeviceType(userVm.getVolumeType().toString());
            }
        }
        userVmResponse.setPassword(userVm.getPassword());
        if (userVm.getJobId() != null) {
            userVmResponse.setJobId(userVm.getJobUuid());
            userVmResponse.setJobStatus(userVm.getJobStatus());
        }
        //userVmResponse.setForVirtualNetwork(userVm.getForVirtualNetwork());

        userVmResponse.setPublicIpId(userVm.getPublicIpUuid());
        userVmResponse.setPublicIp(userVm.getPublicIpAddress());
        userVmResponse.setKeyPairNames(userVm.getKeypairNames());
        userVmResponse.setOsTypeId(userVm.getGuestOsUuid());
        GuestOS guestOS = ApiDBUtils.findGuestOSById(userVm.getGuestOsId());
        if (guestOS != null) {
            userVmResponse.setOsDisplayName(guestOS.getDisplayName());
        }

        if (details.contains(VMDetails.all) || details.contains(VMDetails.stats)) {
            // stats calculation
            VmStats vmStats = ApiDBUtils.getVmStatistics(userVm.getId(), accumulateStats);
            if (vmStats != null) {
                userVmResponse.setCpuUsed(new DecimalFormat("#.##").format(vmStats.getCPUUtilization()) + "%");
                userVmResponse.setNetworkKbsRead((long)vmStats.getNetworkReadKBs());
                userVmResponse.setNetworkKbsWrite((long)vmStats.getNetworkWriteKBs());
                userVmResponse.setDiskKbsRead((long)vmStats.getDiskReadKBs());
                userVmResponse.setDiskKbsWrite((long)vmStats.getDiskWriteKBs());
                userVmResponse.setDiskIORead((long)vmStats.getDiskReadIOs());
                userVmResponse.setDiskIOWrite((long)vmStats.getDiskWriteIOs());
                long totalMemory = (long)vmStats.getMemoryKBs();
                long freeMemory = (long)vmStats.getIntFreeMemoryKBs();
                long correctedFreeMemory = freeMemory >= totalMemory ? 0 : freeMemory;
                userVmResponse.setMemoryKBs(totalMemory);
                userVmResponse.setMemoryIntFreeKBs(correctedFreeMemory);
                userVmResponse.setMemoryTargetKBs((long)vmStats.getTargetMemoryKBs());

            }
        }

        if (details.contains(VMDetails.all) || details.contains(VMDetails.secgrp)) {
            Long securityGroupId = userVm.getSecurityGroupId();
            if (securityGroupId != null && securityGroupId.longValue() != 0) {
                SecurityGroupResponse resp = new SecurityGroupResponse();
                resp.setId(userVm.getSecurityGroupUuid());
                resp.setName(userVm.getSecurityGroupName());
                resp.setDescription(userVm.getSecurityGroupDescription());
                resp.setObjectName("securitygroup");
                if (userVm.getAccountType() == Account.Type.PROJECT) {
                    resp.setProjectId(userVm.getProjectUuid());
                    resp.setProjectName(userVm.getProjectName());
                } else {
                    resp.setAccountName(userVm.getAccountName());
                }
                userVmResponse.addSecurityGroup(resp);
            }
        }

        if (details.contains(VMDetails.all) || details.contains(VMDetails.nics)) {
            long nic_id = userVm.getNicId();
            if (nic_id > 0) {
                NicResponse nicResponse = new NicResponse();
                nicResponse.setId(userVm.getNicUuid());
                nicResponse.setIpaddress(userVm.getIpAddress());
                nicResponse.setGateway(userVm.getGateway());
                nicResponse.setNetmask(userVm.getNetmask());
                nicResponse.setNetworkid(userVm.getNetworkUuid());
                nicResponse.setNetworkName(userVm.getNetworkName());
                nicResponse.setMacAddress(userVm.getMacAddress());
                nicResponse.setIp6Address(userVm.getIp6Address());
                nicResponse.setIp6Gateway(userVm.getIp6Gateway());
                nicResponse.setIp6Cidr(userVm.getIp6Cidr());
                nicResponse.setEnabled(userVm.isNicEnabled());
                nicResponse.setNicDnsName(userVm.getNicDnsName());
                if (userVm.getBroadcastUri() != null) {
                    nicResponse.setBroadcastUri(userVm.getBroadcastUri().toString());
                }
                if (userVm.getIsolationUri() != null) {
                    nicResponse.setIsolationUri(userVm.getIsolationUri().toString());
                }
                if (userVm.getTrafficType() != null) {
                    nicResponse.setTrafficType(userVm.getTrafficType().toString());
                }
                if (userVm.getGuestType() != null) {
                    nicResponse.setType(userVm.getGuestType().toString());
                }

                if (userVm.getVpcUuid() != null) {
                    nicResponse.setVpcId(userVm.getVpcUuid());
                    VpcVO vpc = vpcDao.findByUuidIncludingRemoved(userVm.getVpcUuid());
                    nicResponse.setVpcName(vpc.getName());
                }
                nicResponse.setIsDefault(userVm.isDefaultNic());
                nicResponse.setDeviceId(String.valueOf(userVm.getNicDeviceId()));
                List<NicSecondaryIpVO> secondaryIps = ApiDBUtils.findNicSecondaryIps(userVm.getNicId());
                if (secondaryIps != null) {
                    List<NicSecondaryIpResponse> ipList = new ArrayList<NicSecondaryIpResponse>();
                    for (NicSecondaryIpVO ip : secondaryIps) {
                        NicSecondaryIpResponse ipRes = new NicSecondaryIpResponse();
                        ipRes.setId(ip.getUuid());
                        ipRes.setDescription(ip.getDescription());
                        ApiResponseHelper.setResponseIpAddress(ip, ipRes);
                        ipList.add(ipRes);
                    }
                    nicResponse.setSecondaryIps(ipList);
                }
                IpAddress publicIp = ApiDBUtils.findIpByAssociatedVmIdAndNetworkId(userVm.getId(), userVm.getNetworkId());
                if (publicIp != null) {
                    nicResponse.setPublicIpId(publicIp.getUuid());
                    nicResponse.setPublicIp(publicIp.getAddress().toString());
                }

                populateTrunkNicResponse(nicResponse, nic_id);

                nicResponse.setObjectName("nic");

                List<NicExtraDhcpOptionResponse> nicExtraDhcpOptionResponses = _nicExtraDhcpOptionDao.listByNicId(nic_id).stream()
                        .map(vo -> new NicExtraDhcpOptionResponse(Dhcp.DhcpOptionCode.valueOfInt(vo.getCode()).getName(), vo.getCode(), vo.getValue()))
                        .collect(Collectors.toList());
                nicResponse.setExtraDhcpOptions(nicExtraDhcpOptionResponses);

                Integer nicNetworkRate = userVm.getNicNetworkRate();
                nicResponse.setNetworkRate(nicNetworkRate != null && nicNetworkRate > 0 ? nicNetworkRate : -1);
                userVmResponse.addNic(nicResponse);
            }
        }

        // update tag information
        long tag_id = userVm.getTagId();
        if (tag_id > 0 && !userVmResponse.containTag(tag_id)) {
            addTagInformation(userVm, userVmResponse);
        }

        userVmResponse.setHasAnnotation(annotationDao.hasAnnotations(userVm.getUuid(),
                AnnotationService.EntityType.VM.name(), _accountMgr.isRootAdmin(caller.getId())));

        if (details.contains(VMDetails.all) || details.contains(VMDetails.affgrp)) {
            Long affinityGroupId = userVm.getAffinityGroupId();
            if (affinityGroupId != null && affinityGroupId.longValue() != 0) {
                AffinityGroupResponse resp = new AffinityGroupResponse();
                resp.setId(userVm.getAffinityGroupUuid());
                resp.setName(userVm.getAffinityGroupName());
                resp.setDescription(userVm.getAffinityGroupDescription());
                resp.setObjectName("affinitygroup");
                resp.setAccountName(userVm.getAccountName());
                userVmResponse.addAffinityGroup(resp);
            }
        }

        if (BooleanUtils.isTrue(showUserData)) {
            userVmResponse.setUserData(userVm.getUserData());
        }

        // set resource details map
        // Allow passing details to end user
        // Honour the display field and only return if display is set to true
        List<VMInstanceDetailVO> vmDetails = _vmInstanceDetailsDao.listDetails(userVm.getId(), true);
        if (vmDetails != null) {
            Map<String, String> resourceDetails = new HashMap<String, String>();
            for (VMInstanceDetailVO vmInstanceDetailVO : vmDetails) {
                if (!vmInstanceDetailVO.getName().startsWith(ApiConstants.PROPERTIES) ||
                        (UserVmManager.DisplayVMOVFProperties.value() && vmInstanceDetailVO.getName().startsWith(ApiConstants.PROPERTIES))) {
                    resourceDetails.put(vmInstanceDetailVO.getName(), vmInstanceDetailVO.getValue());
                }
                if ((ApiConstants.BootType.UEFI.toString()).equalsIgnoreCase(vmInstanceDetailVO.getName())) {
                    userVmResponse.setBootType("Uefi");
                    userVmResponse.setBootMode(vmInstanceDetailVO.getValue().toLowerCase());

                }
            }
            if (vmDetails.size() == 0) {
                userVmResponse.setBootType("Bios");
                userVmResponse.setBootMode("legacy");
            }

            if (userVm.getPoolType() != null) {
                userVmResponse.setPoolType(userVm.getPoolType().toString());
            }

            // Remove deny listed settings if user is not admin
            if (caller.getType() != Account.Type.ADMIN) {
                List<String> userVmSettingsToHide = new ArrayList<>();
                String[] parts = QueryService.UserVMDeniedDetails.value().split(",");
                if (parts.length > 0) {
                    Collections.addAll(userVmSettingsToHide, parts);
                }
                if (userVm.getTemplateExtensionId() != null) {
                    userVmSettingsToHide.addAll(extensionHelper.getExtensionReservedResourceDetails(
                            userVm.getTemplateExtensionId()));
                }

                for (String key : userVmSettingsToHide) {
                    resourceDetails.remove(key.trim());
                }
            }
            userVmResponse.setDetails(resourceDetails);
            if (caller.getType() != Account.Type.ADMIN) {
                userVmResponse.setReadOnlyDetails(QueryService.UserVMReadOnlyDetails.value());
            }
            VMTemplateVO template = vmTemplateDao.findByIdIncludingRemoved(userVm.getTemplateId());
            if (template != null && template.isDeployAsIs() && UserVmManager.VmwareAdditionalDetailsFromOvaEnabled.valueIn(userVm.getDataCenterId())) {
                userVmResponse.setAllowedDetails(UserVmManager.VmwareAllowedAdditionalDetailsFromOva.valueIn(userVm.getDataCenterId()));
            }
        }

        userVmResponse.setObjectName(objectName);
        if (userVm.isDynamicallyScalable() == null) {
            userVmResponse.setDynamicallyScalable(false);
        } else {
            userVmResponse.setDynamicallyScalable(userVm.isDynamicallyScalable());
        }

        if (userVm.isDeleteProtection() == null) {
            userVmResponse.setDeleteProtection(false);
        } else {
            userVmResponse.setDeleteProtection(userVm.isDeleteProtection());
        }

        if (userVm.getAutoScaleVmGroupName() != null) {
            userVmResponse.setAutoScaleVmGroupName(userVm.getAutoScaleVmGroupName());
        }
        if (userVm.getAutoScaleVmGroupUuid() != null) {
            userVmResponse.setAutoScaleVmGroupId(userVm.getAutoScaleVmGroupUuid());
        }

        if (userVm.getUserDataId() != null) {
            userVmResponse.setUserDataId(userVm.getUserDataUuid());
            userVmResponse.setUserDataName(userVm.getUserDataName());
            userVmResponse.setUserDataDetails(userVm.getUserDataDetails());
            userVmResponse.setUserDataPolicy(userVm.getUserDataPolicy());
        }

        if (VMLeaseManager.InstanceLeaseEnabled.value() && userVm.getLeaseExpiryDate() != null &&
                VMLeaseManager.LeaseActionExecution.PENDING.name().equals(userVm.getLeaseActionExecution())) {

                userVmResponse.setLeaseExpiryAction(userVm.getLeaseExpiryAction());
                userVmResponse.setLeaseExpiryDate(userVm.getLeaseExpiryDate());
                int leaseDuration = (int) computeLeaseDurationFromExpiryDate(new Date(), userVm.getLeaseExpiryDate());
                userVmResponse.setLeaseDuration(leaseDuration);
        }

        addVmRxTxDataToResponse(userVm, userVmResponse);

        if (TemplateType.VNF.equals(userVm.getTemplateType()) && (details.contains(VMDetails.all) || details.contains(VMDetails.vnfnics))) {
            addVnfInfoToserVmResponse(userVm, userVmResponse);
        }

        return userVmResponse;
    }

    private long computeLeaseDurationFromExpiryDate(Date created, Date leaseExpiryDate) {
        LocalDate createdDate = created.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        LocalDate expiryDate = leaseExpiryDate.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        return ChronoUnit.DAYS.between(createdDate, expiryDate);
    }

    int effectiveCdromMaxCount(UserVmJoinVO userVm) {
        Long hostId = userVm.getHostId() != null && userVm.getHostId() > 0
                ? userVm.getHostId() : userVm.getLastHostId();
        if (hostId == null && userVm.getHypervisorType() != null) {
            List<HostVO> candidates = hostDao.listByDataCenterIdAndHypervisorType(userVm.getDataCenterId(), userVm.getHypervisorType());
            if (!candidates.isEmpty()) {
                hostId = candidates.get(0).getId();
            }
        }
        Long clusterId = userVm.getClusterId();
        if (clusterId == null && hostId != null) {
            HostVO host = hostDao.findById(hostId);
            if (host != null) {
                clusterId = host.getClusterId();
            }
        }
        int configuredCap = TemplateManager.VmIsoMaxCount.valueIn(clusterId);
        int hypervisorCap = advertisedCdromCap(hostId);
        // List endpoint clamps for display robustness; the action paths in TemplateManagerImpl
        // throw on misconfiguration so operators still see the loud error when they try to attach.
        return Math.min(configuredCap, hypervisorCap);
    }

    int advertisedCdromCap(Long hostId) {
        if (hostId == null) {
            return TemplateManager.DEFAULT_CDROM_MAX_PER_VM;
        }
        DetailVO detail = hostDetailsDao.findDetail(hostId, Host.HOST_CDROM_MAX_COUNT);
        if (detail == null || detail.getValue() == null) {
            return TemplateManager.DEFAULT_CDROM_MAX_PER_VM;
        }
        try {
            return Integer.parseInt(detail.getValue());
        } catch (NumberFormatException e) {
            return TemplateManager.DEFAULT_CDROM_MAX_PER_VM;
        }
    }

    private void addVnfInfoToserVmResponse(UserVmJoinVO userVm, UserVmResponse userVmResponse) {
        List<VnfTemplateNicVO> vnfNics = vnfTemplateNicDao.listByTemplateId(userVm.getTemplateId());
        for (VnfTemplateNicVO nic : vnfNics) {
            userVmResponse.addVnfNic(new VnfNicResponse(nic.getDeviceId(), nic.getDeviceName(), nic.isRequired(), nic.isManagement(), nic.getDescription()));
        }
        List<VnfTemplateDetailVO> vnfDetails = vnfTemplateDetailsDao.listDetails(userVm.getTemplateId());
        Collections.sort(vnfDetails, (v1, v2) -> v1.getName().compareToIgnoreCase(v2.getName()));
        for (VnfTemplateDetailVO detail : vnfDetails) {
            userVmResponse.addVnfDetail(detail.getName(), detail.getValue());
        }
    }

    /**
     * The join view backing UserVmJoinVO doesn't select nics.multi_network, so trunk status is derived directly
     * from whether nic_network_map has any rows for this nic, rather than adding a column to that wide,
     * heavily-used view.
     */
    private void populateTrunkNicResponse(NicResponse nicResponse, long nicId) {
        List<NicNetworkMapVO> associations = _nicNetworkMapDao.listByNicId(nicId);
        nicResponse.setTrunked(!associations.isEmpty());
        if (associations.isEmpty()) {
            return;
        }
        nicResponse.setAssociatedNetworks(ApiDBUtils.findAssociatedNetworkResponses(nicId));
    }

    private void addVmRxTxDataToResponse(UserVmJoinVO userVm, UserVmResponse userVmResponse) {
        Long bytesReceived = 0L;
        Long bytesSent = 0L;
        SearchBuilder<UserStatisticsVO> sb = userStatsDao.createSearchBuilder();
        sb.and("deviceId", sb.entity().getDeviceId(), Op.EQ);
        SearchCriteria<UserStatisticsVO> sc = sb.create();
        sc.setParameters("deviceId", userVm.getId());
        for (UserStatisticsVO stat: userStatsDao.search(sc, null)) {
            bytesReceived += stat.getNetBytesReceived() + stat.getCurrentBytesReceived();
            bytesSent += stat.getNetBytesSent() + stat.getCurrentBytesSent();
        }
        userVmResponse.setBytesReceived(bytesReceived);
        userVmResponse.setBytesSent(bytesSent);
    }

    /**
     * The resulting Response attempts to be in line with what is returned from
     * @see com.cloud.api.ApiResponseHelper#{code}createNicResponse(Nic){code}
     */
    @Override
    public UserVmResponse setUserVmResponse(ResponseView view, UserVmResponse userVmData, UserVmJoinVO uvo) {
        Long securityGroupId = uvo.getSecurityGroupId();
        if (securityGroupId != null && securityGroupId.longValue() != 0) {
            SecurityGroupResponse resp = new SecurityGroupResponse();
            resp.setId(uvo.getSecurityGroupUuid());
            resp.setName(uvo.getSecurityGroupName());
            resp.setDescription(uvo.getSecurityGroupDescription());
            resp.setObjectName("securitygroup");
            if (uvo.getAccountType() == Account.Type.PROJECT) {
                resp.setProjectId(uvo.getProjectUuid());
                resp.setProjectName(uvo.getProjectName());
            } else {
                resp.setAccountName(uvo.getAccountName());
            }
            userVmData.addSecurityGroup(resp);
        }

        long nic_id = uvo.getNicId();
        if (nic_id > 0) {
            NicResponse nicResponse = new NicResponse();
            // The numbered comments are to keep track of the data returned from here and ApiResponseHelper.createNicResponse()
            // the data can't be identical but some tidying up/unifying might be possible
            /*1: nicUuid*/
            nicResponse.setId(uvo.getNicUuid());
            /*2: networkUuid*/
            nicResponse.setNetworkid(uvo.getNetworkUuid());
            /*3: vmId makes no sense on a nested nic object so it is omitted here */

            if (uvo.getTrafficType() != null) {
            /*4: trafficType*/
                nicResponse.setTrafficType(uvo.getTrafficType().toString());
            }
            if (uvo.getGuestType() != null) {
                /*5: guestType*/
                nicResponse.setType(uvo.getGuestType().toString());
            }
            /*6: ipAddress*/
            nicResponse.setIpaddress(uvo.getIpAddress());
            /*7: gateway*/
            nicResponse.setGateway(uvo.getGateway());
            /*8: netmask*/
            nicResponse.setNetmask(uvo.getNetmask());
            /*9: networkName*/
            nicResponse.setNetworkName(uvo.getNetworkName());
            /*10: macAddress*/
            nicResponse.setMacAddress(uvo.getMacAddress());
            /*11: IPv6Address*/
            nicResponse.setIp6Address(uvo.getIp6Address());
            /*12: IPv6Gateway*/
            nicResponse.setIp6Gateway(uvo.getIp6Gateway());
            /*13: IPv6Cidr*/
            nicResponse.setIp6Cidr(uvo.getIp6Cidr());
            /* dnsRecordUrl */
            nicResponse.setNicDnsName(uvo.getNicDnsName());

            /*14: deviceId*/
// where do we find           nicResponse.setDeviceId(
// this is probably not String.valueOf(uvo.getNicId())); as this is a db-id
            /*15: broadcastURI*/
            if (uvo.getBroadcastUri() != null) {
                nicResponse.setBroadcastUri(uvo.getBroadcastUri().toString());
            }
            /*16: isolationURI*/
            if (uvo.getIsolationUri() != null) {
                nicResponse.setIsolationUri(uvo.getIsolationUri().toString());
            }
            /*17: default*/
            nicResponse.setIsDefault(uvo.isDefaultNic());
            nicResponse.setDeviceId(String.valueOf(uvo.getNicDeviceId()));
            nicResponse.setEnabled(uvo.isNicEnabled());
            List<NicSecondaryIpVO> secondaryIps = ApiDBUtils.findNicSecondaryIps(uvo.getNicId());
            if (secondaryIps != null) {
                List<NicSecondaryIpResponse> ipList = new ArrayList<NicSecondaryIpResponse>();
                for (NicSecondaryIpVO ip : secondaryIps) {
                    NicSecondaryIpResponse ipRes = new NicSecondaryIpResponse();
                    ipRes.setId(ip.getUuid());
                    ApiResponseHelper.setResponseIpAddress(ip, ipRes);
                    ipList.add(ipRes);
                }
                nicResponse.setSecondaryIps(ipList);
            }
            IpAddress publicIp = ApiDBUtils.findIpByAssociatedVmIdAndNetworkId(uvo.getId(), uvo.getNetworkId());
            if (publicIp != null) {
                nicResponse.setPublicIpId(publicIp.getUuid());
                nicResponse.setPublicIp(publicIp.getAddress().toString());
            }

            populateTrunkNicResponse(nicResponse, nic_id);

            /* 18: extra dhcp options */
            nicResponse.setObjectName("nic");
            List<NicExtraDhcpOptionResponse> nicExtraDhcpOptionResponses = _nicExtraDhcpOptionDao.listByNicId(nic_id)
                    .stream()
                    .map(vo -> new NicExtraDhcpOptionResponse(Dhcp.DhcpOptionCode.valueOfInt(vo.getCode()).getName(), vo.getCode(), vo.getValue()))
                    .collect(Collectors.toList());
            nicResponse.setExtraDhcpOptions(nicExtraDhcpOptionResponses);

            Integer nicNetworkRate = uvo.getNicNetworkRate();
            nicResponse.setNetworkRate(nicNetworkRate != null && nicNetworkRate > 0 ? nicNetworkRate : -1);
            userVmData.addNic(nicResponse);
        }

        long tag_id = uvo.getTagId();
        if (tag_id > 0 && !userVmData.containTag(tag_id)) {
            addTagInformation(uvo, userVmData);
        }

        if (userVmData.hasAnnotation() == null) {
            userVmData.setHasAnnotation(annotationDao.hasAnnotations(uvo.getUuid(),
                    AnnotationService.EntityType.VM.name(), _accountMgr.isRootAdmin(CallContext.current().getCallingAccount().getId())));
        }

        Long affinityGroupId = uvo.getAffinityGroupId();
        if (affinityGroupId != null && affinityGroupId.longValue() != 0) {
            AffinityGroupResponse resp = new AffinityGroupResponse();
            resp.setId(uvo.getAffinityGroupUuid());
            resp.setName(uvo.getAffinityGroupName());
            resp.setDescription(uvo.getAffinityGroupDescription());
            resp.setObjectName("affinitygroup");
            resp.setAccountName(uvo.getAccountName());
            userVmData.addAffinityGroup(resp);
        }

        if (StringUtils.isEmpty(userVmData.getDiskOfferingId()) && !Volume.Type.ROOT.equals(uvo.getVolumeType())) {
            userVmData.setDiskOfferingId(uvo.getDiskOfferingUuid());
            userVmData.setDiskOfferingName(uvo.getDiskOfferingName());
        }

        return userVmData;
    }

    @Override
    public List<UserVmJoinVO> searchByIds(Long... vmIds) {
        // set detail batch query size
        int DETAILS_BATCH_SIZE = 2000;
        String batchCfg = _configDao.getValue("detail.batch.query.size");
        if (batchCfg != null) {
            DETAILS_BATCH_SIZE = Integer.parseInt(batchCfg);
        }
        // query details by batches
        List<UserVmJoinVO> uvList = new ArrayList<UserVmJoinVO>();
        // query details by batches
        int curr_index = 0;
        if (vmIds.length > DETAILS_BATCH_SIZE) {
            while ((curr_index + DETAILS_BATCH_SIZE) <= vmIds.length) {
                Long[] ids = new Long[DETAILS_BATCH_SIZE];
                for (int k = 0, j = curr_index; j < curr_index + DETAILS_BATCH_SIZE; j++, k++) {
                    ids[k] = vmIds[j];
                }
                SearchCriteria<UserVmJoinVO> sc = VmDetailSearch.create();
                sc.setParameters("idIN", ids);
                List<UserVmJoinVO> vms = searchIncludingRemoved(sc, null, null, false);
                if (vms != null) {
                    uvList.addAll(vms);
                }
                curr_index += DETAILS_BATCH_SIZE;
            }
        }
        if (curr_index < vmIds.length) {
            int batch_size = (vmIds.length - curr_index);
            // set the ids value
            Long[] ids = new Long[batch_size];
            for (int k = 0, j = curr_index; j < curr_index + batch_size; j++, k++) {
                ids[k] = vmIds[j];
            }
            SearchCriteria<UserVmJoinVO> sc = VmDetailSearch.create();
            sc.setParameters("idIN", ids);
            List<UserVmJoinVO> vms = searchIncludingRemoved(sc, null, null, false);
            if (vms != null) {
                uvList.addAll(vms);
            }
        }
        return uvList;
    }

    @Override
    public List<UserVmJoinVO> newUserVmView(UserVm... userVms) {

        Hashtable<Long, UserVm> userVmDataHash = new Hashtable<Long, UserVm>();
        for (UserVm vm : userVms) {
            if (!userVmDataHash.containsKey(vm.getId())) {
                userVmDataHash.put(vm.getId(), vm);
            }
        }

        Set<Long> vmIdSet = userVmDataHash.keySet();
        List<UserVmJoinVO> uvms = searchByIds(vmIdSet.toArray(new Long[vmIdSet.size()]));
        // populate transit password field from UserVm
        if (uvms != null) {
            for (UserVmJoinVO uvm : uvms) {
                UserVm v = userVmDataHash.get(uvm.getId());
                uvm.setPassword(v.getPassword());
            }
        }
        return uvms;
    }

    @Override
    public List<UserVmJoinVO> newUserVmView(VirtualMachine... vms) {

        Hashtable<Long,VirtualMachine> userVmDataHash = new Hashtable<>();
        for (VirtualMachine vm : vms) {
            if (!userVmDataHash.containsKey(vm.getId())) {
                userVmDataHash.put(vm.getId(), vm);
            }
        }

        Set<Long> vmIdSet = userVmDataHash.keySet();
        return searchByIds(vmIdSet.toArray(new Long[vmIdSet.size()]));
    }

    @Override
    public List<UserVmJoinVO> listByAccountServiceOfferingTemplateAndNotInState(long accountId, List<State> states,
            List<Long> offeringIds, List<Long> templateIds) {
        SearchBuilder<UserVmJoinVO> userVmSearch = createSearchBuilder();

        userVmSearch.selectFields(userVmSearch.entity().getId(), userVmSearch.entity().getCpu(),
                userVmSearch.entity().getRamSize(), userVmSearch.entity().getGpuCount());

        userVmSearch.and("accountId", userVmSearch.entity().getAccountId(), Op.EQ);
        userVmSearch.and("serviceOfferingId", userVmSearch.entity().getServiceOfferingId(), Op.IN);
        userVmSearch.and("templateId", userVmSearch.entity().getTemplateId(), Op.IN);
        userVmSearch.and("state", userVmSearch.entity().getState(), SearchCriteria.Op.NIN);
        userVmSearch.and("displayVm", userVmSearch.entity().isDisplayVm(), Op.EQ);
        userVmSearch.groupBy(userVmSearch.entity().getId()); // select distinct
        userVmSearch.done();

        SearchCriteria<UserVmJoinVO> sc = userVmSearch.create();
        sc.setParameters("accountId", accountId);
        if (CollectionUtils.isNotEmpty(offeringIds)) {
            sc.setParameters("serviceOfferingId", offeringIds.toArray());
        }
        if (CollectionUtils.isNotEmpty(templateIds)) {
            sc.setParameters("templateId", templateIds.toArray());
        }
        if (CollectionUtils.isNotEmpty(states)) {
            sc.setParameters("state", states.toArray());
        }
        sc.setParameters("displayVm", 1);
        return customSearch(sc, null);
    }

    /**
     * This method fetches instances where
     * 1. lease has expired
     * 2. leaseExpiryActions are valid, either STOP or DESTROY
     * 3. instance State is eligible for expiry action
     * @return list of instances, expiry action can be executed on
     */
    @Override
    public List<UserVmJoinVO> listEligibleInstancesWithExpiredLease() {
        SearchCriteria<UserVmJoinVO> sc = leaseExpiredInstanceSearch.create();
        sc.setParameters("leaseExpired", new Date());
        sc.setParameters("leaseExpiryActions", VMLeaseManager.ExpiryAction.STOP.name(), VMLeaseManager.ExpiryAction.DESTROY.name());
        sc.setParameters("instanceStateNotIn", State.Destroyed, State.Expunging, State.Error, State.Unknown, State.Migrating);
        return listBy(sc);
    }


    /**
     * This method will return instances which are expiring within days
     * in case negative value is given, there won't be any endDate
     *
     * @param days
     * @return
     */
    @Override
    public List<UserVmJoinVO> listLeaseInstancesExpiringInDays(int days) {
        SearchCriteria<UserVmJoinVO> sc = remainingLeaseInDaysSearch.create();
        Date currentDate = new Date();
        sc.setParameters("leaseCurrentDate", currentDate);
        if (days > 0) {
            Calendar calendar = Calendar.getInstance();
            calendar.setTime(currentDate);
            calendar.add(Calendar.DAY_OF_MONTH, days);
            Date nextDate = calendar.getTime();
            sc.setParameters("leaseExpiryEndDate", nextDate);
        }
        return listBy(sc);
    }

    @Override
    public List<UserVmJoinVO> listByZonesHypervisorNotTypesAndOwners(List<Long> zoneIds,
                                                                     Hypervisor.HypervisorType hypervisorType,
                                                                     List<String> excludeTypes, List<Long> accountIds,
                                                                     String domainPath, Filter filter) {
        if (CollectionUtils.isEmpty(zoneIds)) {
            return Collections.emptyList();
        }
        SearchBuilder<UserVmJoinVO> sb = createSearchBuilder();
        sb.and("dataCenterId", sb.entity().getDataCenterId(), SearchCriteria.Op.IN);
        sb.and("hypervisorType", sb.entity().getHypervisorType(), Op.EQ);
        if (CollectionUtils.isNotEmpty(excludeTypes)) {
            sb.and().op("typeNull", sb.entity().getUserVmType(), Op.NULL);
            sb.or("type", sb.entity().getUserVmType(), Op.NOTIN);
            sb.cp();
        }
        boolean accountIdsNotEmpty = CollectionUtils.isNotEmpty(accountIds);
        boolean domainPathNotBlank = StringUtils.isNotBlank(domainPath);
        if (accountIdsNotEmpty || domainPathNotBlank) {
            sb.and().op("account", sb.entity().getAccountId(), Op.IN);
            sb.or("domainPath", sb.entity().getDomainPath(), Op.LIKE);
            sb.cp();
        }
        sb.done();
        SearchCriteria<UserVmJoinVO> sc = sb.create();
        sc.setParameters("dataCenterId", zoneIds.toArray());
        sc.setParameters("hypervisorType", hypervisorType);
        if (CollectionUtils.isNotEmpty(excludeTypes)) {
            sc.setParameters("type", excludeTypes.toArray());
        }
        if (accountIdsNotEmpty) {
            sc.setParameters("account", accountIds.toArray());
        }
        if (domainPathNotBlank) {
            sc.setParameters("domainPath", domainPath + "%");
        }
        return listBy(sc, filter);
    }
}
